"""Direct LSP semantic queries: symbols, definition, references and explicit unavailable/partial results."""
from __future__ import annotations

import hashlib
import json
import os
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

import semantic
import lsp_overlay
import code_tools
import subprocess
from unittest import mock

FAKE_SERVER = textwrap.dedent(r'''
    import json, sys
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
        sys.stdout.buffer.write(b'Content-Length: %d\r\n\r\n' % len(body) + body)
        sys.stdout.buffer.flush()

    def rng(line, column, end_line=None, end_column=1):
        return {'start': {'line': line, 'character': column},
                'end': {'line': end_line if end_line is not None else line, 'character': end_column}}

    def symbols(uri):
        if uri.endswith('/lib/b.dart'):
            return [{'name': 'helper', 'kind': 12, 'range': rng(2, 0, 2, 20), 'selectionRange': rng(2, 5, 2, 11)}]
        return [
            {'name': 'Outer', 'kind': 5, 'range': rng(0, 0, 4, 1), 'selectionRange': rng(0, 6, 0, 11),
             'children': [
                 {'name': 'run', 'kind': 6, 'range': rng(1, 2, 3, 3), 'selectionRange': rng(1, 6, 1, 9)},
             ]},
            {'name': 'helper', 'kind': 12, 'range': rng(6, 0, 8, 1), 'selectionRange': rng(6, 6, 6, 12)},
        ]

    while True:
        message = read()
        if message is None:
            break
        method, params = message.get('method'), message.get('params') or {}
        if method == 'initialize':
            send({'jsonrpc': '2.0', 'id': message['id'], 'result': {'capabilities': {
                'documentSymbolProvider': True, 'definitionProvider': True, 'referencesProvider': True}}})
        elif method == 'textDocument/didOpen':
            opened[params['textDocument']['uri']] = params['textDocument']['text']
        elif method == 'textDocument/documentSymbol':
            send({'jsonrpc': '2.0', 'id': message['id'], 'result': symbols(params['textDocument']['uri'])})
        elif method == 'textDocument/definition':
            target = (root / 'lib/b.dart').as_uri()
            send({'jsonrpc': '2.0', 'id': message['id'], 'result': {
                'uri': target, 'range': rng(2, 4, 2, 8)}})
        elif method == 'textDocument/references':
            send({'jsonrpc': '2.0', 'id': message['id'], 'result': [
                {'uri': (root / 'lib/a.dart').as_uri(), 'range': rng(1, 8, 1, 11)},
                {'uri': (root / 'lib/b.dart').as_uri(), 'range': rng(2, 4, 2, 8)},
            ]})
        elif method == 'shutdown':
            send({'jsonrpc': '2.0', 'id': message['id'], 'result': None})
        elif method == 'exit':
            break
''')


class SemanticTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name) / 'repo'
        self.mirror = self.root / 'workflow/runtime/codegraph/cgc/mirror'
        (self.mirror / 'lib').mkdir(parents=True)
        (self.mirror / 'lib/a.dart').write_text('class Outer {\n  void run() {}\n}\n\nvoid helper() {}\n')
        (self.mirror / 'lib/b.dart').write_text('\n\nvoid helper() {}\n')
        server = Path(self.tmp.name) / 'fake_lsp.py'
        server.write_text(FAKE_SERVER)
        self.previous = os.environ.get('WORKFLOW_LSP_DART')
        os.environ['WORKFLOW_LSP_DART'] = f'{sys.executable} {server}'
        self.addCleanup(self._restore_env)
        settle = mock.patch.object(lsp_overlay.Client, 'settle', return_value=None)
        settle.start()
        self.addCleanup(settle.stop)

    def _restore_env(self):
        if self.previous is None:
            os.environ.pop('WORKFLOW_LSP_DART', None)
        else:
            os.environ['WORKFLOW_LSP_DART'] = self.previous

    def test_symbols_are_hierarchical_and_depth_limited(self):
        full = semantic.symbols(self.root, 'lib/a.dart', depth=0)
        self.assertEqual(full['status'], 'PASS')
        self.assertEqual([item['name'] for item in full['symbols']], ['Outer', 'helper'])
        self.assertEqual(full['symbols'][0]['children'][0]['name'], 'run')
        shallow = semantic.symbols(self.root, 'lib/a.dart', depth=1)
        self.assertNotIn('children', shallow['symbols'][0])

    def test_definition_maps_to_repo_relative_path_and_includes_body(self):
        result = semantic.definition(self.root, 'lib/a.dart', 'helper', include_body=True)
        self.assertEqual(result['status'], 'PASS')
        self.assertEqual(result['definitions'][0]['file'], 'lib/b.dart')
        self.assertEqual(result['definitions'][0]['line'], 3)
        self.assertIn('void helper', result['definitions'][0]['body'])

    def test_references_are_workspace_wide_and_include_the_declaration_option(self):
        result = semantic.references(self.root, 'lib/a.dart', 'run')
        self.assertEqual(result['status'], 'PASS')
        self.assertEqual([(row['file'], row['line']) for row in result['references']], [('lib/a.dart', 2), ('lib/b.dart', 3)])
        self.assertEqual(result['references'][1]['column'], 5)

    def test_missing_server_is_unavailable_not_an_empty_success(self):
        os.environ['WORKFLOW_LSP_DART'] = 'definitely-not-an-installed-lsp'
        result = semantic.references(self.root, 'lib/a.dart', 'run')
        self.assertEqual(result['status'], 'UNAVAILABLE')
        self.assertNotIn('references', result)

    def test_missing_symbol_is_partial_and_reports_why(self):
        result = semantic.definition(self.root, 'lib/a.dart', 'absent')
        self.assertEqual(result['status'], 'PARTIAL')
        self.assertIn('not found', result['reason'])
        self.assertEqual(result['definitions'], [])

    def test_symbols_cache_uses_content_hash_and_server_identity(self):
        first = semantic.symbols(self.root, 'lib/a.dart')
        self.assertFalse(first['cached'])
        self.assertTrue(semantic.symbols(self.root, 'lib/a.dart')['cached'])
        (self.mirror / 'lib/a.dart').write_text('class Changed {}\n')
        self.assertFalse(semantic.symbols(self.root, 'lib/a.dart')['cached'])
        cache = json.loads((self.root / 'workflow/runtime/codegraph/semantic/dart.json').read_text())
        self.assertTrue(cache['symbols']['lib/a.dart']['hash'])

    def test_queries_do_not_write_the_application_or_mirror_tree(self):
        def digest():
            return {path.relative_to(self.root).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest()
                    for path in sorted((self.root / 'workflow/runtime/codegraph/cgc/mirror').rglob('*')) if path.is_file()}
        before = digest()
        semantic.symbols(self.root, 'lib/a.dart')
        semantic.definition(self.root, 'lib/a.dart', 'helper')
        semantic.references(self.root, 'lib/a.dart', 'run')
        self.assertEqual(digest(), before)

    def test_cli_lsp_symbols_prints_json(self):
        done=subprocess.run([sys.executable,str(Path(code_tools.__file__)),'--root',str(self.root),
                             'lsp','symbols','--file','lib/a.dart','--depth','1'],capture_output=True,text=True,
                            env={**os.environ,'WORKFLOW_LSP_DART':os.environ['WORKFLOW_LSP_DART']})
        self.assertEqual(done.returncode,0,done.stderr)
        result=json.loads(done.stdout)
        self.assertEqual(result['status'],'PASS')
        self.assertEqual(result['symbols'][0]['name'],'Outer')

    def test_version_reports_servers_without_installing_anything(self):
        info = semantic.version()
        self.assertEqual(info['status'], 'PASS')
        self.assertTrue(info['servers']['dart']['available'])
        self.assertIn('version', info['servers']['dart'])


if __name__ == '__main__':
    unittest.main()
