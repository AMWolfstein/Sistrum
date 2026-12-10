"""CGC adapter: staged publication, stale-graph reporting, optimizations and map shape.

These run the real pinned CodeGraphContext in the managed interpreter and are skipped
(not passed) when it is not installed: run `python3 workflow/work.py setup` first.
"""
from __future__ import annotations
import json
import os
import time
from pathlib import Path
import shutil
import sqlite3
import subprocess
import tempfile
import unittest
import unittest.mock
import cgc_adapter as adapter

REPOSITORY = Path(__file__).resolve().parents[2]
PYTHON = adapter.python_path(REPOSITORY)
READY = adapter.version(REPOSITORY)['available']

FILES = {
    'lib/core.py': 'def helper(x):\n    return x + 1\n\n\nclass Box:\n    def open(self):\n        return helper(1)\n',
    'lib/use.py': 'from lib.core import helper, Box\n\n\ndef run():\n    return helper(2) + Box().open()\n',
    'lib/Player.kt': ('package com.x\n'
                      'class Player { fun play(id: String): Boolean { stop(1); return true }\n'
                      '  fun stop(v: Int) {}\n}\n'),
    'lib/model.dart': 'int helper(int x) { return x + 1; }\nint run() { return helper(1); }\n',
    'notes.md': 'not source\n',
}


def dump(database):
    """Every node and relationship with its properties, order-independent."""
    connection = sqlite3.connect(f'file:{database}?mode=ro', uri=True)
    try:
        nodes = {}
        result = {'nodes': [], 'rels': []}
        for identifier, label, props in connection.execute('SELECT id,label,props FROM nodes'):
            values = {k: v for k, v in json.loads(props).items() if v is not None and k != 'indexed_at'}
            nodes[identifier] = f"{label}:{values.get('uid') or values.get('path') or values.get('name')}"
            result['nodes'].append(json.dumps([label, values], sort_keys=True))
        for kind, source, target, props in connection.execute('SELECT type,src,dst,props FROM rels'):
            values = {k: v for k, v in json.loads(props).items() if v is not None}
            result['rels'].append(json.dumps([nodes[source], kind, values, nodes[target]], sort_keys=True))
    finally:
        connection.close()
    return {key: sorted(value) for key, value in result.items()}


@unittest.skipUnless(READY, 'Pinned CodeGraphContext not installed; run setup')
class CgcAdapterTests(unittest.TestCase):
    def setUp(self):
        base = os.environ.get('WORKFLOW_TEST_TMP') or None
        self.tmp = tempfile.TemporaryDirectory(dir=base)
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        subprocess.run(['git', 'init', '-q', str(self.root)], check=True)
        for relative, text in FILES.items():
            self.write(relative, text)
        (self.root / '.gitignore').write_text('.work/\n')
        self.paths = sorted(p for p in FILES if p != 'notes.md')
        previous = {k: os.environ.get(k) for k in ('CGC_PYTHON', 'CGC_STORE', 'CGC_OPTIMIZE', 'CGC_WORKERS', 'CGC_PARSER_CACHE')}
        os.environ.update(CGC_PYTHON=str(PYTHON), CGC_WORKERS='2', CGC_PARSER_CACHE=str(REPOSITORY / 'workflow/runtime/parsers'))
        os.environ.pop('CGC_STORE', None)
        os.environ.pop('CGC_OPTIMIZE', None)
        self.addCleanup(lambda: [os.environ.pop(k, None) if v is None else os.environ.__setitem__(k, v)
                                 for k, v in previous.items()])

    def write(self, relative, text):
        target = self.root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text)

    def database(self):
        return adapter.Store(self.root).db

    def test_index_publishes_a_complete_graph_and_reuses_it_when_nothing_changed(self):
        first = adapter.index(self.root, self.paths)
        self.assertTrue(first['validation']['ok'])
        self.assertGreaterEqual(first['validation']['counts']['Function'], 4)
        self.assertEqual(first['writer']['fallbacks'], [])
        self.assertTrue(any('process pool' in item for item in first['writer']['installed']))
        again = adapter.index(self.root, self.paths)
        self.assertTrue(again['reused'])
        self.assertEqual(again['scope_key'], first['scope_key'])
        self.assertFalse(adapter.status(self.root, self.paths)['stale'])

    def test_changed_source_marks_graph_stale_and_incremental_update_equals_full_rebuild(self):
        adapter.index(self.root, self.paths)
        self.write('lib/core.py', FILES['lib/core.py'] + '\n\ndef later():\n    return helper(3)\n')
        self.assertTrue(adapter.status(self.root, self.paths)['stale'])
        adapter.index(self.root, self.paths)  # content-addressed parse cache: unchanged files are not reparsed
        incremental = dump(self.database())
        shutil.rmtree(adapter.Store(self.root).dir)
        adapter.index(self.root, self.paths, force=True)
        self.assertEqual(dump(self.database()), incremental)

    def full_dump(self, paths):
        shutil.rmtree(adapter.Store(self.root).dir)
        adapter.index(self.root, paths, force=True)
        return dump(self.database())

    def test_one_file_edit_updates_in_place_and_relinks_the_files_that_call_into_it(self):
        first = adapter.index(self.root, self.paths)
        self.assertEqual(first['mode'], 'full')
        self.write('lib/core.py', FILES['lib/core.py'].replace('helper', 'assist'))  # callers must lose the old target
        second = adapter.index(self.root, self.paths)
        self.assertEqual((second['mode'], second['incremental_chain']), ('incremental', 1))
        self.assertNotIn('incremental_fallback', second)
        incremental = dump(self.database())
        self.assertEqual(self.full_dump(self.paths), incremental)

    def test_a_new_definition_in_the_edited_file_binds_calls_that_had_no_target_exactly_like_a_full_rebuild(self):
        self.write('lib/use.py', FILES['lib/use.py'] + '\n\ndef again():\n    return later() + helper(5)\n')
        adapter.index(self.root, self.paths)
        self.write('lib/core.py', FILES['lib/core.py'] + '\n\ndef later():\n    return 2\n')
        result = adapter.index(self.root, self.paths)
        self.assertEqual(result['mode'], 'incremental')
        incremental = dump(self.database())
        self.assertTrue(any('later' in row and 'CALLS' in row for row in incremental['rels']))
        self.assertEqual(self.full_dump(self.paths), incremental)

    def test_a_changed_file_set_is_always_a_full_rebuild(self):
        adapter.index(self.root, self.paths)
        self.write('lib/extra.py', 'def run():\n    return 3\n')
        self.assertEqual(adapter.index(self.root, sorted(self.paths + ['lib/extra.py']))['mode'], 'full')

    def test_defining_a_name_a_class_inherited_from_outside_relinks_it_like_a_full_rebuild(self):
        self.write('lib/Child.kt', 'package com.x\nclass Child : Base() { fun go() {} }\n')
        paths = sorted(self.paths + ['lib/Child.kt'])
        adapter.index(self.root, paths)
        self.write('lib/Player.kt', FILES['lib/Player.kt'] + 'open class Base { fun root() {} }\n')
        result = adapter.index(self.root, paths)
        self.assertEqual(result['mode'], 'incremental')
        incremental = dump(self.database())
        self.assertEqual(self.full_dump(paths), incremental)

    def test_inheritance_chains_survive_an_in_place_update_for_kotlin_and_java(self):
        cases = {'kt': ('lib/Child.kt', 'package com.x\nclass Child : Base() { fun go() {} }\n',
                        'lib/Leaf.kt', 'package com.x\nclass Leaf : Child() { fun end() {} }\n',
                        'lib/Player.kt', 'open class Base { fun root() {} }\n', 'open class Base2 { fun root() {} }\n'),
                 'java': ('lib/Child.java', 'package x;\nclass Child extends Base { void go() {} }\n',
                          'lib/Leaf.java', 'package x;\nclass Leaf extends Child { void end() {} }\n',
                          'lib/Base.java', 'package x;\nclass Base { void root() {} }\n', 'package x;\nclass Base2 { void root() {} }\n')}
        for name, (cf, ct, lf, lt, bf, bt, bt2) in cases.items():
            with self.subTest(name):
                self.write(cf, ct)
                self.write(lf, lt)
                paths = sorted(self.paths + [cf, lf] + ([bf] if bf not in self.paths else []))
                original = (self.root / bf).read_text() if (self.root / bf).exists() else ''
                if bf not in FILES:
                    self.write(bf, 'package x;\nclass Other { }\n')
                adapter.index(self.root, paths)
                self.write(bf, (original if bf in FILES else '') + bt)  # Base appears
                self.assertEqual(adapter.index(self.root, paths)['mode'], 'incremental')
                after_add = dump(self.database())
                self.assertEqual(self.full_dump(paths), after_add)
                adapter.index(self.root, paths)
                self.write(bf, (original if bf in FILES else '') + bt2)  # Base renamed away
                self.assertEqual(adapter.index(self.root, paths)['mode'], 'incremental')
                after_rename = dump(self.database())
                self.assertEqual(self.full_dump(paths), after_rename)

    def test_a_cache_from_another_language_server_is_not_merged(self):
        manifest = adapter.index(self.root, self.paths)
        store = adapter.Store(self.root)
        overlay = adapter.lsp_module()
        os.environ['WORKFLOW_LSP_PYTHON'] = 'python3'
        self.addCleanup(lambda: os.environ.pop('WORKFLOW_LSP_PYTHON', None))
        digest = manifest['file_hashes']['lib/core.py']
        edge = {'from': 'open', 'from_line': 6, 'to_file': 'lib/core.py', 'to': 'helper', 'to_line': 1, 'sites': [7]}
        entry = {'hash': digest, 'symbols': 1, 'edges': [edge]}
        overlay.save_cache(store.dir, 'python', {'files': {'lib/core.py': entry}, 'server': 'another server 9.9'})
        with store.lock():
            self.assertIsNone(adapter.apply_overlay(store))
        overlay.save_cache(store.dir, 'python', {'files': {'lib/core.py': entry}, 'server': overlay.identity(['python3'])})
        with store.lock():
            self.assertTrue(adapter.apply_overlay(store))

    def test_replacing_the_language_server_removes_its_answers_even_when_nothing_else_changed(self):
        manifest = adapter.index(self.root, self.paths)
        store = adapter.Store(self.root)
        overlay = adapter.lsp_module()
        os.environ['WORKFLOW_LSP_PYTHON'] = 'python3'
        self.addCleanup(lambda: os.environ.pop('WORKFLOW_LSP_PYTHON', None))
        before = dump(self.database())
        edge = {'from': 'run', 'from_line': 4, 'to_file': 'lib/core.py', 'to': 'open', 'to_line': 6, 'sites': [5]}
        entry = {'hash': manifest['file_hashes']['lib/use.py'], 'symbols': 1, 'edges': [edge]}
        overlay.save_cache(store.dir, 'python', {'files': {'lib/use.py': entry}, 'server': overlay.identity(['python3'])})
        with store.lock():
            merged = adapter.apply_overlay(store)
        self.assertTrue(merged and merged['lsp']['identities'].get('python'))
        self.assertNotEqual(dump(self.database()), before)
        self.assertEqual(adapter.overlay_pending(adapter.Store(self.root).view()['manifest'], store.dir), (False, None))
        os.environ['WORKFLOW_LSP_PYTHON'] = 'python3 -S'  # another command line: another server identity
        again = adapter.index(self.root, self.paths)
        self.assertTrue(again['reused'])
        self.assertEqual(dump(self.database()), before)  # CGC's own graph again, nothing of the old server left

    def overlaid_graph(self):
        manifest = adapter.index(self.root, self.paths)
        store = adapter.Store(self.root)
        overlay = adapter.lsp_module()
        os.environ['WORKFLOW_LSP_PYTHON'] = 'python3'
        self.addCleanup(lambda: os.environ.pop('WORKFLOW_LSP_PYTHON', None))
        base = dump(self.database())
        edge = {'from': 'run', 'from_line': 4, 'to_file': 'lib/core.py', 'to': 'open', 'to_line': 6, 'sites': [5]}
        entry = {'hash': manifest['file_hashes']['lib/use.py'], 'symbols': 1, 'edges': [edge]}
        overlay.save_cache(store.dir, 'python', {'files': {'lib/use.py': entry}, 'server': overlay.identity(['python3'])})
        with store.lock():
            self.assertTrue(adapter.apply_overlay(store))
        self.assertNotEqual(dump(self.database()), base)
        return store, overlay, base

    def test_failing_to_clear_the_old_overlay_never_publishes_a_graph_that_still_carries_it(self):
        store, overlay, base = self.overlaid_graph()
        before = dump(self.database())
        os.environ['WORKFLOW_LSP_PYTHON'] = 'python3 -S'  # a replaced server
        self.write('lib/core.py', FILES['lib/core.py'] + '\n# unrelated\n')
        with unittest.mock.patch.object(overlay, 'strip_edges', side_effect=OSError('disk full')):
            with self.assertRaises(adapter.GraphError):
                adapter.index(self.root, self.paths)
        self.assertEqual(dump(self.database()), before)  # the previous graph is still the published one
        self.assertTrue(adapter.status(self.root, self.paths)['stale'])
        result = adapter.index(self.root, self.paths)  # the error went away
        self.assertFalse(adapter.status(self.root, self.paths)['stale'])
        self.assertNotIn('python', (result.get('lsp') or {}).get('identities', {}))
        self.assertEqual(set(dump(self.database())['rels']) - set(base['rels']), set())  # none of the old server's calls

    def test_an_unreadable_server_version_keeps_the_published_overlay_and_warns(self):
        store, overlay, base = self.overlaid_graph()
        enriched = dump(self.database())
        real = subprocess.run

        def flaky(command, *args, **kwargs):
            if command and command[0] == 'python3':  # only the language server's version probe
                raise UnicodeDecodeError('utf-8', b'x', 0, 1, 'bad')
            return real(command, *args, **kwargs)
        with unittest.mock.patch('subprocess.run', side_effect=flaky):
            self.assertTrue(adapter.index(self.root, self.paths)['reused'])
            self.assertIn('cannot read the version', store.view()['state'].get('lsp_warning', ''))
            with store.lock():
                self.assertIsNone(adapter.apply_overlay(store))  # not "changed": nothing is touched
        self.assertEqual(dump(self.database()), enriched)
        self.assertTrue(adapter.index(self.root, self.paths)['reused'])  # the probe works again
        self.assertEqual(dump(self.database()), enriched)

    def failing_probe(self):
        script = self.root.parent / f'bad-server-{self.id().split(".")[-1]}'
        script.write_text('#!/bin/sh\necho "boom" >&2\nexit 1\n')
        script.chmod(0o755)
        return str(script)

    def test_a_version_probe_that_exits_with_an_error_is_unreadable_not_a_new_server(self):
        store, overlay, base = self.overlaid_graph()
        enriched = dump(self.database())
        os.environ['WORKFLOW_LSP_PYTHON'] = self.failing_probe()
        self.assertTrue(adapter.index(self.root, self.paths)['reused'])
        self.assertEqual(dump(self.database()), enriched)
        self.assertIn('--version failed', store.view()['state'].get('lsp_warning', ''))

    def test_a_merge_that_could_not_happen_is_retried_by_the_next_index(self):
        store, overlay, base = self.overlaid_graph()
        enriched = dump(self.database())
        os.environ['WORKFLOW_LSP_PYTHON'] = self.failing_probe()
        self.write('lib/core.py', FILES['lib/core.py'] + '\n# unrelated\n')
        self.assertEqual(adapter.index(self.root, self.paths)['mode'], 'incremental')
        self.assertFalse(any('lsp:' in row for row in dump(self.database())['rels']))  # cleared, probe unreadable
        os.environ['WORKFLOW_LSP_PYTHON'] = 'python3'
        again = adapter.index(self.root, self.paths)
        self.assertTrue(again['reused'])
        self.assertTrue(any('lsp:added' in row for row in dump(self.database())['rels']))  # merged on the retry

    def test_a_refreshed_cache_whose_merge_failed_is_merged_by_the_next_index_with_the_same_server(self):
        store, overlay, base = self.overlaid_graph()
        manifest = store.view()['manifest']
        self.assertIn('python', manifest['lsp']['fingerprints'])
        edge = {'from': 'run', 'from_line': 4, 'to_file': 'lib/core.py', 'to': 'helper', 'to_line': 1, 'sites': [5]}
        cache = overlay.load_cache(store.dir, 'python')
        cache['files']['lib/use.py'] = {'hash': manifest['file_hashes']['lib/use.py'], 'symbols': 1, 'edges': [edge]}
        overlay.save_cache(store.dir, 'python', cache)  # same server, same hashes, new answers
        with unittest.mock.patch.object(overlay, 'apply_edges', side_effect=OSError('disk full')):
            with store.lock():
                self.assertIsNone(adapter.apply_overlay(store))
        stale_view = dump(self.database())
        self.assertTrue(adapter.index(self.root, self.paths)['reused'])  # merge works again
        self.assertNotEqual(dump(self.database()), stale_view)
        self.assertFalse(adapter.overlay_pending(store.view()['manifest'], store.dir)[0])

    def test_languages_kept_after_another_is_cleared_keep_their_counts(self):
        store, overlay, base = self.overlaid_graph()
        kept = {'applied_at': 'x', 'languages': {'python': 1, 'cpp': 7}, 'identities': {'python': 'old', 'cpp': 'c1'},
                'fingerprints': {'cpp': 'f'}}
        manifest = {**store.view()['manifest'], 'lsp': kept}
        os.environ['WORKFLOW_LSP_CPP'] = self.failing_probe()
        self.addCleanup(lambda: os.environ.pop('WORKFLOW_LSP_CPP', None))
        os.environ['WORKFLOW_LSP_PYTHON'] = "python3 'unbalanced"
        decisions, _w = adapter.overlay_decisions(store.dir, manifest)
        self.assertEqual({k: v[0] for k, v in decisions.items()}, {'python': 'clear', 'cpp': 'keep'})

    def test_each_language_is_judged_alone(self):
        overlay = adapter.lsp_module()
        os.environ['WORKFLOW_LSP_PYTHON'] = "python3 'unbalanced"
        os.environ['WORKFLOW_LSP_KOTLIN'] = self.failing_probe()
        self.addCleanup(lambda: [os.environ.pop(k, None) for k in ('WORKFLOW_LSP_PYTHON', 'WORKFLOW_LSP_KOTLIN')])
        manifest = {'file_hashes': {}, 'lsp': {'identities': {'python': 'old', 'kotlin': 'old2'}}}
        decisions, warnings = adapter.overlay_decisions(self.root / 'nowhere', manifest)
        self.assertEqual({k: v[0] for k, v in decisions.items()}, {'python': 'clear', 'kotlin': 'keep'})
        self.assertEqual(decisions['kotlin'][1], 'old2')  # its recorded identity survives
        self.assertEqual(len(warnings), 2)

    def test_a_broken_server_setting_on_a_reused_index_clears_the_old_marks_and_warns(self):
        store, overlay, base = self.overlaid_graph()
        os.environ['WORKFLOW_LSP_PYTHON'] = "python3 'unbalanced"
        self.assertTrue(adapter.index(self.root, self.paths)['reused'])
        self.assertEqual(dump(self.database()), base)
        self.assertIn('WORKFLOW_LSP_PYTHON', store.view()['state'].get('lsp_warning', ''))

    def test_a_malformed_server_setting_merges_nothing_for_that_language_and_says_so(self):
        store, overlay, base = self.overlaid_graph()
        os.environ['WORKFLOW_LSP_PYTHON'] = "python3 'unbalanced"
        with store.lock():
            adapter.apply_overlay(store)
        self.assertEqual(dump(self.database()), base)
        self.assertIn('WORKFLOW_LSP_PYTHON', store.view()['state'].get('lsp_warning', ''))

    def test_a_malformed_server_setting_is_a_warning_not_an_index_failure(self):
        adapter.index(self.root, self.paths)
        store = adapter.Store(self.root)
        overlay = adapter.lsp_module()
        manifest = store.view()['manifest']
        entry = {'hash': manifest['file_hashes']['lib/use.py'], 'symbols': 0, 'edges': []}
        overlay.save_cache(store.dir, 'python', {'files': {'lib/use.py': entry}, 'server': 'x'})
        os.environ['WORKFLOW_LSP_PYTHON'] = "python3 'unbalanced"
        self.addCleanup(lambda: os.environ.pop('WORKFLOW_LSP_PYTHON', None))
        self.write('lib/core.py', FILES['lib/core.py'] + '\n# y\n')
        self.assertEqual(adapter.index(self.root, self.paths)['mode'], 'incremental')
        self.assertEqual(store.view()['state']['status'], 'complete')

    def test_lsp_apply_keeps_a_failed_cgc_attempt_failed_and_a_corrupt_cache_cannot_break_indexing(self):
        adapter.index(self.root, self.paths)
        store = adapter.Store(self.root)
        cache = store.dir / 'lsp'
        cache.mkdir()
        (cache / 'python.json').write_text(json.dumps({'files': {'lib/core.py': {'hash': 'x', 'edges': 5}}}))
        self.write('lib/core.py', FILES['lib/core.py'] + '\n# x\n')
        with self.assertRaises(adapter.GraphError):
            adapter.index(self.root, self.paths, timeout=0)
        self.assertEqual(store.view()['state']['status'], 'failed')
        with store.lock():
            adapter.apply_overlay(store)
        self.assertEqual(store.view()['state']['status'], 'failed')
        self.assertTrue(adapter.status(self.root, self.paths)['stale'])

    def test_every_full_rebuild_choice_records_its_reason(self):
        adapter.index(self.root, self.paths)
        self.write('lib/core.py', FILES['lib/core.py'] + '\n# x\n')
        with unittest.mock.patch.object(adapter.shutil, 'copy2', side_effect=OSError('disk full')):
            result = adapter.index(self.root, self.paths)
        self.assertEqual(result['mode'], 'full')
        self.assertIn('disk full', result['incremental_fallback'])
        self.write('lib/new.py', 'def n():\n    return 1\n')
        result = adapter.index(self.root, sorted(self.paths + ['lib/new.py']))
        self.assertIn('set of indexed files', result['incremental_fallback'])

    def test_incremental_update_can_be_switched_off_and_never_chains_forever(self):
        adapter.index(self.root, self.paths)
        os.environ['CGC_INCREMENTAL'] = '0'
        self.addCleanup(lambda: os.environ.pop('CGC_INCREMENTAL', None))
        self.write('lib/core.py', FILES['lib/core.py'] + '\n# one\n')
        self.assertEqual(adapter.index(self.root, self.paths)['mode'], 'full')
        os.environ.pop('CGC_INCREMENTAL')
        with unittest.mock.patch.object(adapter, 'INCREMENTAL_CHAIN', 1):
            self.write('lib/core.py', FILES['lib/core.py'] + '\n# two\n')
            self.assertEqual(adapter.index(self.root, self.paths)['mode'], 'incremental')
            self.write('lib/core.py', FILES['lib/core.py'] + '\n# three\n')
            third = adapter.index(self.root, self.paths)
        self.assertEqual(third['mode'], 'full')
        self.assertEqual(third['incremental_chain'], 0)

    def test_an_incremental_failure_falls_back_to_a_full_rebuild_and_says_why(self):
        adapter.index(self.root, self.paths)
        self.write('lib/core.py', FILES['lib/core.py'] + '\n# changed\n')
        with unittest.mock.patch.object(adapter, 'INCREMENTAL_SECONDS', 0):  # the in-place run is killed at once
            result = adapter.index(self.root, self.paths)
        self.assertEqual(result['mode'], 'full')
        self.assertTrue(result['incremental_fallback'])
        self.assertEqual(self.full_dump(self.paths), dump(self.database()))

    def test_optimized_pipeline_builds_the_same_graph_as_plain_cgc(self):
        os.environ['CGC_OPTIMIZE'] = '0'
        plain = adapter.index(self.root, self.paths, force=True)
        self.assertEqual(plain['writer']['installed'], [])
        reference = dump(self.database())
        self.assertTrue(reference['rels'])
        os.environ['CGC_OPTIMIZE'] = '1'
        shutil.rmtree(adapter.Store(self.root).dir)
        adapter.index(self.root, self.paths, force=True)
        self.assertEqual(dump(self.database()), reference)

    def test_failed_update_keeps_the_last_valid_graph_and_reports_it_stale(self):
        adapter.index(self.root, self.paths)
        reference = dump(self.database())
        self.write('lib/core.py', FILES['lib/core.py'] + '\n\ndef later():\n    return 1\n')
        with self.assertRaises(adapter.GraphError):
            adapter.index(self.root, self.paths, timeout=0)  # killed before it can finish
        report = adapter.status(self.root, self.paths)
        self.assertTrue(report['index_exists'])
        self.assertTrue(report['stale'])
        self.assertEqual(report['last_attempt']['status'], 'failed')
        self.assertEqual(dump(self.database()), reference)
        adapter.index(self.root, self.paths)
        self.assertFalse(adapter.status(self.root, self.paths)['stale'])

    def test_extract_serves_the_stale_graph_with_an_explicit_warning(self):
        request = self.root / 'request.json'
        out = self.root / 'graph.json'
        request.write_text(json.dumps({'root': str(self.root), 'files': self.paths}))
        adapter.extract(request, out)
        self.write('lib/core.py', FILES['lib/core.py'] + '\n\ndef later():\n    return 1\n')
        os.environ['CGC_PYTHON'] = str(self.root / 'missing-python')
        adapter.extract(request, out)
        tool = json.loads(out.read_text())['tool']
        self.assertTrue(tool['stale'])
        self.assertIn('CGC interpreter missing', tool['stale_reason'])

    def test_engine_error_caught_by_cgc_blocks_publication(self):
        adapter.index(self.root, self.paths)
        reference = dump(self.database())
        os.environ['WORKFLOW_CGC_ENGINE_TEST_FAIL'] = 'Parameter'
        self.addCleanup(os.environ.pop, 'WORKFLOW_CGC_ENGINE_TEST_FAIL', None)
        with self.assertRaises(adapter.GraphError) as caught:
            adapter.index(self.root, self.paths, force=True)
        self.assertIn('engine error', str(caught.exception))
        self.assertEqual(dump(self.database()), reference)

    def test_incompatible_cgc_runs_without_speedups_and_builds_the_same_graph(self):
        adapter.index(self.root, self.paths)
        reference = dump(self.database())
        os.environ['WORKFLOW_CGC_ADAPTER_FORCE_INCOMPATIBLE'] = '1'
        self.addCleanup(os.environ.pop, 'WORKFLOW_CGC_ADAPTER_FORCE_INCOMPATIBLE', None)
        manifest = adapter.index(self.root, self.paths, force=True)
        self.assertEqual(manifest['writer']['installed'], [])
        self.assertTrue(manifest['writer']['fallbacks'])
        self.assertEqual(dump(self.database()), reference)

    def test_extract_maps_symbols_calls_and_coverage_with_repository_paths(self):
        request = self.root / 'request.json'
        out = self.root / 'graph.json'
        request.write_text(json.dumps({'root': str(self.root), 'files': self.paths, 'auxiliary': ['notes.md']}))
        adapter.extract(request, out)
        graph = json.loads(out.read_text())
        self.assertEqual({n['source_file'] for n in graph['nodes']}, set(self.paths))
        self.assertNotIn('.work', json.dumps(graph['nodes']))
        names = {(n['label'], n['kind']) for n in graph['nodes']}
        self.assertIn(('helper', 'function'), names)
        self.assertIn(('Box', 'class'), names)
        by_id = {n['id']: n for n in graph['nodes']}
        calls = [(by_id[e['source']]['label'], by_id[e['target']]['label'])
                 for e in graph['edges'] if e['relation'] == 'calls']
        self.assertIn(('run', 'helper'), calls)
        self.assertTrue(all(c['status'] == 'indexed' for c in graph['coverage']))
        self.assertEqual(graph['stats']['unindexed_sources'], 0)

    def test_cross_language_calls_are_not_inferred_from_a_shared_name(self):
        request = self.root / 'request.json'
        out = self.root / 'graph.json'
        request.write_text(json.dumps({'root': str(self.root), 'files': self.paths}))
        adapter.extract(request, out)
        graph = json.loads(out.read_text())
        by_id = {n['id']: n for n in graph['nodes']}
        for edge in graph['edges']:
            if edge['relation'] == 'calls':
                self.assertEqual(by_id[edge['source']]['language'], by_id[edge['target']]['language'])

    def test_graph_artifacts_stay_under_ignored_work_and_never_enter_git(self):
        adapter.index(self.root, self.paths)
        subprocess.run(['git', 'add', '-A'], cwd=self.root, check=True)
        staged = subprocess.check_output(['git', 'diff', '--cached', '--name-only'], cwd=self.root, text=True).split()
        self.assertTrue(staged)
        self.assertFalse([p for p in staged if p.startswith('.work/')])
        self.assertTrue(str(adapter.Store(self.root).dir).startswith(str(self.root / '.work')))
        self.assertFalse(list(self.root.glob('.cgcignore')))  # the application tree is never written

    def test_tracked_cgcignore_is_not_written_through_the_mirror(self):
        (self.root / '.cgcignore').write_text('app-owned\n')
        adapter.index(self.root, self.paths + ['.cgcignore'])
        self.assertEqual((self.root / '.cgcignore').read_text(), 'app-owned\n')

    def test_unsafe_corpus_paths_are_rejected(self):
        for bad in ['../outside.py', '/abs.py', '.work/x.py', 'a\\b.py']:
            with self.assertRaises(ValueError):
                adapter.safe_relative(bad)
        (self.root / 'link.py').symlink_to(self.root / 'lib/core.py')
        with self.assertRaises(ValueError):
            adapter.build_mirror(self.root, self.root / '.work/mirror', ['link.py'])


class PublicationTests(unittest.TestCase):
    def store(self, tmp):
        os.environ['CGC_STORE'] = str(Path(tmp) / 'store')
        self.addCleanup(os.environ.pop, 'CGC_STORE', None)
        return adapter.Store(Path(tmp))

    def stage(self, store, text):
        store.staging.mkdir(parents=True, exist_ok=True)
        staged = store.staging / 'graph.sqlite'
        staged.write_text(text)
        return staged

    def test_database_and_manifest_switch_together_and_a_failed_publish_keeps_the_old_version(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = self.store(tmp)
            adapter.publish(store, self.stage(store, 'one'), {'version': 1})
            first = store.db
            self.assertEqual((first.read_text(), {k: v for k, v in store.manifest().items() if k != 'generation'}), ('one', {'version': 1}))
            with unittest.mock.patch.object(adapter, 'write_json', side_effect=[None, OSError('disk full')]):
                with self.assertRaises(OSError):
                    adapter.publish(store, self.stage(store, 'two'), {'version': 2})
            self.assertEqual((store.db, store.db.read_text(), store.manifest().get('version')), (first, 'one', 1))
            adapter.publish(store, self.stage(store, 'three'), {'version': 3})
            self.assertEqual((store.db.read_text(), {k: v for k, v in store.manifest().items() if k != 'generation'}), ('three', {'version': 3}))
            self.assertEqual(len(list((store.dir / 'db').glob('graph*'))), 2)  # recent versions stay for in-flight readers
            self.age(store)
            adapter.publish(store, self.stage(store, 'four'), {'version': 4})
            self.assertEqual(len(list((store.dir / 'db').glob('graph*'))), 2)  # current + previous

    def age(self, store):
        old = time.time() - 2 * adapter.RETAIN_SECONDS
        for path in [*(store.dir / 'db').glob('graph*'), *store.dir.glob('manifest*.json')]:
            os.utime(path, (old, old))

    def test_a_long_running_version_is_kept_after_two_quick_switches(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = self.store(tmp)
            adapter.publish(store, self.stage(store, 'one'), {'version': 1})
            first = store.db
            self.age(store)  # 'one' was written long ago and served for a long time
            adapter.publish(store, self.stage(store, 'two'), {'version': 2})
            adapter.publish(store, self.stage(store, 'three'), {'version': 3})
            self.assertTrue(first.exists())  # its retention started when it was replaced

    def test_view_pairs_database_manifest_and_state_of_one_generation(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = self.store(tmp)
            manifest = {'version': 1}
            adapter.publish(store, self.stage(store, 'one'), manifest)
            store.set_state('complete', generation=store.generation())
            seen = store.view()
            self.assertEqual((seen['manifest']['generation'], seen['state']['generation']), (manifest['generation'], seen['generation']))
            adapter.publish(store, self.stage(store, 'two'), {'version': 2})  # state still names the first generation
            self.assertIn('republished', store.stale([])[1])

    def test_publish_never_touches_a_file_through_a_symlink(self):
        with tempfile.TemporaryDirectory() as tmp, tempfile.TemporaryDirectory() as outside:
            store = self.store(tmp)
            adapter.publish(store, self.stage(store, 'one'), {'version': 1})
            victim = Path(outside) / 'victim'
            victim.write_text('x')
            os.utime(victim, (1, 1))
            first = store.db
            first.unlink()
            first.symlink_to(victim)
            adapter.publish(store, self.stage(store, 'two'), {'version': 2})
            self.assertEqual(victim.stat().st_mtime, 1)

    def test_unstable_view_is_reported_stale(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = self.store(tmp)
            adapter.publish(store, self.stage(store, 'one'), {'version': 1})
            store.set_state('complete', generation=store.generation())
            moving = iter(range(100))
            with unittest.mock.patch.object(adapter, 'read_json', side_effect=lambda path: {'n': next(moving)}):
                self.assertFalse(store.view()['stable'])
            self.assertIn('republished', store.stale([], view={**store.view(), 'stable': False})[1])

    def test_symlinked_pointer_is_not_read(self):
        with tempfile.TemporaryDirectory() as tmp, tempfile.TemporaryDirectory() as outside:
            store = self.store(tmp)
            adapter.publish(store, self.stage(store, 'one'), {'version': 1})
            real = Path(outside) / 'pointer.json'
            real.write_text((store.dir / 'current.json').read_text())
            (store.dir / 'current.json').unlink()
            (store.dir / 'current.json').symlink_to(real)
            self.assertEqual(store.snapshot(), (store.dir / 'db/graph.sqlite', store.dir / 'manifest.json'))

    def test_pointer_must_be_an_object_naming_one_generation(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = self.store(tmp)
            adapter.publish(store, self.stage(store, 'one'), {'version': 1})
            for bad in ([1, 2], {'db': 'db/graph-aaaaaaaaaaaa.sqlite', 'manifest': 'manifest-bbbbbbbbbbbb.json'}):
                (store.dir / 'current.json').write_text(json.dumps(bad))
                self.assertEqual(store.snapshot(), (store.dir / 'db/graph.sqlite', store.dir / 'manifest.json'))
                adapter.publish(store, self.stage(store, 'next'), {'version': 2})  # a bad pointer never breaks publishing
                self.assertEqual(store.db.read_text(), 'next')

    def test_pointer_outside_the_store_shape_is_ignored(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = self.store(tmp)
            adapter.publish(store, self.stage(store, 'one'), {'version': 1})
            (store.dir / 'current.json').write_text(json.dumps({'db': '../../etc/passwd', 'manifest': '/tmp/x.json'}))
            self.assertEqual(store.snapshot(), (store.dir / 'db/graph.sqlite', store.dir / 'manifest.json'))

    def test_cleanup_failure_after_the_switch_is_a_warning_not_a_failed_publication(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = self.store(tmp)
            adapter.publish(store, self.stage(store, 'one'), {'version': 1})
            adapter.publish(store, self.stage(store, 'two'), {'version': 2})
            self.age(store)
            real = Path.unlink
            def failing(path, *a, **k):
                if path.name.startswith('graph-'):
                    raise OSError('busy')
                return real(path, *a, **k)
            with unittest.mock.patch.object(Path, 'unlink', failing):
                problems = adapter.publish(store, self.stage(store, 'three'), {'version': 3})
            self.assertTrue(problems)
            self.assertEqual((store.db.read_text(), {k: v for k, v in store.manifest().items() if k != 'generation'}), ('three', {'version': 3}))

    def test_managed_files_that_are_symlinks_are_refused(self):
        with tempfile.TemporaryDirectory() as tmp, tempfile.TemporaryDirectory() as outside:
            target = Path(outside) / 'victim'
            link = Path(tmp) / 'state.json'
            link.symlink_to(target)
            with self.assertRaises(adapter.GraphError):
                adapter.write_json(link, {'x': 1})
            self.assertFalse(target.exists())

    def test_indexing_never_downloads_parsers_unless_explicitly_allowed(self):
        with unittest.mock.patch.object(adapter, 'cached_languages', return_value=set()), \
                unittest.mock.patch.object(adapter, 'prefetch') as fetch:
            with self.assertRaisesRegex(adapter.GraphError, 'setup'):
                adapter.ensure_parsers(REPOSITORY, ['lib/a.dart'])
        fetch.assert_not_called()


class ConfinedOutputTests(unittest.TestCase):
    def test_managed_output_refuses_symlinked_directories(self):
        with tempfile.TemporaryDirectory() as tmp, tempfile.TemporaryDirectory() as outside:
            root = Path(tmp)
            (root / '.work').symlink_to(outside, target_is_directory=True)
            with self.assertRaises(adapter.GraphError):
                adapter.confined(root, '.work/audit/code')
            self.assertEqual(list(Path(outside).iterdir()), [])


class ParserCacheTests(unittest.TestCase):
    def test_needed_languages_follow_extensions_and_headers_need_both_c_and_cpp(self):
        self.assertEqual(adapter.needed_languages(['a/b.dart', 'x.kt', 'y.h', 'README.md', 'z.rs']),
                         {'dart', 'kotlin', 'c', 'cpp', 'rust'})
        self.assertEqual(adapter.needed_languages(['notes.md']), set())

    def test_missing_parsers_fail_before_any_work_with_an_actionable_message(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with unittest.mock.patch.object(adapter, 'cached_languages', return_value=set()), \
                    unittest.mock.patch.object(adapter, 'prefetch', return_value={'ready': False}):
                with self.assertRaisesRegex(adapter.GraphError, 'setup'):
                    adapter.ensure_parsers(root, ['lib/a.dart'])

    def test_prefetched_parsers_are_used_offline(self):
        with unittest.mock.patch.object(adapter, 'cached_languages', return_value={'dart'}), \
                unittest.mock.patch.object(adapter, 'prefetch') as fetch:
            adapter.ensure_parsers(REPOSITORY, ['lib/a.dart'])
        fetch.assert_not_called()


class CgcLayoutTests(unittest.TestCase):
    def test_pinned_version_and_requirements_agree(self):
        text = (Path(adapter.HERE) / 'requirements.txt').read_text()
        self.assertIn(f'codegraphcontext=={adapter.PINNED}', text)
        packages = [line for line in text.splitlines() if line and not line.startswith('#')]
        self.assertFalse([p for p in packages if p.split('==')[0].lower() in ('kuzu', 'falkordb', 'falkordblite', 'redis', 'mcp')])

    def test_legacy_node_codegraph_is_gone(self):
        self.assertFalse((Path(adapter.HERE) / 'package.json').exists())
        self.assertFalse((Path(adapter.HERE) / 'codegraph_adapter.py').exists())


if __name__ == '__main__':
    unittest.main()
