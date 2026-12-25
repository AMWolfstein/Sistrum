"""Unified v1.5 policy: one review cycle, narrow exceptions, no false PASS.
Legacy tasks have no marker and retain their historical attestation rules.
"""
from . import engine as e, evidence as ev
from .attestation import contract

POLICY='unified-v1'
ROLES={'hunter','skeptic','referee'}
CLASSES={'flaky','preexisting','legacy-only'}


def enabled(t): return t.get('engineering_policy')==POLICY


def _row(v,name):
    return next((r for r in v.get('results',[]) if r.get('name')==name),None)


def _hash_ok(v):
    return v.get('record_hash')==ev.digest({k:x for k,x in v.items() if k!='record_hash'})


def _same_run(v,w):
    return all(v.get(k)==w.get(k) for k in ('diff','checks_hash','input_hash','environment_hash'))


def _valid_exception(t,v,x):
    if not (enabled(t) and t.get('mission') and t.get('phase')=='implementation' and _hash_ok(v)): return False
    name=x.get('check'); row=_row(v,name)
    if not (row and row.get('required') is True and row.get('status') in {'FAIL','BASELINE_FAILURE'} and row.get('returncode') not in (None,0) and row.get('execution')=='EXECUTED'): return False
    if not (x.get('owner_approved') is True and x.get('classification') in CLASSES and all(isinstance(x.get(k),str) and x[k].strip() for k in ('reason','evidence','at'))): return False
    if x.get('task')!=t['id'] or x.get('contract')!=contract(t) or x.get('verification_hash')!=v['record_hash'] or x.get('failure_sha256')!=row['sha256']: return False
    if x.get('id')!=ev.digest({k:y for k,y in x.items() if k!='id'}): return False
    if x['classification']=='flaky':
        prior=x.get('observed_pass') or {}; passed=_row(prior,name)
        if not (prior.get('diagnostic_only') is True or prior in t.get('verification_history',[])): return False
        if not (_hash_ok(prior) and _same_run(v,prior) and passed and passed.get('status')=='PASS' and passed.get('returncode')==0 and passed.get('execution')=='EXECUTED' and passed.get('argv')==row.get('argv') and passed.get('required')==row.get('required') and ev.valid_hash(passed.get('sha256'))): return False
    elif 'observed_pass' in x: return False
    return True


def exceptions(t,v):
    """Only current-record, exact-check exceptions; never a whole-task override."""
    return {x['id']:x for x in t.get('check_exceptions',[]) if _valid_exception(t,v,x)}


def waived(t,v,name):
    return any(x['check']==name for x in exceptions(t,v).values())


def authorize(root,t,name,classification,reason,evidence,approved):
    from .incremental import diagnostics
    e.require(enabled(t) and t.get('mission') and t['phase']=='implementation','Check exceptions are only available for unified mission implementation tasks')
    e.require(approved is True and classification in CLASSES and reason.strip() and evidence.strip(),'Explicit owner approval, classification, reason and investigation evidence required')
    snap=e.current(root,t); v=t.get('verification') or {}; row=_row(v,name)
    e.require(v.get('diff')==snap and v.get('input_hash')==ev.digest(ev.manifest(root)) and v.get('environment_hash')==ev.environment(root,t['checks']) and ev.verify_logs(root,v),'Current intact verification evidence required')
    e.require(row and row.get('required') and row.get('status') in {'FAIL','BASELINE_FAILURE'} and row.get('execution')=='EXECUTED','Only a specifically named executed required failure may be excepted')
    e.require(not waived(t,v,name),'This exact failed check is already excepted')
    x={'task':t['id'],'check':name,'classification':classification,'reason':reason,'evidence':evidence,'owner_approved':True,'at':e.now(),'contract':contract(t),'verification_hash':v['record_hash'],'failure_sha256':row['sha256']}
    if classification=='flaky':
        runs=[p for p in t.get('verification_history',[])+diagnostics(root,t) if _same_run(v,p) and ev.verify_logs(root,p) and (_row(p,name) or {}).get('status')=='PASS' and (_row(p,name) or {}).get('execution')=='EXECUTED']
        e.require(runs,'Flaky requires an actual passing execution of the same check with matching snapshot, declared inputs and environment; review device/external conditions separately')
        x['observed_pass']=runs[-1]
    x['id']=ev.digest(x)
    e.require(_valid_exception(t,v,x),'Invalid check exception')
    t.setdefault('check_exceptions',[]).append(x); t['status']='ACTIVE'; t.pop('approval',None); t['override']=None
    return {'status':'OWNER_APPROVED_EXCEPTION','exception':x,'next':'Independent reviewer must attest this exact failure is safe to defer. Raw failure remains unchanged.'}


def validate_exceptions(t):
    rows=t.get('check_exceptions',[])
    if not rows: return
    e.require(enabled(t) and isinstance(rows,list),'Unexpected check exception policy')
    history={v['record_hash']:v for v in t.get('verification_history',[])}
    ids=set(); pairs=set()
    for x in rows:
        v=history.get(x.get('verification_hash'),{})
        e.require(_valid_exception(t,v,x),'Invalid historical check exception')
        pair=(x['verification_hash'],x['check'])
        e.require(x['id'] not in ids and pair not in pairs,'Duplicate check exception')
        ids.add(x['id']); pairs.add(pair)


def review_valid(t,r,v):
    if not enabled(t): return True
    axes=r.get('role_review')
    if not (t.get('sensitive') and axes is None) and not (isinstance(axes,dict) and set(axes)==ROLES and all(isinstance(x,str) and x.strip() for x in axes.values())): return False
    approved=exceptions(t,v); seen=r.get('check_exception_evidence',{})
    if not (isinstance(seen,dict) and set(seen)==set(approved)): return False
    for key,x in approved.items():
        item=seen[key]
        # The independent reviewer must connect every exception to a deferred finding,
        # which the existing mission cleanup gate will require to be resolved.
        if not (isinstance(item,dict) and set(item)=={'reason','finding_path','finding_description'} and isinstance(item['reason'],str) and item['reason'].strip()): return False
        if not any(f.get('classification')=='NON_BLOCKING' and f.get('path')==item['finding_path'] and f.get('description')==item['finding_description'] for f in r.get('findings',[])): return False
    return True


def local_exception_logs(root,t,v):
    return all(not x.get('observed_pass') or ev.verify_logs(root,x['observed_pass']) for x in exceptions(t,v).values())


def review_files(root,snap):
    return {p:([ev.file_hash(q),bool(q.stat().st_mode&0o111)] if (q:=e.safe(root,p)).is_file() else None) for p in snap['paths']}


def review_delta(root,t,snap):
    if not enabled(t): return None
    last=(t.get('reviews') or [{}])[-1]; old=last.get('review_files')
    if not isinstance(old,dict) or last.get('diff',{}).get('base')!=snap['base']:
        return {'mode':'FULL','changed_since_review':snap['paths']}
    new=review_files(root,snap); changed=sorted(p for p in old.keys()|new.keys() if p not in old or p not in new or old[p]!=new[p])
    return {'mode':'INCREMENTAL_HINT','changed_since_review':changed,'unchanged_since_review':sorted(new.keys()-set(changed)), 'previous_review':last.get('review_artifact',{}).get('sha256'),'note':'Compare against prior review and independently inspect transitive effects. Current acceptance, integration, chunk coverage and sensitive role evidence remain required; unchanged paths are not automatically approved.'}
