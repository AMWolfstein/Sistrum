"""Language-server overlay: extraction cache and merge into the published graph (no CGC and no real server needed)."""
from __future__ import annotations
import json
import os
import sqlite3
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

import lsp_overlay as overlay

FAKE_SERVER = textwrap.dedent('''
    import json, re, sys
    from pathlib import Path
    from urllib.parse import unquote, urlparse
    root = Path.cwd()
    opened = {}

    def read():
        length = 0
        while True:
            line = sys.stdin.buffer.readline()
            if not line:
                return None
            line = line.strip()
            if not line:
                break
            if line.lower().startswith(b'content-length'):
                length = int(line.split(b':')[1])
        return json.loads(sys.stdin.buffer.read(length))

    def send(message):
        body = json.dumps(message).encode()
        sys.stdout.buffer.write(b'Content-Length: %d\\r\\n\\r\\n' % len(body) + body)
        sys.stdout.buffer.flush()

    def functions(text):
        found = []
        for number, line in enumerate(text.splitlines()):
            match = re.match(r'def (\\w+)\\(', line)
            if match:
                found.append((match.group(1), number, match.start(1)))
        return found

    def body(text, name):
        lines, out, inside = text.splitlines(), [], False
        for number, line in enumerate(lines):
            if line.startswith('def '):
                inside = line.startswith(f'def {name}(')
            elif inside:
                out.append((number, line))
        return out

    def rng(number, column, width):
        return {'start': {'line': number, 'character': column}, 'end': {'line': number, 'character': column + width}}

    with open(root / 'requests.log', 'a') as log:
        while True:
            message = read()
            if message is None:
                break
            method, params = message.get('method'), message.get('params') or {}
            log.write(method + '\\n'); log.flush()
            if method == 'initialize':
                send({'jsonrpc': '2.0', 'id': message['id'], 'result': {'capabilities': {}}})
            elif method == 'textDocument/didOpen':
                opened[params['textDocument']['uri']] = params['textDocument']['text']
            elif method == 'textDocument/documentSymbol':
                text = opened[params['textDocument']['uri']]
                send({'jsonrpc': '2.0', 'id': message['id'], 'result': [
                    {'name': name, 'kind': 12, 'range': rng(n, 0, 1), 'selectionRange': rng(n, c, len(name))}
                    for name, n, c in functions(text)]})
            elif method == 'textDocument/prepareCallHierarchy':
                uri, line = params['textDocument']['uri'], params['position']['line']
                name = next(n for n, number, _ in functions(opened[uri]) if number == line)
                send({'jsonrpc': '2.0', 'id': message['id'], 'result': [
                    {'name': name, 'uri': uri, 'kind': 12, 'range': rng(line, 0, 1), 'selectionRange': rng(line, 4, len(name))}]})
            elif method == 'callHierarchy/outgoingCalls':
                item = params['item']
                text = opened[item['uri']]
                calls = []
                for number, line in body(text, item['name']):
                    for called in re.findall(r'(\\w+)\\(', line):
                        for path in sorted(root.glob('*.py')):
                            for name, n, c in functions(path.read_text()):
                                if name == called and name != item['name']:
                                    calls.append({'to': {'name': name, 'uri': path.as_uri(), 'kind': 12,
                                                         'range': rng(n, 0, 1), 'selectionRange': rng(n, c, len(name))},
                                                  'fromRanges': [rng(number, 0, 1)]})
                send({'jsonrpc': '2.0', 'id': message['id'], 'result': calls})
            elif method == 'shutdown':
                send({'jsonrpc': '2.0', 'id': message['id'], 'result': None})
            elif method == 'exit':
                break
''')


def graph(path, nodes, rels):
    """A minimal published graph: Function nodes (id, name, file, line) and call relationships."""
    connection = sqlite3.connect(path)
    connection.executescript('CREATE TABLE nodes(id INTEGER PRIMARY KEY,label TEXT,key TEXT,name TEXT,path TEXT,'
                             'line_number INTEGER,props TEXT);CREATE TABLE rels(id INTEGER PRIMARY KEY,type TEXT,'
                             'src INTEGER,dst INTEGER,props TEXT);')
    for identifier, name, rel, line in nodes:
        connection.execute('INSERT INTO nodes VALUES (?,?,?,?,?,?,?)',
                           (identifier, 'Function', json.dumps(name), name, f'/m/{rel}', line, '{}'))
    for identifier, kind, src, dst, props in rels:
        connection.execute('INSERT INTO rels VALUES (?,?,?,?,?)', (identifier, kind, src, dst, json.dumps(props)))
    connection.commit()
    connection.close()


def methods(path):
    connection = sqlite3.connect(path)
    try:
        return sorted((src, dst, kind, json.loads(props).get('resolution_method'))
                      for src, dst, kind, props in connection.execute('SELECT src,dst,type,props FROM rels'))
    finally:
        connection.close()


def cache(edges, hash_='h'):
    return {'files': {'a.py': {'hash': hash_, 'edges': edges}, 'b.py': {'hash': hash_, 'edges': []}}}


EDGE = {'from': 'caller', 'from_line': 1, 'to_file': 'b.py', 'to': 'callee', 'to_line': 1, 'sites': [3]}


class MergeTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.db = os.path.join(self.tmp.name, 'g.sqlite')

    def build(self, rels):
        graph(self.db, [(1, 'caller', 'a.py', 1), (2, 'callee', 'b.py', 1), (3, 'other', 'b.py', 9)], rels)

    def test_a_reported_edge_is_confirmed_and_one_the_server_does_not_report_is_marked_unconfirmed(self):
        self.build([(10, 'HEURISTIC_CALLS', 1, 2, {'resolution_tier': 8}), (11, 'HEURISTIC_CALLS', 1, 3, {'resolution_tier': 8})])
        report = overlay.apply_edges(self.db, '/m', {'dart': cache([EDGE])})
        self.assertEqual(report['dart']['confirmed'], 1)
        self.assertEqual(report['dart']['unconfirmed'], 1)
        self.assertEqual(methods(self.db), [(1, 2, 'HEURISTIC_CALLS', 'lsp:confirmed'),
                                            (1, 3, 'HEURISTIC_CALLS', 'lsp:unconfirmed')])

    def test_a_call_only_the_server_found_is_added_with_its_origin_and_never_twice(self):
        self.build([])
        overlay.apply_edges(self.db, '/m', {'dart': cache([EDGE])})
        overlay.apply_edges(self.db, '/m', {'dart': cache([EDGE])})
        self.assertEqual(methods(self.db), [(1, 2, 'CALLS', 'lsp:added')])
        connection = sqlite3.connect(self.db)
        props = json.loads(connection.execute('SELECT props FROM rels').fetchone()[0])
        connection.close()
        self.assertEqual((props['source'], props['resolution_tier'], props['line_number']), ('lsp', 0, 3))

    def test_an_added_call_the_server_no_longer_reports_is_removed_but_cgc_edges_are_never_deleted(self):
        self.build([(10, 'CALLS', 1, 3, {})])
        overlay.apply_edges(self.db, '/m', {'dart': cache([EDGE])})
        self.assertEqual(len(methods(self.db)), 2)
        overlay.apply_edges(self.db, '/m', {'dart': cache([])})
        self.assertEqual(methods(self.db), [(1, 3, 'CALLS', 'lsp:unconfirmed')])

    def test_lines_may_differ_a_little_but_not_a_lot(self):
        self.build([])
        near = dict(EDGE, from_line=3, to_line=4)
        far = dict(EDGE, from_line=30)
        self.assertEqual(overlay.apply_edges(self.db, '/m', {'dart': cache([far])})['dart']['unmatched'], 1)
        self.assertEqual(overlay.apply_edges(self.db, '/m', {'dart': cache([near])})['dart']['added'], 1)

    def test_files_the_server_did_not_process_are_left_alone(self):
        self.build([(10, 'HEURISTIC_CALLS', 1, 2, {'resolution_tier': 8})])
        overlay.apply_edges(self.db, '/m', {'dart': {'files': {'b.py': {'hash': 'h', 'edges': []}}}})
        self.assertEqual(methods(self.db), [(1, 2, 'HEURISTIC_CALLS', None)])


class ExtractTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name) / 'repo'
        self.root.mkdir()
        self.store = Path(self.tmp.name) / 'store'
        server = Path(self.tmp.name) / 'fake_lsp.py'
        server.write_text(FAKE_SERVER)
        previous = os.environ.get('WORKFLOW_LSP_DART')
        os.environ['WORKFLOW_LSP_DART'] = f'{sys.executable} {server}'
        self.addCleanup(lambda: os.environ.pop('WORKFLOW_LSP_DART', None) if previous is None
                        else os.environ.__setitem__('WORKFLOW_LSP_DART', previous))
        (self.root / 'a.py').write_text('def caller():\n    callee()\n')
        (self.root / 'b.py').write_text('def callee():\n    pass\n')
        overlay.LANGUAGES['dart']['extensions'] = ('.py',)  # the fake server speaks about python files
        self.addCleanup(lambda: overlay.LANGUAGES['dart'].__setitem__('extensions', ('.dart',)))

    def requests(self):
        log = self.root / 'requests.log'
        return log.read_text().splitlines() if log.exists() else []

    def hashes(self):
        return {'a.py': 'one', 'b.py': 'one'}

    def test_extraction_records_calls_with_sites_and_only_asks_again_for_changed_files(self):
        first = overlay.extract(self.root, self.store, 'dart', self.hashes())
        self.assertEqual((first['status'], first['extracted'], first['cached']), ('complete', 2, 0))
        data = overlay.load_cache(self.store, 'dart')
        self.assertEqual(data['files']['a.py']['edges'], [
            {'from': 'caller', 'from_line': 1, 'to_file': 'b.py', 'to': 'callee', 'to_line': 1, 'sites': [2]}])
        asked = len(self.requests())
        again = overlay.extract(self.root, self.store, 'dart', self.hashes())
        self.assertEqual((again['extracted'], again['cached']), (0, 2))
        self.assertEqual(len(self.requests()), asked)  # no server was started
        changed = overlay.extract(self.root, self.store, 'dart', {'a.py': 'two', 'b.py': 'one'})
        self.assertEqual((changed['extracted'], changed['cached']), (1, 1))

    def test_a_changed_import_dependency_invalidates_an_unchanged_file(self):
        (self.root / 'a.py').write_text("import 'b.py';\n\ndef caller():\n    callee()\n")
        overlay.extract(self.root, self.store, 'dart', {'a.py': 'one', 'b.py': 'one'})
        second = overlay.extract(self.root, self.store, 'dart', {'a.py': 'one', 'b.py': 'two'})
        self.assertEqual(second['extracted'], 2)  # b changed and a's imported dependency changed
        self.assertEqual(second['cached'], 0)
        data = overlay.load_cache(self.store, 'dart')
        self.assertEqual(data['files']['a.py']['deps'], {'b.py': 'two'})

    def test_a_file_that_left_the_scope_leaves_the_cache(self):
        overlay.extract(self.root, self.store, 'dart', self.hashes())
        overlay.extract(self.root, self.store, 'dart', {'b.py': 'one'})
        self.assertEqual(sorted(overlay.load_cache(self.store, 'dart')['files']), ['b.py'])

    def test_cache_is_not_read_or_written_through_symbolic_links_and_malformed_entries_are_ignored(self):
        overlay.extract(self.root, self.store, 'dart', self.hashes())
        path = overlay.cache_file(self.store, 'dart')
        data = json.loads(path.read_text())
        data['files']['a.py']['edges'] = [{'from': 1}]
        data['files']['junk.py'] = 'not an entry'
        path.write_text(json.dumps(data))
        self.assertEqual(sorted(overlay.load_cache(self.store, 'dart')['files']), ['b.py'])
        target = Path(self.tmp.name) / 'elsewhere.json'
        target.write_text('{"files": {}}')
        path.unlink()
        path.symlink_to(target)
        self.assertEqual(overlay.load_cache(self.store, 'dart'), {'files': {}})
        report = overlay.extract(self.root, self.store, 'dart', self.hashes())
        self.assertEqual(report['status'], 'failed')
        self.assertEqual(target.read_text(), '{"files": {}}')

    def test_a_different_server_does_not_reuse_cached_answers(self):
        overlay.extract(self.root, self.store, 'dart', self.hashes())
        path = overlay.cache_file(self.store, 'dart')
        data = json.loads(path.read_text())
        data['server'] = 'some other server 1.0'
        path.write_text(json.dumps(data))
        again = overlay.extract(self.root, self.store, 'dart', self.hashes())
        self.assertEqual((again['extracted'], again['cached']), (2, 0))

    def test_dart_package_import_is_tracked_as_a_dependency(self):
        (self.root / 'lib').mkdir()
        (self.root / 'lib/a.dart').write_text("import 'package:app/b.dart';\n")
        (self.root / 'lib/b.dart').write_text('void b() {}\n')
        deps = overlay._dependencies(self.root, 'lib/a.dart', 'dart', {'lib/a.dart': 'a', 'lib/b.dart': 'b'})
        self.assertEqual(deps, {'lib/b.dart': 'b'})

    def test_a_missing_server_is_reported_and_changes_nothing(self):
        os.environ['WORKFLOW_LSP_DART'] = 'definitely-not-installed-lsp'
        report = overlay.extract(self.root, self.store, 'dart', self.hashes())
        self.assertEqual(report['status'], 'unavailable')
        self.assertFalse((self.store / 'lsp').exists())

    def test_the_time_budget_ends_extraction_with_a_partial_report_and_keeps_what_was_done(self):
        report = overlay.extract(self.root, self.store, 'dart', self.hashes(), budget=-1)
        self.assertEqual(report['status'], 'partial')
        self.assertEqual(report['extracted'], 0)


if __name__ == '__main__':
    unittest.main()
