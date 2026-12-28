"""Adaptive v1.4 policy. Owner-approved amendments, not editable attestations.
Historical records without the policy marker keep their original semantics.
"""
import copy, subprocess
from . import engine as e
from .evidence import digest, record_valid
POLICY='adaptive-v1'
CONTRACT_KEYS=(*e.TICKET_FIELDS,'steps','budget_rationale','change_kind','test_removals','plan_approval','id','type','ticket','mission','phase','base','implementer','created','resolves','strict_lifecycle','review_policy','adaptive_policy')
PLAN_KEYS=(*e.TICKET_FIELDS,'steps','budget_rationale','change_kind','test_removals','notes','resolves','implementer','verification_tools')

def enabled(t): return t.get('adaptive_policy')==POLICY

def binding(t):
    result={k:t.get(k) for k in CONTRACT_KEYS}
    for k in ('verification_tools','lean_records','engineering_policy','evidence_first'):
        if k in t: result[k]=t[k]
    return result

def risk(t):
    if t.get('sensitive'): return 'DEEP'
    if t.get('change_kind') in {'rename','move','docs'} and not t.get('dependencies_approved') and t.get('phase')=='implementation': return 'LIGHT'
    return 'NORMAL'

def authorized(reason,approved):
    e.require(approved is True and isinstance(reason,str) and reason.strip(),'Explicit owner approval and reason required')

def all_reviews(t):
    return [r for a in t.get('amendments',[]) if a.get('action')!='administrative' for r in a['before'].get('reviews',[])]+t.get('reviews',[])

def original(t): return t.get('amendments',[{}])[0].get('before',t) if t.get('amendments') else t

def _event(t,reason,action,mutate):
    before=copy.deepcopy({k:v for k,v in t.items() if k!='amendments'})
    old=t.get('amendments',[])
    mutate(t)
    if action!='administrative':
        for k in ('approval','delivery','commit_message','committed_at','blocking_resolutions','strict_resolutions','guard_approval','implementation_guard','deadcode_scan','deadcode_history','review_extensions','recovery_history','verification_history','verification_recoveries','verification_restarts','check_exceptions'):
            t.pop(k,None)
        t.update(status='ACTIVE',reviews=[],verification=None,override=None,recovery=None,graph=None,baseline=None,adaptive_policy=POLICY)
    after=binding(t)
    t['amendments']=[*old,{'action':action,'reason':reason,'owner_approved':True,'at':e.now(),'before':before,'before_hash':digest(before),'after':after,'after_hash':digest(after)}]
    return t

def check_plan(root,p):
    from .planning_v2 import detailed
    e.validate_ticket({'id':'amend',**p}); detailed(p)
    e.require(isinstance(p.get('implementer'),str) and p['implementer'].strip(),'Implementer required')
    for c in p['checks']:
        e.safe(root,c.get('cwd','.'))
        e.require(type(c.get('allow_baseline_failure',False)) is bool and isinstance(c.get('timeout',900),(int,float)) and c.get('timeout',900)>0,'Invalid check flags or timeout')
        e.require(all(not e.protected(a) and not e.re.search(r'(^|[/\\])workflow([/\\]|$)',a,e.re.I) for a in c['argv']),'Application checks must not target workflow/')

def amend_task(root,s,i,p,reason,approved,action='amend'):
    authorized(reason,approved); t=e.task(s,i); e.require(s['version']==2,'Migrate registry first')
    e.require(set(p)<=set(PLAN_KEYS),'Amendment must contain task plan fields only (not identity, status, reviews or policy)')
    p={**p,'implementer':p.get('implementer',t['implementer'])}
    check_plan(root,p)
    if t.get('lean_records'):
        from .lean_planning import validate_task
        validate_task(p,implementation=bool(t.get('mission') and t.get('phase')=='implementation'))
    # Findings already owed cannot disappear on amendment. Closure and TOR still require independent resolution.
    e.require(set(p.get('resolves',[]))==set(t.get('resolves',[])),'Amendment cannot drop or replace reserved finding obligations')
    if 'resolves' in t: p['resolves']=copy.deepcopy(t['resolves'])
    else: p.pop('resolves',None)
    snap=e.snapshot(root); e.require(snap['base']==t['base'],'HEAD changed; use maintenance resume')
    e.require(all(e.in_scope(x,p['scope']) for x in snap['paths']),'Existing changes outside amended scope; preserve or resolve them first')
    e.require(p.get('dependencies_approved') is True or not any(e.dependency_path(x) for x in snap['paths']),'Amended plan does not authorize current dependency changes')
    # A deep review cannot be silently downgraded by a budget or implementation amendment.
    e.require(not t.get('sensitive') or p.get('sensitive') is True,'Sensitive tasks must retain deep review')
    if t.get('phase')=='final':
        e.require(p['acceptance']==t['acceptance'] and p['checks']==t['checks'],'Final integration acceptance/checks cannot be weakened by task amendment; amend the future mission plan before reservation')
    def mutate(q):
        for k in PLAN_KEYS: q.pop(k,None)
        q.update(copy.deepcopy(p))
        if not q.get('mission') or q['phase'] not in {'implementation','final'}:
            from .planning_v2 import tor_approval
            q['plan_approval']=tor_approval(p,True)
    if action=='amend' and t.get('engineering_policy')=='unified-v1':
        candidate=copy.deepcopy(t); mutate(candidate)
        from .attestation import contract
        # Only display/notes/step hints/legacy estimates may preserve the reviewed epoch.
        if contract(candidate)==contract(t) and candidate.get('change_kind')==t.get('change_kind'):
            _event(t,reason,'administrative',mutate)
            return {'status':'PASS','task':i,'amendment':len(t['amendments']),'next':'continue existing verification/review; no evidence invalidated','retained_review_rounds':len(all_reviews(t))}
    _event(t,reason,action,mutate); return {'status':'PASS','task':i,'amendment':len(t['amendments']),'next':'refresh graph and review; unchanged approved check inputs may reuse prior executed evidence','retained_review_rounds':len(all_reviews(t))}

def reassign(root,s,i,implementer,reason,approved):
    t=e.task(s,i); p={k:copy.deepcopy(t[k]) for k in PLAN_KEYS if k in t}; p['implementer']=implementer
    e.require(implementer.strip() and implementer.strip().casefold()!=t['implementer'].strip().casefold(),'New implementer required')
    return amend_task(root,s,i,p,reason,approved,'reassign')

def check_amendments(t):
    from .review_policy import check_history
    from .attestation import check_progress_review_history
    prev=None
    epochs=t.get('amendments',[])
    for idx,a in enumerate(epochs):
        b=a['before']; after=a['after']; authorized(a.get('reason'),a.get('owner_approved'))
        e.require(a.get('action') in {'amend','reassign','maintenance-rebase','administrative'} and a.get('at') and digest(b)==a['before_hash'] and digest(after)==a['after_hash'],'Invalid amendment record')
        e.require('amendments' not in b and b.get('status') in {'ACTIVE','READY','BLOCKED'},'Invalid historical task epoch')
        if prev is not None: e.require(binding(b)==prev,'Task amendment chain broken')
        if a['action']=='administrative':
            following=epochs[idx+1]['before'] if idx+1<len(epochs) else t
            for key in ('reviews','verification_history','check_exceptions','recovery_history','review_extensions','verification_recoveries','verification_restarts'):
                e.require(following.get(key,[])[:len(b.get(key,[]))]==b.get(key,[]),'Administrative amendment discarded '+key)
        for k in ('id','type','ticket','mission','phase','created','resolves','strict_lifecycle','review_policy'):
            e.require(b.get(k)==after.get(k),'Amendment changed immutable task identity/policy: '+k)
        e.require(after.get('adaptive_policy')==POLICY,'Amendment missing adaptive policy')
        e.require(b.get('engineering_policy')==after.get('engineering_policy') and b.get('evidence_first')==after.get('evidence_first'),'Engineering policy cannot be changed by amendment')
        if a['action']=='administrative':
            allowed={'title','steps','budget_rationale','change_budget','plan_approval'}
            e.require(b.get('engineering_policy')=='unified-v1' and all(binding(b).get(k)==after.get(k) for k in set(binding(b))|set(after) if k not in allowed),'Administrative amendment changed a material contract')
        e.require((a['action']=='maintenance-rebase') or b.get('base')==after.get('base'),'Base may change only by maintenance rebase')
        if a['action']=='maintenance-rebase':
            e.require(all(binding(b)[k]==after[k] for k in CONTRACT_KEYS if k not in {'base','adaptive_policy'}),'Maintenance cannot amend application contract')
        if b.get('steps'):
            check_history(b)
            if b.get('review_policy')=='progress-v1': check_progress_review_history(b)
        if b.get('adaptive_policy')==POLICY: check_verification_history({**b,'amendments':epochs[:idx]})
        if b.get('engineering_policy')=='unified-v1':
            from .unified import validate_exceptions
            validate_exceptions(b)
        prev=after
    if prev is not None: e.require(binding(t)==prev,'Latest task contract does not match approved amendment')

def check_task_transition(old,new):
    prior=old.get('amendments',[]); later=new.get('amendments',[])
    e.require(later[:len(prior)]==prior,'Task amendment history rewritten')
    if len(later)==len(prior):
        e.require(binding(old)==binding(new),'Reserved task contract rewritten')
        if enabled(old):
            for k in ('reviews','recovery_history','review_extensions','verification_history','verification_recoveries','verification_restarts','check_exceptions'):
                e.require(new.get(k,[])[:len(old.get(k,[]))]==old.get(k,[]),'Historical '+k+' rewritten')
        return
    first=later[len(prior)]['before']; e.require(binding(first)==binding(old),'Amendment does not start at previous approved contract')
    # Old imported evidence is append-only across recorded amendments.
    for k in ('reviews','recovery_history','review_extensions','verification_history','verification_recoveries','verification_restarts','check_exceptions'):
        e.require(first.get(k,[])[:len(old.get(k,[]))]==old.get(k,[]),'Prior '+k+' lost during amendment')
    check_amendments(new)

def check_rebases(root,t):
    for a in t.get('amendments',[]):
        if a['action']!='maintenance-rebase': continue
        old=a['before']['base']; new=a['after']['base']
        if old==new: continue
        p=subprocess.run(['git','-C',str(root),'merge-base','--is-ancestor',old,new],capture_output=True)
        e.require(p.returncode==0,'Maintenance rebase not fast-forward')
        for rev in e.git(root,'rev-list',old+'..'+new).decode().splitlines():
            parents=e.git(root,'rev-list','--parents','-n','1',rev).decode().split()
            e.require(len(parents)==2,'Maintenance rebase may not cross merges')
            names=e.git(root,'diff-tree','--no-commit-id','--name-only','--no-renames','-r','-z',parents[1],rev).decode().split('\0')
            e.require(all(e.protected(x) and not x.startswith('workflow/records/') for x in names if x),'Maintenance rebase crossed application or record changes')

def validate_mission_plan(plan,review):
    from .planning_v2 import mission_review
    e.require(isinstance(plan,dict) and isinstance(plan.get('tasks'),list) and plan['tasks'],'Mission needs remaining/committed implementation tickets')
    done=set()
    for t in plan['tasks']:
        e.validate_ticket(t); e.require(t['id'] not in done and set(t.get('depends_on',[]))<=done,'Tickets must be unique and ordered by dependencies'); done.add(t['id'])
    e.validate_ticket({'id':'final',**plan['final']})
    return mission_review(plan,review,True,adaptive=True)

def amend_mission(root,s,mid,plan,review,reason,approved,merge=None,cancel=None):
    authorized(reason,approved); m=s['missions'][mid]; e.require(m['status'] in {'APPROVED','ACTIVE'} and not e.active(s),'Finish current reserved task before changing future tickets; use task amend for the active task')
    e.require(not e.snapshot(root)['paths'],'Application working tree must be clean')
    from .mission_policy import committed
    ts=committed(s,mid); e.require(all(t['phase']=='implementation' for t in ts),'Finishing phases already started; use active task amendment')
    old=m['plan'];
    if m.get('lean_policy')=='lean-v1': e.require(plan.get('lean_planning') is True,'Cannot remove lean planning policy')
    n=len(ts); e.require(plan['tasks'][:n]==old['tasks'][:n],'Committed ticket prefix is immutable')
    if cancel:
        old_ids=[t['id'] for t in old['tasks']]; new_ids=[t['id'] for t in plan['tasks']]
        e.require(cancel in old_ids[n:] and new_ids==[i for i in old_ids if i!=cancel],'Cancel only the specified unstarted ticket; preserve the remaining order')
    if merge:
        ids=[t['id'] for t in old['tasks'][n:]]; e.require(len(merge)>=2 and all(i in ids for i in merge),'Merge only unstarted tickets')
        idx=[ids.index(i) for i in merge]; e.require(idx==list(range(idx[0],idx[0]+len(idx))),'Merge adjacent future tickets in order')
        newids=[t['id'] for t in plan['tasks']]; e.require(sum(i in newids for i in merge)<=1 and len(plan['tasks'])==len(old['tasks'])-len(merge)+1,'Merge must replace the specified tickets by one')
    att=validate_mission_plan(plan,review)
    m.setdefault('plan_amendments',[]).append({'before':copy.deepcopy(old),'before_review':copy.deepcopy(m['plan_review']),'after_hash':digest(plan),'after_review_hash':digest(att),'reason':reason,'owner_approved':True,'at':e.now(),'committed_prefix':n,'merged':merge or [],'removed_tickets':[t['id'] for t in old['tasks'][n:] if t['id'] not in {x['id'] for x in plan['tasks']}]})
    m.update(plan=plan,plan_review=att); return {'status':'PASS','mission':mid,'tasks':len(plan['tasks']),'amendments':len(m['plan_amendments'])}

def check_mission_amendments(m):
    from .planning_v2 import mission_review
    prev=None; prev_review=None
    for a in m.get('plan_amendments',[]):
        authorized(a.get('reason'),a.get('owner_approved')); e.require(a.get('at'),'Missing plan amendment timestamp')
        mission_review(a['before'],a['before_review'],True,adaptive=bool(a['before_review'].get('adaptive_review')))
        if prev is not None: e.require(digest(a['before'])==prev and digest(a['before_review'])==prev_review,'Mission plan amendment chain broken')
        prev=a['after_hash']; prev_review=a['after_review_hash']
    if prev is not None: e.require(digest(m['plan'])==prev and digest(m['plan_review'])==prev_review,'Mission plan differs from latest amendment')

def check_mission_transition(old,new):
    prior=old.get('plan_amendments',[]); later=new.get('plan_amendments',[])
    e.require(later[:len(prior)]==prior,'Mission amendment history rewritten')
    if len(later)==len(prior):
        e.require(old.get('plan')==new.get('plan') and old.get('plan_review')==new.get('plan_review'),'Approved mission plan/review rewritten')
    else:
        a=later[len(prior)]; e.require(a['before']==old['plan'] and a['before_review']==old['plan_review'],'Mission amendment does not bind previous approved plan'); check_mission_amendments(new)

def cancel_mission(root,s,mid,reason,approved):
    authorized(reason,approved); m=s['missions'][mid]
    e.require(m['status'] in {'PLANNING','APPROVED','ACTIVE'} and not e.active(s),'Finish or safely resolve active task before cancelling mission')
    e.require(not e.snapshot(root)['paths'],'Application working tree must be clean')
    from .mission_policy import open_findings
    m.update(status='CANCELLED',cancelled_at=e.now(),cancellation={'reason':reason,'owner_approved':True,'open_findings':[f['id'] for f in open_findings(s,mid)]}); return m

def verification_state(t):
    from .preflight import historical_valid
    history=t.get('verification_history',[]); recoveries={x['after_attempt'] for x in t.get('verification_recoveries',[])}; restarts={x['after_attempt'] for x in t.get('verification_restarts',[])}
    failed=set(); credited=set(); stalls=0; recovery_stalls=0; last_failed=[]
    for n,v in enumerate(history,1):
        if n-1 in restarts: stalls=recovery_stalls=0
        bad={r['name'] for r in v['results'] if r['required'] and r['status']!='PASS' and not (r['status']=='BASELINE_FAILURE' and any(c['name']==r['name'] and c.get('allow_baseline_failure') for c in t['checks']))}
        passed={r['name'] for r in v['results'] if r['status']=='PASS'}; progress=(passed&failed)-credited; credited|=progress; failed|=bad
        if not bad or progress: stalls=recovery_stalls=0
        else:
            stalls+=1
            if n-1 in recoveries: recovery_stalls+=1
        last_failed=sorted(bad)
    n=len(history)
    if n in restarts: stalls=recovery_stalls=0
    return {'attempts':n,'failed_checks':last_failed,'stalled_attempts':stalls,'stalled_recoveries':recovery_stalls,'blocked':bool(last_failed and recovery_stalls>=2),'recovery_required':bool(last_failed and stalls>=2 and n not in recoveries)}

def verification_available(t):
    v=verification_state(t); e.require(not v['blocked'],'Verification recovery stalled; owner restart or amendment required'); e.require(not v['recovery_required'],'Record a materially different verification recovery before retry')

def verification_recovery(t,r):
    v=verification_state(t); e.require(v['failed_checks'] and not v['blocked'],'No recoverable required-check failure')
    n=v['attempts']; h=t.setdefault('verification_recoveries',[])
    e.require(not any(x['after_attempt']==n for x in h),'Recovery already recorded for this attempt')
    e.require(r.get('category') in {'functional','architecture','agent','strategy','contract'} and all(isinstance(r.get(k),str) and r[k].strip() for k in ('assumption','probe','strategy','verification')),'Classify and document a different strategy')
    alts=r.get('alternatives',[]); e.require(isinstance(alts,list) and len({x.strip().casefold() for x in alts if isinstance(x,str) and x.strip()})>=3,'Compare three different alternatives')
    e.require(r['strategy'].strip().casefold() not in {x['strategy'].strip().casefold() for x in h},'Repeated verification recovery strategy')
    item={**r,'after_attempt':n,'at':e.now()}; h.append(item); return item

def verification_restart(t,reason,approved):
    authorized(reason,approved); v=verification_state(t); e.require(v['blocked'],'Verification is not blocked')
    t.setdefault('verification_restarts',[]).append({'after_attempt':v['attempts'],'at':e.now(),'reason':reason,'owner_approved':True}); t['status']='ACTIVE'; return verification_state(t)

def check_verification_history(t):
    from .preflight import historical_valid
    history=t.get('verification_history',[]); recoveries=t.get('verification_recoveries',[]); restarts=t.get('verification_restarts',[])
    for n,v in enumerate(history,1):
        e.require(record_valid(v) and v.get('checks_hash')==digest(t['checks']),'Historical verification record mismatch')
        e.require(historical_valid(t,v,v.get('diff')),'Missing or stale preliminary review in verification history')
        prev={**t,'verification_history':history[:n-1],'verification_recoveries':[x for x in recoveries if x['after_attempt']<n-1],'verification_restarts':[x for x in restarts if x['after_attempt']<n-1]}
        for x in restarts:
            if x['after_attempt']==n-1: verification_restart(prev,x['reason'],x['owner_approved'])
        for x in recoveries:
            if x['after_attempt']==n-1: verification_recovery(prev,{k:v for k,v in x.items() if k not in {'after_attempt','at'}})
        verification_available(prev)
    from .incremental import validate_history
    validate_history(t,history)
    n=len(history)
    e.require(all(type(x.get('after_attempt')) is int and 1<=x['after_attempt']<=n for x in recoveries+restarts),'Invalid verification recovery/restart attempt')
    e.require(len({x['after_attempt'] for x in recoveries})==len(recoveries) and len({x['after_attempt'] for x in restarts})==len(restarts),'Duplicate verification recovery/restart')
    tail={**t,'verification_recoveries':[x for x in recoveries if x['after_attempt']<n],'verification_restarts':[x for x in restarts if x['after_attempt']<n]}
    for x in restarts:
        if x['after_attempt']==n: verification_restart(tail,x['reason'],x['owner_approved'])
    for x in recoveries:
        if x['after_attempt']==n: verification_recovery(tail,{k:v for k,v in x.items() if k not in {'after_attempt','at'}})
    if history: e.require(t.get('verification')==history[-1],'Latest verification differs from immutable attempt history')
