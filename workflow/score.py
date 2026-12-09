#!/usr/bin/env python3
"""Clean-room scoring for the optional Refactor Mode.

The model follows the verified Desloppify properties (confidence weights, per-file caps, a minimum
sample, provisional mechanical-only scores, four score views) without copying its code. Normal audits
must not import or call this module.
"""
from __future__ import annotations


VERSION = 1
MECHANICAL_WEIGHT = 0.25
SUBJECTIVE_WEIGHT = 0.75
MIN_SAMPLE = 200
FILE_CAPS = ((1, 1.0), (3, 1.5), (float('inf'), 2.0))
CONFIDENCE = {'EXTRACTED': 1.0, 'high': 1.0, 'RAN': 1.0, 'REVIEW_REQUIRED': 0.7, 'INFERRED': 0.7, 'medium': 0.7,
              'low': 0.3, 'UNVERIFIED': 0.3}


def confidence_weight(finding):
    return CONFIDENCE.get(str(finding.get('confidence') or '').strip(), 0.7)


def file_cap(count):
    for limit, cap in FILE_CAPS:
        if count <= limit:
            return cap
    return 2.0



def coverage(result):
    """Required language/graph detectors must run; optional coverage/test hints are only reduced."""
    tools = result.get('tools', {})
    required = {'dart', 'rust', 'python', 'shell', 'kotlin', 'java', 'cpp', 'graph-checks'}
    unavailable = sorted(name for name, value in tools.items()
                         if name in required and value.get('status') not in ('RAN', 'PASS'))
    reduced = sorted(name for name, value in tools.items()
                     if name not in required and value.get('status') not in ('RAN', 'PASS'))
    graph = result.get('graph') or {}
    if 'graph-checks' not in tools and graph.get('status') not in (None, 'RAN', 'PASS'):
        unavailable.append('graph')
    return {'complete': not unavailable, 'unavailable': unavailable, 'reduced': reduced,
            'detectors': {name: value.get('status') for name, value in sorted(tools.items())}}


def mechanical(result):
    """(0..100, detail) from findings, confidence, per-file caps; small samples are labelled."""
    findings = result.get('findings', [])
    by_file = {}
    for finding in findings:
        by_file.setdefault(finding.get('path', ''), []).append(finding)
    penalty = 0.0
    details = []
    for path, rows in sorted(by_file.items()):
        raw = sum(confidence_weight(finding) for finding in rows)
        capped = min(raw, file_cap(len(rows)))
        penalty += capped
        details.append({'file': path, 'findings': len(rows), 'raw': round(raw, 3), 'capped': round(capped, 3)})
    files = sum(len(paths) for paths in result.get('file_list', {}).values())
    empty_files = len(result.get('empty_files') or [])
    files = max(1, files - empty_files)
    # Weighted pass rate over the files checked. MIN_SAMPLE only labels confidence: with one
    # mechanical pool, damping a small sample would inflate it. Empty files are not quality evidence.
    rate = round(100 * max(0.0, 1 - penalty / files), 2)
    suppressed = sum(1 for finding in findings if finding.get('suppressed'))
    return rate, {'files': files, 'empty_files': empty_files, 'sample': 'small' if files < MIN_SAMPLE else 'full', 'penalty': round(penalty, 3),
                   'suppressed': suppressed, 'suppression_ratio': round(suppressed / len(findings), 3) if findings else 0.0,
                   'files_detail': details}


def subjective(assessments):
    """Weighted 0..100 from evidence-backed independent assessments; None when none are usable."""
    usable = [item for item in assessments or []
              if isinstance(item.get('score'), (int, float)) and 0 <= item['score'] <= 100 and item.get('evidence')]
    if not usable:
        return None, {'assessments': 0, 'reason': 'no evidence-backed assessments'}
    total = sum(float(item['score']) * confidence_weight(item) for item in usable)
    weights = sum(confidence_weight(item) for item in usable)
    return round(total / weights, 2), {'assessments': len(usable),
                                       'dimensions': sorted({item.get('dimension', 'overall') for item in usable})}


def score(result, target=None, assessments=None, verified=False):
    """ScoreBundle with overall/objective/strict/verified and a provisional mechanical-only view."""
    mechanical_score, mechanical_detail = mechanical(result)
    subjective_score, subjective_detail = subjective(assessments)
    coverage_detail = coverage(result)
    provisional = subjective_score is None
    if provisional:
        overall = strict = mechanical_score
    else:
        overall = round(MECHANICAL_WEIGHT * mechanical_score + SUBJECTIVE_WEIGHT * subjective_score, 2)
        strict = round(min(mechanical_score, subjective_score), 2)
    verified_score = overall if verified and not provisional and coverage_detail['complete'] else None
    return {'version': VERSION, 'target': target, 'overall': overall, 'objective': mechanical_score,
            'strict': strict, 'verified': verified_score, 'provisional': provisional,
            'mechanical': mechanical_detail, 'subjective': subjective_detail,
            'coverage': coverage_detail, 'weights': {'mechanical': MECHANICAL_WEIGHT, 'subjective': SUBJECTIVE_WEIGHT}}


def reached(bundle, target):
    if target is None:
        return False
    if not bundle.get('coverage', {}).get('complete') or bundle.get('provisional'):
        return False
    return bundle.get('overall', 0) >= target

