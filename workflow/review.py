"""Review binding, concise review packages and task resume. Reads Git; never changes it.

A review is bound to the reviewed change by a hash of the diff against a base (default HEAD) plus
the content of untracked files. Administrative records (registry, history, task records, memory,
commits.md) are excluded, so recording a review or completing a task never invalidates it, while
any later edit to the reviewed files does. Git author names are never used as proof of independence.
"""
from __future__ import annotations
import hashlib
import os
from pathlib import Path
import re
import subprocess
import registry

ADMIN = (registry.REGISTRY, registry.HISTORY, 'commits.md', '.specify/memory/project-memory.md',
         '.specify/quick-tasks', '.work')
DIFF_LIMIT = 60_000


def git(root, *args, check=True):
    done = subprocess.run(['git', *args], cwd=root, capture_output=True, check=False)
    if check and done.returncode:
        raise ValueError(f'git {args[0]} failed: {done.stderr.decode(errors="replace").strip()[:300]}')
    return done.stdout


def is_repository(root):
    """True only when ``root`` itself is a Git work tree top level (not a folder inside another repository)."""
    done = subprocess.run(['git', 'rev-parse', '--show-toplevel'], cwd=root, capture_output=True, text=True)
    return done.returncode == 0 and Path(done.stdout.strip()).resolve() == Path(root).resolve()


def excludes():
    return [f':(exclude){path}' for path in ADMIN] + [':(exclude,glob)specs/*/tasks.md']


def change_set(root, base=None):
    """{'base', 'hash', 'files', 'untracked'} of the working-tree change since ``base``; None outside Git."""
    if not is_repository(root):
        return None
    head = git(root, 'rev-parse', '--verify', 'HEAD', check=False).decode().strip() or None
    if base and base.startswith('-'):
        raise ValueError('Invalid Git base')
    base = base or head
    if base and not re.fullmatch(r'[0-9a-fA-F]{7,40}', base):
        base = git(root, 'rev-parse', '--verify', base + '^{commit}').decode().strip()
    pathspec = ['--', '.', *excludes()]
    diff = git(root, 'diff', '--binary', '--no-ext-diff', base or '4b825dc642cb6eb9a060e54bf8d69288fbee4904', *pathspec)
    names = git(root, 'diff', '--name-only', '-z', base or '4b825dc642cb6eb9a060e54bf8d69288fbee4904', *pathspec)
    untracked = [p for p in git(root, 'ls-files', '-z', '--others', '--exclude-standard', *pathspec).decode().split('\0') if p]
    digest = hashlib.sha256(diff)
    for path in sorted(untracked):
        target = root / path
        if target.is_symlink():
            digest.update(b'\0symlink\0' + path.encode() + b'\0' + os.readlink(target).encode(errors='surrogateescape'))
        elif target.is_file():
            executable = b'x' if target.stat().st_mode & 0o111 else b'-'
            digest.update(b'\0untracked\0' + path.encode() + b'\0' + executable + hashlib.sha256(target.read_bytes()).digest())
    staged = set(git(root, 'diff', '--cached', '--name-only', '-z', *pathspec).decode().split('\0')) - {''}
    unstaged = set(git(root, 'diff', '--name-only', '-z', *pathspec).decode().split('\0')) - {''}
    files = sorted({p for p in names.decode().split('\0') if p} | set(untracked))
    return {'base': base, 'head': head, 'hash': digest.hexdigest(), 'files': files, 'untracked': len(untracked),
            'partially_staged': sorted(staged & unstaged)}


def diff_text(root, base, limit=DIFF_LIMIT):
    text = git(root, 'diff', '--no-ext-diff', base or '4b825dc642cb6eb9a060e54bf8d69288fbee4904', '--', '.', *excludes()).decode(errors='replace')
    for path in [p for p in git(root, 'ls-files', '-z', '--others', '--exclude-standard', '--', '.', *excludes()).decode().split('\0') if p]:
        target = root / path
        if target.is_file() and not target.is_symlink():
            body = target.read_text(errors='replace')
            mode = 'executable' if target.stat().st_mode & 0o111 else 'regular'
            text += f'\n--- /dev/null\n+++ b/{path}\n# new {mode} file\n' + ''.join('+' + line + '\n' for line in body.splitlines())
        elif target.is_symlink():
            text += f'\n--- /dev/null\n+++ b/{path}\n# new symlink -> {os.readlink(target)}\n'
    return (text[:limit] + f'\n... diff truncated at {limit} characters; run with --full for all of it\n') if limit and len(text) > limit else text


def task_requirements(root, state, identifier):
    """The task's own requirements: its standalone record, or its row plus the mission artifacts."""
    task = state['tasks'][identifier]
    record = registry.safe(root, task['record'])
    if task['mission']:
        mission = state['missions'][task['mission']]
        artifacts = [f"{mission['path']}/{name}" for name in ('spec.md', 'plan.md', 'tasks.md') if (root / mission['path'] / name).is_file()]
        return f"Mission {task['mission']}: {mission['title']}\nTask: {identifier} — {task['title']}\nRead: " + ', '.join(artifacts)
    return record.read_text(encoding='utf-8').strip()


def package(root, identifier, base=None, full=False):
    """Concise review package: requirements, round, prior results, change summary, diff, verification."""
    with registry.lock(root):
        state = registry.load(root)
    task = state['tasks'].get(identifier)
    if not task:
        raise ValueError(f'Unknown task: {identifier}')
    current = change_set(root, base)
    status = registry.review_state(task, current)
    round_number = min(status['rounds'] + 1, registry.MAX_REVIEW_ROUNDS)
    lines = [f'# Review package — {identifier} (round {round_number} of {registry.MAX_REVIEW_ROUNDS})', '',
             '## Requirements', '', task_requirements(root, state, identifier), '', '## Previous rounds', '']
    for review in task.get('reviews', []):
        lines.append(f"- Round {review['round']}: {review['result']} by {review['reviewer']}"
                     + (f" — {review['checks']}" if review.get('checks') else '')
                     + (' (evidence stale: reviewed change was modified)' if review is task['reviews'][-1] and status['stale'] else ''))
    if not task.get('reviews'):
        lines.append('- none')
    lines += ['', '## Change under review', '']
    if current is None:
        lines.append('Not a Git repository: the review cannot be bound to a diff hash.')
    else:
        lines += [f"- Base: {current['base'] or '(empty tree)'}", f"- Diff hash: {current['hash']}",
                  f"- Files ({len(current['files'])}, {current['untracked']} new):", *[f'  - {p}' for p in current['files'][:80]]]
        if current.get('partially_staged'):
            lines += ['', '> Warning: these files are staged differently from the working tree (a commit would not contain what is '
                      'reviewed): ' + ', '.join(current['partially_staged'][:10]) + '. Stage them fully before committing.']
        lines += ['', '```diff', diff_text(root, current['base'], 0 if full else DIFF_LIMIT).rstrip(), '```']
    lines += ['', '## Verification evidence', '']
    evidence = [r['checks'] for r in task.get('reviews', []) if r.get('checks')]
    lines += [f'- {item}' for item in evidence] or ['- none recorded; report the checks you actually ran and their results']
    lines += ['', 'Verdict: PASS, NEEDS_FIXES (list file/line issues) or BLOCKED (missing evidence/tooling).',
              'Record it: python3 workflow/work.py review ' + identifier + (f" --base {current['base']}" if current and current['base'] != current['head'] else '') + ' --result <VERDICT> --reviewer <you> --implementer <author> --diff-hash ' + (current['hash'][:16] if current else '<hash>') + ' --checks "<what ran>"']
    return '\n'.join(lines) + '\n'


def resume(root, identifier, base=None):
    """Where an interrupted task stands, derived from the registry, its record and Git; nothing is repeated."""
    with registry.lock(root):
        state = registry.load(root)
    task = state['tasks'].get(identifier)
    if not task:
        raise ValueError(f'Unknown task: {identifier}')
    current = change_set(root, bound_base(root, identifier, base))
    status = registry.review_state(task, current)
    done = task['status'] == 'complete'
    open_rows = []
    if not done and task['mission']:
        siblings = [i for i, t in state['tasks'].items() if t['mission'] == task['mission'] and t['status'] != 'complete']
        open_rows = siblings
    if done:
        step = 'Already complete; nothing to repeat.'
    elif status['unresolved_after_max_rounds']:
        step = f'All {registry.MAX_REVIEW_ROUNDS} review rounds are used without PASS: report the open findings to the user; unrelated tasks continue.'
    elif not task.get('reviews'):
        step = 'Implement/finish the change, run targeted checks, then request review (work.py review ' + identifier + ').'
    elif status['last'] == 'PASS' and current is not None and not ((task['reviews'][-1].get('diff') or {}).get('hash')):
        step = (f'The PASS was recorded without a change binding and all {registry.MAX_REVIEW_ROUNDS} review rounds are used: report this to the user; unrelated tasks continue.'
                if status['rounds'] >= registry.MAX_REVIEW_ROUNDS else
                'The PASS was recorded without a change binding: request a new review round for the current change.')
    elif status['last'] == 'PASS' and not status['stale']:
        step = 'Review PASS is bound to the current change: complete the task (work.py task complete) and commit.'
    elif status['stale']:
        step = 'The reviewed change was modified after the review: request the next review round.'
    else:
        step = f"Fix the {status['last']} findings of round {status['rounds']}, then request the next round."
    return {'id': identifier, 'title': task['title'], 'status': task['status'], 'record': task['record'],
            'review': status, 'changed_files': (current or {}).get('files', []), 'open_tasks_in_mission': open_rows,
            'next_step': step}


def bound_base(root, identifier, base=None):
    """Git base to recompute the hash against: the explicit one, else the base of the task's last review."""
    if base:
        return base
    try:
        with registry.lock(root):
            reviews = registry.load(root)['tasks'][identifier].get('reviews') or []
    except (KeyError, ValueError, OSError):
        return None
    return ((reviews[-1].get('diff') or {}).get('base') if reviews else None) or None
