"""Phase and query profiler for pinned CGC indexing (workflow-owned, opt-in).

Installed by the indexing launcher when WORKFLOW_CGC_PROFILE=<json path> is set. It
wraps (never changes) CGC writer methods, pipeline stages and the engine's Connection.execute
to record call counts and wall time, then writes a JSON report at process exit.
"""
from __future__ import annotations

import atexit
import functools
import json
import os
import re
import threading
import time
from typing import Any, Callable

_LOCK = threading.Lock()
_STATS: dict[str, dict[str, Any]] = {}
_QUERIES: dict[str, dict[str, Any]] = {}
_MEM_JUMPS: list = []
_STARTED = time.time()


def _add(table: dict, key: str, elapsed: float, rows: int = 0) -> None:
    with _LOCK:
        item = table.setdefault(key, {"calls": 0, "seconds": 0.0, "rows": 0})
        item["calls"] += 1
        item["seconds"] += elapsed
        item["rows"] += rows


def _wrap(owner: Any, name: str, key: str) -> None:
    fn = getattr(owner, name, None)
    if fn is None or getattr(fn, "_wf_profiled", False):
        return

    if hasattr(fn, "__code__") and fn.__code__.co_flags & 0x80:  # coroutine function
        @functools.wraps(fn)
        async def awrapper(*a: Any, **k: Any) -> Any:
            t = time.perf_counter()
            try:
                return await fn(*a, **k)
            finally:
                _add(_STATS, key, time.perf_counter() - t)
        awrapper._wf_profiled = True  # type: ignore[attr-defined]
        setattr(owner, name, awrapper)
        return

    @functools.wraps(fn)
    def wrapper(*a: Any, **k: Any) -> Any:
        t = time.perf_counter()
        try:
            return fn(*a, **k)
        finally:
            _add(_STATS, key, time.perf_counter() - t)

    wrapper._wf_profiled = True  # type: ignore[attr-defined]
    setattr(owner, name, wrapper)


def _shape(query: str) -> str:
    q = re.sub(r"\s+", " ", query).strip()
    q = re.sub(r"'[^']*'|\"[^\"]*\"", "?", q)
    q = re.sub(r"\b\d+\b", "N", q)
    return q[:160]


def install(report_path: str) -> None:
    import importlib

    # `kuzu` resolves to the workflow SQLite engine in the indexing process.
    engine = importlib.import_module("kuzu")
    from codegraphcontext.tools.indexing import pipeline
    from codegraphcontext.tools.indexing.persistence import writer as w

    for name in dir(w.GraphWriter):
        if name.startswith(("add_", "write_", "_create_")) and callable(getattr(w.GraphWriter, name)):
            _wrap(w.GraphWriter, name, f"writer.{name}")
    cprof_path = os.environ.get("WORKFLOW_CGC_CPROFILE")
    if cprof_path:  # diagnostics: deterministic profile of the database write phase
        import cProfile
        import pstats

        prof = cProfile.Profile()
        orig_add = w.GraphWriter.add_file_to_graph

        def add_file_to_graph(self: Any, *a: Any, **k: Any) -> Any:
            prof.enable()
            try:
                return orig_add(self, *a, **k)
            finally:
                prof.disable()

        add_file_to_graph._wf_profiled = True  # type: ignore[attr-defined]
        w.GraphWriter.add_file_to_graph = add_file_to_graph

        def dump_cprof() -> None:
            import io
            out = io.StringIO()
            pstats.Stats(prof, stream=out).sort_stats("tottime").print_stats(30)
            with open(cprof_path, "w") as f:
                f.write(out.getvalue())
        atexit.register(dump_cprof)
    for name in ("pre_scan_for_imports", "build_function_call_groups",
                 "build_inheritance_and_csharp_files", "discover_files_to_index",
                 "run_tree_sitter_index_async"):
        if hasattr(pipeline, name):
            _wrap(pipeline, name, f"pipeline.{name}")
    try:
        from codegraphcontext.tools import graph_builder as gb

        _wrap(gb.GraphBuilder, "parse_file", "builder.parse_file")
        _wrap(gb, "run_tree_sitter_index_async", "pipeline.run_tree_sitter_index_async")
    except Exception:
        pass

    original_execute: Callable = engine.Connection.execute
    if not getattr(original_execute, "_wf_profiled", False):
        track_mem = os.environ.get("WORKFLOW_CGC_PROFILE_MEM") == "1"
        capture_path = os.environ.get("WORKFLOW_CGC_CAPTURE")  # diagnostics: query stream
        capture = open(capture_path, "a", encoding="utf-8") if capture_path else None
        page = os.sysconf("SC_PAGE_SIZE") if hasattr(os, "sysconf") else 4096

        def rss_now() -> int:
            with open("/proc/self/statm") as f:
                return int(f.read().split()[1]) * page

        @functools.wraps(original_execute)
        def execute(self: Any, query: Any, parameters: Any = None) -> Any:
            t = time.perf_counter()
            before = rss_now() if track_mem else 0
            if capture is not None:
                try:
                    capture.write(json.dumps({"c": id(self), "q": str(query), "p": parameters},
                                             default=str) + "\n")
                except Exception:
                    pass
            try:
                return original_execute(self, query, parameters) if parameters is not None \
                    else original_execute(self, query)
            finally:
                rows = 0
                if isinstance(parameters, dict):
                    for v in parameters.values():
                        if isinstance(v, list):
                            rows = max(rows, len(v))
                _add(_QUERIES, _shape(str(query)), time.perf_counter() - t, rows)
                if track_mem:
                    delta = rss_now() - before
                    if delta > 8 * 1048576:
                        payload = 0
                        try:
                            payload = len(json.dumps(parameters, default=str)) if parameters else 0
                        except Exception:
                            pass
                        with _LOCK:
                            _MEM_JUMPS.append({"delta_mb": round(delta / 1048576, 1),
                                               "rss_after_mb": round((before + delta) / 1048576, 1),
                                               "rows": rows, "param_bytes": payload,
                                               "shape": _shape(str(query))})
        execute._wf_profiled = True  # type: ignore[attr-defined]
        engine.Connection.execute = execute

    rss_series: list = []

    def sample_rss() -> None:
        while True:
            try:
                with open("/proc/self/statm") as f:
                    pages = int(f.read().split()[1])
                rss_series.append((round(time.time() - _STARTED, 1),
                                   round(pages * os.sysconf("SC_PAGE_SIZE") / 1048576, 1)))
            except (OSError, ValueError, AttributeError):  # no /proc or sysconf: no series
                return
            time.sleep(5)

    threading.Thread(target=sample_rss, daemon=True).start()

    def peak_rss_mb() -> float:
        try:
            with open("/proc/self/status") as f:
                for line in f:
                    if line.startswith("VmHWM:"):
                        return round(int(line.split()[1]) / 1024, 1)
        except OSError:
            pass
        return -1.0

    def dump() -> None:
        queries = sorted(_QUERIES.items(), key=lambda kv: kv[1]["seconds"], reverse=True)
        report = {
            "wall_seconds": round(time.time() - _STARTED, 2),
            "peak_rss_mb": peak_rss_mb(),
            "rss_mb_series": rss_series[::max(1, len(rss_series) // 120)],
            "phases": {k: {**v, "seconds": round(v["seconds"], 3)}
                       for k, v in sorted(_STATS.items(), key=lambda kv: -kv[1]["seconds"])},
            "query_total": {"calls": sum(v["calls"] for v in _QUERIES.values()),
                            "seconds": round(sum(v["seconds"] for v in _QUERIES.values()), 3)},
            "memory_jumps": sorted(_MEM_JUMPS, key=lambda j: -j["delta_mb"])[:25],
            "memory_jump_count": len(_MEM_JUMPS),
            "top_queries": [{"shape": k, **{kk: (round(vv, 3) if isinstance(vv, float) else vv)
                                            for kk, vv in v.items()}} for k, v in queries[:40]],
        }
        try:
            with open(report_path, "w", encoding="utf-8") as f:
                json.dump(report, f, indent=2)
        except OSError:
            pass

    atexit.register(dump)


if __name__ == "__main__" and os.environ.get("WORKFLOW_CGC_PROFILE"):
    install(os.environ["WORKFLOW_CGC_PROFILE"])
