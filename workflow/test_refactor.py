"""Refactor Mode orchestration: blind packet, bound subjective assessment, score and resume."""
from __future__ import annotations

import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import refactor
import state


def result(findings=None, tools=None, graph=None):
    findings = findings or []
    return {'status': 'FINDINGS' if findings else 'PASS', 'kind': 'all', 'at': '2026-12-09T00:00:00Z',
            'scope': {'languages': ['dart'], 'paths': ['.'], 'base': None, 'workflow': False},
            'file_list': {'dart': ['lib/a.dart']}, 'tools': tools or {'dart': {'status': 'RAN'}},
            'graph': graph or {'status': 'RAN'}, 'by_category': {}, 'findings': findings, 'gaps': []}


class RefactorTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / 'lib').mkdir()
        (self.root / 'lib/a.dart').write_text('void a() {}\n')
        subprocess.run(['git', 'init', '-q'], cwd=self.root, check=True)
        subprocess.run(['git', 'config', 'user.email', 't@example.invalid'], cwd=self.root, check=True)
        subprocess.run(['git', 'config', 'user.name', 'T'], cwd=self.root, check=True)
        subprocess.run(['git', 'add', '-A'], cwd=self.root, check=True)
        subprocess.run(['git', 'commit', '-qm', 'base'], cwd=self.root, check=True)
        self.config = {'categories': {'graph': {}}, 'graph': {}}
        self.scan = mock.patch.object(refactor, '_config', side_effect=lambda: self.config)
        self.scan.start(); self.addCleanup(self.scan.stop)
        self.data = result()
        self.run_scan = mock.patch.object(refactor, '_result', side_effect=lambda *args, **kwargs: self.data)
        self.run_mock = self.run_scan.start(); self.addCleanup(self.run_scan.stop)
        self.packet_path = self.root / 'packet.json'

    def stage(self, *paths):
        subprocess.run(['git', 'add', *paths], cwd=self.root, check=True)

    def packet(self, reviewer='Anubis', implementer='Ptah'):
        answer = refactor.run(self.root, languages=['dart'], paths=['.'], write_packet_path=self.packet_path,
                              implementer=implementer)
        self.assertEqual(answer['status'], 'PACKET')
        self.packet_data = json.loads(self.packet_path.read_text())
        self.assertTrue(self.packet_data['dimensions'])
        self.assertNotIn('score', self.packet_data); self.assertNotIn('target', self.packet_data)
        self.assertIn('unnecessary_abstractions', {row['name'] for row in self.packet_data['dimensions']})
        return self.packet_data

    def assessment(self, packet, *, reviewer='Anubis', evidence=None, omit=None, score=100, tamper=False):
        rows = []
        for dimension in refactor.DIMENSIONS:
            if dimension['name'] == omit:
                continue
            rows.append({'dimension': dimension['name'], 'score': score,
                         'evidence': evidence or ['lib/a.dart:1']})
        data = {'packet_id': packet['packet_id'], 'packet_hash': packet['packet_hash'],
                'code_hash': packet['code_hash'], 'reviewer': reviewer, 'implementer': packet['implementer'],
                'assessments': rows}
        if tamper:
            data['packet_hash'] = '0' * 64
        path = self.root / f'assessment-{len(list(self.root.glob("assessment-*.json")))}.json'
        path.write_text(json.dumps(data))
        return path

    def test_blind_packet_has_rubric_and_no_score_or_target(self):
        packet = self.packet()
        self.assertEqual(packet['scope']['languages'], ['dart'])
        self.assertEqual(packet['scope']['files'], ['lib/a.dart'])
        self.assertTrue(packet['code_hash'])
        for dimension in packet['dimensions']:
            self.assertIn('rubric', dimension); self.assertIn('evidence', dimension)

    def test_bound_assessment_is_accepted_and_resume_keeps_it(self):
        packet = self.packet()
        first = refactor.run(self.root, target=100, assessment=self.assessment(packet))
        self.assertEqual(first['assessment']['status'], 'ACCEPTED')
        self.assertFalse(first['score']['provisional'])
        self.assertEqual(first['status'], 'TARGET_REACHED')
        resumed = refactor.run(self.root, resume=True)
        self.assertEqual(resumed['assessment']['status'], 'ACCEPTED')
        self.assertEqual(resumed['score']['overall'], 100)

    def test_stale_code_hash_is_refused_and_keeps_score_provisional(self):
        packet = self.packet()
        (self.root / 'lib/a.dart').write_text('void changed() {}\n')
        answer = refactor.run(self.root, target=100, languages=['dart'], paths=['.'],
                              assessment=self.assessment(packet))
        self.assertEqual(answer['assessment']['status'], 'REFUSED')
        self.assertIn('stale', answer['assessment']['reason'])
        self.assertTrue(answer['score']['provisional'])
        self.assertNotEqual(answer['status'], 'TARGET_REACHED')

    def test_self_review_partial_missing_evidence_and_tampered_packet_are_refused(self):
        packet = self.packet()
        for path, reason in [
            (self.assessment(packet, reviewer='ptah'), 'self-review'),
            (self.assessment(packet, reviewer='Ptah (self)'), 'self-review'),
            (self.assessment(packet, omit='architecture'), 'partial'),
            (self.assessment(packet, evidence=['lib/absent.dart:1']), 'outside the packet scope'),
            (self.assessment(packet, evidence=['lib/a.dart:9999']), 'line does not exist'),
            (self.assessment(packet, tamper=True), 'not bound'),
        ]:
            answer = refactor.run(self.root, target=100, languages=['dart'], paths=['.'], assessment=path)
            self.assertEqual(answer['assessment']['status'], 'REFUSED', path)
            self.assertIn(reason, answer['assessment']['reason'])
            self.assertTrue(answer['score']['provisional'])

    def test_plan_only_claims_no_score_and_writes_no_score_history(self):
        self.data = result([{'code': 'unused', 'path': 'lib/a.dart', 'message': 'unused', 'confidence': 'EXTRACTED'}])
        answer = refactor.run(self.root, target=95, languages=['dart'], paths=['.'], plan_only=True)
        self.assertEqual(answer['status'], 'PLAN_ONLY')
        self.assertNotIn('score', answer)
        self.assertFalse((self.root / state.STATE).exists())
        self.assertIsNone(state.refactor_run(self.root))
        self.assertEqual(answer['priority'][0]['code'], 'unused')

    def test_config_change_blocks_until_explicitly_accepted(self):
        packet = self.packet()
        first = refactor.run(self.root, target=100, languages=['dart'], paths=['.'],
                             assessment=self.assessment(packet))
        self.assertEqual(first['status'], 'TARGET_REACHED')
        self.config = {'categories': {'graph': {}}, 'graph': {'function_lines': 10}}
        blocked = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertEqual(blocked['status'], 'BLOCKED')
        self.assertIn('incomparable', blocked['reason'])
        accepted = refactor.run(self.root, target=100, languages=['dart'], paths=['.'],
                                accept_config_change=True, reason='threshold intentionally changed')
        self.assertNotEqual(accepted['status'], 'BLOCKED')
        resumed = refactor.run(self.root, resume=True)
        self.assertNotEqual(resumed['status'], 'BLOCKED')
        saved = state.refactor_run(self.root)
        self.assertTrue(saved['config_hash'])
        self.assertEqual(saved['reason'], 'threshold intentionally changed')

    def test_optional_coverage_gaps_do_not_make_the_target_unreachable(self):
        self.data = result(tools={'dart': {'status': 'RAN'}, 'coverage-dart': {'status': 'UNAVAILABLE'},
                                  'test-references': {'status': 'PARTIAL'}, 'graph-checks': {'status': 'RAN'}})
        packet = self.packet()
        answer = refactor.run(self.root, target=100, assessment=self.assessment(packet))
        self.assertEqual(answer['score']['coverage']['complete'], True)
        self.assertIn('coverage-dart', answer['score']['coverage']['reduced'])
        self.assertEqual(answer['status'], 'TARGET_REACHED')

    def test_changing_a_tool_config_or_deleting_a_test_invalidates_the_baseline(self):
        (self.root / 'ruff.toml').write_text('[lint]\nselect = []\n')
        (self.root / 'test').mkdir(); (self.root / 'test/a_test.py').write_text('def test_a():\n    assert True\n')
        self.stage('ruff.toml', 'test/a_test.py'); subprocess.run(['git', 'commit', '-qm', 'config'], cwd=self.root, check=True)
        first = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertNotEqual(first['status'], 'BLOCKED')
        (self.root / 'ruff.toml').write_text('[lint]\nselect = ["F401"]\n')
        blocked = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertEqual(blocked['status'], 'BLOCKED')
        (self.root / 'ruff.toml').write_text('[lint]\nselect = []\n')
        (self.root / 'test/a_test.py').unlink()
        blocked = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertEqual(blocked['status'], 'BLOCKED')

    def test_adding_a_line_to_a_test_keeps_the_baseline(self):
        (self.root / 'test').mkdir(); (self.root / 'test/a_test.py').write_text('def test_a():\n    assert True\n')
        self.stage('test/a_test.py'); subprocess.run(['git', 'commit', '-qm', 'test'], cwd=self.root, check=True)
        first = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertNotEqual(first['status'], 'BLOCKED')
        baseline = state.refactor_run(self.root)['baseline']
        (self.root / 'test/a_test.py').write_text('def test_a():\n    assert True\n\n# harmless comment\n')
        second = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertNotEqual(second['status'], 'BLOCKED')
        self.assertEqual(state.refactor_run(self.root)['baseline'], baseline)

    def test_moving_a_test_file_keeps_the_baseline(self):
        (self.root / 'test').mkdir(); (self.root / 'test/a_test.py').write_text('def test_a():\n    assert True\n')
        self.stage('test/a_test.py'); subprocess.run(['git', 'commit', '-qm', 'test'], cwd=self.root, check=True)
        first = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertNotEqual(first['status'], 'BLOCKED')
        subprocess.run(['git', 'mv', 'test/a_test.py', 'test/b_test.py'], cwd=self.root, check=True)
        second = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertNotEqual(second['status'], 'BLOCKED')

    def test_nested_tool_config_invalidates_the_baseline(self):
        first = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertNotEqual(first['status'], 'BLOCKED')
        (self.root / 'probe').mkdir()
        (self.root / 'probe/ruff.toml').write_text('[lint]\nselect = []\n')
        blocked = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertEqual(blocked['status'], 'BLOCKED')
        self.assertIn('configuration or scope changed', blocked['reason'])

    def test_accept_reason_unblocks_test_removal_and_survives_resume(self):
        (self.root / 'test').mkdir(); (self.root / 'test/a_test.py').write_text('def test_a():\n    assert True\n')
        self.stage('test/a_test.py'); subprocess.run(['git', 'commit', '-qm', 'test'], cwd=self.root, check=True)
        self.assertNotEqual(refactor.run(self.root, target=100, languages=['dart'], paths=['.'])['status'], 'BLOCKED')
        (self.root / 'test/a_test.py').unlink()
        self.assertEqual(refactor.run(self.root, target=100, languages=['dart'], paths=['.'])['status'], 'BLOCKED')
        accepted = refactor.run(self.root, target=100, languages=['dart'], paths=['.'],
                                accept_config_change=True, reason='the test moved to the new suite')
        self.assertNotEqual(accepted['status'], 'BLOCKED')
        self.assertEqual(state.refactor_run(self.root)['reason'], 'the test moved to the new suite')
        self.assertNotEqual(refactor.run(self.root, resume=True)['status'], 'BLOCKED')
        self.assertEqual(state.refactor_run(self.root)['reason'], 'the test moved to the new suite')

    def test_added_suppression_comment_blocks_until_accepted(self):
        first = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertNotEqual(first['status'], 'BLOCKED')
        (self.root / 'lib/b.py').write_text('import os  # noqa: F401\n')
        blocked = refactor.run(self.root, target=100, languages=['dart'], paths=['.'])
        self.assertEqual(blocked['status'], 'BLOCKED')
        self.assertIn('suppression comments added', blocked['reason'])
        accepted = refactor.run(self.root, target=100, languages=['dart'], paths=['.'],
                                accept_config_change=True, reason='vendor suppression reviewed')
        self.assertNotEqual(accepted['status'], 'BLOCKED')
        self.assertEqual(state.refactor_run(self.root)['reason'], 'vendor suppression reviewed')
        self.assertNotEqual(refactor.run(self.root, resume=True)['status'], 'BLOCKED')
        self.assertEqual(state.refactor_run(self.root)['reason'], 'vendor suppression reviewed')

    def test_missing_coverage_never_claims_target(self):
        self.data = result(tools={'dart': {'status': 'UNAVAILABLE'}})
        answer = refactor.run(self.root, target=50, languages=['dart'], paths=['.'])
        self.assertEqual(answer['status'], 'UNVERIFIED')
        self.assertFalse(answer['score']['coverage']['complete'])

    def test_unsupported_language_is_unavailable_without_scanning(self):
        answer = refactor.run(self.root, target=95, languages=['kotlin'], paths=['.'])
        self.assertEqual(answer['status'], 'UNAVAILABLE')
        self.assertEqual(answer['unsupported'], ['kotlin'])
        self.run_mock.assert_not_called()

    def test_priority_orders_by_estimated_impact_then_code(self):
        self.data = result([{'code': 'b', 'path': 'lib/a.dart', 'message': 'b', 'confidence': 'EXTRACTED'},
                            {'code': 'a', 'path': 'lib/a.dart', 'message': 'a', 'confidence': 'EXTRACTED'},
                            {'code': 'a', 'path': 'lib/b.dart', 'message': 'a2', 'confidence': 'EXTRACTED'}])
        answer = refactor.run(self.root, target=99, languages=['dart'], paths=['.'], plan_only=True)
        self.assertEqual([item['code'] for item in answer['priority']], ['a', 'b'])


if __name__ == '__main__':
    unittest.main()
