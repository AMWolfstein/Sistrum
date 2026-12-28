"""Conservative evidence binding. Hashes attest bytes, not independent agent identity."""
import hashlib, json, os, shutil
from pathlib import Path
from . import engine as e


def digest(value):
    return hashlib.sha256(json.dumps(value,sort_keys=True,ensure_ascii=True,separators=(',',':')).encode()).hexdigest()


def record_valid(record):
    return isinstance(record,dict) and record.get('record_hash')==digest({k:v for k,v in record.items() if k!='record_hash'})


def file_hash(path):
    with path.open('rb') as stream: return hashlib.file_digest(stream,'sha256').hexdigest()


def manifest(root):
    """Application-only inventory, including unchanged tracked inputs and untracked inputs."""
    from .runtime import scoped_files
    files,gaps=scoped_files(root,[])
    return {'files':{p:file_hash(e.safe(root,p)) for p in files},'gaps':gaps}


def environment(root,checks):
    tools=[]
    for c in checks:
        cwd=e.safe(root,c.get('cwd','.'))
        exe=c['argv'][0]
        resolved=shutil.which(exe) if not Path(exe).parent.parts else str((cwd/exe).resolve())
        try:
            p=Path(resolved).resolve(); st=p.stat()
            tools.append([str(p),st.st_size,st.st_mtime_ns])
        except (TypeError,OSError): tools.append([exe,None,None])
    # Only a hash is retained; environment variables themselves (including secrets) are not stored.
    return digest({'environment':dict(os.environ),'executables':tools,'checks':checks})


def verification_record_valid(t,v,snap):
    if not isinstance(v,dict) or v.get('diagnostic_only') or v.get('diff')!=snap or not v.get('results'): return False
    from .preflight import historical_valid
    if not historical_valid(t,v,snap): return False
    rows=v['results']; checks=t.get('checks',[])
    if not isinstance(rows,list) or len(rows)!=len(checks): return False
    if v.get('checks_hash')!=digest(checks): return False
    for row,c in zip(rows,checks):
        if row.get('name')!=c['name'] or row.get('argv')!=c['argv'] or row.get('required')!=c.get('required',True): return False
        if row.get('status') not in {'PASS','FAIL','UNAVAILABLE','BASELINE_FAILURE'} or not valid_hash(row.get('sha256')): return False
        if v.get('incremental_version'):
            if v.get('incremental_version')!='incremental-v1' or row.get('execution') not in {'EXECUTED','REUSED'}: return False
            if row.get('execution')=='REUSED' and (t.get('phase')=='final' or row.get('status')!='PASS' or not valid_hash(row.get('input_fingerprint')) or not valid_hash(row.get('source_record_hash'))): return False
        code=row.get('returncode')
        if (row['status']=='PASS' and code!=0) or (row['status']=='UNAVAILABLE' and code is not None) or (row['status'] in {'FAIL','BASELINE_FAILURE'} and (type(code) is not int or code==0)): return False
        if row['status']=='BASELINE_FAILURE':
            base=t.get('baseline') or {}
            match=[r for r in base.get('results',[]) if r.get('name')==row['name'] and r.get('status')=='FAIL' and r.get('sha256')==row['sha256'] and r.get('returncode')==row.get('returncode')]
            if not (base.get('diff',{}).get('base')==snap.get('base') and not base.get('diff',{}).get('paths') and base.get('checks_hash')==v.get('checks_hash') and match): return False
        if row['required'] and row['status']!='PASS' and not (row['status']=='BASELINE_FAILURE' and c.get('allow_baseline_failure') is True):
            from .unified import waived
            if not waived(t,v,c['name']): return False
    return record_valid(v)


def valid_hash(x):
    import re
    return isinstance(x,str) and bool(re.fullmatch('[a-f0-9]{64}',x))


def verify_logs(root,v):
    if not isinstance(v,dict) or not v.get('results'): return False
    try:
        for row in v['results']:
            name=row['log']; p=e.safe(root,name)
            if Path(name).parts[:2]!=('.work','evidence') or not p.is_file() or file_hash(p)!=row['sha256']: return False
        return record_valid(v)
    except (ValueError,KeyError,TypeError,OSError): return False


def deep_record_valid(t,r,snap):
    if not t.get('sensitive'): return True
    d=r.get('deep_evidence') or {}; report=d.get('report') or {}
    if report.get('status')!='VALIDATED' or report.get('diff_hash')!=snap['hash'] or not valid_hash(d.get('report_sha256')): return False
    roles=report.get('artifacts',{})
    if set(roles)!={'hunter','skeptic','referee'} or not all(valid_hash(x.get('sha256')) for x in roles.values()): return False
    if report.get('unresolved_ids'): return False
    dispositions=r.get('deep_dispositions',{})
    if not isinstance(dispositions,dict) or set(dispositions)!=set(report.get('confirmed_ids',[])) or set(report.get('confirmed_paths',{}))!=set(dispositions): return False
    return all(isinstance(desc,str) and desc.strip() and any(f.get('classification')=='NON_BLOCKING' and f.get('path')==report['confirmed_paths'][bug] and f.get('description')==desc for f in r.get('findings',[])) for bug,desc in dispositions.items())


def bind_deep(root,i,t,r,snap):
    """Use the original schema validator; do not accept prose in place of validated evidence."""
    from . import runtime
    name=r.get('deep_report')
    expected=f'.work/runtime/{i}-bug-evidence.json'
    e.require(name==expected,'Sensitive PASS requires task-bound bug-evidence report: '+expected)
    p=e.safe(root,name); report=json.loads(p.read_text(encoding='utf-8'))
    e.require(report.get('task')==i and report.get('diff_hash')==snap['hash'],'Stale Bug Hunter report')
    roles=report.get('artifacts',{})
    e.require(set(roles)=={'hunter','skeptic','referee'},'Missing Bug Hunter roles')
    for item in roles.values(): e.require(file_hash(e.safe(root,item['path']))==item['sha256'],'Bug Hunter evidence changed')
    checked=runtime.bug_evidence(root,i,*(roles[x]['path'] for x in ('hunter','skeptic','referee')))
    e.require(checked==report,'Bug Hunter report differs from schema revalidation')
    r['deep_evidence']={'report':report,'report_sha256':file_hash(p),'path':name}
    e.require(deep_record_valid(t,r,snap),'Unresolved Bug Hunter verdict or confirmed bug not mapped to a reviewed non-blocking finding; blocking bugs require a fix and fresh hunt')


def local_approval(root,t,snap):
    a=e.approval(t,snap)
    if a=='OVERRIDE_PASS':
        from .attestation import owner_check, task_id
        try: owner_check(t,task_id(root,t),snap,t['override'],'override')
        except (ValueError,KeyError,TypeError,OSError): return None
        return a
    if a!='PASS': return a
    from .attestation import local_check, task_id
    if not local_check(root,t,snap) or t['reviews'][-1]['request']['task']!=task_id(root,t): return None
    v=t.get('verification')
    if not verify_logs(root,v): return None
    from .incremental import local_valid
    if not local_valid(root,t,v): return None
    from .unified import local_exception_logs,enabled,review_files
    if not local_exception_logs(root,t,v): return None
    if enabled(t) and t['reviews'][-1].get('review_files')!=review_files(root,snap): return None
    try:
        artifact=t['reviews'][-1]['review_artifact']
        p=e.safe(root,artifact['path'])
        if file_hash(p)!=artifact['sha256']: return None
        raw=json.loads(p.read_text(encoding='utf-8')); reviewed=t['reviews'][-1]
        if not isinstance(raw,dict) or any(reviewed.get(k)!=v for k,v in raw.items()): return None
    except (KeyError,TypeError,ValueError,OSError): return None
    if any(row['status']=='BASELINE_FAILURE' for row in v['results']) and not verify_logs(root,t.get('baseline')): return None
    if t.get('strict_lifecycle') and (t.get('phase')=='deadcode' or (t.get('phase')=='final' and snap['paths'])):
        from .deadcode import local_valid
        if not local_valid(root,t): return None
    if t.get('sensitive'):
        try:
            d=t['reviews'][-1]['deep_evidence']
            if file_hash(e.safe(root,d['path']))!=d['report_sha256']: return None
            if any(file_hash(e.safe(root,x['path']))!=x['sha256'] for x in d['report']['artifacts'].values()): return None
        except (KeyError,TypeError,ValueError,OSError): return None
    return a


def preserve_review(root,i,filename):
    import uuid
    p=Path(filename)
    if p.is_absolute():
        e.require(p.resolve().is_relative_to(root),'Review record must be local to repository')
        p=p.resolve().relative_to(root)
    e.require(p.parts and p.parts[0]=='.work' and p.suffix=='.json','Review record must be JSON under .work/')
    src=e.safe(root,str(p)); e.require(src.is_file() and src.stat().st_size<=8_000_000,'Invalid review record')
    raw=src.read_bytes(); r=json.loads(raw); e.require(isinstance(r,dict),'Review record must be object')
    # Do not trust caller-supplied binding fields. Persist the exact reviewer-provided bytes.
    e.require(not any(k in r for k in ('review_artifact','deep_evidence','verification_hash','diff','at','findings_ids')),'Reserved review evidence fields')
    rel=f'.work/evidence/{i}/reviews/{uuid.uuid4().hex}.json'; q=e.safe(root,rel); q.parent.mkdir(parents=True,exist_ok=True); q.write_bytes(raw)
    r['review_artifact']={'path':rel,'sha256':hashlib.sha256(raw).hexdigest()}
    return r
