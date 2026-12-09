#!/usr/bin/env python3
"""Local commit-msg guard: task identity, independent PASS and exact staged content.

Hooks are local safeguards, not tamper-proof security: ``git commit --no-verify`` bypasses them.
An existing user hook is never overwritten or composed automatically. The managed hook is installed
only when no commit-msg hook exists; a configured shared ``core.hooksPath`` is reported, never written.
"""
from __future__ import annotations

import os
import re
import stat
import subprocess
from pathlib import Path

import registry
import review

MARK = '# workflow-managed-commit-msg'
ID = re.compile(r'(?<![\w-])((?:M\d{3,}-)?(?:TOR-\d{3,}|T\d{3,}))(?![\w-])')
CODE_SUFFIXES = {'.py', '.sh', '.bash', '.rs', '.kt', '.kts', '.java', '.dart', '.c', '.cc', '.cpp', '.cxx',
                 '.h', '.hh', '.hpp', '.hxx', '.json', '.toml', '.yaml', '.yml', '.gradle', '.cmake'}
PLANNING_FILES = {'AGENTS.md', 'TASK_HISTORY.md', 'CONTRIBUTING.md', 'README.md'}


def git(root, *args, check=True):
    done = subprocess.run(['git', *args], cwd=root, capture_output=True, text=True)
    if check and done.returncode:
        raise ValueError(done.stderr.strip()[:300] or f'git {args[0]} failed')
    return done.stdout


def hooks_dir(root):
    configured = git(root, 'config', '--get', 'core.hooksPath', check=False).strip()
    if configured:
        return None
    return (Path(root) / git(root, 'rev-parse', '--git-path', 'hooks').strip()).resolve()


def _script():
    return ('#!/bin/sh\n'
            + MARK + '\n'
            '# Installed by workflow/hooks.py. Bypass with --no-verify only when you accept the risk.\n'
            'exec python3 "$(git rev-parse --show-toplevel)/workflow/work.py" --root "$(git rev-parse --show-toplevel)" '
            'hook commit-msg "$1"\n')


def _write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding='utf-8')
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


def install(root):
    """Install/replace only the workflow-managed hook; never overwrite a user hook."""
    directory = hooks_dir(root)
    if directory is None:
        return {'status': 'MANUAL', 'installed': None, 'preserved': False, 'composed': False,
                'instruction': 'core.hooksPath is configured to a shared/global directory; refusing to write there. '
                               'Unset core.hooksPath for this repository and run setup, or add '
                               '`python3 "$(git rev-parse --show-toplevel)/workflow/work.py" hook commit-msg "$1"` '
                               'to your existing hook.'}
    hook = directory / 'commit-msg'
    managed = directory / 'commit-msg.workflow'
    script = _script()
    if not hook.exists():
        _write(hook, script)
        return {'status': 'PASS', 'installed': str(hook), 'composed': False, 'preserved': False}
    text = hook.read_text(encoding='utf-8', errors='replace')
    if MARK in text:
        if text != script:
            _write(hook, script)  # our own previous version: upgrade it, never a user hook
        return {'status': 'PASS', 'installed': str(hook), 'composed': False, 'preserved': False, 'already': True}
    if not managed.exists():
        _write(managed, script)
    return {'status': 'PASS', 'installed': None, 'preserved': True, 'composed': False,
            'managed': str(managed), 'instruction': f'Existing {hook} was preserved. '
                                                     f'Call {managed} from it manually; automatic composition is not supported.'}


def _planning(path):
    """Only documents, records and specs are planning; executable/config files always need review."""
    if path == registry.REGISTRY or path in PLANNING_FILES:
        return True
    suffix = Path(path).suffix
    if suffix == '.md':
        return True
    if path.startswith(('.specify/', 'workflow/assets/.specify/')) and suffix in ('.json', '.yaml', '.yml'):
        return True  # Spec Kit records/config, not executable code
    if suffix in CODE_SUFFIXES:
        return False
    if path.startswith(('.specify/quick-tasks/', '.specify/memory/', 'specs/')):
        return True
    return False


def _merge_already_committed(root):
    """True when every merge-result change is the already-committed MERGE_HEAD content."""
    raw = subprocess.run(['git', 'diff', '--cached', '--name-status', '-z', 'HEAD'], cwd=root,
                         capture_output=True, check=False)
    if raw.returncode != 0:
        return False
    parts = [part for part in raw.stdout.decode(errors='replace').split('\0') if part]
    index, paths = 0, []
    while index < len(parts):
        status = parts[index]; index += 1
        if status.startswith(('R', 'C')):
            if index + 1 >= len(parts):
                return False
            paths.append(parts[index + 1]); index += 2
        else:
            if index >= len(parts):
                return False
            paths.append(parts[index]); index += 1
    for path in paths:
        def blob(rev):
            done = subprocess.run(['git', 'rev-parse', '--verify', '-q', f'{rev}:{path}'], cwd=root,
                                  capture_output=True, text=True, check=False)
            return done.stdout.strip() or None
        if blob('') != blob('MERGE_HEAD'):
            return False
    return True


def staged_paths(root):
    """All paths a staged change touches, including both sides of a rename/copy."""
    raw = subprocess.run(['git', 'diff', '--cached', '--name-status', '-z'], cwd=root,
                         capture_output=True, text=True, check=True).stdout
    parts = [part for part in raw.split('\0') if part]
    paths, index = [], 0
    while index < len(parts):
        status = parts[index]
        index += 1
        if status.startswith(('R', 'C')):
            if index + 1 < len(parts):
                paths.extend([parts[index], parts[index + 1]])
                index += 2
        else:
            if index < len(parts):
                paths.append(parts[index]); index += 1
    return sorted(set(paths))


def _merge_in_progress(root):
    return subprocess.run(['git', 'rev-parse', '-q', '--verify', 'MERGE_HEAD'], cwd=root,
                          capture_output=True).returncode == 0


def verify(root, message_file):
    """Raise ValueError unless a code commit has an independent PASS for the exact staged content."""
    root = Path(root)
    message = Path(message_file).read_text(encoding='utf-8', errors='replace')
    found = ID.search(message)
    identifier = found.group(1) if found else None
    staged = staged_paths(root)
    code = [path for path in staged if not _planning(path)]
    if not code:
        return {'status': 'PASS', 'reason': 'planning/documentation-only commit', 'id': identifier}
    if _merge_in_progress(root):
        if _merge_already_committed(root):
            return {'status': 'PASS', 'reason': 'merge commit of already-committed content', 'id': identifier}
        raise ValueError('Merge conflict resolutions or new content need a reviewed task before committing')
    if not identifier:
        raise ValueError('A code commit needs a task/TOR ID in its message (for example [TOR-004])')
    state = registry.load(root)
    task = state['tasks'].get(identifier)
    if not task:
        raise ValueError(f'Commit ID {identifier} is not a registered task')
    base = review.bound_base(root, identifier)
    current = review.change_set(root, base, staged=True)
    if current is None:
        raise ValueError('Git is unavailable; cannot verify the reviewed staged content')
    if current.get('partially_staged'):
        raise ValueError('Partial staging: stage the whole reviewed change before committing')
    try:
        accepted = registry.accepted_review(task, current)
    except (ValueError, KeyError, IndexError) as error:
        last = task.get('reviews', [])[-1] if task.get('reviews') else None
        if not last or last.get('result') != 'PASS' or last.get('self_review'):
            raise ValueError(f'{error}; record an independent PASS bound to the exact staged change') from error
        bound = last.get('diff') or {}
        staged_files = set(current.get('files', []))
        worktree = review.change_set(root, base, staged=False)
        if not (bound.get('content') and current.get('content') == bound['content']
                and not current.get('partially_staged')
                and staged_files == set(bound.get('files', []))
                and staged_files == set((worktree or {}).get('files', []))):
            raise ValueError(f'{error}; record an independent PASS bound to the exact staged change') from error
        accepted = last
    return {'status': 'PASS', 'id': identifier, 'round': accepted['round'], 'reviewer': accepted['reviewer'],
            'staged_hash': current['hash']}


def main(argv):
    if not argv or argv[0] != 'commit-msg' or len(argv) != 2:
        raise SystemExit('usage: hooks.py commit-msg MESSAGE_FILE')
    root = Path(git(os.getcwd(), 'rev-parse', '--show-toplevel').strip())
    try:
        print(verify(root, argv[1]))
    except ValueError as error:
        raise SystemExit(f'workflow hook refused the commit: {error}\nBypass with git commit --no-verify only if you accept the risk.')


if __name__ == '__main__':
    import sys
    main(sys.argv[1:])
