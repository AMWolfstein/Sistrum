#!/usr/bin/env python3
"""Opt-in Refactor Mode: scoped audit, score, priority list and resumable state.

It never edits code, invokes a model, creates tasks, or runs tests. The normal implementation/review
flow performs the work; this module reports the next actionable root cause and the measured score.
"""
from __future__ import annotations

import hashlib
import json
import re
import subprocess
import sys
import time
import uuid
from pathlib import Path

WORKFLOW_ROOT = Path(__file__).resolve().parent
CODE_ROOT = WORKFLOW_ROOT / 'codegraph'
for path in (str(WORKFLOW_ROOT), str(CODE_ROOT)):
    if path not in sys.path:
        sys.path.insert(0, path)

import audit
import review
import score
import state

SUPPORTED = ('dart', 'rust', 'python', 'shell')
UNSUPPORTED = ('kotlin', 'java', 'cpp')

DIMENSIONS = (
    {'name': 'architecture', 'question': 'Do module boundaries and responsibilities match the documented architecture?',
     'evidence': 'Cite the boundary file(s) and the concrete coupling or cohesion you checked.',
     'rubric': {'0-39': 'structural contradiction or unsafe coupling', '40-69': 'mixed responsibilities, no clear owner',
                '70-89': 'sound boundaries with localized exceptions', '90-100': 'clear, verified boundaries throughout'}},
    {'name': 'module_organization', 'question': 'Are files and modules placed and sized coherently?',
     'evidence': 'Cite the moved/oversized or well-factored file(s).',
     'rubric': {'0-39': 'unrelated concerns share files or layers', '40-69': 'visible organization but avoidable mixing',
                '70-89': 'coherent organization with minor exceptions', '90-100': 'organization follows one clear model'}},
    {'name': 'naming_readability', 'question': 'Do names state intent without needing the implementation?',
     'evidence': 'Cite representative names and the behavior they describe or obscure.',
     'rubric': {'0-39': 'misleading or meaningless names', '40-69': 'readable locally, inconsistent globally',
                '70-89': 'clear names with isolated ambiguity', '90-100': 'names consistently encode intent'}},
    {'name': 'complexity', 'question': 'Is control flow and state complexity proportional to the problem?',
     'evidence': 'Cite the deepest branch/state path and the simpler alternative you checked.',
     'rubric': {'0-39': 'unbounded branching/state', '40-69': 'complex paths without a documented reason',
                '70-89': 'bounded complexity with local hotspots', '90-100': 'simplest verified form'}},
    {'name': 'duplication', 'question': 'Is repeated production logic extracted only where it is truly shared?',
     'evidence': 'Cite duplicate bodies or the shared helper and its call sites.',
     'rubric': {'0-39': 'large copy-paste surfaces drift independently', '40-69': 'repetition with cosmetic differences',
                '70-89': 'shared logic is factored, a few justified repeats', '90-100': 'single owners for shared behavior'}},
    {'name': 'unnecessary_abstractions', 'question': 'Are single-use wrappers, interfaces and indirection justified?',
     'evidence': 'Cite each wrapper/interface and its one real use or the second use that justifies it.',
     'rubric': {'0-39': 'indirection obscures simple behavior', '40-69': 'single-use layers without a contract',
                '70-89': 'abstractions earn their keep, a few speculative ones', '90-100': 'every abstraction has a verified role'}},
    {'name': 'dependency_boundaries', 'question': 'Do imports and dependencies point in the allowed direction?',
     'evidence': 'Cite the import edge and the boundary rule it follows or breaks.',
     'rubric': {'0-39': 'cycles or inward imports from outer layers', '40-69': 'leaky boundaries', '70-89': 'directional dependencies with exceptions',
                '90-100': 'verified dependency direction'}},
    {'name': 'error_handling', 'question': 'Are failure paths explicit, bounded and user-safe?',
     'evidence': 'Cite the failure path and its handling/test.',
     'rubric': {'0-39': 'silent loss or uncontrolled crash', '40-69': 'generic handling hides cause', '70-89': 'explicit handling with minor gaps',
                '90-100': 'explicit, tested failure behavior'}},
    {'name': 'test_quality', 'question': 'Do tests assert behavior and protect the risky paths?',
     'evidence': 'Cite the test and the behavior/regression it protects.',
     'rubric': {'0-39': 'absent or assertion-free tests', '40-69': 'happy-path-only or brittle tests', '70-89': 'meaningful coverage with gaps',
                '90-100': 'behavior and failure paths protected'}},
)


def _safe_output(root, value):
    path = Path(value)
    if not path.is_absolute():
        path = Path(root) / path
    if path.is_symlink() or path.parent.is_symlink():
        raise ValueError('packet output must not be a symlink')
    path.parent.mkdir(parents=True, exist_ok=True)
    return path


def _scope_files(result):
    return sorted({path for paths in result.get('file_list', {}).values() for path in paths})


def _code_hash(root, result):
    content = review.content_hash(root, files=_scope_files(result))
    if not content:
        raise ValueError('Git is required to bind a review packet to the current code')
    return content['hash']


def _packet_digest(packet):
    body = {key: value for key, value in packet.items() if key != 'packet_hash'}
    return hashlib.sha256(json.dumps(body, sort_keys=True, default=str).encode()).hexdigest()


def _packet_dir(root):
    path = Path(root) / '.work/refactor/packets'
    if path.is_symlink():
        raise ValueError('packet directory must not be a symlink')
    path.mkdir(parents=True, exist_ok=True)
    return path


def write_packet(root, output, result, scope, implementer):
    """Write a blind packet: scope/rubric/evidence only, never a score or target."""
    if not implementer or not str(implementer).strip():
        raise ValueError('--implementer is required to write a blind review packet')
    files = _scope_files(result)
    packet = {'packet_version': 1, 'packet_id': uuid.uuid4().hex,
              'created_at': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
              'implementer': str(implementer).strip(), 'scope': {**scope, 'files': files},
              'code_hash': _code_hash(root, result), 'dimensions': list(DIMENSIONS),
              'instructions': 'Return a packet_id/packet_hash-bound assessment with a named reviewer different from '
                              'the implementer and an existing file reference for every score. Do not add a target or score.'}
    packet['packet_hash'] = _packet_digest(packet)
    managed = _packet_dir(root) / f'{packet["packet_id"]}.json'
    text = json.dumps(packet, indent=2, sort_keys=True) + '\n'
    managed.write_text(text, encoding='utf-8')
    target = _safe_output(root, output)
    target.write_text(text, encoding='utf-8')
    return {'status': 'PACKET', 'packet': str(target), 'packet_id': packet['packet_id'],
            'packet_hash': packet['packet_hash'], 'code_hash': packet['code_hash'], 'scope': packet['scope'],
            'note': 'Blind packet only: no score and no target are included.'}


def _packet(root, identifier):
    path = _packet_dir(root) / f'{identifier}.json'
    if not path.is_file() or path.is_symlink():
        raise ValueError(f'unknown review packet: {identifier}')
    return json.loads(path.read_text(encoding='utf-8'))


def _evidence(root, packet, values):
    if not isinstance(values, list) or not values:
        raise ValueError('every assessment needs at least one evidence file reference')
    scope = set((packet.get('scope') or {}).get('files') or [])
    checked = []
    for value in values:
        if not isinstance(value, str) or not value.strip():
            raise ValueError('assessment evidence must be file:line references')
        path, _, line_text = value.rpartition(':')
        if not path or not line_text.isdigit():
            raise ValueError(f'assessment evidence needs file:line: {value}')
        path = path.strip()
        if path not in scope:
            raise ValueError(f'assessment evidence is outside the packet scope: {path}')
        target = (Path(root) / path).resolve()
        if not target.is_file() or not target.is_relative_to(Path(root).resolve()):
            raise ValueError(f'assessment evidence file does not exist: {path}')
        lines = target.read_text(encoding='utf-8', errors='replace').splitlines()
        if not 1 <= int(line_text) <= len(lines):
            raise ValueError(f'assessment evidence line does not exist: {value}')
        checked.append(f'{path}:{int(line_text)}')
    return checked


def validate_assessment(root, packet, raw, current_result):
    """Return validated assessments or raise ValueError; validation is bound to packet + code hash."""
    if not isinstance(raw, dict):
        raise ValueError('assessment must be a JSON object')
    if raw.get('packet_id') != packet.get('packet_id') or raw.get('packet_hash') != packet.get('packet_hash'):
        raise ValueError('assessment is not bound to this packet')
    if _packet_digest(packet) != packet.get('packet_hash'):
        raise ValueError('packet contents changed after the assessment')
    if raw.get('code_hash') != _code_hash(root, current_result) or raw.get('code_hash') != packet.get('code_hash'):
        raise ValueError('assessment is stale: the code hash changed')
    reviewer = str(raw.get('reviewer') or '').strip()
    implementer = str(packet.get('implementer') or '').strip()
    if not reviewer:
        raise ValueError('assessment needs a named reviewer')
    reviewer_tokens = set(re.split(r'[^a-z0-9]+', reviewer.casefold()))
    if reviewer.casefold() == implementer.casefold() or 'self' in reviewer_tokens:
        raise ValueError('self-review cannot supply subjective scores')
    rows = raw.get('assessments')
    if not isinstance(rows, list) or len(rows) != len(DIMENSIONS):
        raise ValueError('assessment is partial: score every listed dimension')
    expected = {item['name'] for item in DIMENSIONS}
    seen, result = set(), []
    for row in rows:
        if not isinstance(row, dict) or row.get('dimension') not in expected:
            raise ValueError('assessment has an unknown dimension')
        if row['dimension'] in seen:
            raise ValueError('assessment repeats a dimension')
        value = row.get('score')
        if isinstance(value, bool) or not isinstance(value, (int, float)) or not 0 <= value <= 100:
            raise ValueError('every dimension needs a numeric score from 0 to 100')
        seen.add(row['dimension'])
        result.append({'dimension': row['dimension'], 'score': float(value), 'evidence': _evidence(root, packet, row.get('evidence'))})
    if seen != expected:
        raise ValueError('assessment is partial: score every listed dimension')
    return {'reviewer': reviewer, 'implementer': implementer, 'assessments': result,
            'packet_id': packet['packet_id'], 'packet_hash': packet['packet_hash'], 'code_hash': raw['code_hash']}


def _config():
    return json.loads((CODE_ROOT / 'audit-config.json').read_text(encoding='utf-8'))


def _config_value(root, config):
    """Config hash covers tool configs anywhere in the tree, so a nested suppressor invalidates a baseline.

    Test contents are not hashed here: adding a test or an assertion is not a regression. Test strength
    is compared directionally in ``run`` so only removal or weakening blocks.
    """
    names = {'analysis_options.yaml', 'ruff.toml', '.ruff.toml', 'pyproject.toml', '.shellcheckrc',
             'build.yaml', 'rust-toolchain.toml', 'Cargo.toml'}
    tool_configs = {}
    done = subprocess.run(['git', '-C', str(root), 'ls-files', '-z', '--cached', '--others', '--exclude-standard'],
                          capture_output=True)
    if done.returncode == 0:
        for path in done.stdout.decode(errors='replace').split('\0'):
            if not path or Path(path).name not in names:
                continue
            target = Path(root) / path
            if target.is_file() and not target.is_symlink():
                tool_configs[path] = hashlib.sha256(target.read_bytes()).hexdigest()
    return state.config_hash({'config': config, 'tool_configs': tool_configs})


def _test_path(path):
    parts = Path(path).parts
    return ('test' in parts or 'tests' in parts or 'integration_test' in parts
            or Path(path).name.startswith('test_') or Path(path).stem.endswith(('_test', 'Test', 'Tests')))


def _test_strength(root):
    """Per-test-name counts plus assertion count, so a file move is not a regression."""
    names = re.compile(
        r"def\s+(test_\w+)"
        r"|(?:testWidgets?|test)\s*\(\s*[\"']([^\"']+)"
        r"|#\[\s*(?:\w+::)?test\s*\]\s*(?:async\s+)?fn\s+(\w+)"
        r"|@Test\b[^\n]*\n(?:[ \t]*@[^\n]*\n)*[ \t]*(?:(?:public|private|internal|protected|static|suspend)\s+)*(?:fun|void)\s+(\w+)")
    assertions = re.compile(r'\b(?:expect\w*|assert\w*|verify\w*|check\w*|ensure\w*|fail|panic|unreachable|EXPECT_\w+|ASSERT_\w+)\s*!?\s*\(|\bassert\s+')
    tests, count = {}, 0
    done = subprocess.run(['git', '-C', str(root), 'ls-files', '-z'], capture_output=True)
    if done.returncode != 0:
        return {'tests': tests, 'assertions': 0}
    for path in done.stdout.decode(errors='replace').split('\0'):
        if not path or not _test_path(path):
            continue
        target = Path(root) / path
        if not target.is_file() or target.is_symlink():
            continue
        text = target.read_text(encoding='utf-8', errors='replace')
        for match in names.finditer(text):
            name = next((group for group in match.groups() if group), None)
            if name:
                tests[name] = tests.get(name, 0) + 1
        count += len(assertions.findall(text))
    return {'tests': dict(sorted(tests.items())), 'assertions': count}


SUPPRESSION_PATTERNS = (
    re.compile(r'#\s*noqa\b', re.I),
    re.compile(r'#\s*(?:type|pyright|mypy)\s*:\s*ignore\b', re.I),
    re.compile(r'#\s*pylint\s*:\s*disable\b', re.I),
    re.compile(r'//\s*(?:ignore(?:_for_file)?|coverage\s*:\s*ignore)\b', re.I),
    re.compile(r'#\s*shellcheck\s+disable\b', re.I),
    re.compile(r'@Suppress(?:Warnings)?\s*\(', re.I),
    re.compile(r'#!?\[\s*allow\s*\(', re.I),
    re.compile(r'\bNOLINT\b', re.I),
    re.compile(r'#pragma\s+warning\s*\(\s*disable', re.I),
    re.compile(r'#\s*(?:fmt|isort)\s*:\s*(?:off|skip)\b', re.I),
    re.compile(r'//\s*dart\s+format\s+off\b', re.I),
)
SOURCE_SUFFIXES = {'.py', '.dart', '.rs', '.kt', '.kts', '.java', '.sh', '.bash', '.c', '.cc', '.cpp',
                   '.cxx', '.h', '.hh', '.hpp', '.hxx', '.m', '.mm', '.cs', '.go'}


def _suppression_counts(root):
    """Per-source-file counts of in-code suppression comments; increases are config changes."""
    result = {}
    done = subprocess.run(['git', '-C', str(root), 'ls-files', '-z', '--cached', '--others', '--exclude-standard'],
                          capture_output=True)
    if done.returncode != 0:
        return result
    for path in done.stdout.decode(errors='replace').split('\0'):
        if not path or Path(path).suffix not in SOURCE_SUFFIXES:
            continue
        target = Path(root) / path
        if not target.is_file() or target.is_symlink():
            continue
        text = target.read_text(encoding='utf-8', errors='replace')
        count = sum(len(pattern.findall(text)) for pattern in SUPPRESSION_PATTERNS)
        if count:
            result[path] = count
    return result


def _increased_suppressions(previous, current):
    if not isinstance(previous, dict):
        return []
    return sorted(path for path, count in current.items() if int(count) > int(previous.get(path, 0)))


def _weakened_tests(previous, current):
    if not isinstance(previous, dict):
        return []
    if isinstance(previous.get('tests'), dict):
        current_tests = current.get('tests') or {}
        weak = [name for name, count in previous['tests'].items()
                if int(current_tests.get(name, 0)) < int(count or 0)]
        if int(current.get('assertions', 0)) < int(previous.get('assertions', 0)):
            weak.append('assertions')
        return sorted(weak)
    # Legacy path->count state: any missing path is treated as a removal (one-time rebaseline).
    return sorted(path for path in previous if path not in current)


def _public_scope(scope):
    return {key: value for key, value in scope.items() if key not in ('test_strength', 'suppressions')}


def _scope(languages, paths):
    selected = list(languages or SUPPORTED)
    unsupported = sorted(set(selected) - set(SUPPORTED))
    if unsupported:
        return None, unsupported
    return {'languages': selected, 'paths': list(paths or ['.'])}, []


def prioritize(result):
    """Root causes first, with a simple headroom estimate; evidence is kept, not hidden."""
    groups = {}
    for finding in result.get('findings', []):
        row = groups.setdefault(finding.get('code', 'finding'), {'code': finding.get('code', 'finding'),
                                                                 'count': 0, 'paths': set(), 'confidence': finding.get('confidence'),
                                                                 'categories': set()})
        row['count'] += 1
        row['paths'].add(finding.get('path', ''))
        row['categories'] |= set(finding.get('categories', []))
    ranked = []
    for row in groups.values():
        confidence = score.confidence_weight({'confidence': row['confidence']})
        row = {**row, 'paths': sorted(row['paths'])[:10], 'categories': sorted(row['categories']),
               'estimated_impact': round(row['count'] * confidence, 2)}
        ranked.append(row)
    return sorted(ranked, key=lambda item: (-item['estimated_impact'], item['code']))


def _result(root, languages, paths, record):
    return audit.scan(root, 'all', languages, paths, workflow=False, record=record)[0]


def run(root, *, target=None, languages=None, paths=None, plan_only=False, resume=False,
        accept_config_change=False, reason=None, write_packet_path=None, assessment=None, implementer=None):
    root = Path(root).resolve()
    if target is not None and (type(target) is not int or not 0 <= target <= 100):
        raise ValueError('--target must be an integer from 0 to 100')
    latest = state.refactor_run(root) if not plan_only or (root / state.STATE).is_file() else None
    previous = latest if resume else None
    if resume and not previous:
        raise ValueError('No Refactor Mode run to resume')
    previous_scope = json.loads(previous['scope']) if previous else {}
    latest_scope = json.loads(latest['scope']) if latest else {}
    assessment_raw = None
    assessment_error = None
    if assessment:
        try:
            assessment_raw = json.loads(Path(assessment).read_text(encoding='utf-8'))
        except (OSError, ValueError, TypeError) as error:
            assessment_error = f'cannot read assessment: {error}'
    elif previous_scope.get('assessment'):
        assessment_raw = previous_scope['assessment']
    packet = None
    packet_scope = {}
    if assessment_raw:
        try:
            packet = _packet(root, assessment_raw.get('packet_id', ''))
            packet_scope = packet.get('scope', {})
        except (OSError, ValueError, TypeError) as error:
            assessment_error = str(error)
            packet = None
    requested_languages = languages or packet_scope.get('languages') or previous_scope.get('languages')
    requested_paths = paths or packet_scope.get('paths') or previous_scope.get('paths')
    scope, unsupported = _scope(requested_languages, requested_paths)
    if unsupported:
        return {'status': 'UNAVAILABLE', 'unsupported': unsupported,
                'note': 'Refactor Mode currently verifies Dart, Rust, Python and Bash only.'}
    if packet_scope and (list(packet_scope.get('languages', [])) != scope['languages'] or list(packet_scope.get('paths', [])) != scope['paths']):
        assessment_error = 'assessment packet scope differs from this Refactor run'
        packet = None
    target = target if target is not None else (previous['target'] if previous else 95)
    config = _config()
    config_value = _config_value(root, config)
    result = _result(root, scope['languages'], scope['paths'], record=not plan_only)
    test_strength = _test_strength(root)
    suppressions = _suppression_counts(root)
    scope['test_strength'] = test_strength
    scope['suppressions'] = suppressions
    if write_packet_path:
        if plan_only:
            raise ValueError('--write-packet and --plan-only are separate outputs; choose one')
        packet = write_packet(root, write_packet_path, result, _public_scope(scope), implementer)
        return packet
    scope_value = state.scope_hash(result, include_tests=False)
    findings = result.get('findings', [])
    plan = prioritize(result)
    if plan_only:
        return {'status': 'PLAN_ONLY', 'target': target, 'scope': _public_scope(scope),
                'findings': len(findings), 'priority': plan[:20],
                'assessment': {'status': 'MISSING' if not assessment_raw else 'REFUSED', 'reason': assessment_error or 'no packet assessment supplied'},
                'note': 'No score is claimed in --plan-only; record/refactor state is unchanged.'}
    assessment_status = {'status': 'MISSING', 'reason': 'no packet-bound assessment supplied'}
    assessments = None
    if assessment_raw is not None and packet is not None and not assessment_error:
        try:
            validated = validate_assessment(root, packet, assessment_raw, result)
            assessments = validated['assessments']
            assessment_status = {'status': 'ACCEPTED', 'reviewer': validated['reviewer'],
                                 'packet_id': validated['packet_id'], 'code_hash': validated['code_hash']}
            scope['assessment'] = assessment_raw
        except (ValueError, KeyError, TypeError, OSError) as error:
            assessment_error = str(error)
            assessment_status = {'status': 'REFUSED', 'reason': assessment_error}
    elif assessment_raw is not None:
        assessment_status = {'status': 'REFUSED', 'reason': assessment_error or 'invalid packet'}
    bundle = score.score(result, target, assessments=assessments, verified=assessments is not None)
    bundle['config_hash'] = config_value
    bundle['scope_hash'] = scope_value
    bundle['assessment'] = assessment_status
    baseline = latest['baseline'] if latest else bundle['overall']
    score_id = state.record_score(root, bundle)
    weakened = _weakened_tests(latest_scope.get('test_strength'), test_strength)
    added_suppressions = _increased_suppressions(latest_scope.get('suppressions'), suppressions)
    changed = bool(latest and (latest['config_hash'] != config_value or latest['scope_hash'] != scope_value))
    if latest and (changed or weakened or added_suppressions):
        if not accept_config_change or not reason:
            reasons = []
            if changed:
                reasons.append('configuration or scope changed; baseline incomparable')
            if weakened:
                reasons.append('tests removed or weakened: ' + ', '.join(weakened[:10]))
            if added_suppressions:
                reasons.append('suppression comments added: ' + ', '.join(added_suppressions[:10]))
            state.save_refactor(root, identifier=latest['id'], status='BLOCKED', target=target,
                                scope={**scope, 'test_strength': latest_scope.get('test_strength'),
                                       'suppressions': latest_scope.get('suppressions')},
                                config_hash=latest['config_hash'], scope_hash=latest['scope_hash'],
                                baseline=latest['baseline'], current=bundle['overall'],
                                reason='; '.join(reasons) + '. Re-run with --accept-config-change --reason <why>',
                                next_action='accept the change with a reason, or restore the previous tests/config')
            return {'status': 'BLOCKED', 'reason': '; '.join(reasons),
                    'changes': {'config_or_scope': changed, 'weakened_tests': weakened,
                                'added_suppressions': added_suppressions},
                    'score': bundle, 'score_id': score_id, 'priority': plan[:20], 'assessment': assessment_status}
        baseline = bundle['overall']
    if not bundle['coverage']['complete']:
        status = 'UNVERIFIED'
        next_action = 'run the missing detectors or provide the unavailable evidence; the target is not claimed'
    elif assessment_status['status'] != 'ACCEPTED':
        status = 'UNVERIFIED'
        next_action = 'fix the packet-bound subjective assessment; the score remains provisional'
    elif score.reached(bundle, target):
        status = 'TARGET_REACHED'
        next_action = 'the target is reached; record the independent review before closing the task'
    else:
        status = 'RUNNING'
        next_action = ('plan the highest-impact root cause as a normal TOR/T task, implement it, run checks '
                       'and independent review, then resume Refactor Mode')
    identifier = previous['id'] if previous else None
    effective_reason = reason if reason is not None else (latest['reason'] if latest else None)
    state.save_refactor(root, identifier=identifier, status=status, target=target, scope=scope,
                        config_hash=config_value, scope_hash=scope_value,
                        baseline=baseline if baseline is not None else bundle['overall'],
                        current=bundle['overall'], next_action=next_action, reason=effective_reason)
    return {'status': status, 'target': target, 'scope': _public_scope(scope), 'score': bundle, 'score_id': score_id,
            'baseline': baseline, 'priority': plan[:20], 'next_action': next_action,
            'assessment': assessment_status,
            'suppressed_visible': bundle['mechanical']['suppressed'],
            'note': 'Refactor Mode reports/plans only; it does not edit files or invoke a model.'}
