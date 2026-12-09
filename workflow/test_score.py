"""Deterministic Refactor Mode score: confidence, caps, sample, pools and coverage."""
from __future__ import annotations

import unittest

import score


def result(findings, files=200, tools=None, graph=None):
    return {'findings': findings, 'file_list': {'dart': [f'lib/f{n}.dart' for n in range(files)]},
            'tools': tools or {'dart': {'status': 'RAN'}}, 'graph': graph or {'status': 'RAN'}}


class ScoreTests(unittest.TestCase):
    def test_confidence_and_file_caps_are_deterministic(self):
        one = score.mechanical(result([{'path': 'lib/a.dart', 'confidence': 'EXTRACTED'}]))
        self.assertEqual(one[0], 99.5)
        capped = score.mechanical(result([{'path': 'lib/a.dart', 'confidence': 'EXTRACTED'} for _ in range(9)]))
        self.assertEqual(capped[1]['files_detail'][0]['capped'], 2.0)
        low = score.mechanical(result([{'path': 'lib/a.dart', 'confidence': 'UNVERIFIED'}]))
        self.assertGreater(low[0], one[0])

    def test_score_is_the_pass_rate_whatever_the_project_size(self):
        bad = lambda count: [{'path': f'lib/f{n}.dart', 'confidence': 'EXTRACTED'} for n in range(count)]
        self.assertEqual(score.mechanical(result(bad(200), files=2000))[0], 90.0)
        self.assertEqual(score.mechanical(result(bad(2000), files=2000))[0], 0.0)
        value, detail = score.mechanical(result(bad(1), files=1))
        self.assertEqual((value, detail['sample']), (0.0, 'small'))  # a small scope is never inflated

    def test_empty_filler_files_do_not_change_the_ratio(self):
        rows = [{'path': 'lib/a.dart', 'confidence': 'EXTRACTED'}]
        base = result(rows, files=2)
        filled = result(rows, files=102)
        filled['empty_files'] = [f'lib/empty{n}.dart' for n in range(100)]
        self.assertEqual(score.mechanical(base)[0], score.mechanical(filled)[0])
        self.assertEqual(score.mechanical(filled)[1]['empty_files'], 100)

    def test_provisional_is_mechanical_only_and_verified_waits_for_evidence(self):
        bundle = score.score(result([{'path': 'lib/a.dart', 'confidence': 'EXTRACTED'}]))
        self.assertTrue(bundle['provisional'])
        self.assertEqual(bundle['overall'], bundle['objective'])
        self.assertIsNone(bundle['verified'])
        verified = score.score(result([]), assessments=[{'dimension': 'architecture', 'score': 90, 'evidence': 'review'}], verified=True)
        self.assertFalse(verified['provisional'])
        self.assertEqual(verified['overall'], 92.5)
        self.assertEqual(verified['verified'], 92.5)

    def test_missing_detector_blocks_target_and_coverage_is_explicit(self):
        bundle = score.score(result([], tools={'dart': {'status': 'UNAVAILABLE'}}), target=95, assessments=[{'score': 99, 'evidence': 'x'}], verified=True)
        self.assertFalse(bundle['coverage']['complete'])
        self.assertFalse(score.reached(bundle, 95))
        self.assertFalse(score.reached(score.score(result([])), 50))  # provisional is not a reached target
        self.assertIn('dart', bundle['coverage']['unavailable'])

    def test_suppressed_findings_remain_visible_and_do_not_improve_the_score(self):
        rows = [{'path': 'lib/a.dart', 'confidence': 'EXTRACTED', 'suppressed': True}]
        bundle = score.score(result(rows))
        self.assertEqual(bundle['mechanical']['suppressed'], 1)
        self.assertLess(bundle['overall'], 100)

    def test_same_input_gives_the_same_score(self):
        rows = [{'path': 'lib/a.dart', 'confidence': 'REVIEW_REQUIRED'}]
        self.assertEqual(score.score(result(rows)), score.score(result(rows)))


if __name__ == '__main__':
    unittest.main()
