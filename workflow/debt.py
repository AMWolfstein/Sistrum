"""Review-backed debt. Committed reports are authoritative; runtime views are disposable."""
import fnmatch
import hashlib
import json
import re
from pathlib import PurePosixPath


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def findings(report, verdict):
    blocks = re.findall(r'^Findings: (.*)$', report, re.M)
    require(len(blocks) == 1, 'Review requires exactly one Findings: JSON array (use [] if none)')
    try:
        rows = json.loads(blocks[0])
    except ValueError as exc:
        raise SystemExit('Invalid Findings JSON') from exc
    require(isinstance(rows, list), 'Findings must be an array')
    seen = set()
    for row in rows:
        require(isinstance(row, dict), 'Invalid finding')
        kind = row.get('kind')
        require(kind in ('blocking','non-blocking','out-of-scope','false-positive','resolved','obsolete','deferred'), 'Invalid finding kind')
        require(all(isinstance(row.get(k), str) and row[k].strip() for k in ('evidence','summary')), 'Finding needs summary and evidence')
        if kind in ('resolved','obsolete','deferred') or (kind == 'false-positive' and 'id' in row):
            ident = row.get('id')
            require(isinstance(ident,str) and re.fullmatch(r'TD-[0-9a-f]{20}',ident), 'Existing debt ID required')
        else:
            path, key = row.get('path'), row.get('key')
            require(isinstance(path,str) and path and not PurePosixPath(path).is_absolute() and '..' not in PurePosixPath(path).parts and '\\' not in path and PurePosixPath(path).parts[0] != 'workflow' and path != 'AGENTS.md', 'Finding requires repository-relative application path')
            require(isinstance(key,str) and re.fullmatch(r'[a-z0-9][a-z0-9._:-]*',key), 'Finding requires stable lowercase key (rule:symbol)')
            ident = 'TD-'+hashlib.sha256((path+'\0'+key).encode()).hexdigest()[:20]
            require('id' not in row or row['id']==ident, 'Finding ID mismatch')
        require(ident not in seen, 'Duplicate finding in review: '+ident)
        seen.add(ident); row['id']=ident
        require(not (verdict=='PASS' and kind=='blocking'), 'Blocking finding cannot receive PASS')
    return rows


def apply(records, rows, source):
    for row in rows:
        ident, kind = row['id'], row['kind']
        if kind == 'blocking':
            continue
        old = records.get(ident)
        if kind in ('resolved','obsolete','deferred') or (kind=='false-positive' and 'path' not in row):
            require(old is not None and old['status'] in ('OPEN','SCHEDULED'), 'Unknown or closed debt: '+ident)
            status = {'resolved':'RESOLVED','obsolete':'OBSOLETE','deferred':'OPEN','false-positive':'DISMISSED'}[kind]
        else:
            status = 'DISMISSED' if kind=='false-positive' else 'OPEN'
        history = (old or {}).get('history', []) + [{'source':source,'kind':kind,'evidence':row['evidence']}]
        records[ident] = {**(old or {}), **row, 'status':status, 'history':history}
    return records


def committed(git):
    records = {}; seen=set()
    # First appearance of delivery evidence determines event order, not mission numbering.
    paths = git('log','--first-parent','--reverse','--format=','--name-only','--diff-filter=A','HEAD','--','workflow/tasks').decode().splitlines()
    for path in paths:
        if path in seen or not re.fullmatch(r'workflow/tasks/(?:M|TOR)[0-9]+/evidence/(?:T[0-9]+|FINAL)\.json',path): continue
        seen.add(path)
        try:
            ev=json.loads(git('show','HEAD:'+path)); review=ev['review']; raw=git('show','HEAD:'+path[:-5]+'-review.md') if review.get('debt_schema')==1 else None
        except (KeyError,ValueError): continue
        if raw is None: continue  # Legacy reviews are not retroactively interpreted.
        require(review.get('result')=='PASS' and hashlib.sha256(raw).hexdigest()==review.get('report_hash'), 'Committed debt review integrity failure: '+path)
        apply(records,findings(raw.decode('utf-8'),'PASS'),path)
    return records


def relevant(records, paths):
    return [v for v in records.values() if v['status'] in ('OPEN','SCHEDULED') and any(fnmatch.fnmatchcase(v.get('path',''),p) or v.get('path','').startswith(p.rstrip('/')+'/') for p in paths)]


def assigned(contract, records):
    ids=contract.get('debt_ids',[])
    require(isinstance(ids,list) and all(isinstance(x,str) for x in ids) and len(ids)==len(set(ids)), 'Invalid debt_ids')
    require(all(x in records for x in ids), 'Unknown scheduled debt ID')
    return [x for x in ids if records[x]['status'] in ('OPEN','SCHEDULED')]


def validate(report, verdict, records, contract):
    rows=findings(report,verdict)
    if verdict=='PASS':
        dispositions={r['id'] for r in rows if r['kind'] in ('resolved','obsolete','deferred','false-positive')}
        require(set(assigned(contract,records)) <= dispositions, 'Scheduled debt needs verified resolution, dismissal, obsolescence or explicit deferral')
        apply(dict(records),rows,'pending review')
    return rows


def views(runtime, records, contracts=None):
    import advanced
    records={k:dict(v) for k,v in records.items()}
    for task,contract in (contracts or {}).items():
        for ident in assigned(contract,records):
            records[ident]['status']='SCHEDULED'; records[ident].setdefault('scheduled_tasks',[]).append(task)
    active=[v for v in records.values() if v['status'] in ('OPEN','SCHEDULED')]
    archive=[v for v in records.values() if v['status'] not in ('OPEN','SCHEDULED')]
    advanced.write(runtime/'TECHNICAL_DEBT.json',active); advanced.write(runtime/'TECHNICAL_DEBT_ARCHIVE.json',archive)
    return active
