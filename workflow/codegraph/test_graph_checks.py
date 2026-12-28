"""Graph-backed structural checks over an existing map."""
from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import graph_checks


def node(identifier, file, kind='function', line=1, end=1, label='f'):
    return {'id': identifier, 'source_file': file, 'kind': kind, 'source_location': f'L{line}',
            'end_line': end, 'label': label}


class GraphCheckTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / 'lib').mkdir()

    def test_import_cycle_is_read_from_source_and_reported_once(self):
        (self.root / 'lib/a.dart').write_text("import 'b.dart';\nvoid a() {}\n")
        (self.root / 'lib/b.dart').write_text("import 'a.dart';\nvoid b() {}\n")
        data = {'nodes': [node('a', 'lib/a.dart', 'file'), node('b', 'lib/b.dart', 'file'),
                          node('a1', 'lib/a.dart'), node('b1', 'lib/b.dart')], 'edges': []}
        findings = graph_checks.checks(self.root, data)
        self.assertEqual([finding['code'] for finding in findings], ['import_cycle'])
        self.assertIn('lib/a.dart', findings[0]['message'])

    def test_python_module_is_not_counted_as_an_oversized_function(self):
        (self.root / 'lib/a.py').write_text('\n'.join(f'x{n} = {n}' for n in range(200)) + '\n')
        data = {'nodes': [node('m', 'lib/a.py', 'function', line=1, end=200, label='module')], 'edges': []}
        self.assertEqual(graph_checks.checks(self.root, data), [])

    def test_oversized_function_and_fan_out(self):
        data = {'nodes': [node('f', 'lib/a.dart', line=1, end=200, label='big'),
                          node('g', 'lib/a.dart', line=1, label='caller')],
                'edges': [{'source': 'g', 'target': f'n{n}', 'relation': 'calls'} for n in range(30)]}
        findings = graph_checks.checks(self.root, data)
        codes = {finding['code'] for finding in findings}
        self.assertIn('oversized_function', codes)
        self.assertIn('high_fan_out', codes)


    def test_cycle_inside_a_larger_component_is_found(self):
        (self.root / 'lib/a.dart').write_text("import 'b.dart';\n")
        (self.root / 'lib/b.dart').write_text("import 'c.dart';\n")
        (self.root / 'lib/c.dart').write_text("import 'b.dart';\n")
        nodes = [node('a', 'lib/a.dart', 'file'), node('b', 'lib/b.dart', 'file'), node('c', 'lib/c.dart', 'file')]
        findings = graph_checks.checks(self.root, {'nodes': nodes, 'edges': [], 'scope': {'files': ['lib/a.dart', 'lib/b.dart', 'lib/c.dart']}})
        self.assertEqual([finding['code'] for finding in findings], ['import_cycle'])
        self.assertIn('lib/b.dart', findings[0]['message']); self.assertIn('lib/c.dart', findings[0]['message'])

    def test_dart_package_and_parent_relative_imports_are_resolved(self):
        (self.root / 'pubspec.yaml').write_text('name: demo\n')
        (self.root / 'lib/pkg').mkdir(parents=True)
        (self.root / 'lib/pkg/a.dart').write_text("import 'package:demo/pkg/b.dart';\n")
        (self.root / 'lib/pkg/b.dart').write_text("import '../pkg/a.dart';\n")
        nodes = [node('a', 'lib/pkg/a.dart', 'file'), node('b', 'lib/pkg/b.dart', 'file')]
        findings = graph_checks.checks(self.root, {'nodes': nodes, 'edges': [], 'scope': {'files': ['lib/pkg/a.dart', 'lib/pkg/b.dart']}})
        self.assertEqual([finding['code'] for finding in findings], ['import_cycle'])

    def test_python_absolute_import_is_resolved(self):
        (self.root / 'lib/py').mkdir(parents=True)
        (self.root / 'lib/py/a.py').write_text('import b\n')
        (self.root / 'lib/py/b.py').write_text('import a\n')
        nodes = [node('a', 'lib/py/a.py', 'file'), node('b', 'lib/py/b.py', 'file')]
        findings = graph_checks.checks(self.root, {'nodes': nodes, 'edges': [], 'scope': {'files': ['lib/py/a.py', 'lib/py/b.py']}})
        self.assertEqual([finding['code'] for finding in findings], ['import_cycle'])

    def test_long_import_chain_does_not_use_python_recursion(self):
        chain = self.root / 'lib/chain'; chain.mkdir()
        files = []
        for index in range(1200):
            path = f'lib/chain/f{index}.py'
            (self.root / path).write_text(f'from .f{index + 1} import value\n')
            files.append(path)
        nodes = [node(f'f{index}', path, 'file') for index, path in enumerate(files)]
        findings = graph_checks.checks(self.root, {'nodes': nodes, 'edges': [], 'scope': {'files': files}})
        self.assertNotIn('import_cycle', [finding['code'] for finding in findings])

    def test_duplicate_bodies_use_normalized_source_text(self):
        body = '\n'.join(f'  line {n}' for n in range(30))
        (self.root / 'lib/a.dart').write_text('void same() {\n' + body + '\n}\n')
        (self.root / 'lib/b.dart').write_text('void other() {\n' + body + '\n}\n')
        data = {'nodes': [node('a', 'lib/a.dart', line=1, end=31, label='a'),
                          node('b', 'lib/b.dart', line=1, end=31, label='b')], 'edges': []}
        findings = graph_checks.checks(self.root, data)
        self.assertEqual([finding['code'] for finding in findings], ['duplicate_body'])

    def test_flat_directory_threshold_is_configurable(self):
        nodes = [node(f'f{n}', f'lib/file{n}.dart', 'file') for n in range(5)]
        data = {'nodes': nodes, 'edges': []}
        self.assertEqual(graph_checks.checks(self.root, data), [])
        findings = graph_checks.checks(self.root, data, {'graph': {'flat_directory_files': 3}})
        self.assertEqual([finding['code'] for finding in findings], ['flat_directory'])


if __name__ == '__main__':
    unittest.main()
