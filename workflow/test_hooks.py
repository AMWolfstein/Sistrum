"""Local commit-msg hook: task identity, staged-content PASS and user-hook preservation."""
from __future__ import annotations

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

import hooks
import registry as r
import review


def git(root, *args):
    return subprocess.run(['git', *args], cwd=root, check=True, capture_output=True, text=True).stdout.strip()


class HookTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        git(self.root, 'init', '-q'); git(self.root, 'config', 'user.email', 't@example.invalid'); git(self.root, 'config', 'user.name', 'T')
        (self.root / '.gitignore').write_text('.work/\n')
        (self.root / 'app.py').write_text('print(1)\n')
        r.initialize(self.root)
        git(self.root, 'add', '-A'); git(self.root, 'commit', '-qm', 'base')
        self.message = self.root / '.git' / 'COMMIT_EDITMSG'

    def stage(self, *paths):
        git(self.root, 'add', *paths)

    def verify(self, text):
        self.message.write_text(text)
        return hooks.verify(self.root, self.message)

    def test_install_creates_only_the_managed_hook_and_is_idempotent(self):
        self.assertEqual(hooks.install(self.root)['status'], 'PASS')
        hook = hooks.hooks_dir(self.root) / 'commit-msg'
        self.assertTrue(hook.is_file()); self.assertTrue(os.access(hook, os.X_OK))
        self.assertTrue(hooks.install(self.root)['already'])

    def test_existing_user_hook_is_preserved_without_composition(self):
        hook = hooks.hooks_dir(self.root) / 'commit-msg'; hook.parent.mkdir(parents=True, exist_ok=True)
        hook.write_text('#!/bin/sh\necho user-hook\n')
        result = hooks.install(self.root)
        self.assertTrue(result['preserved']); self.assertIn('user-hook', hook.read_text())
        self.assertTrue((hooks.hooks_dir(self.root) / 'commit-msg.workflow').is_file())
        self.assertNotIn(hooks.MARK, hook.read_text())
        self.assertIn('not supported', result['instruction'])

    def test_global_core_hookspath_is_never_written(self):
        git(self.root, 'config', 'core.hooksPath', str(self.root / 'shared-hooks'))
        result = hooks.install(self.root)
        self.assertEqual(result['status'], 'MANUAL')
        self.assertFalse((self.root / 'shared-hooks').exists())

    def test_planning_only_commits_need_no_id_or_pass(self):
        (self.root / 'workflow').mkdir(); (self.root / 'workflow/plan.md').write_text('plan')
        self.stage('workflow/plan.md')
        self.assertEqual(self.verify('planning: TOR work')['reason'], 'planning/documentation-only commit')
        self.assertEqual(self.verify('plain planning')['status'], 'PASS')

    def test_scripts_under_specify_and_agents_are_not_planning(self):
        (self.root / '.specify/scripts/bash').mkdir(parents=True)
        (self.root / '.specify/scripts/bash/probe.sh').write_text('#!/bin/sh\necho probe\n')
        self.stage('.specify/scripts/bash/probe.sh')
        with self.assertRaisesRegex(ValueError, 'task/TOR ID'):
            self.verify('docs: planning only')

    def test_specify_records_are_planning_but_specify_scripts_are_not(self):
        (self.root / '.specify').mkdir(exist_ok=True)
        (self.root / '.specify/init-options.json').write_text('{}\n')
        self.stage('.specify/init-options.json')
        self.assertEqual(self.verify('spec kit record')['status'], 'PASS')
        git(self.root, 'commit', '-qm', 'record')
        (self.root / '.specify/scripts/bash').mkdir(parents=True)
        (self.root / '.specify/scripts/bash/probe.sh').write_text('#!/bin/sh\n')
        self.stage('.specify/scripts/bash/probe.sh')
        with self.assertRaisesRegex(ValueError, 'task/TOR ID'):
            self.verify('spec kit script')

    def test_application_commit_needs_a_registered_id_and_pass(self):
        (self.root / 'app.py').write_text('print(2)\n'); self.stage('app.py')
        with self.assertRaisesRegex(ValueError, 'task/TOR ID'):
            self.verify('fix: no id')
        with self.assertRaisesRegex(ValueError, 'not a registered task'):
            self.verify('fix: unknown [TOR-999]')
        identifier = r.reserve(self.root, 'App change')['id']
        with self.assertRaisesRegex(ValueError, 'independent PASS'):
            self.verify(f'fix: app [{identifier}]')

    def test_pass_bound_to_exact_staged_tree_and_new_files(self):
        identifier = r.reserve(self.root, 'App change')['id']
        (self.root / 'app.py').write_text('print(2)\n')
        (self.root / 'new.py').write_text('new = 1\n')
        current = review.change_set(self.root)
        r.record_review(self.root, identifier, 'PASS', 'reviewer', 'author', 'checks', current)
        r.complete(self.root, identifier, 'reviewer', 1, 'checks', current, 'author',
                   require_recorded=True, require_implementer=True)
        self.stage('app.py', 'new.py')
        result = self.verify(f'fix: app [{identifier}]')
        self.assertEqual(result['status'], 'PASS')

    def test_partial_staging_and_stale_pass_are_refused(self):
        identifier = r.reserve(self.root, 'App change')['id']
        (self.root / 'app.py').write_text('print(2)\n')
        r.record_review(self.root, identifier, 'PASS', 'reviewer', 'author', 'checks', review.change_set(self.root))
        self.stage('app.py')
        (self.root / 'app.py').write_text('print(3)\n')
        with self.assertRaisesRegex(ValueError, 'stale|differs|Partial staging'):
            self.verify(f'fix: app [{identifier}]')

    def test_rename_is_judged_by_both_old_and_new_paths(self):
        (self.root / 'lib').mkdir(); (self.root / 'lib/b.py').write_text('old = 1\n')
        (self.root / 'specs').mkdir(); self.stage('lib/b.py'); git(self.root, 'commit', '-qm', 'add app file')
        git(self.root, 'mv', 'lib/b.py', 'specs/b.py')
        with self.assertRaisesRegex(ValueError, 'task/TOR ID'):
            self.verify('move: no id')
        identifier = r.reserve(self.root, 'Move')['id']
        with self.assertRaisesRegex(ValueError, 'PASS'):
            self.verify(f'move [{identifier}]')

    def test_workflow_executable_code_needs_review_but_docs_do_not(self):
        (self.root / 'workflow').mkdir(); (self.root / 'workflow/README.md').write_text('# docs\n')
        self.stage('workflow/README.md')
        self.assertEqual(self.verify('workflow docs')['status'], 'PASS')
        git(self.root, 'commit', '-qm', 'docs')
        (self.root / 'workflow/hooks.py').write_text('# changed\n')
        self.stage('workflow/hooks.py')
        with self.assertRaisesRegex(ValueError, 'task/TOR ID'):
            self.verify('workflow code')

    def test_merge_commit_with_no_staged_content_is_allowed(self):
        git(self.root, 'checkout', '-q', '-b', 'other')
        (self.root / 'other.py').write_text('value = 1\n'); self.stage('other.py'); git(self.root, 'commit', '-qm', 'other')
        git(self.root, 'checkout', '-q', '-'); (self.root / 'main.py').write_text('main = 1\n')
        self.stage('main.py'); git(self.root, 'commit', '-qm', 'main')
        git(self.root, 'merge', '--no-ff', '-m', 'merge other', 'other')
        self.assertEqual(self.verify('merge other')['status'], 'PASS')

    def test_merge_of_committed_code_is_allowed_while_merging(self):
        git(self.root, 'checkout', '-q', '-b', 'other')
        (self.root / 'other.py').write_text('value = 1\n'); self.stage('other.py'); git(self.root, 'commit', '-qm', 'other')
        git(self.root, 'checkout', '-q', '-'); (self.root / 'main.py').write_text('main = 1\n')
        self.stage('main.py'); git(self.root, 'commit', '-qm', 'main')
        done = subprocess.run(['git', 'merge', '--no-commit', '--no-ff', 'other'], cwd=self.root,
                              capture_output=True, text=True)
        self.assertEqual(done.returncode, 0, done.stderr)
        try:
            self.assertEqual(self.verify('merge other')['status'], 'PASS')
        finally:
            subprocess.run(['git', 'merge', '--abort'], cwd=self.root, capture_output=True)

    def test_range_pass_does_not_authorize_new_staged_code(self):
        base = git(self.root, 'rev-parse', 'HEAD')
        (self.root / 'range.py').write_text('range = 1\n')
        self.stage('range.py'); git(self.root, 'commit', '-qm', 'range')
        head = git(self.root, 'rev-parse', 'HEAD')
        identifier = r.reserve(self.root, 'Range hook')['id']
        r.record_review(self.root, identifier, 'PASS', 'reviewer', 'author', 'checks',
                        review.change_set(self.root, base, head=head))
        (self.root / 'other.py').write_text('other = 1\n')
        self.stage('other.py')
        with self.assertRaisesRegex(ValueError, 'stale|PASS'):
            self.verify(f'range [{identifier}]')

    def test_installed_hook_accepts_the_documented_pass_complete_commit_flow(self):
        import sys
        real_workflow = Path(__file__).resolve().with_name('workflow')  # only for a clear error below
        del real_workflow
        source = Path(__file__).resolve().parents[1] / 'workflow'
        (self.root / 'workflow').symlink_to(source, target_is_directory=True)
        self.stage('workflow'); git(self.root, 'commit', '-qm', 'workflow link')
        hooks.install(self.root)
        identifier = r.reserve(self.root, 'Hook flow')['id']
        (self.root / 'app.py').write_text('print(2)\n')
        current = review.change_set(self.root)
        r.record_review(self.root, identifier, 'PASS', 'reviewer', 'author', 'checks', current)
        r.complete(self.root, identifier, 'reviewer', 1, 'checks', current, 'author',
                   require_recorded=True, require_implementer=True)
        self.stage('app.py')
        done = subprocess.run(['git', 'commit', '-m', f'fix: app [{identifier}]'], cwd=self.root,
                              capture_output=True, text=True, env={**os.environ, 'PATH': os.environ['PATH']})
        self.assertEqual(done.returncode, 0, done.stderr + done.stdout)

    def test_self_review_is_not_a_pass(self):
        identifier = r.reserve(self.root, 'App change')['id']
        (self.root / 'app.py').write_text('print(2)\n')
        r.record_review(self.root, identifier, 'PASS', 'Same', 'same', 'checks', review.change_set(self.root))
        self.stage('app.py')
        with self.assertRaisesRegex(ValueError, 'Self-review'):
            self.verify(f'fix: app [{identifier}]')


if __name__ == '__main__':
    unittest.main()
