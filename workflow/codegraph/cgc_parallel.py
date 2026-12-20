"""Process-pool parsing and a persistent parse cache for pinned CGC (workflow-owned).

CGC parses files in threads (``asyncio.to_thread(parse_file, …)``); its parsers are
pure Python around tree-sitter, so threads are bound by the GIL. This module replaces
``GraphBuilder.parse_file`` inside the indexing process with:

  1. a lookup in a content-addressed cache (SQLite, workflow/runtime/cache), and
  2. on a miss, parsing in a bounded ``ProcessPoolExecutor`` whose workers each build one
     GraphBuilder (parsers and grammars initialised once per worker) and apply the same
     verified speedups (cgc_speedups) and canonical ordering.

Cache key = SHA-256 of: file bytes, absolute path (parse results embed it), repo path,
is_dependency, CGC version, tree-sitter / tree-sitter-language-pack versions, the SHA-256
of the workflow adapter sources that shape parse output (cgc_speedups, cgc_parallel,
cgc_compat), CGC's INDEX_SOURCE/INDEX_VARIABLES settings and this cache schema. Any
change to an input produces a new key; stale entries are never reused. A corrupt cache
entry is ignored and re-parsed. Files whose parser reads other project files (Solidity
remappings) are never cached. A file that changes while it is parsed is not cached and
fails the index (the mirror hard-links the working tree).

Results are deterministic regardless of worker count: each file is parsed
independently and canonically ordered; CGC's pipeline then consumes them in its own
sorted file order.
"""
from __future__ import annotations

import hashlib
import json
import os
import pickle
import sqlite3
import threading
from concurrent.futures import ProcessPoolExecutor
from typing import Any, Optional

CACHE_SCHEMA = 1
# Parsers that read files other than the one parsed (CGC's Solidity parser loads the
# project's remappings) cannot be keyed by the file alone.
_UNCACHED_EXT = {".sol"}
_POOL: Optional[ProcessPoolExecutor] = None
_WORKER_BUILDER: Any = None
_LOCK = threading.Lock()
STATS = {"cache_hits": 0, "cache_misses": 0, "parsed_in_pool": 0, "workers": 0,
         "cache_errors": 0, "parse_errors": 0, "infra_errors": 0, "infra_error_samples": []}


# --------------------------------------------------------------------------- worker side
class _NullSession:
    def __enter__(self) -> "_NullSession":
        return self

    def __exit__(self, *a: Any) -> bool:
        return False

    def run(self, *a: Any, **k: Any) -> Any:
        class _R:
            def single(self) -> None:
                return None

            def __iter__(self):  # type: ignore[no-untyped-def]
                return iter([])

            def data(self) -> list:
                return []

            def consume(self) -> None:
                return None
        return _R()


class _NullDriver:
    def session(self, **k: Any) -> _NullSession:
        return _NullSession()


class _NullManager:
    """Parsing never touches the database; schema calls go to a null session."""

    def get_driver(self, *a: Any) -> _NullDriver:
        return _NullDriver()

    def get_backend_type(self) -> str:
        return "kuzudb"


def _speedups_module() -> Any:
    import importlib.util

    here = os.path.dirname(os.path.abspath(__file__))
    spec = importlib.util.spec_from_file_location("wf_cgc_speedups",
                                                  os.path.join(here, "cgc_speedups.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)  # type: ignore[union-attr]
    return module


def _worker_init() -> None:
    global _WORKER_BUILDER
    import asyncio
    import logging

    logging.getLogger("codegraphcontext").setLevel(logging.WARNING)
    _speedups_module().install_all()
    from codegraphcontext.core.jobs import JobManager
    from codegraphcontext.tools.graph_builder import GraphBuilder

    _WORKER_BUILDER = GraphBuilder(_NullManager(), JobManager(), asyncio.new_event_loop())


def _worker_parse(repo_path: str, file_path: str, is_dependency: bool) -> bytes:
    from pathlib import Path

    result = _WORKER_BUILDER.parse_file(Path(repo_path), Path(file_path), is_dependency)
    return pickle.dumps(result, protocol=pickle.HIGHEST_PROTOCOL)


# --------------------------------------------------------------------------- cache
def _versions() -> str:
    from importlib.metadata import PackageNotFoundError, version

    parts = []
    for pkg in ("codegraphcontext", "tree-sitter", "tree-sitter-language-pack"):
        try:
            parts.append(f"{pkg}={version(pkg)}")
        except PackageNotFoundError:
            parts.append(f"{pkg}=none")
    try:
        from codegraphcontext.cli.config_manager import get_config_value

        parts.append(f"INDEX_SOURCE={get_config_value('INDEX_SOURCE')}")
        parts.append(f"INDEX_VARIABLES={get_config_value('INDEX_VARIABLES')}")
    except Exception:
        parts.append("config=unavailable")
    here = os.path.dirname(os.path.abspath(__file__))
    code = hashlib.sha256()
    for name in ("cgc_speedups.py", "cgc_parallel.py", "cgc_compat.py"):
        try:
            with open(os.path.join(here, name), "rb") as f:
                code.update(name.encode() + b"\0" + f.read())
        except OSError:
            code.update(name.encode() + b"\0missing")
    parts.append(f"adapter={code.hexdigest()};schema={CACHE_SCHEMA}")
    return ";".join(parts)


class ParseCache:
    def __init__(self, path: Optional[str]):
        self.path = path
        self.conn: Optional[sqlite3.Connection] = None
        self.versions = _versions()
        if path:
            os.makedirs(os.path.dirname(path), exist_ok=True)
            try:
                self.conn = sqlite3.connect(path, check_same_thread=False, timeout=30)
                self.conn.execute("PRAGMA journal_mode=WAL")
                self.conn.execute("CREATE TABLE IF NOT EXISTS parse(key TEXT PRIMARY KEY, "
                                  "result BLOB NOT NULL)")
            except sqlite3.Error:
                STATS["cache_errors"] += 1
                self.conn = None

    def key(self, repo_path: str, file_path: str, is_dependency: bool) -> Optional[str]:
        if os.path.splitext(file_path)[1].lower() in _UNCACHED_EXT:
            return None
        return self.fresh_key(repo_path, file_path, is_dependency)

    def fresh_key(self, repo_path: str, file_path: str, is_dependency: bool) -> Optional[str]:
        try:
            with open(file_path, "rb") as f:
                data = f.read()
        except OSError:
            return None
        h = hashlib.sha256()
        for part in (self.versions, repo_path, file_path, str(bool(is_dependency))):
            h.update(part.encode("utf-8", "surrogateescape") + b"\0")
        h.update(data)
        return h.hexdigest()

    def get(self, key: Optional[str]) -> Any:
        if not key or self.conn is None:
            return None
        try:
            with _LOCK:
                row = self.conn.execute("SELECT result FROM parse WHERE key = ?", (key,)).fetchone()
            return pickle.loads(row[0]) if row else None
        except Exception:
            STATS["cache_errors"] += 1
            return None

    def put(self, key: Optional[str], blob: bytes) -> None:
        if not key or self.conn is None:
            return
        try:
            with _LOCK:
                self.conn.execute("INSERT OR REPLACE INTO parse VALUES (?, ?)", (key, blob))
                self.conn.commit()
        except sqlite3.Error:
            STATS["cache_errors"] += 1


def _infra(stats: dict, message: str) -> None:
    stats["infra_errors"] += 1
    if len(stats["infra_error_samples"]) < 5:
        stats["infra_error_samples"].append(message[:300])


# --------------------------------------------------------------------------- install
def default_workers() -> int:
    """CPU count, bounded by available memory (~400 MB budget per worker)."""
    cpus = os.cpu_count() or 2
    avail = available_memory_mb()
    by_mem = max(1, int(avail / 400)) if avail else cpus
    return max(1, min(cpus, by_mem, 16))


def available_memory_mb() -> Optional[float]:
    """Available memory (Linux MemAvailable); elsewhere half of physical memory."""
    try:
        with open("/proc/meminfo") as f:
            return next(int(line.split()[1]) for line in f
                        if line.startswith("MemAvailable:")) / 1024
    except (OSError, StopIteration, ValueError):
        pass
    try:
        return os.sysconf("SC_PHYS_PAGES") * os.sysconf("SC_PAGE_SIZE") / 2 / 1024 / 1024
    except (AttributeError, OSError, ValueError):
        return None


def install(workers: Optional[int] = None, cache_path: Optional[str] = None) -> list[str]:
    global _POOL
    from codegraphcontext.tools import graph_builder as gb

    current = gb.GraphBuilder.parse_file
    if getattr(current, "_workflow_parallel", False):
        return []
    import importlib
    import sys

    # Worker processes must import the worker functions by name: load this file as the
    # importable module "cgc_parallel" (spawn/forkserver children inherit sys.path).
    here = os.path.dirname(os.path.abspath(__file__))
    if here not in sys.path:
        sys.path.insert(0, here)
    mod = importlib.import_module("cgc_parallel")
    cache = mod.ParseCache(cache_path)  # stats recorded on the reported module
    workers = workers or default_workers()
    mod.STATS["workers"] = workers
    import atexit
    import multiprocessing

    ctx = multiprocessing.get_context("spawn" if os.name == "nt" else "forkserver")
    pool = ProcessPoolExecutor(max_workers=workers, mp_context=ctx, initializer=mod._worker_init)
    mod._POOL = pool
    atexit.register(lambda: pool.shutdown(wait=False, cancel_futures=True))
    stats = mod.STATS

    def parse_file(self: Any, repo_path: Any, file_path: Any, is_dependency: bool = False) -> Any:
        from concurrent.futures.process import BrokenProcessPool

        key = cache.key(str(repo_path), str(file_path), is_dependency)
        hit = cache.get(key)
        if hit is not None:
            stats["cache_hits"] += 1
            return hit
        before = key or cache.fresh_key(str(repo_path), str(file_path), is_dependency)
        stats["cache_misses"] += 1
        try:
            blob = pool.submit(mod._worker_parse, str(repo_path), str(file_path),
                               bool(is_dependency)).result()
        except (BrokenProcessPool, pickle.PicklingError, AttributeError, ImportError,
                OSError) as exc:
            # Infrastructure failure, not a parser result: recorded and fatal for the
            # index (staging validation refuses to publish).
            _infra(stats, f"{file_path}: {exc!r}")
            raise
        except BaseException as exc:
            # CGC's parse_file never raises (it returns an error dict), so anything here
            # comes from the pool (EOFError, UnpicklingError, MemoryError, cancellation).
            # Fatal: staging validation refuses to publish.
            stats["parse_errors"] += 1
            _infra(stats, f"{file_path}: {exc!r}")
            raise
        if cache.fresh_key(str(repo_path), str(file_path), is_dependency) != before:
            _infra(stats, f"{file_path}: changed while it was being indexed")
            raise RuntimeError(f"{file_path} changed while it was being indexed")
        stats["parsed_in_pool"] += 1
        cache.put(key, blob)
        return pickle.loads(blob)

    parse_file._workflow_parallel = True  # type: ignore[attr-defined]
    gb.GraphBuilder.parse_file = parse_file
    return ([f"parsing: process pool x{workers} + content-addressed cache"]
            + install_prescan(mod, pool, cache))


# --------------------------------------------------------------------------- pre-scan
# CGC's pre_scan_for_imports parses every file again (serially) to build the symbol ->
# defining-files map: 57 s on the real repository, repeated on every index. Verified on
# the real repository: merging per-file scanner results in CGC's own file order (with
# CGC's de-duplicating merge) reproduces the original map exactly, including path order
# (21,775 names, identical). Each file's scan is therefore cached by content and run in
# the worker pool on a miss.
def _worker_prescan(ext: str, file_path: str) -> bytes:
    from pathlib import Path

    from codegraphcontext.tools.indexing import pre_scan as ps

    scanner = ps._get_registry().get(ext)
    result = scanner([Path(file_path)], _WORKER_BUILDER.get_parser) if scanner else {}
    return pickle.dumps(result, protocol=pickle.HIGHEST_PROTOCOL)


def install_prescan(mod: Any, pool: Any, cache: "ParseCache") -> list[str]:
    from codegraphcontext.tools.indexing import pipeline
    from codegraphcontext.tools.indexing import pre_scan as ps

    if getattr(pipeline.pre_scan_for_imports, "_workflow_prescan", False):
        return []
    stats = mod.STATS
    stats.setdefault("prescan_hits", 0)
    stats.setdefault("prescan_misses", 0)

    def pre_scan_for_imports(files: list, parsers_keys: Any, get_parser: Any) -> dict:
        files_by_ext: dict = {}
        for file in files:
            ext = ".d.ts" if file.name.endswith(".d.ts") else file.suffix
            if ext in parsers_keys:
                files_by_ext.setdefault(ext, []).append(file)
        registry = ps._get_registry()
        imports_map: dict = {}
        for ext, file_list in files_by_ext.items():
            if not registry.get(ext):
                continue
            results: list = [None] * len(file_list)
            pending = []
            for i, f in enumerate(file_list):
                key = cache.key("prescan:" + ext, str(f), False)
                hit = cache.get(key)
                if hit is not None:
                    stats["prescan_hits"] += 1
                    results[i] = hit
                else:
                    stats["prescan_misses"] += 1
                    before = key or cache.fresh_key("prescan:" + ext, str(f), False)
                    pending.append((i, key, before, f,
                                    pool.submit(mod._worker_prescan, ext, str(f))))
            for i, key, before, f, fut in pending:
                try:
                    blob = fut.result()
                except BaseException as exc:
                    _infra(stats, f"pre-scan {f}: {exc!r}")
                    raise
                if cache.fresh_key("prescan:" + ext, str(f), False) != before:
                    _infra(stats, f"pre-scan {f}: changed while it was being indexed")
                    raise RuntimeError(f"{f} changed while it was being indexed")
                cache.put(key, blob)
                results[i] = pickle.loads(blob)
            per_ext: dict = {}
            for result in results:
                for name, paths in result.items():
                    bucket = per_ext.setdefault(name, [])
                    for p in paths:
                        if p not in bucket:
                            bucket.append(p)
            # CGC's merge across languages (pre_scan.pre_scan_for_imports).
            for name, paths in per_ext.items():
                if not paths:
                    imports_map.setdefault(name, [])
                    continue
                bucket = imports_map.setdefault(name, [])
                seen = set(bucket)
                bucket.extend(p for p in paths if not (p in seen or seen.add(p)))
        return imports_map

    pre_scan_for_imports._workflow_prescan = True  # type: ignore[attr-defined]
    pipeline.pre_scan_for_imports = pre_scan_for_imports
    return ["pre-scan: per-file cache + process pool"]
