"""Durable audit findings, stable identities, baselines and score/refactor state."""
from __future__ import annotations

import hashlib
import json
import tempfile
import unittest
from pathlib import Path

import state


def finding(code='unused_import', path='lib/a.dart', message='unused import', line=1, **extra):
    return {'code': code, 'path': path, 'message': message, 'line': line, 'categories': ['dead-code'],
            'severity': 'warning', 'confidence': 'REVIEW_REQUIRED', 'evidence': 'tool-diagnostic', **extra}


def result(findings, *, status='FINDINGS', gaps=None, files=None, tools=None):
    return {'status': status, 'kind': 'all', 'at': '2026-12-09T00:00:00Z',
            'scope': {'languages': [], 'paths': ['.'], 'base': None, 'workflow': False},
            'file_list': files if files is not None else {'dart': ['lib/a.dart']},
            'tools': tools or {}, 'by_category': {'dead-code': len(findings)}, 'findings': findings,
            'gaps': gaps or []}


class StateTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / 'lib').mkdir()

    def record(self, findings, **kwargs):
        return state.record_audit(self.root, result(findings, **kwargs), {'categories': ['dead-code']}, record=True)

    def test_stable_id_ignores_line_and_file_moves_are_explicit(self):
        first = state.finding_id(finding(line=1))
        second = state.finding_id(finding(line=99))
        self.assertEqual(first, second)
        self.assertEqual(first, state.finding_id(finding(line=1, message='unused import')))
        self.assertNotEqual(first, state.finding_id(finding(code='other')))
        self.assertNotEqual(first, state.finding_id(finding(path='lib/b.dart')))

    def test_new_existing_resolved_and_accepted_are_recorded(self):
        first = self.record([finding(message='one'), finding(message='two')])
        self.assertEqual(first['counts']['new'], 2)
        second = self.record([finding(message='one')])
        self.assertEqual(second['counts']['existing'], 1)
        self.assertEqual(second['counts']['resolved'], 1)
        state.suppress(self.root, state.finding_id(finding(message='one')), 'known false positive')
        third = self.record([finding(message='one')])
        self.assertEqual(third['counts']['accepted'], 1)
        connection=state.connect(self.root);self.assertEqual(connection.execute('SELECT reason FROM suppressions').fetchone()[0], 'known false positive');connection.close()

    def test_production_file_moves_do_not_change_the_scope_hash(self):
        first = result([], files={'dart': ['lib/a.dart']})
        second = result([], files={'dart': ['lib/moved/a.dart']})
        self.assertEqual(state.scope_hash(first), state.scope_hash(second))

    def test_explicit_baseline_with_a_different_path_is_incomparable(self):
        self.record([finding(message='one')])
        data = result([], files={'dart': ['lib/b.dart']})
        data['scope']['paths'] = ['lib/b']
        second = state.record_audit(self.root, data, {'categories': ['dead-code']}, record=True, baseline=1)
        self.assertEqual(second['counts']['resolved'], 0)
        self.assertTrue(second['incomparable'])

    def test_explicit_baseline_run_compares_new_and_resolved(self):
        self.record([finding(message='one'), finding(message='two')])
        second = state.record_audit(self.root, result([finding(message='two')]), {'categories': ['dead-code']},
                                    record=True, baseline=1)
        self.assertEqual(second['counts']['existing'], 1)
        self.assertEqual(second['counts']['resolved'], 1)
        self.assertEqual(second['baseline_run'], 1)

    def test_a_later_complete_run_resolves_after_one_incomplete_run(self):
        self.record([finding(message='one')])
        self.record([], status='INCOMPLETE', gaps=['dart'])
        third = self.record([])
        self.assertEqual(third['counts']['resolved'], 1)

    def test_missing_tool_marks_previous_findings_unverified_not_resolved(self):
        self.record([finding(message='one')])
        second = self.record([], status='INCOMPLETE', gaps=['dart'])
        self.assertEqual(second['counts']['resolved'], 0)
        self.assertEqual(second['counts']['unverified'], 1)
        self.assertTrue(second['coverage_gap'])
        connection=state.connect(self.root);self.assertIsNone(connection.execute('SELECT resolved_run FROM findings').fetchone()[0]);connection.close()

    def test_changed_scope_does_not_resolve_old_findings(self):
        self.record([finding(message='one')])
        data = result([], files={'dart': ['lib/b.dart']})
        data['scope']['paths'] = ['lib/b']
        second = state.record_audit(self.root, data, {'categories': ['dead-code']}, record=True)
        self.assertEqual(second['counts']['resolved'], 0)

    def test_resolution_is_per_detector_and_never_resolves_a_partial_detector(self):
        python = finding(message='one', source='python')
        fixed = finding(message='two', source='python')
        graph = finding(code='import_cycle', message='cycle', source='graph-checks')
        first = state.record_audit(self.root, result([python, fixed, graph], tools={
            'python': {'status': 'RAN'}, 'graph-checks': {'status': 'RAN'}}),
            {'categories': ['dead-code']}, record=True)
        self.assertEqual(first['counts']['new'], 3)
        second = state.record_audit(self.root, result([python], status='INCOMPLETE', gaps=['graph-checks'], tools={
            'python': {'status': 'RAN'}, 'graph-checks': {'status': 'PARTIAL'}}),
            {'categories': ['dead-code']}, record=True)
        self.assertEqual(second['counts']['resolved'], 1)
        self.assertEqual(second['counts']['unverified'], 1)
        self.assertEqual(second['counts']['existing'], 1)

    def test_explicit_baseline_does_not_resolve_a_detector_that_did_not_run_there(self):
        self.record([finding(message='one', source='python')], status='INCOMPLETE', gaps=['python'],
                    tools={'python': {'status': 'PARTIAL'}})
        second = state.record_audit(self.root, result([], tools={'python': {'status': 'RAN'}}),
                                    {'categories': ['dead-code']}, record=True, baseline=1)
        self.assertEqual(second['counts']['resolved'], 0)
        self.assertEqual(second['counts']['unverified'], 1)

    def test_adding_a_production_file_keeps_the_baseline(self):
        self.record([finding(message='one')])
        second = state.record_audit(self.root, result([finding(message='one')], files={'dart': ['lib/a.dart', 'lib/b.dart']}),
                                    {'categories': ['dead-code']}, record=True)
        self.assertEqual(second['counts']['existing'], 1)
        self.assertEqual(second['counts']['resolved'], 0)

    def test_score_and_refactor_state_survive_deleted_graph(self):
        run_id = state.record_score(self.root, {'target': 90, 'overall': 42.5, 'objective': 40, 'strict': 35,
                                                'verified': None, 'provisional': True, 'config_hash': 'c', 'scope_hash': 's',
                                                'coverage': {'mechanical': 'partial'}})
        self.assertGreater(run_id, 0)
        connection=state.connect(self.root);self.assertEqual(connection.execute('SELECT overall FROM scores ORDER BY id DESC').fetchone()[0], 42.5);connection.close()
        refactor = state.save_refactor(self.root, status='running', target=90, scope={'languages': ['dart']},
                                       config_hash='c', scope_hash='s', baseline=42.5, current=42.5,
                                       next_action='implement next task')
        graph = self.root / '.work/graph'
        graph.mkdir(parents=True)
        (graph / 'x').write_text('graph')
        import shutil
        shutil.rmtree(graph)
        self.assertEqual(state.refactor_run(self.root, refactor)['next_action'], 'implement next task')
        state.save_refactor(self.root, status='BLOCKED', target=90, scope={}, config_hash='c', scope_hash='s',
                            reason='no safe progress', identifier=refactor)
        self.assertEqual(state.refactor_run(self.root, refactor)['status'], 'BLOCKED')

    def test_state_file_is_ignored_and_source_tree_is_unchanged(self):
        source = self.root / 'lib/a.dart'
        source.write_text('void a() {}')
        before = hashlib.sha256(source.read_bytes()).hexdigest()
        self.record([finding()])
        self.assertEqual(before, hashlib.sha256(source.read_bytes()).hexdigest())
        self.assertTrue((self.root / state.STATE).is_file())

    def test_future_schema_is_refused(self):
        connection = state.connect(self.root)
        connection.execute('PRAGMA user_version=99')
        connection.commit()
        connection.close()
        with self.assertRaisesRegex(ValueError, 'schema'):
            state.connect(self.root)


if __name__ == '__main__':
    unittest.main()
