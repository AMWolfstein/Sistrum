"""Version-pinned compatibility layer for running pinned CGC on the workflow engine.

The workflow never modifies the installed CodeGraphContext package. Inside the indexing
subprocess (started by ``adapters/cgc.py``) this module:

* registers the workflow SQLite engine (``cgc_sqlite``) under the module name ``kuzu``
  before CGC is imported. CGC selects its embedded backend with
  ``importlib.import_module("kuzu")``, so CGC's analysis, writer and session layer run
  unchanged while the graph is stored in SQLite;
* installs the measured speedups (``cgc_speedups``) and process-pool parsing
  (``cgc_parallel``) only when CGC's version and the SHA-256 of every CGC function they
  depend on match the verified values; otherwise CGC runs unmodified (slower; same
  graph up to CGC's own parse-order variation, see reports/cgc-sqlite-engine.md) and
  the reason is reported;
* writes a status file (``WORKFLOW_CGC_ADAPTER_STATUS``) that the facade validates
  before publishing a graph (engine save, parse infrastructure errors, stats).
"""
from __future__ import annotations

import atexit
import hashlib
import importlib.util
import inspect
import json
import os
import sys
from typing import Any, Optional

ADAPTER_VERSION = 2
PINNED_VERSIONS = {"codegraphcontext": "0.6.13"}
# CGC functions the speedups wrap or reproduce (CGC 0.6.13).
FINGERPRINTS = {
    "kotlin.KotlinTreeSitterParser._collection_lambda_hint":
        "0114fc588bdc74c26491b6e6571b8c441830020d7780118229d658ea851f356c",
    "kotlin.KotlinTreeSitterParser.parse":
        "5511a8d3d04ebece9e14b68960ad15b8e8212fb7992e0f8d0f87b375fc75c2ad",
    "tsm._execute_query_locked":
        "ca3e61e6feaf4541d3972f2de60bc3c9d3dbf35b8102178e5897ba3c1dd84ecb",
    "tsm.execute_query":
        "1dae7607f2f56f5ef2bfe7200ef04b3462529dd99a6c736fac5cbd9e81547ebd",
    "config.load_config":
        "5215e955cc3c70bae3a7244f6b383df4e03a943ed2e8c9c0ecd89650c83f0333",
    "builder.GraphBuilder.parse_file":
        "c62ce0d6ec700082b60f481f7ca2d6e5e43774e2add5d7cc039f1f5885a259fc",
    "embedded.EmbeddedSessionWrapper.run":
        "8a329ffba8ef8eeb5ccd4dfa1a9db351aa560eb3ccfd599dfdd460d77acc9c0e",
    "pipeline.run_tree_sitter_index_async":
        "93fedf6bc54cbfd7a103b6bed782104a1a337806357fb267600ac51fa4d1559f",
    "prescan.pre_scan_for_imports":
        "3375c21c4d5b676631f790ed90e3c103634f1f3cf68348fcb7ac25df8455dc11",
    # In-place update (cgc_incremental): these writer methods are replaced, update_file_in_graph is reused.
    "writer.GraphWriter.delete_file_from_graph":
        "bcda5c12bd2da1afe64c98dd79661f9cb49510db755e47df8e9de00246ed9963",
    "writer.GraphWriter.get_caller_file_paths":
        "6428f526b26da802337d34b758cd1e81d0ccb41c3a655d980a2e7b38cb094faf",
    "writer.GraphWriter.get_inheritance_neighbor_paths":
        "c7806697bec0b9c13b9e02d33e97292bd487c690b3436bf8dbe62cd543cdb87a",
    "writer.GraphWriter.delete_outgoing_calls_from_files":
        "ed393d19420d174422b5ec753c9116633017968bfba74855658fe48bc5e5200c",
    "writer.GraphWriter.delete_inherits_for_files":
        "9b87a0d84c3ea99ccc7fe7516463219211dbd3f346a38dd95ac3db20ec1c9908",
    "writer.GraphWriter.get_repo_class_lookup":
        "b032bc20486a69033aa90c940f8a1982c5a7443756cc02781f4c345fe7446617",
    "writer.GraphWriter._purge_dangling_pathless_nodes":
        "259838e71fe7619af3f3e97ac4aabf467258ca446fddaa0d9caf840dc2214bca",
    "builder.GraphBuilder.update_file_in_graph":
        "432031f2c2e6e3a94a884a799cd3626e888c04acc9aacf57d4fdcd5c640df1cb",
}
_HERE = os.path.dirname(os.path.abspath(__file__))
_STATUS: dict[str, Any] = {"adapter_version": ADAPTER_VERSION, "engine": "workflow-sqlite",
                           "installed": [], "fallbacks": []}


def _load(name: str, alias: str) -> Any:
    if alias in sys.modules:
        return sys.modules[alias]
    spec = importlib.util.spec_from_file_location(alias, os.path.join(_HERE, name))
    module = importlib.util.module_from_spec(spec)
    sys.modules[alias] = module
    spec.loader.exec_module(module)  # type: ignore[union-attr]
    return module


def register_engine() -> Any:
    """Make ``import kuzu`` resolve to the workflow SQLite engine in this process."""
    engine = _load("cgc_sqlite.py", "cgc_sqlite")
    sys.modules["kuzu"] = engine
    return engine


def _resolve(name: str) -> Any:
    from codegraphcontext.cli import config_manager as cm
    from codegraphcontext.core import database_embedded_kuzu as embedded
    from codegraphcontext.tools import graph_builder as builder
    from codegraphcontext.tools.indexing import pipeline
    from codegraphcontext.tools.indexing import pre_scan as prescan
    from codegraphcontext.tools.indexing.persistence import writer
    from codegraphcontext.tools.languages import kotlin
    from codegraphcontext.utils import tree_sitter_manager as tsm

    roots = {"kotlin": kotlin, "tsm": tsm, "config": cm, "builder": builder,
             "embedded": embedded, "pipeline": pipeline, "prescan": prescan, "writer": writer}
    head, *rest = name.split(".")
    obj: Any = roots[head]
    for part in rest:
        obj = getattr(obj, part)
    return obj


def check() -> dict[str, Any]:
    from importlib.metadata import PackageNotFoundError, version

    result: dict[str, Any] = {"adapter_version": ADAPTER_VERSION, "compatible": True,
                              "reasons": [], "versions": {}, "fingerprints": {}}
    for pkg, pinned in PINNED_VERSIONS.items():
        try:
            got = version(pkg)
        except PackageNotFoundError:
            got = None
        result["versions"][pkg] = got
        if got != pinned:
            result["compatible"] = False
            result["reasons"].append(f"{pkg} {got} installed, adapter verified on {pinned}")
    if result["compatible"]:
        for name, expected in FINGERPRINTS.items():
            try:
                actual = hashlib.sha256(inspect.getsource(_resolve(name)).encode()).hexdigest()
            except Exception as exc:
                actual = f"unavailable: {exc}"
            ok = actual == expected
            result["fingerprints"][name] = "match" if ok else "changed"
            if not ok:
                result["compatible"] = False
                result["reasons"].append(f"CGC source changed: {name}")
    if os.environ.get("WORKFLOW_CGC_ADAPTER_FORCE_INCOMPATIBLE") == "1":  # test hook
        result["compatible"] = False
        result["reasons"].append("forced incompatible (WORKFLOW_CGC_ADAPTER_FORCE_INCOMPATIBLE=1)")
    return result


def install(*, optimize: bool = True, workers: Optional[int] = None,
            parse_cache: Optional[str] = None) -> dict[str, Any]:
    """Call in the indexing subprocess before CGC runs (after register_engine())."""
    status_path = os.environ.get("WORKFLOW_CGC_ADAPTER_STATUS")
    if status_path:
        atexit.register(_dump, status_path)
    compat = check()
    _STATUS["compatibility"] = compat
    if not optimize:
        _STATUS["fallbacks"].append({"scope": "speedups", "reason": "disabled by configuration"})
        return _STATUS
    if not compat["compatible"]:
        _STATUS["fallbacks"].append({"scope": "speedups", "reason": "; ".join(compat["reasons"])})
        try:
            from codegraphcontext.utils.debug_log import warning_logger

            warning_logger("[CGC-ADAPTER] CGC differs from the verified version; running CGC "
                           "without workflow speedups: " + "; ".join(compat["reasons"]))
        except Exception:
            pass
        return _STATUS
    speedups = _load("cgc_speedups.py", "cgc_speedups")
    _STATUS["installed"] += speedups.install_all() + speedups.install_engine_batching()
    parallel = _load("cgc_parallel.py", "cgc_parallel_launcher")
    _STATUS["installed"] += parallel.install(workers=workers, cache_path=parse_cache)
    return _STATUS


def _dump(path: str) -> None:
    status = dict(_STATUS)
    engine = sys.modules.get("cgc_sqlite")
    if engine is not None:
        status["engine_saves"] = getattr(engine, "SAVES", [])
        status["engine_unsupported"] = list(getattr(engine, "UNSUPPORTED", []))
        status["engine_errors"] = dict(getattr(engine, "ERRORS", {}))
    parallel = sys.modules.get("cgc_parallel")
    if parallel is not None:
        status["parallel"] = dict(parallel.STATS)
    speedups = sys.modules.get("cgc_speedups")
    if speedups is not None:
        status["speedups"] = dict(speedups.STATS)
    try:
        with open(path, "w", encoding="utf-8") as f:
            json.dump(status, f, indent=2, default=str)
    except OSError:
        pass
