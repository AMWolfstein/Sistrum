#!/usr/bin/env python3
"""Durable workflow state under ``.work/state/workflow.sqlite``.

One ignored SQLite database holds audit runs/findings, suppressions, score history and resumable
Refactor Mode runs. It is deliberately separate from the CGC graph, so a graph rebuild cannot erase
findings or scores. Normal audits do not write here unless ``--record`` is passed.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import sqlite3
import time
from pathlib import Path

STATE = '.work/state/workflow.sqlite'
SCHEMA = 1
RAN_STATUSES = frozenset({'RAN', 'PASS', 'PARTIAL'})
COMPLETE_STATUSES = frozenset({'RAN', 'PASS'})


def _path(root):
    return Path(root) / STATE


def connect(root):
    path = _path(root)
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.parent.is_symlink():
        raise ValueError('state directory must not be a symlink')
    connection = sqlite3.connect(path)
    connection.row_factory = sqlite3.Row
    version = connection.execute('PRAGMA user_version').fetchone()[0]
    if version not in (0, SCHEMA):
        connection.close()
        raise ValueError(f'Unsupported workflow state schema {version}; expected {SCHEMA}')
    connection.executescript('''
        CREATE TABLE IF NOT EXISTS runs(
            id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, at TEXT NOT NULL,
            status TEXT NOT NULL, scope_hash TEXT NOT NULL, config_hash TEXT NOT NULL,
            scope TEXT NOT NULL, tools TEXT NOT NULL, categories TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS findings(
            id TEXT PRIMARY KEY, detector TEXT NOT NULL, path TEXT NOT NULL, message TEXT NOT NULL,
            severity TEXT, confidence TEXT, evidence TEXT, categories TEXT NOT NULL,
            fingerprint TEXT NOT NULL, first_run INTEGER NOT NULL, last_run INTEGER NOT NULL,
            resolved_run INTEGER, resolution TEXT, suppressed INTEGER NOT NULL DEFAULT 0,
            source TEXT);
        CREATE TABLE IF NOT EXISTS run_findings(
            run_id INTEGER NOT NULL, finding_id TEXT NOT NULL, state TEXT NOT NULL,
            PRIMARY KEY(run_id, finding_id));
        CREATE TABLE IF NOT EXISTS suppressions(
            finding_id TEXT PRIMARY KEY, reason TEXT NOT NULL, at TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS scores(
            id INTEGER PRIMARY KEY AUTOINCREMENT, at TEXT NOT NULL, target INTEGER,
            overall REAL, objective REAL, strict REAL, verified REAL, provisional INTEGER NOT NULL,
            config_hash TEXT NOT NULL, scope_hash TEXT NOT NULL, coverage TEXT NOT NULL,
            detail TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS refactor_runs(
            id INTEGER PRIMARY KEY AUTOINCREMENT, status TEXT NOT NULL, target INTEGER NOT NULL,
            scope TEXT NOT NULL, config_hash TEXT NOT NULL, scope_hash TEXT NOT NULL,
            baseline REAL, current REAL, next_action TEXT, reason TEXT,
            created TEXT NOT NULL, updated TEXT NOT NULL);
        PRAGMA user_version = 1;
    ''')
    columns = {row[1] for row in connection.execute('PRAGMA table_info(findings)')}
    if 'source' not in columns:
        connection.execute('ALTER TABLE findings ADD COLUMN source TEXT')
    connection.commit()
    return connection


def now():
    return time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())


def normalize(value):
    return re.sub(r'[^a-z0-9]+', '-', str(value or '').casefold()).strip('-')


def finding_id(finding):
    """Stable across line shifts: detector + repository path + normalized detail, never the line."""
    detector = normalize(finding.get('code') or 'finding')
    path = str(finding.get('path') or '').replace('\\', '/')
    detail = normalize(finding.get('message') or finding.get('name') or '')
    return f'{detector}::{path}::{detail[:120]}'


def fingerprint(finding):
    payload = {key: finding.get(key) for key in ('code', 'path', 'message', 'severity', 'confidence', 'categories')}
    return hashlib.sha256(json.dumps(payload, sort_keys=True, default=str).encode()).hexdigest()


def config_hash(config):
    return hashlib.sha256(json.dumps(config, sort_keys=True, default=str).encode()).hexdigest()


def _test_path(path):
    return ('/test/' in '/' + path or '/tests/' in '/' + path or '/integration_test/' in '/' + path
            or Path(path).name.startswith('test_') or Path(path).stem.endswith(('_test', 'Test', 'Tests')))


def scope_hash(result, include_tests=True):
    """Comparable scope: languages/paths plus protected boundaries and, for audits, the test manifest.

    Adding, splitting or moving production files must not discard a baseline; deleting or editing a
    test still changes the manifest and invalidates an audit baseline. Moving a file into a protected
    path (for example ``third_party/``) changes the boundary and invalidates a Refactor baseline.
    """
    scope = result.get('scope', {})
    payload = {'scope': {'languages': scope.get('languages'), 'paths': scope.get('paths'),
                         'workflow': scope.get('workflow')},
               'protected': sorted(result.get('protected_skipped') or [])}
    if include_tests:
        payload['tests'] = sorted(path for paths in result.get('file_list', {}).values()
                                  for path in paths if _test_path(path))
    return hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).hexdigest()


def _run_tools(row):
    try:
        data = json.loads(row['tools'] or '{}')
    except (TypeError, ValueError):
        return {}
    return data if isinstance(data, dict) else {}


def _runs_for_detectors(connection, kind, config_value, scope_value, current_tools, before_id=None):
    """Most recent earlier run that recorded each detector (any status, so gaps stay visible)."""
    pending = set(current_tools)
    result = {}
    if not pending:
        return result
    sql = 'SELECT * FROM runs WHERE kind=? AND config_hash=? AND scope_hash=?'
    params = [kind, config_value, scope_value]
    if before_id is not None:
        sql += ' AND id<?'
        params.append(before_id)
    rows = connection.execute(sql + ' ORDER BY id DESC', params)
    for row in rows:
        tools = _run_tools(row)
        for name in list(pending):
            if name in tools:
                result[name] = row
                pending.discard(name)
        if not pending:
            break
    return result


def _rows_for_detectors(connection, runs):
    selected = {}
    for detector, run in runs.items():
        for finding in _rows(connection, run['id']):
            if finding['source'] in (detector, None):
                selected.setdefault(finding['id'], finding)
    return list(selected.values())


def _status(tools, source):
    return ((tools or {}).get(source) or {}).get('status')


def _summary(previous, current, suppressed, coverage_gap, current_tools, previous_tools=None, resolve=True):
    """One comparison rule for every detector status.

    A finding is comparable only when its detector ran (RAN/PASS/PARTIAL) in both this run and the
    most recent earlier run where it ran, with the same config/scope. New/existing/resolved require
    that comparison; anything else is unverified. Resolution additionally requires complete
    coverage (RAN/PASS) in both runs.
    """
    previous_by_id = {row['id']: row for row in previous}
    current_by_id = {finding['id']: finding for finding in current}
    accepted = {row['id'] for row in previous if row['suppressed']} | {finding['id'] for finding in current if finding['suppressed']}

    def comparable(source):
        if not resolve:
            return False
        if source is None:  # legacy state without detector provenance
            return not coverage_gap
        return _status(current_tools, source) in RAN_STATUSES and _status(previous_tools, source) in RAN_STATUSES

    def complete(source):
        if not resolve:
            return False
        if source is None:
            return not coverage_gap
        return _status(current_tools, source) in COMPLETE_STATUSES and _status(previous_tools, source) in COMPLETE_STATUSES

    new, existing, resolved, unverified = set(), set(), set(), set()
    for identifier, finding in current_by_id.items():
        source = finding.get('source')
        if not comparable(source):
            unverified.add(identifier)
        elif identifier in previous_by_id:
            existing.add(identifier)
        else:
            new.add(identifier)
    for identifier, row in previous_by_id.items():
        if identifier in current_by_id:
            continue
        source = row['source'] if 'source' in row.keys() else None
        if comparable(source) and complete(source):
            resolved.add(identifier)
        else:
            unverified.add(identifier)
    resolved, unverified = sorted(resolved), sorted(unverified)
    return {'new': sorted(new), 'existing': sorted(existing),
            'resolved': resolved, 'accepted': sorted(accepted), 'unverified': unverified,
            'coverage_gap': coverage_gap, 'counts': {'new': len(new), 'existing': len(existing),
                                                      'resolved': len(resolved), 'accepted': len(accepted),
                                                      'unverified': len(unverified)}}


def _rows(connection, run_id):
    return connection.execute('SELECT f.* FROM findings f JOIN run_findings r ON r.finding_id=f.id '
                              'WHERE r.run_id=? ORDER BY f.path,f.id', (run_id,)).fetchall()


def latest_run(connection, kind=None, config_hash_value=None, scope_hash_value=None):
    sql = 'SELECT * FROM runs'
    clauses, params = [], []
    if kind:
        clauses.append('kind=?'); params.append(kind)
    if config_hash_value:
        clauses.append('config_hash=?'); params.append(config_hash_value)
    if scope_hash_value:
        clauses.append('scope_hash=?'); params.append(scope_hash_value)
    if clauses:
        sql += ' WHERE ' + ' AND '.join(clauses)
    return connection.execute(sql + ' ORDER BY id DESC LIMIT 1', params).fetchone()


def annotate(result):
    """Add stable ids/fingerprints without opening or creating the state database."""
    for finding in result.get('findings', []):
        finding['id'] = finding_id(finding)
        finding['fingerprint'] = fingerprint(finding)
    return result


def record_audit(root, result, config, record=False, baseline=None):
    """Annotate findings with stable ids; optionally persist a run and compare a baseline.

    History is compared per detector: a finding is resolved only when the detector that produced it
    ran in a comparable current run and in the most recent earlier run where that detector ran.
    Missing tools or a changed scope leave old findings ``unverified``; an incomplete run never
    prevents a later complete detector from resolving its own findings.
    """
    connection = connect(root)
    try:
        annotate(result)
        config_value, scope_value = config_hash(config), scope_hash(result)
        current_tools = result.get('tools', {})
        previous, previous_run, previous_tools = [], None, None
        explicit = baseline not in (None, 'last')
        if explicit:
            previous, previous_row = load_baseline(connection, root, baseline)
            previous_run = dict(previous_row) if previous_row else None
            previous_tools = _run_tools(previous_row) if previous_row else {}
        else:
            room = latest_run(connection, result.get('kind'), config_value, scope_value)
            previous_run = dict(room) if room else None
            latest_tools = _run_tools(room) if room else {}
            lookup = {**latest_tools, **current_tools}
            runs = _runs_for_detectors(connection, result.get('kind'), config_value, scope_value, lookup)
            if runs:
                previous = _rows_for_detectors(connection, runs)
                previous_tools = {name: _run_tools(run).get(name, {}) for name, run in runs.items()}
            else:
                # Legacy state (or a run with no detector metadata): compare the last complete run.
                legacy = connection.execute(
                    "SELECT * FROM runs WHERE kind=? AND config_hash=? AND scope_hash=? "
                    "AND status IN ('PASS','FINDINGS') ORDER BY id DESC LIMIT 1",
                    (result.get('kind'), config_value, scope_value)).fetchone()
                if legacy:
                    previous = _rows(connection, legacy['id'])
        coverage_gap = bool(result.get('gaps'))
        incomparable = bool(previous_run and (
            previous_run.get('config_hash') != config_value or previous_run.get('scope_hash') != scope_value))
        if incomparable:
            coverage_gap = True
        suppressed = {row[0] for row in connection.execute('SELECT finding_id FROM suppressions')}
        for finding in result.get('findings', []):
            finding['suppressed'] = finding['id'] in suppressed
        summary = _summary(previous, result.get('findings', []), suppressed, coverage_gap, current_tools,
                           previous_tools, resolve=not incomparable) if previous_run else {
            'new': sorted(finding['id'] for finding in result.get('findings', [])), 'existing': [], 'resolved': [],
            'accepted': sorted(finding['id'] for finding in result.get('findings', []) if finding['suppressed']),
            'unverified': [], 'coverage_gap': coverage_gap,
            'counts': {'new': len(result.get('findings', [])), 'existing': 0,
                       'resolved': 0, 'accepted': sum(1 for f in result.get('findings', []) if f['suppressed']),
                       'unverified': 0}}
        result['state'] = {'recorded': False, 'baseline_run': previous_run['id'] if previous_run else None,
                           'incomparable': incomparable, **summary}
        if not record:
            return result['state']
        cursor = connection.execute(
            'INSERT INTO runs(kind,at,status,scope_hash,config_hash,scope,tools,categories) VALUES (?,?,?,?,?,?,?,?)',
            (result.get('kind', 'all'), result.get('at') or now(), result.get('status', 'UNKNOWN'),
             scope_value, config_value, json.dumps(result.get('scope', {}), sort_keys=True),
             json.dumps(result.get('tools', {}), sort_keys=True), json.dumps(result.get('by_category', {}), sort_keys=True)))
        run_id = cursor.lastrowid
        for finding in result.get('findings', []):
            identifier = finding['id']
            source = finding.get('source')
            known = connection.execute('SELECT id FROM findings WHERE id=?', (identifier,)).fetchone()
            if known:
                connection.execute('UPDATE findings SET last_run=?, message=?, severity=?, confidence=?, evidence=?, '
                                   'categories=?, fingerprint=?, source=?, resolution=NULL, resolved_run=NULL WHERE id=?',
                                   (run_id, finding.get('message', ''), finding.get('severity'), finding.get('confidence'),
                                    finding.get('evidence'), json.dumps(finding.get('categories', []), sort_keys=True),
                                    finding['fingerprint'], source, identifier))
            else:
                connection.execute('INSERT INTO findings(id,detector,path,message,severity,confidence,evidence,categories,'
                                   'fingerprint,first_run,last_run,suppressed,source) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)',
                                   (identifier, finding.get('code', 'finding'), finding.get('path', ''),
                                    finding.get('message', ''), finding.get('severity'), finding.get('confidence'),
                                    finding.get('evidence'), json.dumps(finding.get('categories', []), sort_keys=True),
                                    finding['fingerprint'], run_id, run_id, 1 if identifier in suppressed else 0, source))
            connection.execute('INSERT OR REPLACE INTO run_findings(run_id,finding_id,state) VALUES (?,?,?)',
                               (run_id, identifier, 'accepted' if identifier in suppressed else 'seen'))
        for identifier in summary['resolved']:
            connection.execute('UPDATE findings SET resolved_run=?, resolution=? WHERE id=? AND resolved_run IS NULL',
                               (run_id, 'absent from a detector that ran in a comparable run', identifier))
        connection.commit()
        result['state'].update(recorded=True, run_id=run_id)
        return result['state']
    finally:
        connection.close()


def load_baseline(connection, root, spec):
    """Baseline from a recorded run id; JSON report files are not durable comparable history."""
    if isinstance(spec, int) or str(spec).isdigit():
        row = connection.execute('SELECT * FROM runs WHERE id=?', (int(spec),)).fetchone()
        if not row:
            raise ValueError(f'Unknown baseline run: {spec}')
        return _rows(connection, row['id']), row
    raise ValueError('Baseline must be a recorded run id (for example --baseline 12 or --baseline last after '
                     'audit --record); JSON report files are not comparable history.')


def suppress(root, identifier, reason):
    connection = connect(root)
    try:
        if not connection.execute('SELECT 1 FROM findings WHERE id=?', (identifier,)).fetchone():
            raise ValueError(f'Unknown finding id: {identifier}')
        connection.execute('INSERT OR REPLACE INTO suppressions(finding_id,reason,at) VALUES (?,?,?)',
                           (identifier, reason, now()))
        connection.execute('UPDATE findings SET suppressed=1 WHERE id=?', (identifier,))
        connection.commit()
        return {'status': 'PASS', 'suppressed': identifier}
    finally:
        connection.close()


def record_score(root, score):
    connection = connect(root)
    try:
        connection.execute('INSERT INTO scores(at,target,overall,objective,strict,verified,provisional,'
                           'config_hash,scope_hash,coverage,detail) VALUES (?,?,?,?,?,?,?,?,?,?,?)',
                           (now(), score.get('target'), score.get('overall'), score.get('objective'), score.get('strict'),
                            score.get('verified'), 1 if score.get('provisional') else 0,
                            score.get('config_hash', ''), score.get('scope_hash', ''),
                            json.dumps(score.get('coverage', {}), sort_keys=True), json.dumps(score, sort_keys=True)))
        connection.commit()
        return connection.execute('SELECT last_insert_rowid() AS id').fetchone()['id']
    finally:
        connection.close()


def refactor_run(root, identifier=None):
    connection = connect(root)
    try:
        row = (connection.execute('SELECT * FROM refactor_runs WHERE id=?', (identifier,)).fetchone()
               if identifier else connection.execute('SELECT * FROM refactor_runs ORDER BY id DESC LIMIT 1').fetchone())
        return dict(row) if row else None
    finally:
        connection.close()


def save_refactor(root, *, status, target, scope, config_hash, scope_hash, baseline=None, current=None,
                  next_action=None, reason=None, identifier=None):
    connection = connect(root)
    try:
        stamp = now()
        if identifier:
            connection.execute('UPDATE refactor_runs SET status=?,target=?,scope=?,config_hash=?,scope_hash=?,'
                               'baseline=?,current=?,next_action=?,reason=?,updated=? WHERE id=?',
                               (status, target, json.dumps(scope, sort_keys=True), config_hash, scope_hash,
                                baseline, current, next_action, reason, stamp, identifier))
            identifier = int(identifier)
        else:
            cursor = connection.execute('INSERT INTO refactor_runs(status,target,scope,config_hash,scope_hash,baseline,'
                                        'current,next_action,reason,created,updated) VALUES (?,?,?,?,?,?,?,?,?,?,?)',
                                        (status, target, json.dumps(scope, sort_keys=True), config_hash, scope_hash,
                                         baseline, current, next_action, reason, stamp, stamp))
            identifier = cursor.lastrowid
        connection.commit()
        return identifier
    finally:
        connection.close()
