"""Lifecycle scenarios not covered by the other suites: abort, scope, profiles, routing, migration idempotence."""
import json, pathlib, sys, unittest
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import integration as I
import test_maintenance as T

class Missions(T.Repo):
    def plan(self, **contract):
        self.cli('start', 'fix', 'Scenario'); f = self.w/'tasks/M001'
        for n in ('a.md', 'b.md'): (f/'design'/n).write_text(n)
        (f/'PLAN.md').write_text('- [ ] T001 — Test\n')
        c = {'commands': [[sys.executable, '-c', 'pass']], **contract}
        (f/'checks.json').write_text(json.dumps({'T001': c, 'FINAL': c}))
        self.cli('plan-ready'); self.git('add', '.'); self.git('commit', '-m', 'docs(plan): plan [M001]'); self.cli('next')
    def test_abort(self):
        self.plan(); self.cli('abort', '--reason', 'changed my mind')
        self.git('add', '.'); self.git('commit', '-m', 'chore(workflow): abort [M001-ABORT]'); self.cli('complete')
        self.assertFalse((self.w/'runtime/active.json').exists())
        self.assertEqual(json.loads((self.w/'tasks/M001/STATE.json').read_text())['status'], 'CANCELLED')
    def test_task_scope(self):
        self.plan(paths=['allowed/*'], profile='kotlin'); (self.root/'outside.kt').write_text('x')
        self.assertIn('Changed path outside task scope', self.cli('check', ok=False))
    def test_workflow_edit_rejected_in_mission(self):
        self.plan(); (self.root/'AGENTS.md').write_text('x')
        self.assertIn('excluded from application tasks', self.cli('check', ok=False))
    def test_unknown_profile(self):
        self.plan(profile='nope'); self.assertIn('Unknown test profile', self.cli('check', ok=False))
    def test_docs_profile_rejects_code(self):
        self.plan(profile='docs'); (self.root/'code.kt').write_text('x')
        self.assertIn('Docs profile cannot cover code changes', self.cli('check', ok=False))
    def test_migration_idempotent(self):
        f = self.w/'tasks/M007/evidence'; f.mkdir(parents=True)
        (f.parent/'PLAN.md').write_text('- [x] T001 — Done\n')
        for t in ('T001', 'FINAL'): (f/f'{t}.json').write_text(json.dumps({'task': t, 'review': {'result': 'PASS'}, 'checks': {'t': 0}}))
        self.git('add', '.'); self.git('-c', 'core.hooksPath=', 'commit', '-m', 'fixture: legacy records')
        self.cli('migrate-legacy', '--apply'); a = (self.w/'runtime/legacy-import.json').read_bytes()
        self.cli('migrate-legacy', '--apply'); self.assertEqual(a, (self.w/'runtime/legacy-import.json').read_bytes())
        self.assertEqual(self.git('status', '--porcelain'), '')
        self.assertEqual(self.cli('start', 'fix', 'next'), 'M008')

class Routing(unittest.TestCase):
    def test_kotlin(self): self.assertIn('ECC-main/kotlin-testing', I.route(['a/B.kt'], 'fix'))
    def test_cpp(self): self.assertIn('ECC-main/cpp-testing', I.route(['a/b.cpp'], 'fix'))
    def test_audit(self): self.assertIn('deepseek-stack-main/ds-design-audit', I.route([], 'audit'))
    def test_plain(self): self.assertFalse(any('kotlin' in s for s in I.route(['README.md'], 'fix')))

if __name__ == '__main__': unittest.main()
