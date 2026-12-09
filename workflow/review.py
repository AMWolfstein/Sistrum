"""Review binding, concise review packages and task resume. Reads Git; never changes it.

A review is bound to the reviewed change by a hash of the diff against a base (default HEAD) plus
the content of untracked files. Administrative records (registry, history, task records and memory)
are excluded, so recording a review or completing a task never invalidates it, while
any later edit to the reviewed files does. Git author names are never used as proof of independence.
"""
from __future__ import annotations
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import registry
import state

ADMIN = (registry.REGISTRY, registry.HISTORY, '.specify/memory/project-memory.md',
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


def _resolve(root, ref):
    """Resolve one commit-ish, rejecting option-like input. Raises ValueError via git()."""
    if not ref or str(ref).startswith('-'):
        raise ValueError('Invalid Git ref')
    return git(root, 'rev-parse', '--verify', str(ref) + '^{commit}').decode().strip()


def change_set(root, base=None, staged=False, head=None):
    """{'base','head','hash','files',...} of a worktree/staged change or an explicit commit range.

    ``head`` selects range mode: base..head are immutable commits, no untracked files are included,
    and ``staged`` is refused. Without ``head`` the existing worktree behaviour is unchanged.
    """
    if not is_repository(root):
        return None
    repo_head = git(root, 'rev-parse', '--verify', 'HEAD', check=False).decode().strip() or None
    if head is not None:
        if staged:
            raise ValueError('A commit range cannot be reviewed as staged content')
        if not base:
            raise ValueError('A commit range needs an explicit --base')
        base, head = _resolve(root, base), _resolve(root, head)
        if base == head:
            raise ValueError('Review range is empty: --base and --head are the same commit')
        if subprocess.run(['git', 'merge-base', '--is-ancestor', base, head],
                          cwd=root, capture_output=True).returncode:
            raise ValueError('Review --head is not a descendant of --base')
        if not repo_head or subprocess.run(['git', 'merge-base', '--is-ancestor', head, repo_head],
                                           cwd=root, capture_output=True).returncode:
            raise ValueError('Review --head is not part of the current branch history')
        pathspec = ['--', '.', *excludes()]
        diff = git(root, 'diff', '--binary', '--no-ext-diff', base, head, *pathspec)
        names = git(root, 'diff', '--name-only', '-z', base, head, *pathspec)
        files = sorted({p for p in names.decode().split('\0') if p})
        return {'base': base, 'head': head, 'repo_head': repo_head, 'kind': 'commit-range',
                'hash': hashlib.sha256(diff).hexdigest(), 'files': files, 'untracked': 0,
                'partially_staged': [], 'staged': False, 'content': None}
    base = _resolve(root, base) if base else repo_head
    pathspec = ['--', '.', *excludes()]
    empty = '4b825dc642cb6eb9a060e54bf8d69288fbee4904'
    flags = ['--cached'] if staged else []
    diff = git(root, 'diff', *flags, '--binary', '--no-ext-diff', base or empty, *pathspec)
    names = git(root, 'diff', *flags, '--name-only', '-z', base or empty, *pathspec)
    untracked = [] if staged else [p for p in git(root, 'ls-files', '-z', '--others', '--exclude-standard', *pathspec).decode().split('\0') if p]
    digest = hashlib.sha256(diff)
    for path in sorted(untracked):
        target = root / path
        if target.is_symlink():
            digest.update(b'\0symlink\0' + path.encode() + b'\0' + os.readlink(target).encode(errors='surrogateescape'))
        elif target.is_file():
            executable = b'x' if target.stat().st_mode & 0o111 else b'-'
            digest.update(b'\0untracked\0' + path.encode() + b'\0' + executable + hashlib.sha256(target.read_bytes()).digest())
    staged_paths = set(git(root, 'diff', '--cached', '--name-only', '-z', *pathspec).decode().split('\0')) - {''}
    unstaged = set(git(root, 'diff', '--name-only', '-z', *pathspec).decode().split('\0')) - {''}
    files = sorted({p for p in names.decode().split('\0') if p} | set(untracked))
    content = content_hash(root, staged=staged, files=files)
    return {'base': base, 'head': repo_head, 'repo_head': repo_head, 'kind': 'worktree',
            'hash': digest.hexdigest(), 'files': files, 'untracked': len(untracked),
            'partially_staged': sorted(staged_paths & unstaged), 'staged': staged,
            'content': content['hash'] if content else None}


def diff_text(root, base, limit=DIFF_LIMIT, head=None):
    if head is not None:
        text = git(root, 'diff', '--no-ext-diff', base, head, '--', '.', *excludes()).decode(errors='replace')
    else:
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


def _admin(relative):
    return (relative == registry.REGISTRY or relative == registry.HISTORY
            or relative == '.specify/memory/project-memory.md' or relative.startswith('.specify/quick-tasks/')
            or relative.startswith('.work/') or relative.startswith('specs/') and relative.endswith('/tasks.md'))


def content_hash(root, staged=False, files=None):
    """Canonical path + mode + bytes hash of the changed non-admin files (or all when files is None)."""
    if not is_repository(root):
        return None
    if files is None:
        if staged:
            files = [p for p in git(root, 'diff', '--cached', '--name-only', '-z', '--', *excludes()).decode().split('\0') if p]
        else:
            files = [p for p in git(root, 'diff', '--name-only', '-z', 'HEAD', '--', *excludes()).decode().split('\0') if p]
            files += [p for p in git(root, 'ls-files', '-z', '--others', '--exclude-standard', '--', *excludes()).decode().split('\0') if p]
    digest = hashlib.sha256()
    rows = []
    for path in sorted(set(files)):
        if _admin(path):
            continue
        if staged:
            try:
                body = git(root, 'cat-file', 'blob', f':{path}')
            except ValueError:
                continue
            raw = git(root, 'ls-files', '-s', '-z', '--', path).decode().split('\0')[0]
            mode = raw.split(' ', 1)[0] if raw else '100644'
        else:
            target = root / path
            if target.is_symlink():
                mode, body = '120000', os.readlink(target).encode(errors='surrogateescape')
            elif target.is_file():
                mode = '100755' if target.stat().st_mode & 0o111 else '100644'
                body = target.read_bytes()
            else:
                continue
        rows.append((path, mode, hashlib.sha256(body).hexdigest()))
    for path, mode, blob in rows:
        digest.update(path.encode() + b'\0' + mode.encode() + b'\0' + blob.encode() + b'\0')
    return {'hash': digest.hexdigest(), 'files': len(rows)}


def _acceptance(root, state, identifier):
    task = state['tasks'][identifier]
    record = registry.safe(root, task['record'])
    text = record.read_text(encoding='utf-8') if record.is_file() else ''
    match = re.search(r'## Acceptance(?: and checks)?\n(.*?)(?:\n## |\Z)', text, re.S)
    return (match.group(1).strip() if match else '') or f"Task: {identifier} — {task['title']}"


def _impact(root, current):
    path = root / '.work/codegraph/map.json'
    if not current or not path.is_file():
        return {'status': 'UNAVAILABLE', 'reason': 'no saved graph map'}
    try:
        import sys
        sys.path.insert(0, str(Path(__file__).with_name('codegraph')))
        import test_relationships
        data = json.loads(path.read_text())
        changed = set(current['files'])
        affected = {file: test_relationships.affected(data, file)['tests'][:10] for file in current['files'][:40]}
        nodes = {node['id']: node for node in data.get('nodes', [])}
        callers = []
        for edge in data.get('edges', []):
            target = nodes.get(edge.get('target'))
            if target and target.get('source_file') in changed:
                source = nodes.get(edge.get('source'))
                if source:
                    callers.append({'file': source.get('source_file'), 'symbol': source.get('label'),
                                    'target': target.get('label'), 'relation': edge.get('relation')})
        native = [record for record in data.get('native_bindings', []) if record.get('file') in changed
                  or any(candidate.get('file') in changed for candidate in record.get('candidates', []))]
        if not any(affected.values()) and not callers and not native:
            return {'status': 'PARTIAL', 'reason': 'no graph relationships for these files; map may be stale or out of scope',
                    'affected_tests': {}, 'callers': [], 'native_boundaries': []}
        return {'status': 'RAN', 'affected_tests': {k: v for k, v in affected.items() if v},
                'callers': callers[:40], 'native_boundaries': native[:20]}
    except (OSError, ValueError, KeyError, TypeError) as error:
        return {'status': 'PARTIAL', 'reason': str(error)[:200]}


def _audit_state(root):
    path = root / '.work/state/workflow.sqlite'
    if not path.is_file():
        return {'status': 'UNAVAILABLE', 'reason': 'no recorded audit state'}
    try:
        import sqlite3
        connection = sqlite3.connect(f'file:{path}?mode=ro', uri=True)
        connection.row_factory = sqlite3.Row
        try:
            runs = connection.execute('SELECT * FROM runs ORDER BY id DESC LIMIT 1').fetchall()
            if not runs:
                return {'status': 'UNAVAILABLE', 'reason': 'state DB has no runs'}
            run = runs[0]
            try:
                tools = json.loads(run['tools'])
            except (TypeError, ValueError):
                tools = {}
            current_rows = connection.execute(
                'SELECT r.finding_id, f.source FROM run_findings r JOIN findings f ON f.id=r.finding_id '
                "WHERE r.run_id=? AND r.state!='resolved'", (run['id'],)).fetchall()
            current_ids = {row[0] for row in current_rows}
            current_by_source = {}
            for identifier, source in current_rows:
                current_by_source.setdefault(source, set()).add(identifier)
            previous_runs, comparable, previous_ids, resolved = {}, set(), set(), set()
            for detector, value in sorted(tools.items()):
                if not isinstance(value, dict) or value.get('status') not in state.RAN_STATUSES:
                    continue
                prior = state._runs_for_detectors(connection, run['kind'], run['config_hash'], run['scope_hash'],
                                                  {detector: value}, before_id=run['id']).get(detector)
                if not prior:
                    continue
                try:
                    prior_status = (json.loads(prior['tools']).get(detector) or {}).get('status')
                except (TypeError, ValueError):
                    prior_status = None
                if prior_status not in state.RAN_STATUSES:
                    continue
                previous_runs[detector] = prior['id']
                comparable |= current_by_source.get(detector, set())
                previous = {row[0] for row in connection.execute(
                    'SELECT r.finding_id FROM run_findings r JOIN findings f ON f.id=r.finding_id '
                    'WHERE r.run_id=? AND f.source=?', (prior['id'], detector))}
                previous_ids |= previous
                if (value.get('status') in state.COMPLETE_STATUSES
                        and prior_status in state.COMPLETE_STATUSES):
                    resolved |= previous - current_ids
            counts = dict(connection.execute(
                "SELECT state,COUNT(*) FROM run_findings WHERE run_id=? AND state!='resolved' GROUP BY state",
                (run['id'],)).fetchall())
            gaps = sorted(name for name, value in tools.items()
                          if isinstance(value, dict) and value.get('status') not in ('RAN', 'PASS'))
            return {'status': 'RAN', 'run': run['id'], 'at': run['at'], 'audit_status': run['status'],
                    'kind': run['kind'], 'counts': counts,
                    'regressions': sorted(comparable - previous_ids),
                    'resolved': sorted(resolved),
                    'previous_runs': previous_runs, 'coverage_gaps': gaps}
        finally:
            connection.close()
    except (sqlite3.Error, OSError) as error:
        return {'status': 'PARTIAL', 'reason': str(error)[:200]}


def package(root, identifier, base=None, full=False, head=None):
    """Concise review package: requirements, round, prior results, change summary, diff, verification."""
    with registry.lock(root):
        state = registry.load(root)
    task = state['tasks'].get(identifier)
    if not task:
        raise ValueError(f'Unknown task: {identifier}')
    current = change_set(root, base, head=head)
    status = registry.review_state(task, current)
    round_number = status['rounds'] + 1
    lines = [f'# Review package — {identifier} (round {round_number})', '',
             '## Requirements', '', task_requirements(root, state, identifier), '', '## Previous rounds', '']
    for review in task.get('reviews', []):
        lines.append(f"- Round {review['round']}: {review['result']} by {review['reviewer']}"
                     + (f" — {review['checks']}" if review.get('checks') else '')
                     + (f"; root cause {review['root_cause']}" if review.get('root_cause') else '')
                     + (f"; approach {review['approach']}" if review.get('approach') else '')
                     + (' (evidence stale: reviewed change was modified)' if review is task['reviews'][-1] and status['stale'] else ''))
    if not task.get('reviews'):
        lines.append('- none')
    if status['recovery_required']:
        lines += ['', '## Recovery required', '',
                  f"Two similar failed attempts at `{status['root_cause']}`. The next round must record all four recovery fields;",
                  'a changed diff or wording alone is not progress. The independent reviewer verifies that the strategy is',
                  'materially different and the probe actually tests the shared assumption.', '',
                  '- Failed attempts: ' + ', '.join(f"round {n}" for n in status['failed_rounds']),
                  '- Earlier approaches: ' + ('; '.join(status['failed_approaches']) if status['failed_approaches'] else 'none recorded')]
    lines += ['', '## Acceptance', '', _acceptance(root, state, identifier), '', '## Impact', '']
    impact = _impact(root, current)
    lines.append(json.dumps(impact, indent=2, sort_keys=True) if impact.get('status') == 'RAN' else
                 f"{impact.get('status')}: {impact.get('reason', '')}")
    lines += ['', '## Audit state', '', json.dumps(_audit_state(root), sort_keys=True), '',
              '## Change under review', '']
    if current is None:
        lines.append('Not a Git repository: the review cannot be bound to a diff hash.')
    else:
        files_line = [f"- Files ({len(current['files'])}, {current['untracked']} new):",
                      *[f'  - {p}' for p in current['files'][:80]]]
        if current.get('kind') == 'commit-range':
            lines += [f"- Base: {current['base']}", f"- Head: {current['head']}",
                      f"- Diff hash: {current['hash']}", *files_line]
        else:
            worktree = content_hash(root, files=current['files'])
            staged = content_hash(root, staged=True, files=current['files'])
            lines += [f"- Base: {current['base'] or '(empty tree)'}", f"- Diff hash: {current['hash']}",
                      f"- Worktree content hash: {worktree['hash'] if worktree else 'unavailable'}",
                      f"- Staged content hash: {staged['hash'] if staged else 'unavailable'}", *files_line]
        if current.get('partially_staged'):
            lines += ['', '> Warning: these files are staged differently from the working tree (a commit would not contain what is '
                      'reviewed): ' + ', '.join(current['partially_staged'][:10]) + '. Stage them fully before committing.']
        lines += ['', '```diff', diff_text(root, current['base'], 0 if full else DIFF_LIMIT,
                                           head=current.get('head') if current.get('kind') == 'commit-range' else None).rstrip(), '```']
    lines += ['', '## Verification evidence', '']
    evidence = [r['checks'] for r in task.get('reviews', []) if r.get('checks')]
    lines += [f'- {item}' for item in evidence] or ['- none recorded; report the checks you actually ran and their results']
    audit = _audit_state(root)
    lines += ['', '## Regressions and coverage gaps', '',
              f"- Regressions: {', '.join(audit.get('regressions', [])) if audit.get('regressions') else 'none recorded'}",
              f"- Resolved: {', '.join(audit.get('resolved', [])) if audit.get('resolved') else 'none recorded'}",
              f"- Coverage gaps: {', '.join(audit.get('coverage_gaps', [])) if audit.get('coverage_gaps') else 'none recorded or no recorded state'}"]
    command = 'python3 workflow/work.py review ' + identifier
    if current:
        if current.get('kind') == 'commit-range':
            command += f" --base {current['base']} --head {current['head']}"
        elif current['base'] != current['head']:
            command += f" --base {current['base']}"
    lines += ['', 'Verdict: PASS, NEEDS_FIXES (list file/line issues) or BLOCKED (missing evidence/tooling).',
              'Record it: ' + command + ' --result <VERDICT> --reviewer <you> --implementer <author> --diff-hash ' + (current['hash'][:16] if current else '<hash>') + ' --checks "<what ran>"'
              + (' --root-cause <slug> --approach "<what this round tried>"' if not status['recovery_required'] else ' --recovery-assumption "<shared assumption>" --recovery-probe "<how it was tested>" --recovery-strategy "<different strategy>" --recovery-verification "<how it will be verified>"')]
    return '\n'.join(lines) + '\n'


def resume(root, identifier, base=None, head=None):
    """Where an interrupted task stands, derived from the registry, its record and Git; nothing is repeated."""
    with registry.lock(root):
        state = registry.load(root)
    task = state['tasks'].get(identifier)
    if not task:
        raise ValueError(f'Unknown task: {identifier}')
    base, head = bound_range(root, identifier, base, head)
    current = change_set(root, base, head=head)
    status = registry.review_state(task, current)
    done = task['status'] == 'complete'
    open_rows = []
    if not done and task['mission']:
        siblings = [i for i, t in state['tasks'].items() if t['mission'] == task['mission'] and t['status'] != 'complete']
        open_rows = siblings
    if done:
        step = 'Already complete; nothing to repeat.'
    elif status['recovery_required']:
        step = (f'Two similar failed attempts at {status["root_cause"]}: record the recovery fields '
                '(assumption, probe, strategy, verification) and a materially different approach before another round.')
    elif not task.get('reviews'):
        step = 'Implement/finish the change, run targeted checks, then request review (work.py review ' + identifier + ').'
    elif status['last'] == 'PASS' and current is not None and not ((task['reviews'][-1].get('diff') or {}).get('hash')):
        step = 'The PASS was recorded without a change binding: request a new review round for the current change.'
    elif status['last'] == 'PASS' and not status['stale']:
        step = 'Review PASS is bound to the current change: complete the task (work.py task complete) and commit.'
    elif status['stale']:
        step = 'The reviewed change was modified after the review: request the next review round.'
    else:
        step = f"Fix the {status['last']} findings of round {status['rounds']}, then request the next round."
    return {'id': identifier, 'title': task['title'], 'status': task['status'], 'record': task['record'],
            'review': status, 'changed_files': (current or {}).get('files', []), 'open_tasks_in_mission': open_rows,
            'next_step': step}


def bound_range(root, identifier, base=None, head=None):
    """(base, head) to replay a review: explicit, else the last review's recorded range."""
    if base and head:
        return base, head
    try:
        with registry.lock(root):
            reviews = registry.load(root)['tasks'][identifier].get('reviews') or []
    except (KeyError, ValueError, OSError):
        return base, head
    diff = (reviews[-1].get('diff') or {}) if reviews else {}
    return (base or diff.get('base'),
            head or (diff.get('head') if diff.get('kind') == 'commit-range' else None))


def bound_base(root, identifier, base=None):
    """Git base to recompute the hash against: the explicit one, else the base of the task's last review."""
    return bound_range(root, identifier, base, None)[0]
