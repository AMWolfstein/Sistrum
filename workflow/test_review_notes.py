import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import notes
import registry as r
import review


def git(root,*args):
    return subprocess.run(['git',*args],cwd=root,check=True,capture_output=True,text=True).stdout.strip()


class Repo(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.root=Path(self.tmp.name)
        git(self.root,'init','-q');git(self.root,'config','user.email','t@example.invalid');git(self.root,'config','user.name','T')
        (self.root/'.gitignore').write_text('.work/\n');(self.root/'app.py').write_text('print(1)\n')
        r.initialize(self.root)
        git(self.root,'add','-A');git(self.root,'commit','-qm','base')

    def work(self,*args):
        done=subprocess.run([sys.executable,str(Path(__file__).with_name('work.py')),'--root',str(self.root),*args],capture_output=True,text=True)
        return done


class ReviewBindingTests(Repo):
    def test_hash_covers_tracked_edits_and_new_files_but_not_administrative_records(self):
        clean=review.change_set(self.root);self.assertEqual(clean['files'],[])
        (self.root/'app.py').write_text('print(2)\n');edited=review.change_set(self.root)
        self.assertNotEqual(edited['hash'],clean['hash']);self.assertEqual(edited['files'],['app.py'])
        r.reserve(self.root,'admin only');self.assertEqual(review.change_set(self.root)['hash'],edited['hash'])
        (self.root/'new.py').write_text('x=1\n');added=review.change_set(self.root)
        self.assertNotEqual(added['hash'],edited['hash']);self.assertEqual(added['untracked'],1)
        (self.root/'new.py').write_text('x=2\n');self.assertNotEqual(review.change_set(self.root)['hash'],added['hash'])

    def test_hash_covers_symlinks_executable_bit_and_reports_partial_staging(self):
        (self.root/'tool.sh').write_text('echo 1\n');before=review.change_set(self.root)['hash']
        (self.root/'tool.sh').chmod(0o755);executable=review.change_set(self.root)['hash'];self.assertNotEqual(before,executable)
        (self.root/'link').symlink_to('app.py');linked=review.change_set(self.root)['hash']
        (self.root/'link').unlink();(self.root/'link').symlink_to('tool.sh');self.assertNotEqual(linked,review.change_set(self.root)['hash'])
        (self.root/'app.py').write_text('print(2)\n');git(self.root,'add','app.py');(self.root/'app.py').write_text('print(3)\n')
        self.assertEqual(review.change_set(self.root)['partially_staged'],['app.py'])

    def test_review_pass_is_invalidated_when_the_reviewed_change_is_modified(self):
        identifier=r.reserve(self.root,'Change app')['id'];(self.root/'app.py').write_text('print(2)\n')
        done=self.work('review',identifier,'--result','PASS','--reviewer','fresh-context','--implementer','author','--diff-hash',review.change_set(self.root)['hash'][:16],'--checks','pytest PASS')
        self.assertEqual(done.returncode,0,done.stderr);self.assertTrue(json.loads(done.stdout)['bound'])
        (self.root/'app.py').write_text('print(3)\n')
        done=self.work('task','complete',identifier,'--reviewer','fresh-context','--round','1','--checks','pytest PASS')
        self.assertEqual(done.returncode,2);self.assertIn('stale',done.stderr)
        self.assertEqual(json.loads(self.work('resume',identifier).stdout)['review']['stale'],True)
        (self.root/'app.py').write_text('print(2)\n')  # restoring the reviewed content restores the evidence
        self.assertEqual(self.work('task','complete',identifier,'--reviewer','fresh-context','--round','1','--checks','pytest PASS').returncode,0)
        r.validate(self.root)

    def test_cli_requires_the_diff_hash_for_a_pass_and_never_invents_one_at_completion(self):
        identifier=r.reserve(self.root,'Change app')['id'];(self.root/'app.py').write_text('print(2)\n')
        done=self.work('review',identifier,'--result','PASS','--reviewer','rev','--implementer','dev','--checks','ok')
        self.assertEqual(done.returncode,2);self.assertIn('--diff-hash',done.stderr)
        done=self.work('review',identifier,'--result','PASS','--reviewer','rev','--implementer','dev','--diff-hash','0'*16,'--checks','ok')
        self.assertEqual(done.returncode,2);self.assertIn('differs',done.stderr)
        done=self.work('task','complete',identifier,'--implementer','dev')
        self.assertEqual(done.returncode,2);self.assertIn('No review round is recorded',done.stderr)

    def test_package_prints_the_record_command_with_the_hash_and_the_non_head_base(self):
        identifier=r.reserve(self.root,'Change app')['id'];(self.root/'app.py').write_text('print(2)\n')
        base=git(self.root,'rev-parse','HEAD');git(self.root,'commit','-qam','second')
        text=self.work('review',identifier,'--base',base).stdout
        self.assertIn(f'--base {base}',text);self.assertIn('--diff-hash',text)

    def _commit(self, message, files):
        for path, text in files.items():
            (self.root / path).write_text(text)
        git(self.root, 'add', '-A'); git(self.root, 'commit', '-qm', message)
        return git(self.root, 'rev-parse', 'HEAD')

    def test_commit_range_hash_covers_only_the_named_commits(self):
        base = git(self.root, 'rev-parse', 'HEAD')
        a = self._commit('A', {'a.txt': 'a\n', 'app.py': 'print(2)\n'})
        b = self._commit('B', {'b.txt': 'b\n', 'app.py': 'print(3)\n'})
        c = self._commit('C', {'app.py': 'print(4)\n'})
        first = review.change_set(self.root, base, head=a)
        self.assertEqual(first['kind'], 'commit-range'); self.assertEqual(first['untracked'], 0)
        self.assertEqual(first['files'], ['a.txt', 'app.py'])
        second = review.change_set(self.root, base, head=b)
        self.assertIn('b.txt', second['files'])
        only_b = review.change_set(self.root, a, head=b)
        self.assertEqual(only_b['files'], ['app.py', 'b.txt'])
        self.assertEqual(len({first['hash'], second['hash'], only_b['hash']}), 3)
        (self.root / 'a.txt').write_text('mutated\n'); (self.root / 'new.txt').write_text('new\n')
        self.assertEqual(review.change_set(self.root, base, head=a)['hash'], first['hash'])
        self.assertEqual(review.change_set(self.root, a, head=b)['hash'], only_b['hash'])
        self.assertTrue(c)

    def test_commit_range_rejects_an_empty_inverted_or_rewritten_range(self):
        base = git(self.root, 'rev-parse', 'HEAD')
        a = self._commit('A', {'a.txt': 'a\n'})
        b = self._commit('B', {'b.txt': 'b\n'})
        with self.assertRaisesRegex(ValueError, 'explicit --base'):
            review.change_set(self.root, head=a)
        with self.assertRaisesRegex(ValueError, 'empty'):
            review.change_set(self.root, base=a, head=a)
        with self.assertRaisesRegex(ValueError, 'descendant'):
            review.change_set(self.root, base=b, head=a)
        with self.assertRaisesRegex(ValueError, 'staged'):
            review.change_set(self.root, base=base, head=a, staged=True)
        git(self.root, 'checkout', '-q', a)
        git(self.root, 'commit', '--amend', '-qm', 'A rewritten')
        with self.assertRaisesRegex(ValueError, 'current branch history'):
            review.change_set(self.root, base=base, head=a)

    def test_range_review_package_prints_base_head_and_the_same_diff(self):
        base = git(self.root, 'rev-parse', 'HEAD')
        a = self._commit('A', {'a.txt': 'a\n', 'app.py': 'print(2)\n'})
        identifier = r.reserve(self.root, 'Range review')['id']
        text = self.work('review', identifier, '--base', base, '--head', a).stdout
        self.assertIn(f'--base {base}', text); self.assertIn(f'--head {a}', text)
        self.assertIn(f'- Head: {a}', text)
        self.assertNotIn('Worktree content hash', text)
        self.assertIn(review.change_set(self.root, base, head=a)['hash'][:16], text)
        self.assertIn('+a', text)

    def test_recorded_range_pass_completes_the_task_without_being_stale(self):
        base = git(self.root, 'rev-parse', 'HEAD')
        a = self._commit('A', {'app.py': 'print(2)\n'})
        identifier = r.reserve(self.root, 'Range completion')['id']
        digest = review.change_set(self.root, base, head=a)['hash'][:16]
        done = self.work('review', identifier, '--base', base, '--head', a, '--result', 'PASS',
                         '--reviewer', 'rev', '--implementer', 'dev', '--diff-hash', digest, '--checks', 'ok')
        self.assertEqual(done.returncode, 0, done.stderr)
        stored = r.load(self.root)['tasks'][identifier]['reviews'][-1]['diff']
        self.assertEqual(stored['kind'], 'commit-range'); self.assertEqual(stored['base'], base); self.assertEqual(stored['head'], a)
        done = self.work('task', 'complete', identifier, '--implementer', 'dev')
        self.assertEqual(done.returncode, 0, done.stderr)
        r.validate(self.root)

    def test_completed_range_stays_valid_after_a_later_commit(self):
        base = git(self.root, 'rev-parse', 'HEAD')
        a = self._commit('A', {'app.py': 'print(2)\n'})
        identifier = r.reserve(self.root, 'Range later commit')['id']
        digest = review.change_set(self.root, base, head=a)['hash'][:16]
        self.assertEqual(self.work('review', identifier, '--base', base, '--head', a, '--result', 'PASS',
                                   '--reviewer', 'rev', '--implementer', 'dev', '--diff-hash', digest,
                                   '--checks', 'ok').returncode, 0)
        self._commit('C', {'app.py': 'print(4)\n'})
        done = self.work('task', 'complete', identifier, '--implementer', 'dev')
        self.assertEqual(done.returncode, 0, done.stderr)

    def test_range_pass_does_not_bind_a_different_worktree_change(self):
        base = git(self.root, 'rev-parse', 'HEAD')
        a = self._commit('A', {'app.py': 'print(2)\n'})
        identifier = r.reserve(self.root, 'Range stale')['id']
        diff = review.change_set(self.root, base, head=a)
        r.record_review(self.root, identifier, 'PASS', 'rev', 'dev', 'ok', diff)
        (self.root / 'other.py').write_text('other = 1\n')
        worktree = review.change_set(self.root, base)
        with self.assertRaisesRegex(ValueError, 'stale'):
            r.accepted_review(r.load(self.root)['tasks'][identifier], worktree)

    def test_bound_range_replays_the_recorded_range_and_rewrite_is_refused(self):
        base = git(self.root, 'rev-parse', 'HEAD')
        a = self._commit('A', {'app.py': 'print(2)\n'})
        identifier = r.reserve(self.root, 'Range replay')['id']
        diff = review.change_set(self.root, base, head=a)
        r.record_review(self.root, identifier, 'PASS', 'rev', 'dev', 'ok', diff)
        self.assertEqual(review.bound_range(self.root, identifier), (base, a))
        git(self.root, 'commit', '--amend', '-qm', 'A rewritten')
        done = self.work('task', 'complete', identifier, '--implementer', 'dev')
        self.assertEqual(done.returncode, 2)
        self.assertIn('current branch history', done.stderr)
        self.assertEqual(r.load(self.root)['tasks'][identifier]['status'], 'reserved')

    def test_git_author_names_are_not_independence_evidence(self):
        identifier=r.reserve(self.root,'Change app')['id'];(self.root/'app.py').write_text('print(2)\n')
        git(self.root,'config','user.name','Reviewer Person')  # a different author name proves nothing
        self.work('review',identifier,'--result','PASS','--reviewer','Agent A','--implementer','agent a','--diff-hash',review.change_set(self.root)['hash'][:16],'--checks','ok')
        done=self.work('task','complete',identifier,'--reviewer','Agent A','--round','1','--checks','ok')
        self.assertEqual(done.returncode,2);self.assertIn('Self-review',done.stderr)

    def test_review_package_is_concise_and_has_requirements_round_diff_and_checks(self):
        identifier=r.reserve(self.root,'Change app')['id'];(self.root/'app.py').write_text('print(2)\n')
        text=self.work('review',identifier).stdout
        for part in ['round 1','## Requirements','## Acceptance','## Impact','## Audit state','Change app','## Change under review','Diff hash','Worktree content hash','Staged content hash','-print(1)','+print(2)','## Verification evidence','## Regressions and coverage gaps','Coverage gaps:']:
            self.assertIn(part,text)
        (self.root/'big.txt').write_text('x\n'*60000)
        self.assertIn('diff truncated',self.work('review',identifier).stdout)
        self.assertNotIn('diff truncated',self.work('review',identifier,'--full').stdout)

    def test_cli_requires_recovery_fields_after_two_same_root_cause_failures(self):
        identifier=r.reserve(self.root,'Recover app')['id'];(self.root/'app.py').write_text('print(2)\n')
        base=review.change_set(self.root)['hash'][:16]
        for approach in ('first','second'):
            done=self.work('review',identifier,'--result','NEEDS_FIXES','--reviewer','rev','--implementer','dev',
                           '--diff-hash',base,'--checks','fails','--root-cause','stale cache','--approach',approach)
            self.assertEqual(done.returncode,0,done.stderr)
        package=self.work('review',identifier).stdout
        self.assertIn('## Recovery required',package);self.assertIn('first',package)
        done=self.work('review',identifier,'--result','NEEDS_FIXES','--reviewer','rev','--implementer','dev','--diff-hash',base,'--root-cause','stale cache')
        self.assertEqual(done.returncode,2);self.assertIn('recovery-assumption',done.stderr)
        done=self.work('review',identifier,'--result','PASS','--reviewer','rev','--implementer','dev','--diff-hash',base,
                       '--checks','ok','--recovery-assumption','cache key ignores file','--recovery-probe','unit test',
                       '--recovery-strategy','invalidate on content hash','--recovery-verification','focused test')
        self.assertEqual(done.returncode,0,done.stderr)
        self.assertFalse(json.loads(done.stdout)['recovery_required'])
        self.assertEqual(self.work('task','complete',identifier,'--implementer','dev').returncode,0)

    def test_change_set_outside_git_is_unbound_and_completion_still_works(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);r.initialize(root);identifier=r.reserve(root,'no git')['id']
            self.assertIsNone(review.change_set(root))
            r.record_review(root,identifier,'PASS','rev','impl','checks',None)
            self.assertEqual(r.complete(root,identifier,'rev',1,'checks',None)['status'],'COMPLETE')


class ResumeTests(Repo):
    def test_resume_reports_the_next_step_from_registry_and_git(self):
        identifier=r.reserve(self.root,'Resume me')['id']
        self.assertIn('request review',review.resume(self.root,identifier)['next_step'])
        (self.root/'app.py').write_text('print(2)\n')
        r.record_review(self.root,identifier,'NEEDS_FIXES','rev','impl','tests fail',review.change_set(self.root),root_cause='test failure')
        state=review.resume(self.root,identifier);self.assertIn('Fix the NEEDS_FIXES',state['next_step']);self.assertEqual(state['changed_files'],['app.py'])
        r.record_review(self.root,identifier,'PASS','rev','impl','ok',review.change_set(self.root))
        self.assertIn('complete the task',review.resume(self.root,identifier)['next_step'])
        r.complete(self.root,identifier,'rev',2,'ok',review.change_set(self.root))
        self.assertIn('Already complete',review.resume(self.root,identifier)['next_step'])

    def test_resume_after_two_similar_failures_requires_recovery(self):
        identifier=r.reserve(self.root,'Hard one')['id']
        for approach in ('first','second'):
            r.record_review(self.root,identifier,'NEEDS_FIXES','rev','impl',None,review.change_set(self.root),
                            root_cause='stale cache',approach=approach)
        state=review.resume(self.root,identifier)
        self.assertTrue(state['review']['recovery_required'])
        self.assertIn('recovery fields',state['next_step'])


class MemoryTests(Repo):
    def test_entries_are_short_deduplicated_and_grouped(self):
        self.assertTrue(notes.memory_add(self.root,'decision','Use the SQLite engine; kuzu is not installed','M001',today='2026-12-03')['added'])
        self.assertFalse(notes.memory_add(self.root,'decision','use the sqlite engine -- kuzu is NOT installed')['added'])
        notes.memory_add(self.root,'lesson','Run targeted tests before the full suite')
        text=(self.root/notes.MEMORY).read_text()
        self.assertIn('## Decisions\n\n- 2026-12-03 [M001] Use the SQLite engine',text);self.assertIn('## Lessons learned',text)
        self.assertEqual([e['kind'] for e in notes.memory_list(self.root,grep='sqlite')],['decision'])
        with self.assertRaises(ValueError):notes.memory_add(self.root,'lesson','x'*401)
        with self.assertRaises(ValueError):notes.memory_add(self.root,'lesson','ok','not-an-id')
        with self.assertRaises(ValueError):notes.memory_add(self.root,'opinion','ok')

    def test_memory_file_is_not_review_evidence_so_adding_notes_keeps_a_pass_valid(self):
        identifier=r.reserve(self.root,'Change')['id'];(self.root/'app.py').write_text('print(2)\n')
        before=review.change_set(self.root)['hash'];notes.memory_add(self.root,'lesson','A lesson')
        self.assertEqual(review.change_set(self.root)['hash'],before)
