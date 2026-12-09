"""Tracked task identities and derived history; no task executor or source fingerprints.

Identities (dates never appear in IDs):
    mission  M001      task  M001-T001      TOR  TOR-001  (M001-TOR-001 for a TOR inside a mission)
The registry (.specify/task-registry.json) is the allocator; TASK_HISTORY.md is derived from it.
"""
from __future__ import annotations
from contextlib import contextmanager
import json
import os
from pathlib import Path, PurePosixPath
import re
import socket
import subprocess
import tempfile
import time
import uuid

REGISTRY = '.specify/task-registry.json'
HISTORY = 'TASK_HISTORY.md'
VERSION = 2
RESULTS = ('PASS', 'NEEDS_FIXES', 'BLOCKED')
RECOVERY_FIELDS = ('assumption', 'probe', 'strategy', 'verification')

ROW = re.compile(r'^- \[([ xX])\] ((?:M\d{3,}-)?(?:TOR-\d{3,}|T\d{3,})) (.+)$', re.M)
LEGACY_ROW = re.compile(r'^- \[([ xX])\] ((?:M\d+-)?(?:TOR-?|T)\d+) (.+)$', re.M)  # also canonical rows: an interrupted import is repeatable
CANDIDATE = re.compile(r'^- \[[ xX]\].*$', re.M)
TASK_ID = re.compile(r'(?:(M\d{3,})-)?(TOR-|T)(\d{3,})')
LEGACY_ID = re.compile(r'(?:(M\d+)-)?(TOR-?|T)(\d+)')
STANDALONE_HEADER = re.compile(r'^# (TOR-\d{3,}) — (.+)\n')
LEGACY_HEADER = re.compile(r'^# (TOR\d+) — (.+)\n')


# ----------------------------------------------------------------------------- identities

def task_id(mission, kind, number):
    """Canonical ID: M001-T001, TOR-001, M001-TOR-001."""
    body = f'T{number:03d}' if kind == 'T' else f'TOR-{number:03d}'
    return f'{mission}-{body}' if mission else body


def parse_id(identifier):
    """(mission, kind, number) of a canonical ID, else ValueError."""
    found = TASK_ID.fullmatch(identifier)
    if not found:
        raise ValueError(f'Invalid task ID: {identifier}')
    mission, prefix, raw = found.groups()
    if prefix == 'T' and not mission:
        raise ValueError(f'A plain task needs its mission: {identifier}')
    return mission, 'TOR' if prefix == 'TOR-' else 'T', int(raw)


def parse_legacy(identifier):
    found = LEGACY_ID.fullmatch(identifier)
    if not found:
        raise ValueError(f'Invalid legacy task ID: {identifier}')
    mission, kind, raw = found.groups()
    return mission, kind.rstrip('-'), int(raw)


def legacy_to_canonical(identifier):
    """TOR001 -> TOR-001, M001-TOR002 -> M001-TOR-002; canonical IDs are returned unchanged."""
    if TASK_ID.fullmatch(identifier):
        return identifier
    mission, kind, number = parse_legacy(identifier)
    return task_id(mission, kind, number)


def rows(text, legacy=False):
    pattern = LEGACY_ROW if legacy else ROW
    result = []
    for line in CANDIDATE.findall(text):
        found = pattern.fullmatch(line)
        if not found:
            raise ValueError(f'Malformed task checkbox/ID: {line}')
        result.append(found.groups())
    return result


# ----------------------------------------------------------------------------- files

def unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f'Duplicate JSON key: {key}')
        result[key] = value
    return result


def safe(root, relative):
    path = PurePosixPath(relative)
    if not relative or path.is_absolute() or '..' in path.parts or '\\' in relative or path.as_posix() != relative:
        raise ValueError(f'Unsafe repository path: {relative}')
    target = root / relative
    if target.is_symlink() or not target.resolve().is_relative_to(root.resolve()):
        raise ValueError(f'Symlink/outside-root path: {relative}')
    return target


def atomic(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode='w', encoding='utf-8', dir=path.parent, delete=False) as out:
        temporary = Path(out.name)
        try:
            out.write(text)
            out.flush()
            os.fsync(out.fileno())
        except BaseException:
            temporary.unlink(missing_ok=True)
            raise
    try:
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def rename_id(text, old, new):
    """Rewrite every standalone occurrence of a task ID (never inside a longer ID or a number)."""
    return re.sub(r'(?<![\w-])' + re.escape(old) + r'(?!\d)', new, text)


def now():
    return time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())


# ----------------------------------------------------------------------------- lock

LOCK_NAME = 'task-registry.lock'
LOCK_GRACE = 5.0  # seconds an owner-less lock directory is trusted (owner.json is written right after mkdir)


def process_start(pid):
    """Kernel start time of a process (Linux); tells a reused PID from the real lock owner."""
    try:
        stat = Path(f'/proc/{pid}/stat').read_text()
        return stat[stat.rindex(')') + 2:].split()[19]
    except (OSError, ValueError, IndexError):
        return None


def owner_alive(owner):
    """True unless the recorded owner is provably gone: same host and its PID dead or reused."""
    if owner.get('host') != socket.gethostname():
        return True  # another machine cannot be judged; never steal
    pid = owner.get('pid')
    if type(pid) != int or pid < 1:
        return False
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        pass
    started = owner.get('started')
    return not (started and process_start(pid) not in (None, started))


def read_owner(path):
    try:
        return json.loads((path / 'owner.json').read_text())
    except (OSError, ValueError):
        return None


def _reclaim_directory(path):
    """Remove ``path`` when its owner is provably dead. Callers must hold the reclaim arbitration."""
    owner = read_owner(path)
    try:
        age = time.time() - path.stat().st_mtime
    except OSError:
        return True  # vanished meanwhile
    if owner is None:
        if age < LOCK_GRACE:
            return False
    elif owner_alive(owner):
        return False
    for child in path.iterdir():
        child.unlink(missing_ok=True)
    path.rmdir()
    return True


def reclaim_stale(path):
    """Remove a lock whose owner is provably dead; True when the lock is gone and acquiring may retry.

    Reclaimers are serialized by an OS file lock (``flock``): the kernel releases it when its holder dies, even
    when the holder was paused or killed mid-reclaim, so one reclaimer at a time inspects and removes the lock
    directory and nobody can delete a lock that a new owner has just created. Where ``fcntl`` is unavailable
    (Windows) a guard directory with an owner record does the same job.
    """
    try:
        import fcntl
    except ImportError:
        fcntl = None
    if fcntl is not None:
        try:
            handle = open(path.with_name(path.name + '.reclaim.flock'), 'a+')
        except OSError:
            return False
        try:
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError:
                return False  # another reclaimer is working; the caller retries
            try:
                return _reclaim_directory(path)
            except OSError:
                return False
        finally:
            handle.close()  # releases the flock
    guard = path.with_name(path.name + '.reclaim')
    mine = {'pid': os.getpid(), 'started': process_start(os.getpid()), 'host': socket.gethostname(), 'token': uuid.uuid4().hex}
    try:
        guard.mkdir()
    except FileExistsError:
        holder = read_owner(guard)
        try:
            abandoned = (holder is None and time.time() - guard.stat().st_mtime > LOCK_GRACE) or \
                        (holder is not None and not owner_alive(holder))
            if abandoned and (read_owner(guard) or {}).get('token') == (holder or {}).get('token'):
                (guard / 'owner.json').unlink(missing_ok=True)
                guard.rmdir()
        except OSError:
            pass
        return False
    except OSError:
        return False
    try:
        (guard / 'owner.json').write_text(json.dumps(mine))
        return _reclaim_directory(path)
    except OSError:
        return False
    finally:
        try:
            (guard / 'owner.json').unlink(missing_ok=True)
            guard.rmdir()
        except OSError:
            pass


@contextmanager
def _creation(path, deadline):
    """Hold the reclaim arbitration while a lock directory is created and its owner record written.

    A reclaimer therefore never sees the directory half made, whatever the pause or death of its creator
    (the kernel drops the flock with the process). Without ``fcntl`` (Windows) the grace period still covers it."""
    try:
        import fcntl
        handle = open(path.with_name(path.name + '.reclaim.flock'), 'a+')
    except (ImportError, OSError):
        yield
        return
    try:
        while True:
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except OSError:
                if time.monotonic() >= deadline:
                    raise ValueError(f'Registry locked: timed out waiting for lock arbitration at {path}')
                time.sleep(.01)
        yield
    finally:
        handle.close()


@contextmanager
def lock(root, timeout=10):
    work = safe(root, '.work')
    work.mkdir(exist_ok=True)
    if work.is_symlink():
        raise ValueError('Managed .work must not be a symlink')
    path = work / LOCK_NAME
    token = uuid.uuid4().hex
    owner = {'pid': os.getpid(), 'started': process_start(os.getpid()), 'host': socket.gethostname(),
             'token': token, 'at': time.time()}
    deadline = time.monotonic() + timeout
    while True:
        try:
            with _creation(path, deadline):
                path.mkdir()
                try:
                    (path / 'owner.json').write_text(json.dumps(owner))
                except OSError:
                    path.rmdir() if not any(path.iterdir()) else None
                    raise
            break
        except FileExistsError:
            if reclaim_stale(path):
                continue
            if time.monotonic() >= deadline:
                holder = read_owner(path) or {}
                raise ValueError(f'Registry locked by pid {holder.get("pid", "?")} (alive, on another host, or just started); '
                                 f'inspect that process before removing {path}')
            time.sleep(.025)
    try:
        yield
    finally:
        if (read_owner(path) or {}).get('token') == token:  # never remove a lock another process now owns
            (path / 'owner.json').unlink(missing_ok=True)
            try:
                path.rmdir()
            except OSError:
                pass


# ----------------------------------------------------------------------------- state

def title(value):
    if not isinstance(value, str) or not value.strip() or any(ord(c) < 32 for c in value):
        raise ValueError('Title must be one nonempty line')
    return value.strip()


def empty():
    return {'version': VERSION, 'next_mission': 1, 'next_tor': 1, 'next_completion': 1, 'missions': {}, 'tasks': {}}


def history(state):
    done = sorted((t['completion'], identifier, t['title']) for identifier, t in state['tasks'].items()
                  if t['status'] == 'complete')
    return '# Task history\n\n' + ''.join(f'- {identifier} — {name}\n' for _, identifier, name in done)


def expected_record(state, identifier, mission):
    return f"{state['missions'][mission]['path']}/tasks.md" if mission else f'.specify/quick-tasks/{identifier}.md'


def check_missions(missions):
    highest = 0
    for identifier, mission in missions.items():
        found = re.fullmatch(r'M(\d{3,})', identifier)
        if not found or int(found[1]) < 1:
            raise ValueError(f'Invalid mission ID: {identifier}')
        if not mission.get('nonce'):
            raise ValueError(f'Missing mission reservation: {identifier}')
        title(mission['title'])
        highest = max(highest, int(found[1]))
        parts = PurePosixPath(mission['path']).parts
        if len(parts) != 2 or parts[0] != 'specs' or '..' in parts:
            raise ValueError('Mission path must be specs/<feature>')
    if len({m['path'] for m in missions.values()}) != len(missions):
        raise ValueError('Mission paths are duplicated')
    return highest


def normalize_root_cause(value):
    """Stable slug for a root cause; empty or punctuation-only values are refused."""
    slug = re.sub(r'[^a-z0-9]+', '-', str(value or '').casefold()).strip('-')
    if not slug:
        raise ValueError('Root cause must contain letters or digits')
    if len(slug) > 120:
        raise ValueError('Root cause is too long (120 characters)')
    return slug


def normalize_comparison(value):
    """Normalize free-form strategy/approach text for equality without the slug length cap."""
    return re.sub(r'[^a-z0-9]+', '-', str(value or '').casefold()).strip('-')


def check_reviews(identifier, task):
    reviews = task.get('reviews', [])
    rounds = [review.get('round') for review in reviews]
    for number, review in enumerate(reviews, 1):
        if type(review.get('round')) is not int or review['round'] < 1 or rounds.count(review['round']) != 1:
            raise ValueError(f'Review rounds must be positive and unique: {identifier} entry {number}')
        if review.get('result') not in RESULTS or not review.get('reviewer'):
            raise ValueError(f'Invalid review record: {identifier} round {review["round"]}')
        if review.get('root_cause') is not None:
            normalize_root_cause(review['root_cause'])
        if review.get('recovery') is not None:
            recovery = review['recovery']
            if not isinstance(recovery, dict) or any(not recovery.get(field) for field in RECOVERY_FIELDS):
                raise ValueError(f'Incomplete recovery record: {identifier} round {review["round"]}')
            normalize_root_cause(recovery.get('root_cause') or review.get('root_cause') or '')


def check_completion(identifier, task, orders):
    evidence = task.get('evidence', {})
    full = (evidence.get('reviewer') and evidence.get('result') == 'PASS'
            and type(evidence.get('round')) is int and evidence['round'] > 0 and evidence.get('checks'))
    if not evidence.get('imported') and not full:
        raise ValueError(f'Missing completion evidence: {identifier}')
    number = task['completion']
    if type(number) != int or number < 1 or number in orders:
        raise ValueError('Duplicate/invalid completion order')
    orders.add(number)


def check_tasks(state, missions):
    tasks, tor_numbers, orders, finals = state['tasks'], set(), set(), set()
    highest_t = {m: 0 for m in missions}
    for identifier, task in tasks.items():
        mission, kind, number = parse_id(identifier)
        if number < 1 or (kind == 'T' and not mission):
            raise ValueError(f'Noncanonical task ID: {identifier}')
        if task['mission'] != mission or task['kind'] != kind or (mission and mission not in missions):
            raise ValueError(f'Wrong mission/kind: {identifier}')
        title(task['title'])
        if not task.get('nonce'):
            raise ValueError(f'Missing task reservation: {identifier}')
        if kind == 'TOR':
            if number in tor_numbers:
                raise ValueError(f'TOR number reused across missions/standalone: {number}')
            tor_numbers.add(number)
        else:
            highest_t[mission] = max(highest_t[mission], number)
        if task['record'] != expected_record(state, identifier, mission):
            raise ValueError(f'Unexpected record path: {identifier}')
        if task.get('final'):
            if not mission or kind != 'T' or mission in finals:
                raise ValueError('Invalid/duplicate final task')
            finals.add(mission)
        if task['status'] not in ('reserved', 'complete'):
            raise ValueError('Unknown task status')
        check_reviews(identifier, task)
        if task['status'] == 'complete':
            check_completion(identifier, task, orders)
        elif task.get('completion') is not None:
            raise ValueError('Unfinished task has completion order')
    return tor_numbers, orders, highest_t


def check_data(state):
    if not isinstance(state, dict):
        raise ValueError('Invalid registry')
    if state.get('version') == 1:
        raise ValueError('Registry uses legacy task IDs (TOR001); run: python3 workflow/work.py migrate')
    if state.get('version') != VERSION:
        raise ValueError('Unsupported task registry version')
    if not isinstance(state.get('missions'), dict) or not isinstance(state.get('tasks'), dict):
        raise ValueError('Invalid registry collections')
    missions, tasks = state['missions'], state['tasks']
    highest_mission = check_missions(missions)
    tor_numbers, orders, highest_t = check_tasks(state, missions)
    counters = [('next_mission', highest_mission), ('next_tor', max(tor_numbers, default=0)),
                ('next_completion', max(orders, default=0))]
    for key, maximum in counters:
        if type(state[key]) != int or state[key] <= maximum:
            raise ValueError(f'Counter would reuse an ID/order: {key}')
    for task in tasks.values():
        if task.get('final') and task['status'] == 'complete' and any(
                t['mission'] == task['mission'] and t['status'] != 'complete' for t in tasks.values()):
            raise ValueError('Completed mission has unfinished tasks')
    for mission, maximum in highest_t.items():
        if type(missions[mission]['next_task']) != int or missions[mission]['next_task'] <= maximum:
            raise ValueError(f'Task counter would reuse an ID: {mission}')


def load(root):
    state = json.loads(safe(root, REGISTRY).read_text(encoding='utf-8'), object_pairs_hook=unique)
    check_data(state)
    return state


def save(root, state):
    check_data(state)
    atomic(safe(root, REGISTRY), json.dumps(state, indent=2, ensure_ascii=False, sort_keys=True) + '\n')
    atomic(safe(root, HISTORY), history(state))


# ----------------------------------------------------------------------------- task records

def record_complete(text):
    statuses = re.findall(r'^- Status: (IN_PROGRESS|COMPLETE)\s*$', text, re.M)
    if len(statuses) != 1:
        raise ValueError('Standalone record requires one explicit Status line')
    return statuses[0] == 'COMPLETE'


def read_record_rows(root, state):
    seen = {}
    for relative in sorted({t['record'] for t in state['tasks'].values()}):
        try:
            text = safe(root, relative).read_text(encoding='utf-8')
        except FileNotFoundError:
            raise ValueError(f'Task record missing: {relative} (interrupted reservation?); run: python3 workflow/work.py repair')
        if relative.endswith('/tasks.md'):
            for check, identifier, name in rows(text):
                if identifier in seen:
                    raise ValueError(f'Duplicate task checkbox: {identifier}')
                final = name.startswith('[FINAL] ')
                seen[identifier] = (relative, check.lower() == 'x', name.removeprefix('[FINAL] '), final)
        else:
            found = STANDALONE_HEADER.match(text)
            if not found:
                raise ValueError(f'Invalid standalone task header: {relative}')
            if found[1] in seen:
                raise ValueError('Duplicate task record')
            seen[found[1]] = (relative, record_complete(text), found[2], False)
    return seen


def registered_record_paths(root):
    """Record files on disk, including ones created outside the allocator."""
    paths = {p.relative_to(root).as_posix() for p in (root / '.specify/quick-tasks').glob('TOR*.md')}
    for file in (root / 'specs').glob('*/tasks.md'):
        if rows(file.read_text(encoding='utf-8')):
            paths.add(file.relative_to(root).as_posix())
    return paths


def record_rows(root, state):
    seen = read_record_rows(root, state)
    for identifier, task in state['tasks'].items():
        expected = (task['record'], task['status'] == 'complete', task['title'], bool(task.get('final')))
        if seen.get(identifier) != expected:
            raise ValueError(f'Record/registry mismatch: {identifier}')
    if set(seen) != set(state['tasks']):
        raise ValueError(f'Unregistered task rows: {sorted(set(seen) - set(state["tasks"]))}')
    if registered_record_paths(root) != {t['record'] for t in state['tasks'].values()}:
        raise ValueError('Task files exist outside registered record paths')


# ----------------------------------------------------------------------------- validation

def git_text(root, *args):
    return subprocess.run(['git', *args], cwd=root, capture_output=True, text=True, check=True).stdout


def check_against_base(root, state, base):
    """No reservation may be removed/reassigned and no counter may move backwards since ``base``."""
    if not re.fullmatch(r'[0-9a-fA-F]{7,40}', base):
        raise ValueError('Base must be a Git commit SHA')
    subprocess.run(['git', 'rev-parse', '--verify', base + '^{commit}'], cwd=root, check=True, capture_output=True)
    if not subprocess.run(['git', 'ls-tree', '-z', base, '--', REGISTRY], cwd=root, capture_output=True, check=True).stdout:
        return
    previous = json.loads(git_text(root, 'show', f'{base}:{REGISTRY}'), object_pairs_hook=unique)
    if previous.get('version') == 1:
        return  # pre-migration registry: identities were only renamed, counters carry over
    check_data(previous)
    groups = [('missions', ('nonce', 'path', 'title')), ('tasks', ('nonce', 'mission', 'kind', 'record', 'title', 'final'))]
    for group, keys in groups:
        for identifier, value in previous[group].items():
            current = state[group].get(identifier)
            if not current or any(current.get(k) != value.get(k) for k in keys):
                raise ValueError(f'Reservation removed/reassigned since base: {identifier}')
            if group == 'tasks' and value['status'] == 'complete' and (
                    current['status'] != 'complete' or current['completion'] != value['completion']):
                raise ValueError('Completed history was rewritten')
            if group == 'missions' and current['next_task'] < value['next_task']:
                raise ValueError('Mission counter decreased')
    for identifier in set(state['missions']) - set(previous['missions']):
        if int(identifier[1:]) < previous['next_mission']:
            raise ValueError('New mission reuses an earlier counter range')
    for identifier in set(state['tasks']) - set(previous['tasks']):
        task = state['tasks'][identifier]
        number = parse_id(identifier)[2]
        if task['kind'] == 'TOR' and number < previous['next_tor']:
            raise ValueError('New TOR reuses an earlier counter range')
        if task['kind'] == 'T' and task['mission'] in previous['missions'] \
                and number < previous['missions'][task['mission']]['next_task']:
            raise ValueError('New task reuses an earlier counter range')
    if any(state[k] < previous[k] for k in ('next_mission', 'next_tor', 'next_completion')):
        raise ValueError('Global counter decreased')


def _validate(root, base=None):
    state = load(root)
    record_rows(root, state)
    if safe(root, HISTORY).read_text(encoding='utf-8') != history(state):
        raise ValueError('TASK_HISTORY.md is not synchronized; run history')
    if base:
        check_against_base(root, state, base)
    return {'status': 'PASS', 'missions': len(state['missions']),
            'reserved': sum(t['status'] == 'reserved' for t in state['tasks'].values()),
            'completed': sum(t['status'] == 'complete' for t in state['tasks'].values())}


def validate(root, base=None):
    with lock(root):
        return _validate(root, base)


# ----------------------------------------------------------------------------- operations

def new_mission(root, name, path):
    name = title(name)
    safe(root, path)
    if len(PurePosixPath(path).parts) != 2 or not path.startswith('specs/'):
        raise ValueError('Mission path must be specs/<feature>')
    with lock(root):
        state = load(root)
        if any(m['path'] == path for m in state['missions'].values()):
            raise ValueError('Mission path already reserved')
        identifier = f'M{state["next_mission"]:03d}'
        state['next_mission'] += 1
        state['missions'][identifier] = {'title': name, 'path': path, 'next_task': 1, 'nonce': uuid.uuid4().hex}
        save(root, state)
        return identifier


def standalone_record(identifier, name):
    return (f'# {identifier} — {name}\n\n- Status: IN_PROGRESS\n\n## Acceptance and checks\n\n'
            'Fill the concrete request, baseline, paths, acceptance, map result and validation.\n\n'
            '## Review\n\nPending independent review.\n')


def insert_row(state, entry, mission, content, row):
    """Append a task row; extras stay above the mission's [FINAL] row."""
    finals = [i for i, t in state['tasks'].items() if t is not entry and t['mission'] == mission and t.get('final')]
    if finals:
        position = content.index(f'- [ ] {finals[0]} ')
        return content[:position] + row + content[position:]
    return content.rstrip() + '\n\n' + row


def reserve(root, name, mission=None, tor=False, final=False):
    name = title(name)
    if name.startswith('[FINAL]'):
        raise ValueError('Use --final with a plain task title')
    with lock(root):
        state = load(root)
        if mission and mission not in state['missions']:
            raise ValueError('Unknown mission')
        tor = tor or not mission
        if final and (tor or not mission):
            raise ValueError('Final must be a regular mission task')
        existing = [t for t in state['tasks'].values() if t['mission'] == mission and t.get('final')] if mission else []
        if existing and (final or existing[0]['status'] == 'complete'):
            raise ValueError('Mission final task already reserved/completed')
        if tor:
            number, kind = state['next_tor'], 'TOR'
            state['next_tor'] += 1
        else:
            number, kind = state['missions'][mission]['next_task'], 'T'
            state['missions'][mission]['next_task'] += 1
        identifier = task_id(mission, kind, number)
        record = expected_record(state, identifier, mission)
        target = safe(root, record)
        if not mission and target.exists():
            raise ValueError('Standalone record exists; refusing overwrite')
        entry = {'title': name, 'mission': mission, 'kind': kind, 'record': record, 'status': 'reserved',
                 'nonce': uuid.uuid4().hex, 'final': final, 'completion': None}
        state['tasks'][identifier] = entry
        row = f'- [ ] {identifier} ' + ('[FINAL] ' if final else '') + name + '\n'
        if mission:
            content = target.read_text(encoding='utf-8') if target.exists() else f'# {mission} tasks\n\n'
            content = insert_row(state, entry, mission, content, row)
        else:
            content = standalone_record(identifier, name)
        save(root, state)  # Persist the reservation before the record write; a crash never reuses an ID.
        atomic(target, content)
        return {'id': identifier, 'record': record}


def new_review(task, result, reviewer, implementer, checks, diff, root_cause=None, approach=None, recovery=None):
    reviewer = title(reviewer)
    implementer = title(implementer) if implementer else None
    entry = {'round': len(task.get('reviews', [])) + 1, 'result': result, 'reviewer': reviewer,
             'implementer': implementer, 'self_review': bool(implementer) and implementer.casefold() == reviewer.casefold(),
             'checks': title(checks) if checks else None, 'diff': diff, 'at': now()}
    if root_cause:
        entry['root_cause'] = normalize_root_cause(root_cause)
    if approach:
        entry['approach'] = title(approach)[:400]
    if recovery:
        entry['recovery'] = {**{k: title(recovery[k])[:500] for k in RECOVERY_FIELDS},
                             'root_cause': normalize_root_cause(recovery.get('root_cause') or root_cause or '')}
    return entry


def same_root_cause(first, second):
    """Normalized equality plus token overlap, so reordering/rephrasing a slug does not evade recovery."""
    a, b = normalize_root_cause(first), normalize_root_cause(second)
    if a == b:
        return True
    left, right = set(a.split('-')), set(b.split('-'))
    return len(left) >= 2 and len(right) >= 2 and len(left & right) >= 2 and len(left & right) / len(left | right) >= 0.5


def recovery_state(task):
    """Recovery gate after two materially similar failed attempts at one root cause."""
    reviews = task.get('reviews', [])
    trailing = []
    for review in reversed(reviews):
        if review.get('result') == 'PASS' or not review.get('root_cause'):
            break
        trailing.append(review)
    required = len(trailing) >= 2 and same_root_cause(trailing[0].get('root_cause'), trailing[1].get('root_cause'))
    root = trailing[0].get('root_cause') if trailing else None
    approaches = [r.get('approach') for r in reversed(reviews)
                  if root and same_root_cause(root, r.get('root_cause')) and r.get('approach')]
    return {'required': required, 'root_cause': root if required else None,
            'failed_rounds': [r.get('round') for r in reversed(trailing[:2])] if required else [],
            'approaches': approaches}


def record_review(root, identifier, result, reviewer, implementer=None, checks=None, diff=None, expected_hash=None,
                  root_cause=None, approach=None, recovery=None):
    """Append one review round. ``diff`` ({'hash', 'base', ...}) binds it to the exact reviewed change.

    After two consecutive non-PASS rounds with the same root cause, the next round must carry all four
    recovery fields and a strategy that differs from every earlier approach for that root cause.
    """
    if result not in RESULTS:
        raise ValueError(f'Review result must be one of {", ".join(RESULTS)}')
    if result != 'PASS' and not str(root_cause or '').strip():
        raise ValueError('NEEDS_FIXES/BLOCKED needs --root-cause so repeated failures can be recognized')
    if expected_hash and (diff is None or not str(diff.get('hash', '')).startswith(expected_hash)):
        raise ValueError('The change differs from the one the reviewer was shown (diff hash mismatch); '
                         'prepare a fresh review package and review again')
    with lock(root):
        state = load(root)
        task = state['tasks'].get(identifier)
        if not task or task['status'] != 'reserved':
            raise ValueError('Review needs an existing unfinished task')
        gate = recovery_state(task)
        if gate['required']:
            if not recovery or any(not str(recovery.get(field) or '').strip() for field in RECOVERY_FIELDS):
                raise ValueError(f'Two similar failed attempts at {gate["root_cause"]}: record '
                                 '--recovery-assumption, --recovery-probe, --recovery-strategy and '
                                 '--recovery-verification before another review round')
            if root_cause and not same_root_cause(root_cause, gate['root_cause']):
                raise ValueError(f'Recovery must address the repeated root cause {gate["root_cause"]}')
            strategy = normalize_comparison(recovery['strategy'])
            if any(strategy == normalize_comparison(previous) for previous in gate['approaches']):
                raise ValueError('Recovery strategy repeats an earlier approach; propose a materially different strategy')
            if approach and strategy == normalize_comparison(approach):
                raise ValueError('Recovery strategy must differ from this round approach')
            recovery = {**recovery, 'root_cause': gate['root_cause']}
            root_cause = gate['root_cause']
        entry = new_review(task, result, reviewer, implementer, checks, diff, root_cause, approach, recovery)
        task.setdefault('reviews', []).append(entry)
        save(root, state)
        return entry


def review_state(task, current_diff=None):
    """Review progress. Evidence is stale when the reviewed change differs from the current one."""
    reviews = task.get('reviews', [])
    last = reviews[-1] if reviews else None
    bound = (last or {}).get('diff') or {}
    stale = bool(bound.get('hash') and current_diff and bound['hash'] != current_diff.get('hash'))
    gate = recovery_state(task)
    return {'rounds': len(reviews), 'last': last and last['result'], 'stale': stale,
            'recovery_required': gate['required'], 'root_cause': gate['root_cause'],
            'failed_rounds': gate['failed_rounds'], 'failed_approaches': gate['approaches']}


def accepted_review(task, current_diff):
    """The PASS round that may complete ``task``; raises when evidence is missing, stale or self-review."""
    last = task['reviews'][-1]
    if last['result'] != 'PASS':
        raise ValueError(f'Last review round is {last["result"]}; a PASS review is required')
    if last.get('self_review'):
        raise ValueError('Self-review is not an independent PASS')
    bound = (last.get('diff') or {}).get('hash')
    if bound and current_diff is None:
        raise ValueError('Cannot verify the reviewed change (Git unavailable): fix Git access, then retry')
    if not bound and current_diff is not None:
        raise ValueError('The recorded review is not bound to a change (recorded outside Git); review the current change again')
    if bound and bound != current_diff.get('hash'):
        raise ValueError('Review evidence is stale: the reviewed changes were modified; request a new review round')
    return last


def complete(root, identifier, reviewer, round_number, checks, current_diff=None, implementer=None, require_implementer=False,
             require_recorded=False):
    """Mark a task complete after a PASS review of the current change.

    With no recorded rounds this records one PASS from the given reviewer (earlier workflow behaviour);
    The CLI sets ``require_recorded`` (a PASS round must already be recorded, so completion never invents one) and
    ``require_implementer`` (the implementer's identity must be known so self-review is detected).
    With recorded rounds the last one must be an independent PASS still bound to ``current_diff``.
    """
    reviewer, checks = title(reviewer), title(checks)
    if type(round_number) is not int or round_number < 1:
        raise ValueError('Review round must be a positive integer')
    with lock(root):
        state = load(root)
        record_rows(root, state)
        task = state['tasks'][identifier]
        if task['status'] != 'reserved':
            raise ValueError('Task already completed')
        if task.get('final') and any(t['status'] != 'complete' for i, t in state['tasks'].items()
                                     if t['mission'] == task['mission'] and i != identifier):
            raise ValueError('Final task has unfinished dependencies')
        if task.get('reviews'):
            last = accepted_review(task, current_diff)
            declared = last.get('implementer') or (title(implementer) if implementer else None)
            if require_implementer and not declared:
                raise ValueError('The recorded review has no implementer identity: pass --implementer so independence can be checked')
            if declared and declared.casefold() == last['reviewer'].casefold():
                raise ValueError('Self-review is not an independent PASS')
            reviewer, round_number, checks = last['reviewer'], last['round'], last.get('checks') or checks
        else:
            if require_recorded:
                raise ValueError('No review round is recorded: run `work.py review ID` for the package, then record the '
                                 'verdict with `work.py review ID --result PASS --reviewer ... --implementer ... --diff-hash ...`')
            if require_implementer and not implementer:
                raise ValueError('Pass the implementer identity so independence can be checked')
            task['reviews'] = [new_review(task, 'PASS', reviewer, implementer, checks, current_diff)]
            if task['reviews'][0]['self_review']:
                raise ValueError('Self-review is not an independent PASS')
        target = safe(root, task['record'])
        content = target.read_text(encoding='utf-8')
        if task['mission']:
            content = content.replace(f'- [ ] {identifier} ', f'- [x] {identifier} ', 1)
        else:
            content = content.replace('- Status: IN_PROGRESS', '- Status: COMPLETE', 1)
        task.update(status='complete', completion=state['next_completion'],
                    evidence={'reviewer': reviewer, 'round': round_number, 'checks': checks, 'result': 'PASS',
                              'independence': 'checked' if task['reviews'][-1].get('implementer') else 'declared'})
        state['next_completion'] += 1
        save(root, state)
        atomic(target, content)
        return {'id': identifier, 'status': 'COMPLETE'}


def repair(root):
    """Recreate task records lost to an interrupted reservation. Reserved tasks only: completed work is never rewritten."""
    with lock(root):
        state = load(root)
        restored = []
        for identifier, task in state['tasks'].items():
            if task['status'] == 'complete':  # registry saved, record write interrupted: finish closing the record
                target = safe(root, task['record'])
                if target.is_file():
                    text = target.read_text(encoding='utf-8')
                    closed = (text.replace(f'- [ ] {identifier} ', f'- [x] {identifier} ', 1) if task['mission']
                              else text.replace('- Status: IN_PROGRESS', '- Status: COMPLETE', 1))
                    if closed != text:
                        atomic(target, closed)
                        restored.append(identifier)
                continue
            if task['status'] != 'reserved' or safe(root, task['record']).exists() and (
                    not task['mission'] or f'- [ ] {identifier} ' in safe(root, task['record']).read_text(encoding='utf-8')):
                continue
            target = safe(root, task['record'])
            if task['mission']:
                content = target.read_text(encoding='utf-8') if target.exists() else f"# {task['mission']} tasks\n\n"
                row = f'- [ ] {identifier} ' + ('[FINAL] ' if task.get('final') else '') + task['title'] + '\n'
                content = insert_row(state, task, task['mission'], content, row)
            else:
                content = standalone_record(identifier, task['title'])
            atomic(target, content)
            restored.append(identifier)
        if safe(root, HISTORY).exists() is False or safe(root, HISTORY).read_text(encoding='utf-8') != history(state):
            atomic(safe(root, HISTORY), history(state))  # registry saved, history write interrupted
            restored.append(HISTORY)
        return {**_validate(root), 'restored': restored}


# ----------------------------------------------------------------------------- initialize / migrate

def imported_entry(state, kind, name, mission, record, done, final=False):
    entry = {'title': title(name), 'mission': mission, 'kind': kind, 'record': record,
             'status': 'complete' if done else 'reserved', 'nonce': uuid.uuid4().hex, 'final': final,
             'completion': state['next_completion'] if done else None,
             'evidence': {'imported': True, 'source': record} if done else {}}
    if done:
        state['next_completion'] += 1
    return entry


def import_feature_records(root, state, rewrites):
    """Legacy specs/*/tasks.md files become missions; task IDs are renamed to M001-T001 form."""
    for file in sorted((root / 'specs').glob('*/tasks.md')):
        content = file.read_text(encoding='utf-8')
        items = rows(content, legacy=True)
        if not items:
            continue
        mission = f'M{state["next_mission"]:03d}'
        state['next_mission'] += 1
        record = file.relative_to(root).as_posix()
        name = content.splitlines()[0].lstrip('# ').removeprefix('Tasks: ')
        state['missions'][mission] = {'title': title(name), 'path': file.parent.relative_to(root).as_posix(),
                                      'next_task': 1, 'nonce': uuid.uuid4().hex}
        for check, old, label in items:
            _, kind, number = parse_legacy(old)
            identifier = task_id(mission, kind, number)
            if identifier in state['tasks']:
                raise ValueError('Duplicate imported task')
            final = label.startswith('[FINAL] ')
            state['tasks'][identifier] = imported_entry(state, kind, label.removeprefix('[FINAL] '), mission, record,
                                                        check.lower() == 'x', final)
            if kind == 'TOR':
                state['next_tor'] = max(state['next_tor'], number + 1)
            else:
                state['missions'][mission]['next_task'] = max(state['missions'][mission]['next_task'], number + 1)
            content = re.sub(r'(?<![\w-])' + re.escape(old) + r'(?!\d)', identifier, content)
        rewrites[file] = content


def import_standalone_records(root, state, renames):
    for file in sorted((root / '.specify/quick-tasks').glob('TOR*.md')):
        text = file.read_text(encoding='utf-8')
        found = LEGACY_HEADER.match(text) or STANDALONE_HEADER.match(text)
        if not found:
            raise ValueError('Invalid standalone task during migration')
        old, name = found.groups()
        identifier = legacy_to_canonical(old)
        record = f'.specify/quick-tasks/{identifier}.md'
        if identifier in state['tasks']:
            twin = root / record
            if old != identifier and file.name != twin.name and twin.is_file() and twin.read_text(encoding='utf-8') == rename_id(text, old, identifier):
                renames[file] = (twin, twin.read_text(encoding='utf-8'))  # identical leftover of an interrupted import
                continue
            raise ValueError('Duplicate imported TOR')
        state['tasks'][identifier] = imported_entry(state, 'TOR', name, None, record, record_complete(text))
        state['next_tor'] = max(state['next_tor'], parse_id(identifier)[2] + 1)
        if old != identifier:
            renames[file] = (root / record, rename_id(text, old, identifier))


def initialize(root, migrate=False):
    with lock(root):
        if safe(root, REGISTRY).exists():
            if migrate:  # repeat after an interruption: finish the cleanup of an import that already saved the registry
                return _migrate_locked(root)
            raise ValueError('Registry already exists; refusing reset')
        state, rewrites, renames = empty(), {}, {}
        if migrate:
            import_feature_records(root, state, rewrites)
            import_standalone_records(root, state, renames)
        check_data(state)
        existing = safe(root, HISTORY)
        if existing.exists() and existing.read_text(encoding='utf-8') != history(state):
            raise ValueError('Existing history differs from imported records; preserve and reconcile it explicitly before init')
        for file in rewrites:
            safe(root, file.relative_to(root).as_posix())
        for file, text in rewrites.items():
            atomic(file, text)
        for _, (new, text) in renames.items():
            atomic(new, text)
        save(root, state)  # registry last: an interrupted import is repeated from the untouched originals
        for old in renames:
            old.unlink(missing_ok=True)
        return _validate(root)


def migrate_ids(root):
    """Rename a version-1 registry (TOR001, M001-TOR002) to canonical IDs; data and order are preserved.

    Every destination is checked before the first write, and record files are written before the registry, so an
    interrupted run is simply repeated and never overwrites a different file.
    """
    with lock(root):
        return _migrate_locked(root)


def _migrate_locked(root):
    state = json.loads(safe(root, REGISTRY).read_text(encoding='utf-8'), object_pairs_hook=unique)
    if state.get('version') == VERSION:  # finish an interrupted run: drop legacy record files that have a canonical twin
        for legacy in sorted((root / '.specify/quick-tasks').glob('TOR[0-9]*.md')):
            twin = legacy_to_canonical(legacy.stem)
            converted = rename_id(legacy.read_text(encoding='utf-8'), legacy.stem, twin)
            if twin in state['tasks'] and safe(root, state['tasks'][twin]['record']).is_file() and \
                    safe(root, state['tasks'][twin]['record']).read_text(encoding='utf-8') == converted:
                legacy.unlink()  # only an identical duplicate; a different file is left for the user
        if not safe(root, HISTORY).exists() or safe(root, HISTORY).read_text(encoding='utf-8') != history(state):
            atomic(safe(root, HISTORY), history(state))  # registry saved, history write interrupted
        return {**_validate(root), 'migrated': 0, 'note': 'Registry already uses canonical IDs'}
    if state.get('version') != 1:
        raise ValueError('Unsupported task registry version')
    mapping = {old: legacy_to_canonical(old) for old in state['tasks']}
    if len(set(mapping.values())) != len(mapping):
        raise ValueError('Migration would merge two task IDs')
    tasks, writes, removals = {}, {}, []
    for old, task in state['tasks'].items():
        new = mapping[old]
        record = task['record'] if task['mission'] else f'.specify/quick-tasks/{new}.md'
        tasks[new] = {**task, 'record': record}
        source = safe(root, task['record'])
        text = writes.get(record)
        if text is None and source.exists():
            text = source.read_text(encoding='utf-8')
        if text is not None:
            writes[record] = rename_id(text, old, new)
        if record != task['record']:
            removals.append(source)
    for relative, text in writes.items():  # nothing is written until every destination is known to be safe
        target = safe(root, relative)
        if target.exists() and target.read_text(encoding='utf-8') != text and \
                target not in [safe(root, task['record']) for task in state['tasks'].values()]:
            raise ValueError(f'Migration would overwrite a different file: {relative}; reconcile it first')
    state.update(version=VERSION, tasks=tasks)
    check_data(state)
    for relative, text in writes.items():
        atomic(safe(root, relative), text)
    save(root, state)
    for source in removals:
        source.unlink(missing_ok=True)
    return {**_validate(root), 'migrated': sum(a != b for a, b in mapping.items())}
