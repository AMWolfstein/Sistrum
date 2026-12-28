"""Incremental graph update for pinned CGC (runs inside the managed interpreter).

Starts from a copy of the published graph and applies CGC's own file-modification steps
(the ones its watcher uses): re-index each changed file, then re-link the files that call
into it or inherit from it. Only the touched files are rewritten; the engine then saves
the whole graph once (about two seconds for ~40k nodes).

The facade decides when this is allowed (same file set, a few changed files, graph built
by the same CGC and adapter) and falls back to a full rebuild otherwise.
"""
from __future__ import annotations

import json
import os
import sys
import time
from pathlib import Path
from typing import Any

STATS: dict[str, Any] = {}
CALL_TYPES = ('CALLS', 'HEURISTIC_CALLS')
# Writer methods replaced by direct operations on the engine graph (the engine has no Cypher DELETE).
# cgc_compat fingerprints each of them, so any change in CGC disables the incremental path.
WRITER_METHODS = ('delete_file_from_graph', 'get_caller_file_paths', 'get_inheritance_neighbor_paths',
                  'delete_outgoing_calls_from_files', 'delete_inherits_for_files', 'get_repo_class_lookup')


def _graph():
    engine = sys.modules['kuzu']
    opened = [db for db in engine._OPEN.values() if not db.closed and not db.read_only]
    if len(opened) != 1:
        raise RuntimeError(f'expected one open graph, found {len(opened)}')
    return opened[0].graph


def _ids_at(g, path):
    """Node ids (any label) whose ``path`` property equals ``path``."""
    return {nid for label in g.by_label for nid in g.by_path.get((label, path), ())}


def _path_of(g, nid):
    return g.nodes[nid][1].get('path')


def install_writer_methods(writer_class, normalize_path, normalize_prefix):
    """Give CGC's GraphWriter the six operations the update needs, executed on the engine graph."""
    def get_caller_file_paths(self, file_path_str):
        g = _graph()
        targets = _ids_at(g, file_path_str)
        found = set()
        for rtype, src, dst, _props in g.rels.values():
            if rtype in CALL_TYPES and dst in targets:
                path = _path_of(g, src)
                if path and path != file_path_str:
                    found.add(path)
        return found

    def get_inheritance_neighbor_paths(self, file_path_str):
        g = _graph()
        found = set()
        for rtype, src, dst, _props in g.rels.values():
            if rtype != 'INHERITS':
                continue
            a, b = _path_of(g, src), _path_of(g, dst)
            if a == file_path_str and b and b != file_path_str:
                found.add(b)
            elif b == file_path_str and a and a != file_path_str:
                found.add(a)
        return found

    def delete_outgoing_calls_from_files(self, file_paths):
        g, wanted = _graph(), set(file_paths)
        g.delete_rels([rid for rid, (rtype, src, _d, _p) in g.rels.items()
                       if rtype in CALL_TYPES and _path_of(g, src) in wanted])

    def delete_inherits_for_files(self, file_paths):
        g, wanted = _graph(), set(file_paths)
        g.delete_rels([rid for rid, (rtype, src, dst, _p) in g.rels.items()
                       if rtype == 'INHERITS' and (_path_of(g, src) in wanted or _path_of(g, dst) in wanted)])

    def get_repo_class_lookup(self, repo_path):
        g, prefix, found = _graph(), normalize_prefix(repo_path), {}
        for nid in g.by_label.get('Class', ()):
            props = g.nodes[nid][1]
            path = props.get('path')
            if path and path.startswith(prefix):
                found.setdefault(path, set()).add(props.get('name'))
        return found

    def delete_file_from_graph(self, path):
        g, file_path = _graph(), normalize_path(path)
        files = sorted(g.by_path.get(('File', file_path), ()))
        if not files:
            return
        incoming = {}
        for rid, (rtype, src, dst, _p) in g.rels.items():
            if rtype == 'CONTAINS':
                incoming.setdefault(dst, []).append((rid, src))
        parents, frontier = [], list(files)
        while frontier:
            found = []
            for node in frontier:
                for _rid, src in incoming.get(node, ()):
                    if g.nodes[src][0] == 'Directory':
                        found.append(src)
            parents.extend(found)
            frontier = found
        parent_paths = sorted({_path_of(g, d) for d in parents if _path_of(g, d)}, reverse=True)
        g.delete_rels([rid for rid, (rtype, src, dst, _p) in g.rels.items()
                       if rtype == 'CONTAINS' and src in files and g.nodes[dst][0] == 'Module'])
        elements = {dst for rtype, src, dst, _p in g.rels.values() if rtype == 'CONTAINS' and src in files}
        parameters = {dst for rtype, src, dst, _p in g.rels.values()
                      if rtype == 'HAS_PARAMETER' and src in elements and g.nodes[dst][0] == 'Parameter'}
        g.delete_nodes(set(files) | elements | parameters)
        for directory in parent_paths:
            for nid in sorted(g.by_path.get(('Directory', directory), ())):
                if not any(rtype == 'CONTAINS' and src == nid for rtype, src, _d, _p in g.rels.values()):
                    g.delete_nodes([nid])
        _purge_dangling(g)

    for method in WRITER_METHODS:
        setattr(writer_class, method, locals()[method])


def _purge_dangling(g):
    """Shared pathless nodes nothing refers to any more (modules, external symbols, parameters)."""
    while True:
        refs, imported, parametrized = set(), set(), set()
        for rtype, _src, dst, _p in g.rels.values():
            refs.add(dst)
            if rtype in ('IMPORTS', 'INCLUDES'):
                imported.add(dst)
            elif rtype == 'HAS_PARAMETER':
                parametrized.add(dst)
        doomed = {n for n in g.by_label.get('Module', ()) if n not in imported}
        doomed |= {n for label in ('ExternalClass', 'ExternalFunction') for n in g.by_label.get(label, ()) if n not in refs}
        doomed |= {n for n in g.by_label.get('Parameter', ()) if n not in parametrized}
        if not doomed:
            return
        g.delete_nodes(doomed)


def run(mirror: str, changed: list[str], report: str, status: dict) -> int:
    """Update the open graph for ``changed`` (mirror-relative paths); write a JSON report."""
    started = time.time()
    from codegraphcontext.cli.cli_helpers import _initialize_services
    from codegraphcontext.tools.indexing.persistence import writer as writer_module

    if not (status.get('compatibility') or {}).get('compatible'):
        sys.stderr.write('in-place update refused: CGC differs from the verified version\n')
        return 3
    install_writer_methods(writer_module.GraphWriter, writer_module._normalize_path, writer_module._normalize_prefix)
    repo = Path(mirror).resolve()
    phases: dict[str, float] = {}
    mark = [time.time()]

    def lap(name):
        now = time.time()
        phases[name] = round(now - mark[0], 2)
        mark[0] = now

    db_manager, builder, _finder, _context = _initialize_services(cwd=repo)
    lap('open')
    from codegraphcontext.tools.indexing import pipeline
    supported = set(builder.parsers.keys())
    files = sorted(p for p in repo.rglob('*') if p.is_file() and p.suffix in supported)
    # The pipeline's (cached, pooled) pre-scan; GraphBuilder.pre_scan_imports reaches the unpatched serial one.
    imports_map = pipeline.pre_scan_for_imports(files, builder.parsers.keys(), builder.get_parser)
    lap('pre_scan')
    absolute = [(repo / rel).resolve() for rel in changed]
    changed_strings = {p.as_posix() for p in absolute}
    graph = _graph()
    old_names = {graph.nodes[n][1].get('name') for path in changed_strings for n in _ids_at(graph, path)}

    callers: set[str] = set()
    inheritors: set[str] = set()
    for path in changed_strings:
        callers |= {p for p in builder.get_caller_file_paths(path) if p}
        inheritors |= {p for p in builder.get_inheritance_neighbor_paths(path) if p}
    parsed_all = {}
    for candidate in files:
        parsed = builder.parse_file(repo, candidate)
        if 'error' not in parsed:
            parsed_all[candidate.resolve().as_posix()] = parsed
    lap('parse')
    # A call may start (or stop) resolving to the changed files when they gain (or lose) a symbol of that name.
    new_names = {item.get('name') for path in changed_strings for key in ('functions', 'classes', 'interfaces', 'enums',
                 'structs', 'traits', 'records', 'objects', 'unions') for item in parsed_all.get(path, {}).get(key, [])}
    names = (old_names | new_names) - {None}
    by_name = {path for path, fd in parsed_all.items() if path not in changed_strings
               and any(call.get('name') in names for call in fd.get('function_calls', []))}
    # A class that inherited from an unresolved (external) name must be relinked when that name gets defined here.
    for rtype, src, dst, _props in graph.rels.values():
        if rtype == 'INHERITS' and graph.nodes[dst][0] == 'ExternalClass' and graph.nodes[dst][1].get('name') in names:
            owner = _path_of(graph, src)
            if owner and owner not in changed_strings:
                inheritors.add(owner)
    # Deleting a file's inheritance edges also deletes the edges pointing INTO it, so every file whose class extends
    # one of these (and, repeatedly, theirs) must be relinked too.
    grew = True
    while grew:
        grew = False
        for rtype, src, dst, _props in graph.rels.values():
            if rtype == 'INHERITS' and _path_of(graph, dst) in (inheritors | changed_strings):
                owner = _path_of(graph, src)
                if owner and owner not in inheritors and owner not in changed_strings:
                    inheritors.add(owner)
                    grew = True
    affected = changed_strings | callers | inheritors | by_name
    for path in absolute:
        builder.update_file_in_graph(path, repo, imports_map)
    others = sorted(affected - changed_strings)
    if others:
        builder.delete_outgoing_calls_from_files(others)
    if inheritors:
        builder.delete_inherits_for_files(sorted(inheritors))
    lap('rewrite')
    # Resolve with EVERY file in the candidate pool (it decides ambiguous names, exactly as in a full index) but
    # only the touched files' calls: the other files' edges are unchanged and are not recomputed.
    everything = [fd if path in affected else {**fd, 'function_calls': []} for path, fd in parsed_all.items()]
    keep = {Path(p).resolve().as_posix() for p in affected}
    writer = builder._writer
    original = writer.write_function_call_groups

    def only_touched(*groups):
        return original(*[[row for row in (group or []) if isinstance(row, dict)
                           and Path(str(row.get('caller_file_path', ''))).resolve().as_posix() in keep]
                          for group in groups])
    writer.write_function_call_groups = only_touched
    builder.link_function_calls(everything, imports_map, builder.get_repo_class_lookup(repo))
    writer.write_function_call_groups = original
    lap('calls')
    builder.link_inheritance([fd for fd in everything if Path(fd['path']).resolve().as_posix() in keep], imports_map)
    _purge_dangling(graph)  # external symbols nothing refers to any more
    lap('inherit')
    db_manager.close_driver()
    lap('close')
    STATS.update({'changed': len(absolute), 'callers': len(callers), 'inheritors': len(inheritors),
                  'relinked': len(keep), 'phases': phases, 'seconds': round(time.time() - started, 2)})
    try:
        Path(report).write_text(json.dumps(STATS), encoding='utf-8')
    except OSError:
        pass
    return 0


if __name__ == '__main__':  # pragma: no cover - launched by cgc_adapter through the launcher prelude
    sys.exit(run(sys.argv[1], json.loads(sys.argv[2]), sys.argv[3], {}))
