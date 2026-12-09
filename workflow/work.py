#!/usr/bin/env python3
"""Portable workflow helpers: status/doctor/setup, identity reservations, derived history,
review binding/packages, resume and project memory."""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import registry


def parser():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[1])
    sub = p.add_subparsers(dest='command', required=True)
    init = sub.add_parser('init')
    init.add_argument('--migrate', action='store_true')
    sub.add_parser('repair', help='Recreate task records lost to an interrupted reservation')
    sub.add_parser('migrate', help='Rename a version-1 registry to canonical IDs (TOR001 -> TOR-001)')
    mission = sub.add_parser('mission')
    new = mission.add_subparsers(dest='action', required=True).add_parser('new')
    new.add_argument('--title', required=True)
    new.add_argument('--path', required=True)
    task = sub.add_parser('task')
    ts = task.add_subparsers(dest='action', required=True)
    reserve = ts.add_parser('reserve')
    reserve.add_argument('--title', required=True)
    reserve.add_argument('--mission')
    reserve.add_argument('--tor', action='store_true')
    reserve.add_argument('--final', action='store_true')
    complete = ts.add_parser('complete')
    complete.add_argument('id')
    complete.add_argument('--reviewer', help='Ignored: the recorded PASS round supplies reviewer, round and checks')
    complete.add_argument('--round', type=int, help='Ignored: see --reviewer')
    complete.add_argument('--checks', help='Ignored: see --reviewer')
    complete.add_argument('--implementer')
    complete.add_argument('--base', help='Git base of the reviewed change (default HEAD)')
    complete.add_argument('--head', help='Git head of a committed range (default: worktree)')
    review = sub.add_parser('review', help='Prepare a review package, or record a round with --result')
    review.add_argument('id')
    review.add_argument('--base', help='Git base of the change under review (default HEAD)')
    review.add_argument('--head', help='Git head of a committed range (default: worktree)')
    review.add_argument('--full', action='store_true', help='Do not truncate the diff')
    review.add_argument('--result', choices=list(registry.RESULTS))
    review.add_argument('--reviewer')
    review.add_argument('--implementer')
    review.add_argument('--checks')
    review.add_argument('--diff-hash', help='Hash prefix shown in the review package; the verdict is refused if the change differs')
    review.add_argument('--root-cause', help="Stable slug of the failure's root cause; repeated slugs trigger recovery")
    review.add_argument('--approach', help='What this round tried, recorded for recovery comparison')
    review.add_argument('--recovery-assumption', help='Shared assumption behind the failed attempts')
    review.add_argument('--recovery-probe', help='How the assumption was actually tested')
    review.add_argument('--recovery-strategy', help='Materially different strategy for the next attempt')
    review.add_argument('--recovery-verification', help='How the new strategy will be verified')
    hook = sub.add_parser('hook', help='Run a local Git hook (installed by setup)')
    hook.add_argument('name', choices=['commit-msg'])
    hook.add_argument('message_file')
    refactor = sub.add_parser('refactor', help='Opt-in Refactor Mode: scoped score, priority and resumable plan')
    refactor.add_argument('--target', type=int)
    refactor.add_argument('--lang', nargs='+', default=[])
    refactor.add_argument('--path', action='append', default=[])
    refactor.add_argument('--plan-only', action='store_true')
    refactor.add_argument('--resume', action='store_true')
    refactor.add_argument('--accept-config-change', action='store_true')
    refactor.add_argument('--reason')
    refactor.add_argument('--write-packet', metavar='PATH', help='Write a blind packet (no score/target) for independent review')
    refactor.add_argument('--assessment', help='Import a packet-bound subjective assessment JSON')
    refactor.add_argument('--implementer', help='Name recorded in a blind packet; the reviewer must differ')
    resume = sub.add_parser('resume', help='Show where an interrupted task stands and its next step')
    resume.add_argument('id')
    resume.add_argument('--base')
    resume.add_argument('--head')
    memory = sub.add_parser('memory', help='Short durable notes: decisions, recurring problems, lessons')
    ms = memory.add_subparsers(dest='action', required=True)
    add = ms.add_parser('add')
    add.add_argument('--kind', choices=['decision', 'problem', 'lesson'], required=True)
    add.add_argument('--task')
    add.add_argument('text')
    listing = ms.add_parser('list')
    listing.add_argument('--kind', choices=['decision', 'problem', 'lesson'])
    listing.add_argument('--grep')
    validate = sub.add_parser('validate')
    validate.add_argument('--base')
    sub.add_parser('history')
    sub.add_parser('status')
    doctor = sub.add_parser('doctor')
    doctor.add_argument('--full', action='store_true')
    setup = sub.add_parser('setup')
    setup.add_argument('--offline', action='store_true')
    return p


def run_review(a, root):
    import review
    if not a.result:
        sys.stdout.write(review.package(root, a.id, a.base, a.full, a.head))
        return None
    if not a.reviewer:
        raise ValueError('Recording a review needs --reviewer')
    current = review.change_set(root, a.base, head=a.head)
    if a.result == 'PASS' and current is not None and not a.diff_hash:
        raise ValueError('A PASS must carry --diff-hash (printed by `work.py review ID`) so it is bound to the change the reviewer saw')
    if a.diff_hash and len(a.diff_hash) < 16:
        raise ValueError('--diff-hash must be the 16 characters printed by the review package (or the full hash)')
    recovery = {field: getattr(a, f'recovery_{field}') for field in registry.RECOVERY_FIELDS
                if getattr(a, f'recovery_{field}')}
    entry = registry.record_review(root, a.id, a.result, a.reviewer, a.implementer, a.checks,
                                   current, a.diff_hash, a.root_cause, a.approach, recovery or None)
    state = registry.review_state(registry.load(root)['tasks'][a.id], current)
    return {'id': a.id, 'round': entry['round'], 'result': entry['result'], 'bound': bool(entry['diff']),
            'self_review': entry['self_review'], 'recovery_required': state['recovery_required'],
            'root_cause': state['root_cause']}


def run_task(a, root):
    if a.action == 'reserve':
        return registry.reserve(root, a.title, a.mission, a.tor, a.final)
    import review
    base, head = review.bound_range(root, a.id, a.base, a.head)
    current = review.change_set(root, base, head=head)
    result = registry.complete(root, a.id, a.reviewer or 'recorded', a.round or 1, a.checks or 'recorded review', current,
                               a.implementer, require_implementer=True, require_recorded=True)
    if current and current.get('partially_staged'):
        result['warning'] = 'Staged and working-tree content differ for: ' + ', '.join(current['partially_staged'][:10]) + '; stage them fully before the commit'
    return result


def run_environment(a, root):
    import environment
    if a.command == 'status':
        return environment.status(root)
    if a.command == 'doctor':
        return environment.doctor(root, a.full)
    return environment.setup(root, a.offline)


def run_notes(a, root):
    import notes
    if a.action == 'add':
        return notes.memory_add(root, a.kind, a.text, a.task)
    return {'entries': notes.memory_list(root, a.kind, a.grep)}


def dispatch(a, root):
    c = a.command
    if c in ('status', 'doctor', 'setup'):
        return run_environment(a, root)
    if c == 'init':
        return registry.initialize(root, a.migrate)
    if c == 'repair':
        return registry.repair(root)
    if c == 'migrate':
        return registry.migrate_ids(root)
    if c == 'mission':
        return {'id': registry.new_mission(root, a.title, a.path)}
    if c == 'task':
        return run_task(a, root)
    if c == 'review':
        return run_review(a, root)
    if c == 'resume':
        import review
        return review.resume(root, a.id, a.base, a.head)
    if c == 'hook':
        import hooks
        return hooks.verify(root, a.message_file)
    if c == 'refactor':
        import refactor
        return refactor.run(root,target=a.target,languages=a.lang or None,paths=a.path or None,
                            plan_only=a.plan_only,resume=a.resume,accept_config_change=a.accept_config_change,
                            reason=a.reason,write_packet_path=a.write_packet,assessment=a.assessment,
                            implementer=a.implementer)
    if c == 'memory':
        return run_notes(a, root)
    if c == 'validate':
        return registry.validate(root, a.base)
    with registry.lock(root):
        registry.save(root, registry.load(root))
    return {'status': 'PASS', 'history': registry.HISTORY}


def main():
    p = parser()
    a = p.parse_args()
    root = a.root.resolve()
    try:
        result = dispatch(a, root)
        if result is None:
            return 0
        print(json.dumps(result))
        return 2 if result.get('status') == 'INCOMPLETE' else 0
    except (ValueError, KeyError, TypeError, OSError, subprocess.SubprocessError) as error:
        print(json.dumps({'status': 'ERROR', 'error': str(error)}), file=sys.stderr)
        return 2


if __name__ == '__main__':
    raise SystemExit(main())
