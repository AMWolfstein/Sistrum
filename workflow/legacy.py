"""Read-only import of pre-checkpoint missions. Never upgrades old review evidence."""
import hashlib
import json
import re

ID = re.compile(r'(?:M|TOR)[0-9]{3,}')
TASK = re.compile(r'^- \[([ xX])\] (T[0-9]{3,}) — (.+)$', re.M)

def scan(w):
    records = {}
    for folder in sorted((w/'tasks').glob('*')):
        if not folder.is_dir() or not ID.fullmatch(folder.name) or (folder/'STATE.json').exists():
            continue
        issues = []
        files = {}
        for p in sorted(folder.rglob('*')):
            if p.is_symlink():
                issues.append('Symlink: '+str(p.relative_to(folder)))
            elif p.is_file():
                files[p.relative_to(folder).as_posix()] = hashlib.sha256(p.read_bytes()).hexdigest()
        plan = folder/'PLAN.md'
        content = plan.read_text(encoding='utf-8') if plan.is_file() else ''
        rows = TASK.findall(content)
        ids = [r[1] for r in rows]
        if not rows or len(ids)!=len(set(ids)):
            issues.append('Missing or duplicate task IDs')
        completed = [r[1] for r in rows if r[0].lower()=='x']
        pending = [r[1] for r in rows if r[0]==' ']
        if ids != completed+pending:
            issues.append('Completed tasks are not a prefix')
        def evidence(task):
            p = folder/'evidence'/f'{task}.json'
            if not p.is_file(): return False
            try:
                e=json.loads(p.read_text(encoding='utf-8'))
                return (e.get('task')==task and e.get('review',{}).get('result')=='PASS'
                        and isinstance(e.get('checks'),dict) and bool(e['checks'])
                        and all(type(v) is int and v==0 for v in e['checks'].values()))
            except (ValueError, TypeError, AttributeError): return False
        for task in completed:
            if not evidence(task): issues.append('Missing or invalid legacy evidence: '+task)
        final = evidence('FINAL')
        if not final: issues.append('No valid legacy FINAL evidence')
        status = 'COMPLETED' if not pending and not issues else 'LEGACY_UNRESOLVED'
        records[folder.name] = {'id':folder.name,'title':content.splitlines()[0].lstrip('# ').strip() if content else folder.name,
            'legacy':True,'policy':'legacy-recorded-verdict-not-revalidated','status':status,
            'completed_tasks':completed,'pending_tasks':pending,'task_count':len(rows),
            'issues':issues,'source_hashes':files}
    return records
