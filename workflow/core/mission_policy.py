"""Strict sequential missions and mandatory finishing tasks (new missions only)."""
from . import engine as e

TERMINAL=('cleanup','deadcode','final')

def open_missions(s): return [i for i,m in s['missions'].items() if m['status'] not in {'CLOSED','CANCELLED'}]
def strict(s,t): return bool(t.get('strict_lifecycle') or (t.get('mission') and s['missions'][t['mission']].get('strict_lifecycle')))
def zero_required(s,t): return strict(s,t) and (not t.get('mission') or t['phase'] in TERMINAL)
def committed(s,mid): return sorted((t for t in s['tasks'].values() if t.get('mission')==mid and t['status']=='COMMITTED'),key=lambda t:int(t['id'].rsplit('T',1)[-1]))
def schedule(m): return [('implementation',t['id']) for t in m['plan']['tasks']]+[(x,None) for x in TERMINAL]
def open_findings(s,mid=None,tid=None):
    return [f for f in s['findings'].values() if f['status']=='OPEN' and any((s['tasks'][i].get('mission')==mid if mid else i==tid) for i in f['tasks'])]
def pending(s,t):
    return [f for f in open_findings(s,t.get('mission'),t['id']) if (t.get('phase')=='cleanup' or t['id'] in f['tasks'] or t.get('phase') in ('deadcode','final'))]

def next_step(s,mid):
    m=s['missions'][mid]; order=schedule(m); done=committed(s,mid)
    e.require(len(done)<len(order),'All mandatory tasks committed; close mission')
    return order[len(done)]

def reserve(s,mid,phase,plan):
    if not mid:
        e.require(not open_missions(s),'Close the current mission before starting TOR'); return
    m=s['missions'][mid]
    if not m.get('strict_lifecycle'): return
    e.require(open_missions(s)==[mid],'Only the current mission may execute')
    p,key=next_step(s,mid); e.require(p==phase and (p!='implementation' or key==plan.get('ticket')),'Out of order: next required phase/ticket is '+p+'/'+str(key))
    if phase=='cleanup':
        required={f['id'] for f in open_findings(s,mid)}
        e.require(set(plan.get('resolves',[]))==required,'Cleanup must include ALL open mission findings (including empty set)')
    if phase in ('deadcode','final'): e.require(not open_findings(s,mid),'Resolve all mission findings first')
    if phase in ('cleanup','deadcode'):
        # Terminal work has its own owner-approved exact scope/budget, including discovered callers.
        # Require the full integration checks from the approved plan as well as any additional checks.
        mandatory=m['plan']['final']['checks']
        if m.get('adaptive_policy')!='adaptive-v1': e.require(all(c in plan['checks'] for c in mandatory if c.get('required',True)),'Mandatory closure tasks must include approved final required checks')
        else: e.require(any(c.get('required',True) for c in plan['checks']),'Closure work requires targeted mandatory checks; final retains full integration checks')
        e.require(not plan.get('ticket'),'Closure phases do not use implementation ticket IDs')

def deadcode_request(s,t):
    mid=t['mission']; prior=committed(s,mid)
    e.require(prior,'Missing mission baseline')
    return {'mission':mid,'baseline':prior[0]['base'],'through':t['base'],'affected_paths':sorted({p for q in prior for p in q['delivery']['paths']}), 'categories':['files','symbols','imports_exports','dependencies','assets','localization','branches','native_bridges','configuration','tests']}

def check_deadcode(s,t,r):
    report=r.get('deadcode_report'); req=deadcode_request(s,t)
    # At historical validation after commit, exclude self and subsequent tasks.
    if t['status']=='COMMITTED':
        prior=[q for q in committed(s,t['mission']) if int(q['id'].rsplit('T',1)[-1])<int(t['id'].rsplit('T',1)[-1])]
        req={'mission':t['mission'],'baseline':prior[0]['base'],'through':t['base'],'affected_paths':sorted({p for q in prior for p in q['delivery']['paths']}),'categories':req['categories']}
    e.require(isinstance(report,dict) and report.get('request')==req,'Dead-code review must bind full mission baseline and affected paths')
    e.require(report.get('unresolved')==[],'Mission-induced dead code remains')
    coverage=report.get('coverage'); e.require(isinstance(coverage,dict) and set(coverage)==set(req['categories']) and all(isinstance(v,str) and v.strip() for v in coverage.values()),'Document dead-code analysis for every category')
    e.require(isinstance(report.get('tools'),list) and report['tools'] and all(isinstance(v,str) and v.strip() for v in report['tools']),'Record actual CGC/native analysis and baseline comparison')
    e.require(isinstance(report.get('removed'),list) and isinstance(report.get('retained'),list) and isinstance(report.get('preexisting'),list),'Document removed, retained and pre-existing candidates')
    from .deadcode import check
    snap=t.get('delivery') if t['status']=='COMMITTED' else (t.get('verification') or {}).get('diff')
    check(t,snap,req,r)

def review_pass(s,t,r):
    if not zero_required(s,t): return []
    e.require(not r.get('findings'),'TOR/mandatory finishing task PASS requires ZERO new findings')
    unresolved=pending(s,t)
    nonblock={f['id'] for f in unresolved if f['classification']=='NON_BLOCKING'}
    e.require(nonblock<=set(r.get('verified_resolutions',[])),'All prior non-blockers must be independently resolved')
    evidence=r.get('resolution_evidence',{})
    e.require(all(isinstance(evidence.get(x),str) and evidence[x].strip() for x in nonblock),'Resolution evidence required for every non-blocker')
    if t['phase']=='deadcode' or (t['phase']=='final' and (t.get('verification') or {}).get('diff',{}).get('paths')): check_deadcode(s,t,r)
    return sorted(nonblock)

def ready(s,t):
    if not zero_required(s,t): return
    e.require(not t.get('override'),'Owner override cannot bypass zero-findings/mandatory closure gate')
    e.require(t.get('reviews') and t['reviews'][-1]['result']=='PASS','Independent PASS required')
    review_pass(s,t,t['reviews'][-1])

def close(s,mid):
    m=s['missions'][mid]
    if not m.get('strict_lifecycle'): return
    done=committed(s,mid)
    e.require([(t['phase'],t.get('ticket') if t['phase']=='implementation' else None) for t in done]==schedule(m),'All ordered implementation and three finishing tasks must be committed')
    e.require(not open_findings(s,mid),'No open mission findings permitted at closure')
    e.require(all(t.get('approval')=='PASS' for t in done[-3:]),'Independent PASS required for all finishing tasks')

def validate(s):
    # Historical imported missions are not upgraded retroactively.
    if any(m.get('strict_lifecycle') for m in s['missions'].values()) or any(t.get('strict_lifecycle') for t in s['tasks'].values()):
        e.require(len(open_missions(s))<=1,'Multiple unfinished missions')
    for mid,m in s['missions'].items():
        if not m.get('strict_lifecycle'): continue
        ts=committed(s,mid); order=schedule(m) if m.get('plan') else []
        seq=[(t['phase'],t.get('ticket') if t['phase']=='implementation' else None) for t in ts]
        e.require(all(t['id']==f'{mid}-T{n:03}' for n,t in enumerate(ts,1)),'Mission task IDs out of order')
        e.require(seq==order[:len(seq)],'Committed tasks out of approved order')
        active=[t for t in s['tasks'].values() if t.get('mission')==mid and t['status'] in {'ACTIVE','READY','BLOCKED'}]
        if active:
            t=active[0]; e.require(t['id']==f'{mid}-T{len(seq)+1:03}','Active task ID out of order'); e.require(len(seq)<len(order) and (t['phase'],t.get('ticket') if t['phase']=='implementation' else None)==order[len(seq)],'Active task out of order')
        if m['status']=='CLOSED': close(s,mid)
        elif m['status']=='CANCELLED':
            from .adaptive import authorized
            c=m.get('cancellation',{}); authorized(c.get('reason'),c.get('owner_approved')); e.require(m.get('cancelled_at') and not active,'Cancelled mission has active task')
            e.require(set(c.get('open_findings',[]))=={f['id'] for f in open_findings(s,mid)},'Cancellation must preserve unresolved findings')
        else:
            e.require(all(s['tasks'][i].get('mission')==mid for i in e.active(s)),'Other active task interleaved with current mission')
    for t in s['tasks'].values():
        if not zero_required(s,t) or t['status']!='COMMITTED': continue
        r=t['reviews'][-1]; e.require(t.get('approval')=='PASS' and r.get('result')=='PASS' and not r.get('findings'),'Invalid strict task delivery')
        if t['phase']=='deadcode' or (t['phase']=='final' and t.get('delivery',{}).get('paths')): check_deadcode(s,t,r)
        for f in s['findings'].values():
            if t['id'] in f['tasks'] and f['status']=='OPEN': raise ValueError('Committed strict task has open finding')
        if not t.get('mission'): continue
        if t['phase'] in TERMINAL:
            e.require(all(s['findings'][fid]['status']=='RESOLVED' for fid in t.get('resolves',[])),'Unresolved closure finding')


def check_transition(previous,current):
    """Git history validation also enforces resolution provenance and order."""
    new_deliveries={i:t for i,t in current['tasks'].items() if t['status']=='COMMITTED' and previous['tasks'].get(i,{}).get('status')!='COMMITTED'}
    for mid,m in current['missions'].items():
        if not m.get('strict_lifecycle'): continue
        if mid not in previous['missions']:
            e.require(not open_missions(previous) and not e.active(previous),'New mission created before prior work finished')
        old=previous['missions'].get(mid,{})
        if old.get('status')!='CLOSED' and m['status']=='CLOSED':
            e.require(any(t.get('mission')==mid and t['phase']=='final' for t in new_deliveries.values()),'Mission closure must be in its final delivery commit')
    from .adaptive import all_reviews
    for i,t in current['tasks'].items():
        if not t.get('strict_lifecycle'): continue
        if t['status']=='CANCELLED' and t.get('mission'): raise ValueError('Ordered mission task cannot be cancelled')
        if i not in previous['tasks'] and not t.get('mission'):
            e.require(not open_missions(previous),'TOR interleaved with unfinished mission')
        if i in new_deliveries and zero_required(current,t):
            r=t['reviews'][-1]
            prior=[f for f in previous['findings'].values() if f['status']=='OPEN' and (any(previous['tasks'][tid].get('mission')==t.get('mission') for tid in f['tasks']) if t.get('phase') in TERMINAL and t.get('mission') else i in f['tasks'])]
            for f in prior:
                fid=f['id']; after=current['findings'][fid]
                e.require(after['status']=='RESOLVED' and after.get('resolved_by')==i,'Prior finding not resolved by strict delivery')
                e.require(fid in r.get('fixed_findings',[]) or (fid in r.get('verified_resolutions',[]) and r.get('resolution_evidence',{}).get(fid)),'Prior finding has no independent resolution evidence')
    for fid,f in current['findings'].items():
        if not any(current['tasks'][i].get('strict_lifecycle') for i in f['tasks']): continue
        for i in f['tasks']:
            e.require((f.get('source')=='CODE_HEALTH' and fid in current['tasks'][i].get('resolves',[])) or any(fid in r.get('findings_ids',[]) for r in all_reviews(current['tasks'][i])),'Finding not linked to original review or health promotion')
        e.require(not f.get('mission_disposition'),'Strict finding deferral forbidden')
        if f['status']=='RESOLVED' and previous['findings'].get(fid,{}).get('status')!='RESOLVED':
            t=new_deliveries.get(f.get('resolved_by')); e.require(t and t.get('approval')=='PASS','Finding resolution requires an independent delivery')
            r=t['reviews'][-1]; e.require(fid in r.get('fixed_findings',[]) or (fid in r.get('verified_resolutions',[]) and r.get('resolution_evidence',{}).get(fid)),'Finding resolution missing from independent review')
    # Every reported finding from a strict task must be preserved and linked.
    for i,t in current['tasks'].items():
        if not t.get('strict_lifecycle'): continue
        for r in all_reviews(t):
            for fid in r.get('findings_ids',[]): e.require(fid in current['findings'] and i in current['findings'][fid]['tasks'],'Review finding dropped')
