#!/usr/bin/env python3
"""Optional graph-backed structural checks over the existing CGC/LSP map.

These are suggestions, not dead-code proof. Thresholds are conservative/configurable under ``graph``
in audit-config.json. Import cycles are read from source because CGC often has no IMPORTS edges.
"""
from __future__ import annotations

import hashlib
import posixpath
import re
from pathlib import Path

DEFAULTS = {'function_lines': 120, 'class_lines': 500, 'fan_out': 25, 'flat_directory_files': 40}
SKIP_LABELS = {'module', '<module>', '__init__'}
SOURCE_SUFFIXES = ('.dart', '.py', '.rs', '.kt', '.java', '.c', '.cc', '.cpp', '.cxx', '.h', '.hh', '.hpp', '.hxx', '.swift', '.lua')
_PACKAGE_CACHE = {}


def _line(node):
    value = node.get('source_location', 'L1')
    try:
        return int(str(value).removeprefix('L'))
    except ValueError:
        return 1


def _finding(code, path, line, message):
    return {'code': code, 'path': path, 'line': line, 'message': message, 'categories': ['architecture'],
            'severity': 'warning', 'confidence': 'REVIEW_REQUIRED', 'evidence': 'graph-structural'}


def _package_name(root):
    key = str(Path(root).resolve())
    if key not in _PACKAGE_CACHE:
        name = None
        try:
            match = re.search(r'^name:\s*([A-Za-z_][\w-]*)', (Path(root) / 'pubspec.yaml').read_text(encoding='utf-8'), re.M)
            name = match.group(1) if match else None
        except OSError:
            pass
        _PACKAGE_CACHE[key] = name
    return _PACKAGE_CACHE[key]


def _add(found, known, language, candidate):
    target = posixpath.normpath(candidate.replace('\\', '/'))
    if target in ('.', '') or target.startswith('../') or target == '..':
        return
    while target.startswith('./'):
        target = target[2:]
    suffixes = ('.dart',) if language == 'dart' else ('.py',) if language == 'python' else ('.rs',) if language == 'rust' else SOURCE_SUFFIXES
    candidates = [target] if Path(target).suffix else [target + suffix for suffix in suffixes]
    if language == 'python':
        candidates += [posixpath.join(target, '__init__.py')]
    elif language == 'dart':
        candidates += [posixpath.join(target, 'package.dart')]
    for item in candidates:
        if item in known:
            found.add(item)
            return


def _python_imports(text, path, known, found):
    base = posixpath.dirname(path)
    for raw in text.splitlines():
        line = raw.strip()
        match = re.match(r'^from\s+(\.+)([\w.]*)\s+import\s+(.+?)(?:\s*#.*)?$', line)
        if match:
            dots, module, names = match.groups()
            prefix = '../' * max(0, len(dots) - 1)
            anchor = posixpath.normpath(posixpath.join(base, prefix + module.replace('.', '/')))
            _add(found, known, 'python', anchor)
            for name in re.split(r'\s*,\s*', names.strip('() ')):
                name = name.split(' as ')[0].strip()
                if name and name != '*':
                    _add(found, known, 'python', posixpath.join(anchor, name.replace('.', '/')))
            continue
        match = re.match(r'^from\s+([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)\s+import\s+(.+?)(?:\s*#.*)?$', line)
        if match:
            module, names = match.groups()
            anchor = module.replace('.', '/')
            _add(found, known, 'python', anchor)
            _add(found, known, 'python', posixpath.join(base, anchor))
            for name in re.split(r'\s*,\s*', names.strip('() ')):
                name = name.split(' as ')[0].strip()
                if name and name != '*':
                    _add(found, known, 'python', posixpath.join(anchor, name))
                    _add(found, known, 'python', posixpath.join(base, anchor, name))
            continue
        match = re.match(r'^import\s+(.+?)(?:\s*#.*)?$', line)
        if match:
            for item in re.split(r'\s*,\s*', match.group(1)):
                name = item.split(' as ')[0].strip()
                if not name or not re.match(r'^[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*$', name):
                    continue
                module = name.replace('.', '/')
                _add(found, known, 'python', module)
                _add(found, known, 'python', posixpath.join(base, module))


def _imports(root, path, known):
    try:
        text = (Path(root) / path).read_text(encoding='utf-8', errors='replace')
    except OSError:
        return set()
    base = posixpath.dirname(path)
    found = set()

    if path.endswith('.dart'):
        for value in re.findall(r"^\s*(?:import|export)\s+['\"]([^'\"]+)", text, re.M):
            if value.startswith('dart:'):
                continue
            if value.startswith('package:'):
                package, _, rest = value[len('package:'):].partition('/')
                if package == _package_name(root):
                    _add(found, known, 'dart', posixpath.join('lib', rest))
                continue
            _add(found, known, 'dart', posixpath.join(base, value))
    elif path.endswith('.py'):
        _python_imports(text, path, known, found)
    elif path.endswith('.rs'):
        for value in re.findall(r'^\s*(?:pub\s+)?mod\s+(\w+)\s*;', text, re.M):
            _add(found, known, 'rust', posixpath.join(base, value))
            _add(found, known, 'rust', posixpath.join(base, value, 'mod'))
    elif path.endswith(('.c', '.cc', '.cpp', '.h', '.hpp', '.cxx', '.hh', '.hxx')):
        for value in re.findall(r'^\s*#\s*include\s+"([^"]+)"', text, re.M):
            _add(found, known, 'c', posixpath.join(base, value))
    return found


def _cycles(root, nodes, scope_files=None, selected=None):
    files = {path for path in (scope_files or []) if path}
    files |= {node.get('source_file') for node in nodes.values() if node.get('source_file')}
    files = {path for path in files if Path(path).suffix in SOURCE_SUFFIXES and (Path(root) / path).is_file()}
    graph = {path: _imports(root, path, files) for path in sorted(files)}
    # Iterative Kosaraju: linear, no Python recursion limit on long import chains.
    visited, order = set(), []
    for start in sorted(graph):
        if start in visited:
            continue
        visited.add(start)
        stack = [(start, iter(sorted(graph[start])))]
        while stack:
            node, edges = stack[-1]
            try:
                nxt = next(edges)
            except StopIteration:
                order.append(node)
                stack.pop()
                continue
            if nxt not in visited:
                visited.add(nxt)
                stack.append((nxt, iter(sorted(graph[nxt]))))
    reverse = {path: set() for path in graph}
    for source, targets in graph.items():
        for target in targets:
            reverse[target].add(source)
    seen_components, components = set(), []
    for start in reversed(order):
        if start in seen_components:
            continue
        component, stack = [], [start]
        seen_components.add(start)
        while stack:
            node = stack.pop()
            component.append(node)
            for previous in sorted(reverse[node]):
                if previous not in seen_components:
                    seen_components.add(previous)
                    stack.append(previous)
        if len(component) > 1 or start in graph.get(start, ()):
            components.append(tuple(sorted(component)))
    found, seen = [], set()
    selected = set(selected or ())
    for component in sorted(set(components)):
        key = tuple(sorted(component))
        if key in seen:
            continue
        seen.add(key)
        path = next((item for item in component if not selected or item in selected), component[0])
        found.append(_finding('import_cycle', path, 1,
                              'Import cycle: ' + ' -> '.join([*component, component[0]])))
    return found


def _spans(nodes):
    found = []
    for node in nodes:
        if node.get('kind') not in ('function', 'class') or str(node.get('label', '')).lower() in SKIP_LABELS:
            continue
        start, end = _line(node), int(node.get('end_line') or _line(node))
        span = max(0, end - start + 1)
        limit = DEFAULTS['function_lines'] if node['kind'] == 'function' else DEFAULTS['class_lines']
        if span > limit:
            found.append(_finding('oversized_' + node['kind'], node.get('source_file', ''), start,
                                  f'{node["kind"]} {node.get("label") or "?"} spans {span} lines (limit {limit})'))
    return found


def _fan_out(nodes, edges):
    outgoing = {}
    for edge in edges:
        if edge.get('relation') == 'calls':
            outgoing[edge.get('source')] = outgoing.get(edge.get('source'), 0) + 1
    return [_finding('high_fan_out', node.get('source_file', ''), _line(node),
                     f'Function {node.get("label") or "?"} has {count} outgoing calls (limit {DEFAULTS["fan_out"]})')
            for node in nodes if node.get('kind') == 'function' and (count := outgoing.get(node.get('id'), 0)) > DEFAULTS['fan_out']]


def _normalized_body(root, node):
    path = (Path(root) / node.get('source_file', '')).resolve()
    try:
        path.relative_to(Path(root).resolve())
        lines = path.read_text(encoding='utf-8', errors='replace').splitlines()
        start, end = _line(node), int(node.get('end_line') or _line(node))
        body = '\n'.join(lines[max(0, start - 1):end]).strip()
    except (OSError, ValueError):
        return None
    if len(body) < 80:
        return None
    # Drop the declaration/signature so two functions with the same body but different names match.
    brace = body.find('{')
    if brace >= 0:
        body = body[brace + 1:]
    else:
        body = body.split('\n', 1)[1] if '\n' in body else ''
    body = re.sub(r'\s+', ' ', body).strip()
    return body or None


def _bodies(nodes, root):
    seen, found = {}, []
    for node in nodes:
        if node.get('kind') != 'function' or str(node.get('label', '')).lower() in SKIP_LABELS:
            continue
        body = _normalized_body(root, node)
        if not body:
            continue
        digest = hashlib.sha256(body.encode()).hexdigest()
        if digest in seen and seen[digest] != node.get('source_file'):
            found.append(_finding('duplicate_body', node.get('source_file', ''), _line(node),
                                  f'Function {node.get("label") or "?"} duplicates a body in {seen[digest]}'))
        else:
            seen[digest] = node.get('source_file', '')
    return found


def _flat_dirs(nodes):
    directories = {}
    for node in nodes:
        if node.get('kind') == 'file':
            path = Path(node.get('source_file', ''))
            directories.setdefault(str(path.parent), set()).add(str(path))
    return [_finding('flat_directory', directory, 1, f'{len(files)} source files in one directory (limit {DEFAULTS["flat_directory_files"]})')
            for directory, files in sorted(directories.items())
            if directory != '.' and len(files) > DEFAULTS['flat_directory_files']]


def checks(root, data, config=None, selected=None):
    """Graph-backed architecture findings; empty when the map has no usable nodes."""
    graph = (config or {}).get('graph', {})
    old = DEFAULTS.copy()
    try:
        DEFAULTS.update({key: value for key, value in graph.items() if key in DEFAULTS})
        nodes = {node['id']: node for node in data.get('nodes', []) if node.get('id')}
        edges = data.get('edges', [])
        scope_files = (data.get('scope') or {}).get('files') or []
        return (_cycles(root, nodes, scope_files, selected) + _spans(nodes.values()) + _fan_out(nodes.values(), edges)
                + _bodies(nodes.values(), Path(root)) + _flat_dirs(nodes.values()))
    finally:
        DEFAULTS.clear(); DEFAULTS.update(old)
