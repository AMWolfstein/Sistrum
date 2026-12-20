#!/usr/bin/env python3
"""Code-to-test relationships derived from the existing CGC/LSP map.

No graph is built here and no test is executed. Links are classified by evidence strength so a missing
edge is never proof of missing coverage:

* ``confirmed`` - a CALLS edge the language server confirmed, or CGC resolved exactly.
* ``inferred``  - a heuristic CALLS edge (name-only binding).
* ``imports``   - an IMPORT edge; lower confidence than a call.
* ``indirect``  - reaches code through one intermediate non-test file.
* ``uncertain`` - a shared platform-channel name or a native boundary candidate.

Shared tests are tests that reach more than one code file; shared code is code reached by more than
one test. Dynamic/native/reflection paths remain candidates and must be verified by reading source.
"""
from __future__ import annotations

import re

TEST_PATH = re.compile(r'(^|/)(tests?|__tests__|androidTest|integration_test|test_driver)/|(^|/)test_[^/]*\.py$|'
                       r'(_test|_tests|\.test|\.spec|Test|Tests|IT)\.[A-Za-z]+$|(^|/)src/test/')


def is_test(path):
    return bool(TEST_PATH.search(path))


def _nodes(data):
    return {node['id']: node for node in data.get('nodes', []) if node.get('id')}


def _links_for_test(start, nodes, adjacency, max_depth=2):
    """{code file: {'kind', 'confidence', 'symbols', 'via'}} reachable from one test node."""
    found = {}
    queue = [(start, 0, [])]
    seen = {start}
    while queue:
        current, depth, path = queue.pop(0)
        if depth >= max_depth:
            continue
        for edge in adjacency.get(current, []):
            target = edge.get('target')
            node = nodes.get(target)
            if not node or target in seen or is_test(node.get('source_file', '')):
                continue
            relation = edge.get('relation')
            if relation not in ('calls', 'imports'):
                continue
            code_file = node['source_file']
            direct = depth == 0
            if relation == 'calls':
                if direct:
                    kind = 'confirmed' if edge.get('confidence') == 'EXTRACTED' else 'inferred'
                else:
                    kind = 'indirect'
            elif direct:
                kind = 'imports'
            else:
                kind = 'indirect'
            rank = {'confirmed': 4, 'imports': 3, 'inferred': 2, 'indirect': 1}
            old = found.get(code_file)
            if old is None or rank[kind] > rank[old['kind']]:
                found[code_file] = {'kind': kind, 'confidence': edge.get('confidence', 'INFERRED'),
                                    'symbols': {node.get('label') or node.get('name') or '?'}, 'via': path}
            else:
                old['symbols'].add(node.get('label') or node.get('name') or '?')
            seen.add(target)
            queue.append((target, depth + 1, [*path, current]))
    return found


def links(data):
    """Test file -> application code relationships from one saved map."""
    nodes = _nodes(data)
    adjacency = {}
    for edge in data.get('edges', []):
        if edge.get('relation') in ('calls', 'imports') and edge.get('source') in nodes:
            adjacency.setdefault(edge['source'], []).append(edge)
    channels = {}
    for record in data.get('platform_channels', []):
        if record.get('name') and record.get('file'):
            channels.setdefault(record['name'], set()).add(record['file'])
    native_files = set()
    for record in data.get('native_bindings', []):
        if record.get('file'):
            native_files.add(record['file'])
        for candidate in record.get('candidates', []):
            if candidate.get('file'):
                native_files.add(candidate['file'])
    tests = {}
    for node in nodes.values():
        if node.get('kind') != 'file' and is_test(node.get('source_file', '')):
            for code_file, link in _links_for_test(node['id'], nodes, adjacency).items():
                row = tests.setdefault(node['source_file'], {}).setdefault(
                    code_file, {'kind': link['kind'], 'confidence': link['confidence'], 'symbols': set(), 'via': link['via']})
                rank = {'confirmed': 4, 'imports': 3, 'inferred': 2, 'indirect': 1}
                if rank[link['kind']] > rank[row['kind']]:
                    row.update(kind=link['kind'], confidence=link['confidence'], via=link['via'])
                row['symbols'] |= link['symbols']
    # A shared platform-channel name is a candidate, never a call.
    for test_file, code_files in tests.items():
        for name, owners in channels.items():
            if test_file not in owners:
                continue
            for owner in owners - {test_file}:
                if owner not in code_files:
                    code_files[owner] = {'kind': 'uncertain', 'confidence': 'INFERRED', 'symbols': {name}, 'via': []}
    for test_file in list(tests):
        for code_file, row in tests[test_file].items():
            row['native'] = code_file in native_files
            if row['native'] and row['kind'] == 'confirmed':
                row['kind'] = 'inferred' if row['confidence'] != 'EXTRACTED' else 'confirmed'
    reached = {}
    for test_file, code_files in tests.items():
        for code_file in code_files:
            reached.setdefault(code_file, set()).add(test_file)
    table = []
    for test_file, code_files in sorted(tests.items()):
        rows = []
        for code_file, link in sorted(code_files.items(), key=lambda item: (item[1]['kind'], item[0])):
            old = link
            rows.append({'file': code_file, 'kind': old['kind'], 'confidence': old['confidence'],
                         'confirmed': 1 if old['kind'] == 'confirmed' else 0,
                         'guessed': 1 if old['kind'] in ('inferred', 'uncertain') else 0,
                         'imports': 1 if old['kind'] == 'imports' else 0,
                         'indirect': 1 if old['kind'] == 'indirect' else 0,
                         'uncertain': 1 if old['kind'] == 'uncertain' else 0,
                         'native': old['native'], 'symbols': sorted(old['symbols'])[:10],
                         'via': old['via']})
        table.append({'test': test_file, 'shared': len(rows) > 1, 'code': rows})
    summary = {kind: sum(1 for row in table for item in row['code'] if item['kind'] == kind)
               for kind in ('confirmed', 'inferred', 'imports', 'indirect', 'uncertain')}
    summary['tests'] = len(table)
    summary['links'] = sum(len(row['code']) for row in table)
    summary['shared_tests'] = sum(row['shared'] for row in table)
    summary['shared_code'] = sum(1 for files in reached.values() if len(files) > 1)
    return {'summary': summary, 'tests': table, 'reached': {path: sorted(files) for path, files in sorted(reached.items())}}


def affected(data, code_file):
    """Reverse view: tests that reach one code file, strongest evidence first."""
    result = links(data)
    rows = [{'test': row['test'], **item}
            for row in result['tests'] for item in row['code'] if item['file'] == code_file]
    rank = {'confirmed': 4, 'imports': 3, 'inferred': 2, 'indirect': 1, 'uncertain': 0}
    return {'file': code_file, 'tests': sorted(rows, key=lambda row: (-rank[row['kind']], row['test'])),
            'status': 'RAN' if rows else 'UNVERIFIED',
            'note': 'No row is not proof that no test covers this file.'}
