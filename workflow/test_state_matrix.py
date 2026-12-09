"""Generated detector-status matrix: one shared comparison rule for every status."""
from __future__ import annotations

import shutil
import tempfile
import unittest
from pathlib import Path

import state

STATUSES = ['RAN', 'PASS', 'PARTIAL', 'INCOMPLETE', 'UNAVAILABLE', 'absent']
RAN = {'RAN', 'PASS', 'PARTIAL'}
COMPLETE = {'RAN', 'PASS'}
PRESENT = {'RAN', 'PASS', 'PARTIAL', 'INCOMPLETE'}


def finding(message):
    return {'code': 'F401', 'path': 'lib/a.py', 'message': message, 'line': 1,
            'categories': ['dead-code'], 'severity': 'warning', 'confidence': 'REVIEW_REQUIRED',
            'evidence': 'tool-diagnostic', 'source': 'probe'}


def result(findings, status):
    tools = {} if status == 'absent' else {'probe': {'status': status}}
    return {'status': 'INCOMPLETE' if status in ('INCOMPLETE', 'UNAVAILABLE') else 'FINDINGS',
            'kind': 'all', 'scope': {'languages': ['python'], 'paths': ['.']},
            'file_list': {'python': ['lib/a.py']}, 'tools': tools, 'gaps': [] if status in COMPLETE else ['probe'],
            'findings': findings, 'by_category': {}}


class StateMatrixTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / 'lib').mkdir()
        self.persistent, self.removed, self.added = finding('persistent'), finding('removed'), finding('added')
        self.ids = {name: state.finding_id(item) for name, item in
                    (('P', self.persistent), ('R', self.removed), ('A', self.added))}

    def test_status_matrix_matches_one_shared_rule(self):
        config = {'categories': ['dead-code']}
        for prev in STATUSES:
            for cur in STATUSES:
                shutil.rmtree(self.root / '.work', ignore_errors=True)
                state.record_audit(self.root, result([self.persistent, self.removed] if prev in PRESENT else [], prev),
                                   config, record=True)
                summary = state.record_audit(
                    self.root, result([self.persistent, self.added] if cur in PRESENT else [], cur),
                    config, record=True)
                comparable = prev in RAN and cur in RAN
                complete = prev in COMPLETE and cur in COMPLETE
                expected = {'new': {self.ids['A']} if comparable else set(),
                            'existing': {self.ids['P']} if comparable else set(),
                            'resolved': {self.ids['R']} if comparable and complete else set(),
                            'unverified': set()}
                if cur in PRESENT and not comparable:
                    expected['unverified'] |= {self.ids['P'], self.ids['A']}
                if prev in PRESENT:
                    if cur not in PRESENT or not comparable:
                        expected['unverified'] |= {self.ids['P'], self.ids['R']}
                    elif not complete:
                        expected['unverified'].add(self.ids['R'])
                actual = {key: set(summary.get(key, [])) for key in expected}
                self.assertEqual(actual, expected, f'{prev} -> {cur}')


if __name__ == '__main__':
    unittest.main()
