"""Evidence-first review: one local draft on the stable candidate, never a PASS."""
from . import engine as e, evidence as ev, attestation, unified


def enabled(root,t):
    return t.get('evidence_first') is True


def request(root,s,t):
    snap=e.current(root,t)
    owed=set(t.get('resolves',[]))
    owed.update(i for i,f in s['findings'].items() if f.get('status')=='OPEN' and t['id'] in f.get('tasks',[]) and f.get('classification')=='BLOCKING')
    return {'task':t['id'],'base':snap['base'],'diff_hash':snap['hash'],'contract':attestation.contract(t),
            'input_hash':ev.digest(ev.manifest(root)), 'files':unified.review_files(root,snap), 'acceptance':t['acceptance'],'findings':sorted(owed)}


def template(req):
    return {'request':req,'reviewer':'','session':'','result':'READY_FOR_VERIFICATION',
            'role_review':{k:'' for k in sorted(unified.ROLES)},
            'acceptance_evidence':{str(i):'' for i in range(len(req['acceptance']))},
            'finding_evidence':{k:'' for k in req['findings']},'blocking_findings':[]}


def validate(req,t,r):
    e.require(isinstance(r,dict) and r.get('request')==req,'Preflight stale: review current candidate')
    e.require(r.get('result')=='READY_FOR_VERIFICATION','Preflight is readiness only, never PASS')
    for k in ('reviewer','session'):
        e.require(isinstance(r.get(k),str) and r[k].strip() and r[k].strip().casefold()!=t['implementer'].strip().casefold(),'Independent preliminary reviewer required')
    roles=r.get('role_review',{})
    e.require(isinstance(roles,dict) and set(roles)=={'hunter','skeptic','referee'} and all(isinstance(x,str) and x.strip() for x in roles.values()),'All three preliminary role summaries required')
    for field,keys in [('acceptance_evidence',[str(i) for i in range(len(req['acceptance']))]),('finding_evidence',req['findings'])]:
        rows=r.get(field,{})
        e.require(isinstance(rows,dict) and set(rows)==set(keys) and all(isinstance(x,str) and x.strip() for x in rows.values()),'Preflight missing '+field)
    e.require(r.get('blocking_findings')==[],'Resolve preliminary blockers before expensive verification')


def path(root,t): return e.safe(root,f'.work/evidence/{t["id"]}/preflight.json')


def record(root,s,t,r):
    req=request(root,s,t); validate(req,t,r)
    e.require(request(root,s,t)==req,'Candidate changed during preflight')
    e.atomic(path(root,t),r)
    return {'status':'READY_FOR_VERIFICATION','record_hash':ev.digest(r),'note':'Not a final review or verification PASS'}


def require_current(root,s,t):
    import json
    p=path(root,t)
    e.require(p.is_file(),'Evidence-first review required: work review ID --preflight, then --preflight-record FILE')
    r=json.loads(p.read_text()); validate(request(root,s,t),t,r)
    return r


def historical_valid(t,v,snap):
    if not t.get('evidence_first'): return True
    try:
        r=v['preflight']; req=r['request']
        if any(req.get(k)!=value for k,value in {'task':t['id'],'base':snap['base'],'diff_hash':snap['hash'],'input_hash':v['input_hash'],'contract':attestation.contract(t),'acceptance':t['acceptance']}.items()): return False
        validate(req,t,r)
        return True
    except (ValueError,KeyError,TypeError,AttributeError): return False


def previous(root,t,req):
    """Reuse reading context, never blindly transfer a verdict."""
    import json
    p=path(root,t)
    if not p.is_file(): return None
    try:
        old=json.loads(p.read_text()); prior=old['request']; before=prior['files']; after=req['files']
        if prior['base']!=req['base'] or prior['contract']!=req['contract']: return None
        return {'previous':old,'changed_paths':unified.changed_paths(before,after),'note':'Recheck affected callers, tests and obligations; unchanged paths are not automatically approved.'}
    except (OSError,ValueError,KeyError,TypeError): return None
