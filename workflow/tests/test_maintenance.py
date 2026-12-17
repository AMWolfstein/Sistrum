"""End-to-end checks in a temporary Git repository, with the real hooks installed."""
import json, os, pathlib, shutil, subprocess, sys, tempfile, unittest
SOURCE = pathlib.Path(__file__).resolve().parents[1]
MSG = 'chore(workflow): maintenance test'
ENV = {k: v for k, v in os.environ.items() if not k.startswith('GIT_')}

class Repo(unittest.TestCase):
    def setUp(self):
        td = tempfile.TemporaryDirectory(); self.addCleanup(td.cleanup)
        self.tmp = pathlib.Path(td.name); self.root = self.tmp/'repo'; self.w = self.root/'workflow'; self.w.mkdir(parents=True)
        for p in SOURCE.glob('*.py'): shutil.copy(p, self.w)
        shutil.copytree(SOURCE/'hooks', self.w/'hooks')
        for n in ('.gitignore', 'config.default.json'): shutil.copy(SOURCE/n, self.w)
        (self.w/'tests').mkdir()
        # The nested suite that `maintenance check` runs.
        (self.w/'tests/test_ok.py').write_text('import unittest\nclass T(unittest.TestCase):\n    def test_ok(self): pass\n')
        (self.root/'app.kt').write_text('fun main() {}\n')
        self.git('init', '-b', 'main'); self.git('config', 'user.email', 'test@example.invalid'); self.git('config', 'user.name', 'Test')
        self.git('add', '.'); self.git('commit', '-m', 'baseline')
        self.run_(sys.executable, 'workflow/git_guard.py', 'install')
        self.base = self.git('rev-parse', 'HEAD')
    def run_(self, *args, ok=True):
        r = subprocess.run(args, cwd=self.root, text=True, capture_output=True, env=ENV)
        self.assertEqual(r.returncode == 0, ok, r.stdout + r.stderr); return (r.stdout + r.stderr) if not ok else r.stdout.strip()
    def git(self, *a, **kw): return self.run_('git', *a, **kw)
    def cli(self, *a, **kw): return self.run_(sys.executable, 'workflow/cli.py', *a, **kw)
    def start(self, *allow, **kw):
        args = ['maintenance', 'start', '--approval', 'owner approved', '--message', MSG]
        for x in allow or ('workflow/',): args += ['--allow', x]
        return self.cli(*args, **kw)
    def edit(self, path='workflow/NOTE.md', text='note\n'):
        p = self.root/path; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text); self.git('add', path)
    def report(self, fp, result='PASS', reviewer='b'):
        p = self.tmp/'report.md'; p.write_text(f'Maintenance: {fp}\nReviewer: {reviewer}\nVerdict: {result}\n'); return str(p)
    def review(self, result='PASS', **kw):
        fp = self.cli('maintenance', 'fingerprint')
        return self.cli('maintenance', 'review', '--author', 'a', '--reviewer', 'b', '--result', result, '--evidence', self.report(fp, result), **kw)
    def approve(self):
        self.cli('maintenance', 'check'); self.review()
    def blocked(self, message=MSG):
        head = self.git('rev-parse', 'HEAD')
        self.git('commit', '-m', message, ok=False)
        self.assertEqual(head, self.git('rev-parse', 'HEAD'))

class Maintenance(Repo):
    def test_full_cycle_allocates_nothing_and_protection_returns(self):
        self.start(); self.edit(); self.approve(); self.git('commit', '-m', MSG)
        self.assertEqual(self.git('rev-list', '--count', self.base + '..HEAD'), '1')
        self.assertFalse((self.w/'runtime/maintenance.json').exists())
        self.assertFalse((self.w/'tasks').exists())
        self.edit(text='second\n'); self.blocked()
        self.git('reset', '--hard', 'HEAD')
        self.assertEqual(self.cli('start', 'fix', 'first mission'), 'M001')
        shutil.rmtree(self.w/'tasks'); (self.w/'runtime/active.json').unlink(); (self.w/'runtime/registry.json').unlink()
        self.assertEqual(self.cli('start', 'fix', 'first tor', '--tor'), 'TOR001')
    def test_no_session_no_commit(self):
        self.edit(); self.blocked()
    def test_approval_required(self):
        self.cli('maintenance', 'start', '--message', MSG, '--allow', 'workflow/', ok=False)
        self.cli('maintenance', 'start', '--approval', '   ', '--message', MSG, '--allow', 'workflow/', ok=False)
    def test_forbidden_allow_entries(self):
        for entry in ('app.kt', 'src/', './', 'workflow/tasks/', 'workflow/tasks/M001/PLAN.md', 'workflow/runtime/', 'workflow/../app.kt', '.github/', '.github/workflows/../../app.kt'):
            self.start(entry, ok=False)
    def test_tests_required(self):
        self.start(); self.edit(); self.review(ok=False); self.blocked()
    def test_failing_tests_block(self):
        self.start(); self.edit('workflow/tests/test_ok.py', 'import unittest\nclass T(unittest.TestCase):\n    def test_no(self): self.fail()\n')
        self.cli('maintenance', 'check', ok=False); self.blocked()
    def test_removing_all_tests_blocks(self):
        self.start(); self.git('rm', '-q', 'workflow/tests/test_ok.py'); (self.w/'tests').mkdir(exist_ok=True)
        self.cli('maintenance', 'check', ok=False); self.blocked()
    def test_review_required(self):
        self.start(); self.edit(); self.cli('maintenance', 'check'); self.blocked()
    def test_needs_fixes_blocks(self):
        self.start(); self.edit(); self.cli('maintenance', 'check'); self.review('NEEDS_FIXES', ok=False); self.blocked()
    def test_self_review_blocked(self):
        self.start(); self.edit(); self.cli('maintenance', 'check'); fp = self.cli('maintenance', 'fingerprint')
        self.cli('maintenance', 'review', '--author', 'b', '--reviewer', 'B', '--result', 'PASS', '--evidence', self.report(fp, reviewer='B'), ok=False)
    def test_report_for_other_changes_rejected(self):
        self.start(); self.edit(); self.cli('maintenance', 'check')
        self.cli('maintenance', 'review', '--author', 'a', '--reviewer', 'b', '--result', 'PASS', '--evidence', self.report('0' * 64), ok=False)
    def test_change_after_review(self):
        self.start(); self.edit(); self.approve(); self.edit(text='swapped\n'); self.blocked()
    def test_recheck_without_new_review(self):
        self.start(); self.edit(); self.approve(); self.edit(text='swapped\n'); self.cli('maintenance', 'check'); self.blocked()
    def test_unstaged_change(self):
        self.start(); self.edit(); self.approve(); (self.root/'app.kt').write_text('changed\n'); self.blocked()
    def test_commit_all_cannot_smuggle(self):
        self.start(); self.edit(); self.approve(); (self.root/'app.kt').write_text('changed\n')
        self.git('commit', '-am', MSG, ok=False); self.assertEqual(self.base, self.git('rev-parse', 'HEAD'))
    def test_application_code_blocked(self):
        self.start(); self.edit(); self.edit('app.kt', 'evil\n'); self.cli('maintenance', 'check', ok=False); self.blocked()
    def test_history_blocked(self):
        self.start(); self.edit('workflow/tasks/M001/PLAN.md'); self.cli('maintenance', 'check', ok=False); self.blocked()
    def test_outside_declared_scope(self):
        self.start('AGENTS.md'); self.edit(); self.cli('maintenance', 'check', ok=False); self.blocked()
    def test_symlink_blocked(self):
        self.start(); os.symlink('../app.kt', self.w/'link'); self.git('add', 'workflow/link')
        self.cli('maintenance', 'check', ok=False); self.blocked()
    def test_session_edited_after_review(self):
        self.start(); self.edit(); self.approve()
        p = self.w/'runtime/maintenance.json'; s = json.loads(p.read_text()); s['allow'].append('AGENTS.md'); p.write_text(json.dumps(s)); self.blocked()
    def test_report_tampered(self):
        self.start(); self.edit(); self.approve(); (self.w/'runtime/maintenance-review.md').write_text('changed'); self.blocked()
    def test_wrong_message(self):
        self.start(); self.edit(); self.approve(); self.blocked('feat(app): something else [M001-T001]')
    def test_head_moved(self):
        self.start(); self.edit(); self.approve()
        tree = self.git('rev-parse', 'HEAD^{tree}'); other = self.git('commit-tree', tree, '-p', self.base, '-m', 'other'); self.git('update-ref', 'HEAD', other); self.blocked()
    def test_mission_cannot_start_during_session(self):
        self.start(); self.cli('start', 'fix', 'x', ok=False)
    def test_session_cannot_start_during_mission(self):
        self.cli('start', 'fix', 'x'); shutil.rmtree(self.w/'tasks'); self.start(ok=False)
    def test_session_cannot_start_dirty(self):
        (self.root/'app.kt').write_text('dirty\n'); self.start(ok=False)
    def test_old_mission_flag_is_gone(self):
        self.cli('start', 'fix', 'x', '--maintenance', '--approval', 'x', ok=False)
    def test_abort_restores_normal_protection(self):
        self.start(); self.edit(); self.approve(); self.cli('maintenance', 'abort'); self.blocked()
    def test_project_files_when_explicitly_allowed(self):
        self.start('AGENTS.md', '.github/workflows/ci.yml'); self.edit('AGENTS.md'); self.edit('.github/workflows/ci.yml'); self.approve(); self.git('commit', '-m', MSG)

if __name__ == '__main__': unittest.main()
