"""Measured, semantics-preserving speedups for pinned CGC analysis (workflow-owned).

Installed by ``cgc_compat.install()`` only when CGC's source fingerprints match the
verified versions; never edits the installed package.

1. Kotlin ``_collection_lambda_hint`` memoization.
   Profile (202-file real sample, single thread): 187.7 s of 216.3 s parsing time was
   ``re.search`` inside ``KotlinTreeSitterParser._collection_lambda_hint``. For every call
   expression it walks up to the file root and runs the same regex on the text of each
   ancestor node, so large ancestors (up to the whole file) are scanned thousands of
   times. The regex result depends only on the ancestor's text, i.e. its byte span in
   the current file, so it is cached per (thread, file, start_byte, end_byte). The rest
   of the method (type lookups that depend on the call site) is unchanged.
"""
from __future__ import annotations

import re
import threading
from typing import Any, Optional

_TLS = threading.local()
_RECEIVER = re.compile(r"([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)\s*\.\s*(forEach|any|map|mapValues)\s*\{",
                       re.S)
_PARAM = re.compile(r"\{\s*([A-Za-z_]\w*)\s*->")
STATS = {"kotlin_lambda_hint_calls": 0, "kotlin_lambda_cache_hits": 0}


def install() -> list[str]:
    from codegraphcontext.tools.languages import kotlin as kt

    cls = kt.KotlinTreeSitterParser
    if getattr(cls._collection_lambda_hint, "_workflow_memo", False):
        return []
    original_parse = cls.parse

    def parse(self: Any, *args: Any, **kwargs: Any) -> Any:
        _TLS.cache = {}  # one file per call, per thread
        try:
            return original_parse(self, *args, **kwargs)
        finally:
            _TLS.cache = {}

    def _collection_lambda_hint(
        self: Any,
        node: Any,
        context: Any,
        enclosing_class: Optional[str],
        raw_var_map: dict,
        raw_declarations: Optional[dict] = None,
        line_number: Optional[int] = None,
    ) -> tuple:
        cache = getattr(_TLS, "cache", None)
        if cache is None:
            cache = _TLS.cache = {}
        STATS["kotlin_lambda_hint_calls"] += 1
        curr = node.parent
        while curr:
            key = (curr.start_byte, curr.end_byte)
            hit = cache.get(key)
            if hit is None:
                text = self._get_node_text(curr)
                if "{" not in text:
                    hit = (False,)
                else:
                    receiver_match = _RECEIVER.search(text)
                    if not receiver_match:
                        hit = (False,)
                    else:
                        param_match = _PARAM.search(text)
                        hit = (True, receiver_match.group(1), receiver_match.group(2),
                               param_match.group(1) if param_match else "it")
                cache[key] = hit
            else:
                STATS["kotlin_lambda_cache_hits"] += 1
            if not hit[0]:
                curr = curr.parent
                continue

            _, receiver_expr, function_name, param_name = hit
            if receiver_expr.endswith(".values"):
                base_name = receiver_expr.rsplit(".", 1)[0]
                receiver_type = self._lookup_raw_variable_type(
                    raw_var_map, base_name, context, enclosing_class, raw_declarations,
                    line_number,
                )
                return param_name, self._map_value_type(receiver_type), None

            receiver_type = self._lookup_raw_variable_type(
                raw_var_map, receiver_expr, context, enclosing_class, raw_declarations,
                line_number,
            )
            if function_name == "mapValues":
                return param_name, None, self._map_value_type(receiver_type)
            return param_name, self._collection_element_type(receiver_type), None
        return None, None, None

    _collection_lambda_hint._workflow_memo = True  # type: ignore[attr-defined]
    cls._collection_lambda_hint = _collection_lambda_hint
    cls.parse = parse
    return ["kotlin: memoized _collection_lambda_hint regex per file"]


# --------------------------------------------------------------------------- 2. query cache
# Profile (158 real Dart files, single thread): 5.3 s of 8.7 s was tree-sitter Query
# compilation in ``tree_sitter_manager._execute_query_locked``: CGC compiles the same
# query string on every call (1,264 compilations). A compiled Query is immutable input
# to QueryCursor, and CGC already serialises query execution with _QUERY_LOCK, so the
# compiled object is cached per (language, query string).
_QUERY_CACHE: dict = {}


def install_query_cache() -> list[str]:
    from codegraphcontext.utils import tree_sitter_manager as tsm

    original = tsm._execute_query_locked
    if getattr(original, "_workflow_query_cache", False):
        return []

    def _execute_query_locked(Query: Any, language: Any, query_string: str, node: Any) -> Any:
        def cached_query(lang: Any, qs: str) -> Any:
            key = (id(lang), qs)
            q = _QUERY_CACHE.get(key)
            if q is None:
                q = Query(lang, qs)
                _QUERY_CACHE[key] = (q, lang)  # keep lang alive so id() stays unique
                return q
            return q[0]
        return original(cached_query, language, query_string, node)

    _execute_query_locked._workflow_query_cache = True  # type: ignore[attr-defined]
    tsm._execute_query_locked = _execute_query_locked
    return ["tree-sitter: compiled query cache"]


# --------------------------------------------------------------------------- 3. determinism
# CGC parsers return several lists in an order that varies between calls in one process
# (sets of tree-sitter nodes): measured on the real sample for functions, classes,
# variables, imports and function_calls (C/C++, Dart, Rust) and Rust struct `bases`.
# Contents are identical; only order varies. Order can change which of two colliding
# (name, line) symbols gets occurrence_index 0, so the parse result is put in a
# canonical order: top-level item lists by source position, then full content; Rust
# `bases` (a derive set) sorted. Argument lists and other ordered fields are untouched.
_ORDERED_KEYS = ("functions", "classes", "variables", "imports", "function_calls", "structs",
                 "enums", "unions", "macros", "traits", "interfaces", "records", "properties",
                 "mixins", "extensions", "modules", "objects", "enum_members", "typealiases")


def _canonical_key(item: Any) -> tuple:
    import json as _json

    if isinstance(item, dict):
        line = item.get("line_number")
        line = line if isinstance(line, int) else -1
        return (line, _json.dumps(item, sort_keys=True, default=str))
    return (-1, repr(item))


def canonicalize(result: Any) -> Any:
    if not isinstance(result, dict):
        return result
    for key in _ORDERED_KEYS:
        value = result.get(key)
        if isinstance(value, list) and len(value) > 1:
            if result.get("lang") == "rust" and key == "structs":
                for item in value:
                    if isinstance(item, dict) and isinstance(item.get("bases"), list):
                        item["bases"] = sorted(item["bases"], key=str)
            result[key] = sorted(value, key=_canonical_key)
        elif isinstance(value, list) and result.get("lang") == "rust" and key == "structs":
            for item in value:
                if isinstance(item, dict) and isinstance(item.get("bases"), list):
                    item["bases"] = sorted(item["bases"], key=str)
    return result


def install_deterministic_parse() -> list[str]:
    from codegraphcontext.tools import graph_builder as gb

    original = gb.GraphBuilder.parse_file
    if getattr(original, "_workflow_canonical", False):
        return []

    def parse_file(self: Any, *args: Any, **kwargs: Any) -> Any:
        return canonicalize(original(self, *args, **kwargs))

    parse_file._workflow_canonical = True  # type: ignore[attr-defined]
    gb.GraphBuilder.parse_file = parse_file
    return ["parse output: canonical ordering"]


# Measured on the real repository: tree-sitter returns the captures of one query in a
# different order across re-parses of identical source in one process (Rust
# cap-primitives fs/file.rs: trait captures at lines 182, 94 or 94, 182). CGC parsers
# that keep the last item per name (Rust `_find_types`: cfg-gated variants of one
# trait/struct) then keep a different definition from run to run. Captures are put in
# a canonical order: grouped by capture name in the order the names appear in the
# query text, document order inside each group (outer node first). The set of captures
# is unchanged.
def _capture_rank(query_string: str) -> dict:
    names = re.findall(r"@([\w.]+)", query_string)
    return {n: i for i, n in reversed(list(enumerate(names)))}


def canonical_captures(captures: Any, query_string: str) -> Any:
    if not isinstance(captures, list) or not captures:
        return captures
    first = captures[0]
    if not (isinstance(first, tuple) and len(first) == 2 and isinstance(first[1], str)
            and hasattr(first[0], "start_byte")):
        return captures
    rank = _capture_rank(query_string)
    return sorted(captures, key=lambda c: (rank.get(c[1], len(rank)), c[0].start_byte,
                                           -c[0].end_byte, c[1]))


def install_canonical_captures() -> list[str]:
    from codegraphcontext.utils import tree_sitter_manager as tsm

    current = tsm._execute_query_locked
    if getattr(current, "_workflow_canonical_captures", False):
        return []

    def _execute_query_locked(Query: Any, language: Any, query_string: str, node: Any) -> Any:
        return canonical_captures(current(Query, language, query_string, node), query_string)

    _execute_query_locked._workflow_canonical_captures = True  # type: ignore[attr-defined]
    _execute_query_locked._workflow_query_cache = getattr(  # type: ignore[attr-defined]
        current, "_workflow_query_cache", False)
    tsm._execute_query_locked = _execute_query_locked
    return ["tree-sitter: canonical capture order"]


def install_all() -> list[str]:
    return (install() + install_query_cache() + install_canonical_captures()
            + install_deterministic_parse() + install_config_cache())


# --------------------------------------------------------------------------- 4. engine batching
# CGC splits UNWIND batches that contain a node MERGE into one query per row to avoid a
# KuzuDB planner bug (CGC#1605). The workflow SQLite engine executes UNWIND rows one at
# a time, in order — exactly the per-row semantics — so the split only adds overhead
# (one translation + execution per row). Only valid with the workflow SQLite engine.
def install_engine_batching() -> list[str]:
    from codegraphcontext.core import database_embedded_kuzu as k

    cls = k.EmbeddedSessionWrapper
    original = cls.run
    if getattr(original, "_workflow_engine_batching", False):
        return []

    def run(self: Any, query: Any, **parameters: Any) -> Any:
        self._skip_unwind_fallback = True
        return original(self, query, **parameters)

    run._workflow_engine_batching = True  # type: ignore[attr-defined]
    cls.run = run
    return ["session: batched UNWIND (SQLite engine executes rows in order)"]


# --------------------------------------------------------------------------- 5. config cache
# Profile (202-file sample, database write phase): ~7 s of 21 s was YAML parsing.
# Every ``get_config_value`` -> ``load_config`` -> ``find_local_env`` ->
# ``load_context_config`` re-reads and YAML-parses ~/.codegraphcontext/config.yaml (twice
# per file write, plus secret-redaction checks). Inside one indexing process the
# workflow-owned HOME/config files do not change, so ``load_config`` is cached. The cache
# is invalidated exactly: by any write/delete on ``os.environ`` (CGC sets a few variables
# at start/end of a run; a counter on os._Environ mutations tracks them) and by any
# change of the config files' mtimes. A copy is returned to every caller.
_CONFIG_CACHE: dict = {}
_ENV_VERSION = [0]


def _install_env_counter() -> None:
    import os as _os

    cls = type(_os.environ)
    if getattr(cls.__setitem__, "_workflow_env_counter", False):
        return
    orig_set, orig_del = cls.__setitem__, cls.__delitem__

    def __setitem__(self: Any, key: Any, value: Any) -> None:
        _ENV_VERSION[0] += 1
        orig_set(self, key, value)

    def __delitem__(self: Any, key: Any) -> None:
        _ENV_VERSION[0] += 1
        orig_del(self, key)

    __setitem__._workflow_env_counter = True  # type: ignore[attr-defined]
    cls.__setitem__, cls.__delitem__ = __setitem__, __delitem__


def install_config_cache() -> list[str]:
    import os as _os

    from codegraphcontext.cli import config_manager as cm

    original = cm.load_config
    if getattr(original, "_workflow_config_cache", False):
        return []
    _install_env_counter()
    files = [getattr(cm, "CONFIG_FILE", None), getattr(cm, "CONTEXT_CONFIG_FILE", None)]

    def _mtimes() -> tuple:
        out = []
        for f in files:
            try:
                out.append(_os.stat(f).st_mtime_ns if f is not None else None)
            except OSError:
                out.append(None)
        return tuple(out)

    def load_config() -> dict:
        key = (_ENV_VERSION[0], _mtimes())
        cached = _CONFIG_CACHE.get(key)
        if cached is None:
            cached = original()
            _CONFIG_CACHE.clear()
            _CONFIG_CACHE[(_ENV_VERSION[0], _mtimes())] = cached
        return dict(cached)

    load_config._workflow_config_cache = True  # type: ignore[attr-defined]
    cm.load_config = load_config
    return ["config: load_config cached per process (env-keyed)"]
