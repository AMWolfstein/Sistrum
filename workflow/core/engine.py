"""Local, evidence-bound task lifecycle. No agent or network dependencies."""
import datetime, hashlib, json, os, pathlib, re, sqlite3, subprocess, sys, tempfile, fnmatch
from contextlib import contextmanager
P=pathlib.Path
# One policy table for live and historical version checks. Old commits keep their original policies.
VERSIONS=('1.3.0','1.4.0','1.4.1','1.4.2','1.5.0','2.0.0')
POLICY_START={'progress':0,'adaptive':1,'lean':2,'incremental':3,'unified':4,'evidence-first':5}
def supports(version,policy): return version in VERSIONS[POLICY_START[policy]:]

def now(): return datetime.datetime.now(datetime.timezone.utc).isoformat()
def require(condition,message):
    if not condition: raise ValueError(message)
def git(root,*args,check=True):
    r=subprocess.run(['git','-C',str(root),*args],capture_output=True,check=check)
    return r.stdout

def protected(p):
    p=str(p).replace('\\','/').removeprefix('./').casefold()
    return p.split('/')[0] in {'workflow','.work','.specify','.agents','.git'} or p in {'agents.md','task_history.md','.github/workflows/workflow-integrity.yml'}

def safe(root,p):
    q=root/p
    require(not P(p).is_absolute() and '..' not in P(p).parts and q.resolve().is_relative_to(root),'Unsafe path: '+str(p))
    require(not any(x.is_symlink() for x in [q,*q.parents] if x!=root and x.is_relative_to(root)),'Symlink path: '+str(p))
    return q

def atomic(path,obj):
    path.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent,mode='w',encoding='utf-8',delete=False) as f:
        json.dump(obj,f,indent=2,ensure_ascii=False); f.write('\n'); f.flush(); os.fsync(f.fileno()); tmp=P(f.name)
    tmp.replace(path)

def empty(): return {'version':1,'next_mission':1,'next_tor':1,'missions':{},'tasks':{},'findings':{},'memory':[]}

def path(root): return safe(root,'workflow/records/registry.json')
def load(root):
    from .records import load as read_records
    return read_records(root)

def save(root,s):
    from .records import save as save_records
    save_records(root,s)

def record_path(p):
    from .records import managed
    return managed(p)
@contextmanager
def locked(root):
    lock=safe(root,'.work/workflow-lock.sqlite'); lock.parent.mkdir(exist_ok=True)
    con=sqlite3.connect(lock,timeout=15)
    try:
        con.execute('BEGIN IMMEDIATE'); yield; con.commit()
    finally: con.close()

@contextmanager
def transaction(root):
    with locked(root):
        s=load(root); yield s; save(root,s)

def paths(root,staged=False):
    raw=git(root,'diff','--cached' if staged else 'HEAD','--name-only','--no-renames','-z')
    if not staged: raw+=git(root,'ls-files','--others','--exclude-standard','-z')
    return sorted(set(os.fsdecode(x) for x in raw.split(b'\0') if x))

def snapshot(root,staged=False):
    require(not git(root,'ls-files','--unmerged'),'Resolve Git conflicts first')
    ps=[p for p in paths(root,staged) if not protected(p)]
    h=hashlib.sha256(); h.update(git(root,'rev-parse','HEAD'))
    for p in ps:
        require(not p.startswith('-'),'Unsafe filename'); safe(root,p)
        h.update(p.encode('utf-8','surrogateescape')+b'\0')
        if staged:
            entry=git(root,'ls-files','--stage','-z','--',p); h.update(entry)
            
        else:
            q=safe(root,p)
            if q.is_file():
                mode=b'100755' if q.stat().st_mode&0o111 else b'100644'
                if git(root,'config','--bool','core.filemode',check=False).strip()==b'false':
                    existing=git(root,'ls-files','--stage','--',p).split(); mode=existing[0] if existing else b'100644'
                oid=git(root,'hash-object','--path='+p,'--',str(q)).strip()
                h.update(mode+b' '+oid+b' 0\t'+os.fsencode(p)+b'\0')
    return {'hash':h.hexdigest(),'paths':ps,'base':git(root,'rev-parse','HEAD').decode().strip()}

def in_scope(p,scope):
    return any(fnmatch.fnmatchcase(p,g) or p==g.rstrip('/') or p.startswith(g.rstrip('/')+'/') for g in scope)

def dependency_path(p):
    return P(p).name in {'pubspec.yaml','pubspec.lock','Cargo.toml','Cargo.lock','package.json','package-lock.json','requirements.txt','pyproject.toml','libs.versions.toml','build.gradle','build.gradle.kts','settings.gradle','settings.gradle.kts','gradle.properties','gradle.lockfile','Podfile','Podfile.lock','native-dependencies.json','CMakeLists.txt','conanfile.txt','conanfile.py','vcpkg.json','pnpm-lock.yaml','yarn.lock','uv.lock','poetry.lock','Pipfile','Pipfile.lock','go.mod','go.sum','gradle-wrapper.properties'} or P(p).name.endswith('.lockfile') or P(p).name.startswith('requirements-') or P(p).suffix.lower() in {'.so','.a','.aar','.dll','.dylib','.jar'} or any(part.casefold() in {'vendor','vendored','third_party','third-party'} for part in P(p).parts)

def no_change_allowed(t): return t.get('phase') in {'final','deadcode'} or (t.get('strict_lifecycle') and t.get('phase')=='cleanup') or bool(t.get('resolves')) and (t.get('phase')=='cleanup' or t.get('type')=='TOR')

def mission_scope(m):
    plan=m.get('plan') or {}; return sorted({p for ticket in [*plan.get('tasks',[]),plan.get('final',{})] for p in ticket.get('scope',[])})

def current(root,t,staged=False,guard=True):
    snap=snapshot(root,staged); require(not any(protected(p) and not record_path(p) for p in paths(root,staged)), 'Protected workflow or metadata changes: commit separately before task'); require(snap['base']==t['base'],'HEAD changed; resume/replan required')
    require(all(any(fnmatch.fnmatchcase(p,g) or p==g.rstrip('/') or p.startswith(g.rstrip('/')+'/') for g in t['scope']) for p in snap['paths']),'Changes outside approved scope')
    require(t.get('dependencies_approved') is True or not any(dependency_path(p) for p in snap['paths']),'Dependency/vendor changes require approved scope and explicit dependency approval')
    if t.get('phase')=='cleanup' and t.get('mission') and not t.get('strict_lifecycle'):
        m=load(root)['missions'][t['mission']]; require(all(in_scope(p,mission_scope(m)) for p in snap['paths']),'Cleanup changes outside approved mission scope')
    if guard:
        from .guard import enforce
        enforce(root,t,snap,"INDEX" if staged else None)
    return snap

def active(s): return [i for i,t in s['tasks'].items() if t['status'] in {'ACTIVE','READY','BLOCKED'}]
def task(s,i):
    require(i in s['tasks'],'Unknown task'); t=s['tasks'][i]; require(t.get('id')==i,'Task identity mismatch'); require(t['status'] in {'ACTIVE','READY','BLOCKED'},'Task is not active'); return t

def mission(s,title,adaptive=False,lean=False):
    if s['version']==2:
        from .mission_policy import open_missions
        require(not open_missions(s) and not active(s),'Finish current mission/task before creating a mission')
    i=f"M{s['next_mission']:03}"; s['next_mission']+=1; s['missions'][i]={'title':title,'status':'PLANNING','next_task':1,'plan':None};
    if s['version']==2: s['missions'][i]['strict_lifecycle']=True
    if adaptive and s['version']==2: s['missions'][i]['adaptive_policy']='adaptive-v1'
    if lean and s['version']==2: s['missions'][i]['lean_policy']='lean-v1'
    return i

TICKET_FIELDS=('title','scope','acceptance','checks','sensitive','dependencies_approved','change_budget')

def ticket_contract(ticket):
    from .guard import budget
    contract={k:budget(ticket) if k=='change_budget' else ticket.get(k,False) if k in {'sensitive','dependencies_approved'} else ticket.get(k) for k in TICKET_FIELDS}
    # Omit the empty policy so existing recorded review hashes remain compatible.
    if ticket.get('test_removals'): contract['test_removals']=ticket['test_removals']
    from .planning_v2 import FIELDS
    for k in FIELDS:
        if k in ticket: contract[k]=ticket[k]
    return contract

def validate_ticket(ticket):
    from .guard import budget
    budget(ticket)
    from .guard import removal_policy
    removal_policy(ticket)
    require(isinstance(ticket.get('id'),str) and ticket['id'].strip(),'Ticket ID required')
    require(all(ticket.get(k) for k in ('title','scope','acceptance','checks')),'Approved ticket must define title, scope, acceptance and checks')
    require(isinstance(ticket['scope'],list) and all(isinstance(p,str) and p and p!='.' and not protected(p) and '..' not in P(p).parts and not P(p).is_absolute() for p in ticket['scope']),'Invalid ticket scope')
    require(isinstance(ticket['acceptance'],list) and all(isinstance(x,str) and x.strip() for x in ticket['acceptance']),'Invalid ticket acceptance')
    require(isinstance(ticket['checks'],list) and all(isinstance(c,dict) and isinstance(c.get('argv'),list) and c['argv'] and c.get('name') for c in ticket['checks']),'Invalid ticket checks')
    require(all(type(ticket.get(k,False)) is bool for k in ('sensitive','dependencies_approved')),'Ticket flags must be boolean')

def new_task(root,s,plan,mid=None,phase='implementation',owner_approved=False):
    require(phase in {'implementation','cleanup','deadcode','final'},'Unknown mission phase')
    require(not any(protected(p) and not record_path(p) for p in paths(root)), 'Commit workflow setup separately before starting tasks'); require(not active(s),'One active task per registry/worktree; resume or cancel it')
    require(not snapshot(root)['paths'],'Application working tree must be clean before reservation; existing work is not overwritten')
    require(isinstance(plan,dict) and all(plan.get(k) for k in ('title','scope','acceptance','implementer','checks')),'Plan needs title, scope, acceptance, implementer, checks')
    require(isinstance(plan['scope'],list) and all(isinstance(p,str) and p and p!='.' and not protected(p) and '..' not in P(p).parts and not P(p).is_absolute() for p in plan['scope']),'Explicit application scope required')
    require(isinstance(plan['acceptance'],list) and all(isinstance(x,str) and x.strip() for x in plan['acceptance']),'Acceptance criteria required')
    require(isinstance(plan['implementer'],str) and plan['implementer'].strip(),'Implementer required')
    require(isinstance(plan['checks'],list) and all(isinstance(c,dict) and isinstance(c.get('argv'),list) and c['argv'] and all(isinstance(x,str) and x for x in c['argv']) and c.get('name') for c in plan['checks']),'Checks require name and argv list')
    require(all(type(plan.get(k,False)) is bool for k in ('sensitive','dependencies_approved')),'Task flags must be boolean')
    require(all(type(c.get('required',True)) is bool and type(c.get('allow_baseline_failure',False)) is bool for c in plan['checks']),'Check flags must be boolean')
    require(len({c['name'] for c in plan['checks']})==len(plan['checks']),'Duplicate check names')
    require(any(c.get('required',True) for c in plan['checks']),'At least one required check')
    for c in plan['checks']:
        require(not protected(c.get('cwd','.')),'Protected check cwd')
        safe(root,c.get('cwd','.'))
        for arg in c['argv']:
            require(not protected(arg) and not re.search(r'(^|[/\\])workflow([/\\]|$)',arg,re.I),'Application checks must not target workflow/')
        require(isinstance(c.get('timeout',900),(int,float)) and c.get('timeout',900)>0,'Invalid timeout')
    if plan.get('resolves'):
        require(isinstance(plan['resolves'],list) and all(fid in s['findings'] and s['findings'][fid]['status']=='OPEN' for fid in plan['resolves']),'Cleanup must reference open findings'); require(all(in_scope(s['findings'][fid]['path'],plan['scope']) for fid in plan['resolves']),'Finding outside approved scope')
    if s['version']==2:
        from .mission_policy import reserve
        reserve(s,mid,phase,plan)
    if mid:
        m=s['missions'][mid]; require(m['status'] in {'APPROVED','ACTIVE'},'Mission plan not approved');
        if phase=='implementation':
            tickets=m['plan']['tasks']; key=plan.get('ticket'); require(key and any(x['id']==key for x in tickets),'Task must match approved mission ticket');
            done={t.get('ticket') for t in s['tasks'].values() if t.get('mission')==mid and t['status']=='COMMITTED'}; require(key not in done,'Ticket already completed'); ticket=next(x for x in tickets if x['id']==key); require(set(ticket.get('depends_on',[]))<=done,'Ticket dependencies incomplete'); validate_ticket(ticket); require(ticket_contract(ticket)==ticket_contract(plan),'Task must exactly match approved ticket title, scope, acceptance, checks and risk flags')
        if phase=='cleanup' and not m.get('strict_lifecycle'):
            require(plan.get('resolves'),'Cleanup task requires findings IDs'); require(set(plan['resolves'])<={f['id'] for f in cleanup_candidates(s,mid)},'Cleanup must use findings from this mission'); require(all(in_scope(s['findings'][fid]['path'],plan['scope']) and in_scope(s['findings'][fid]['path'],mission_scope(m)) for fid in plan['resolves']),'Cleanup findings outside task/mission scope')
        if phase=='deadcode': require(m.get('strict_lifecycle'),'Dead-code phase requires new mission policy')
        if phase=='final':
            done={t.get('ticket') for t in s['tasks'].values() if t.get('mission')==mid and t['status']=='COMMITTED'}; require({x['id'] for x in m['plan']['tasks']}<=done,'Approved mission tickets remain'); require(ticket_contract(m['plan']['final'])==ticket_contract(plan),'Final task must match approved integration contract')
        i=f"{mid}-T{m['next_task']:03}"; m['next_task']+=1; m['status']='ACTIVE'
        require(phase!='final' or not cleanup_candidates(s,mid),'Mission cleanup pending before final task')
    else: require(phase=='implementation','Cleanup/final require a mission'); i=f"TOR{s['next_tor']:03}"; s['next_tor']+=1
    allowed={'title','scope','acceptance','implementer','checks','ticket','sensitive','resolves','notes','dependencies_approved','change_budget','test_removals','steps','budget_rationale','change_kind','verification_tools'}
    require(not (set(plan)-allowed),'Unknown task plan fields: '+str(set(plan)-allowed))
    plan_approval=None
    if s['version']==2:
        from .planning_v2 import detailed,check_mission,tor_approval
        detailed(plan)
        if mid and phase in {'implementation','final'}: check_mission(s['missions'][mid])
        else: plan_approval=tor_approval(plan,owner_approved)
    from .guard import budget
    budget(plan)
    from .guard import removal_policy
    removal_policy(plan)
    s['tasks'][i]={**plan,'id':i,'type':'MISSION' if mid else 'TOR','mission':mid,'phase':phase,'status':'ACTIVE','base':git(root,'rev-parse','HEAD').decode().strip(),'created':now(),'reviews':[],'verification':None,'override':None,'recovery':None,'graph':None,'baseline':None}
    if s['version']==2 and (not mid or s['missions'][mid].get('strict_lifecycle')): s['tasks'][i]['strict_lifecycle']=True
    if s['version']==2:
        s['tasks'][i]['review_policy']='progress-v1'
        version=(root/'workflow/VERSION').read_text().strip()
        if supports(version,'unified'): s['tasks'][i]['engineering_policy']='unified-v1'
        if supports(version,'evidence-first'): s['tasks'][i]['evidence_first']=True
        if supports(version,'adaptive'): s['tasks'][i]['adaptive_policy']='adaptive-v1'
        if supports(version,'lean'):
            from .lean_planning import validate_task
            validate_task(plan,implementation=phase=='implementation' and mid is not None)
            s['tasks'][i]['lean_records']=True
    if plan_approval: s['tasks'][i]['plan_approval']=plan_approval
    return i

def baseline(root,s,i):
    t=task(s,i); snap=current(root,t); require(not snap['paths'],'Baseline must precede application edits'); t['baseline']=execute_checks(root,t,i,'baseline'); return t['baseline']

def execute_checks(root,t,i,label,incremental=False,fresh=False,only=None,preliminary=None):
    from . import evidence as ev
    snap=current(root,t); manifest=ev.manifest(root); inputs=ev.digest(manifest); env=ev.environment(root,t['checks'])
    from . import incremental as inc
    use_incremental=incremental and label=='verify' and t.get('phase')!='final' and not only
    import uuid
    results=[]; directory=safe(root,'.work/evidence/'+i+'/'+label+'/'+uuid.uuid4().hex); directory.mkdir(parents=True,exist_ok=False)
    for idx,c in enumerate(t['checks']):
        if only and c['name'] not in only: continue
        key=inc.fingerprint(root,c,manifest) if use_incremental or (incremental and only) else None
        cached=inc.cached_row(root,t,c,key) if key and not fresh else None
        if cached is not None:
            results.append(cached); continue
        # Plan commands are explicitly approved by user; shell=False, no implicit download.
        cwd=safe(root,c.get('cwd','.')); require(not protected(c.get('cwd','.')),'Protected check cwd')
        from .commands import execute
        outcome,data=execute(c['argv'],cwd,c.get('timeout',900)); code=outcome['returncode']; status=outcome['status']
        log=directory/f'{idx:02}.log'; log.write_bytes(data)
        fingerprint=hashlib.sha256(data).hexdigest()
        base=t.get('baseline') or {}
        if label=='verify' and status=='FAIL' and base.get('diff',{}).get('base')==snap['base'] and not base.get('diff',{}).get('paths') and base.get('checks_hash')==ev.digest(t['checks']) and ev.verify_logs(root,base):
            if any(x.get('name')==c['name'] and x.get('status')=='FAIL' and x.get('sha256')==fingerprint and x.get('returncode')==code for x in base['results']): status='BASELINE_FAILURE'
        results.append({'name':c['name'],'argv':c['argv'],'status':status,'returncode':code,'required':c.get('required',True),'log':str(log.relative_to(root)),'sha256':fingerprint,'seconds':outcome['seconds']})
        if incremental:
            results[-1]['execution']='EXECUTED'
            results[-1]['cache_status']='FRESH_REQUESTED' if fresh else ('NO_APPROVED_INPUT_POLICY' if not c.get('cache_inputs') else ('NO_VALID_PRIOR_PASS' if key else 'INPUTS_UNPROVEN'))
            # Record a reusable fingerprint only if the command left its declared inputs unchanged.
            if key and key==inc.fingerprint(root,c,manifest):
                if inc.kind(c)=='flutter-apk':
                    artifact=inc.artifact_hash(root,c)
                    if status!='PASS': results[-1]['input_fingerprint']=key
                    elif artifact: results[-1].update(input_fingerprint=key,artifact_hash=artifact)
                else: results[-1]['input_fingerprint']=key
    require(current(root,t)==snap,'Verification changed application files; rerun after resolving')
    require(inputs==ev.digest(ev.manifest(root)),'Application inputs changed during verification')
    v={'diff':snap,'results':results,'at':now(),'checks_hash':ev.digest(t['checks']),'input_hash':inputs,'environment_hash':env}
    if incremental:
        v['incremental_version']=inc.VERSION
        v['reused_checks']=sum(r.get('execution')=='REUSED' for r in results)
        v['executed_checks']=len(results)-v['reused_checks']
    if preliminary is not None:
        require(preliminary['request']['input_hash']==inputs and preliminary['request']['diff_hash']==snap['hash'],'Candidate changed after preliminary review')
        v['preflight']=preliminary
    if only: v['diagnostic_only']=True
    v['record_hash']=ev.digest(v)
    if only: atomic(directory/'record.json',v)
    if use_incremental and v['reused_checks']:
        require(inc.local_valid(root,t,v),'Reused inputs changed during verification; run verify --fresh')
    return v

def verify(root,s,i,reuse=False,fresh=False,only=None):
    from . import evidence as ev
    t=task(s,i); snap=current(root,t); require(snap['paths'] or no_change_allowed(t),'No application changes')
    from .guard import enforce
    report=enforce(root,t,snap)
    if not only: t['implementation_guard']=report
    v=t.get('verification') or {}
    modern=t.get('adaptive_policy')=='adaptive-v1' and (root/'workflow/VERSION').is_file() and supports((root/'workflow/VERSION').read_text().strip(),'incremental')
    if only:
        require(modern and set(only)<={c['name'] for c in t['checks']},'Diagnostic check must be in approved contract')
        return execute_checks(root,t,i,'diagnostic',incremental=True,fresh=True,only=only)
    from . import preflight
    preliminary=preflight.require_current(root,s,t) if preflight.enabled(root,t) else None
    if not modern and not fresh and reuse and verification_ok(t,snap) and ev.verify_logs(root,v) and v.get('input_hash')==ev.digest(ev.manifest(root)) and v.get('environment_hash')==ev.environment(root,t['checks']) and all(x['status']=='PASS' for x in v['results']):
        return {**v,'cache':'REUSED_IDENTICAL_INPUTS'}
    from . import adaptive
    if adaptive.enabled(t): adaptive.verification_available(t)
    t['verification']=execute_checks(root,t,i,'verify',incremental=modern,fresh=fresh,preliminary=preliminary)
    if adaptive.enabled(t): t.setdefault('verification_history',[]).append(t['verification'])
    from .review_policy import blocked,progress_policy
    t['status']='BLOCKED' if (progress_policy(t) and blocked(t)) or (adaptive.enabled(t) and adaptive.verification_state(t)['blocked']) else 'ACTIVE'; return t['verification']

def verification_ok(t,snap):
    from .evidence import verification_record_valid
    return verification_record_valid(t,t.get('verification'),snap)

def finding(s,i,f):
    require(f.get('classification') in {'BLOCKING','NON_BLOCKING'},'Invalid classification'); require(all(isinstance(f.get(k),str) and f[k].strip() for k in ('path','description','evidence','fix')),'Finding requires path, description, evidence, fix'); require(not protected(f['path']) and not P(f['path']).is_absolute() and '..' not in P(f['path']).parts,'Protected or invalid finding path')
    key='F-'+hashlib.sha256((((s['tasks'][i].get('mission') or i)+'\0') if s['tasks'][i].get('strict_lifecycle') else '').encode()+ (f['path']+'\0'+f['description']).encode()).hexdigest()[:16]; old=s['findings'].get(key,{}); row={**f,'id':key,'tasks':sorted(set(old.get('tasks',[])+[i])),'status':'OPEN','at':now(),'accepted_risk':False}
    if s['tasks'][i].get('strict_lifecycle'): row['was_non_blocking']=bool(old.get('was_non_blocking') or old.get('classification')=='NON_BLOCKING' or f['classification']=='NON_BLOCKING')
    s['findings'][key]=row; return key

def review(root,s,i,r):
    t=task(s,i); snap=current(root,t)
    if s['version']==2:
        from .review_policy import available,bind,check_coverage,verify_progress_claims,progress_policy
        available(t)
        if progress_policy(t): verify_progress_claims(root,t,r,snap)
        if r.get('result')=='PASS': check_coverage(bind(root,t,snap),r)
    require(r.get('diff_hash')==snap['hash'],'Review does not match current diff'); require(r.get('reviewer','').strip() and r['reviewer'].strip().casefold()!=t['implementer'].strip().casefold(),'Independent reviewer required'); require(r.get('session','').strip() and r['session'].strip().casefold()!=t['implementer'].strip().casefold(),'Independent session identifier required'); require(r.get('result') in {'PASS','NEEDS_FIXES','BLOCKED'} and r.get('summary','').strip(),'Review verdict and summary required')
    require(r['result']!='PASS' or snap['paths'] or no_change_allowed(t),'No application changes'); require(r['result']!='PASS' or (verification_ok(t,snap) and __import__('core.evidence',fromlist=['verify_logs']).verify_logs(root,t.get('verification'))),'Required verification not passed or evidence modified'); require(r['result']!='PASS' or r.get('acceptance')==t['acceptance'],'Reviewer must explicitly attest all acceptance criteria'); require(r['result']!='PASS' or not any(f.get('classification')=='BLOCKING' for f in r.get('findings',[])),'Blocking finding prevents PASS')
    if r['result']=='PASS':
        from .incremental import local_valid
        from .unified import review_valid, local_exception_logs
        require(local_valid(root,t,t['verification']),'Verification inputs or reused evidence changed; verify again')
        require(review_valid(t,r,t['verification']) and local_exception_logs(root,t,t['verification']),'Unified review requires all three role summaries and explicit independent evidence/finding for every check exception')
    from .evidence import valid_hash
    artifact=r.get('review_artifact') or {}
    require(valid_hash(artifact.get('sha256')) and artifact.get('path','').startswith(f'.work/evidence/{i}/reviews/'),'Review record must be preserved by the CLI')
    require(isinstance(r.get('review_payload'),str),'Imported independent review required')
    failures=[x for x in t['reviews'] if x['result']!='PASS']; repeated=len(failures)>=2 and failures[-1].get('root_cause') and failures[-1].get('root_cause')==failures[-2].get('root_cause')
    if repeated and t.get('review_policy')!='progress-v1': require(t.get('recovery') and t['recovery']['after_round']==len(t['reviews']),'Record a materially different recovery strategy before re-review')
    if r['result']=='NEEDS_FIXES': require(r.get('root_cause') and r.get('approach') and (any(f.get('classification')=='BLOCKING' for f in r.get('findings',[])) or (t.get('strict_lifecycle') and (not t.get('mission') or t.get('phase')!='implementation') and r.get('findings'))),'Failed review requires a blocking finding, root cause and approach')
    ids=[finding(s,i,f) for f in r.get('findings',[])];
    if r['result']=='PASS':
        from .guard import inspect, check_removal_review
        check_removal_review(inspect(root,t,snap),r)
        pending=[f for f in s['findings'].values() if i in f['tasks'] and f['status']=='OPEN' and f['classification']=='BLOCKING'];
        require(set(r.get('fixed_findings',[]))=={f['id'] for f in pending},'Explicitly verify resolution of prior blocking findings');
        # Resolution is finalized only when the approved diff is committed.
        t['blocking_resolutions']=[f['id'] for f in pending]
        from .mission_policy import review_pass
        if t.get('strict_lifecycle'): t['strict_resolutions']=review_pass(s,t,r)
        if t.get('strict_lifecycle') and (t.get('phase')=='deadcode' or (t.get('phase')=='final' and snap['paths'])):
            from .deadcode import local_valid
            require(local_valid(root,t),'Dead-code scan evidence changed or missing')
        required_resolutions=set(t.get('resolves',[])); require(required_resolutions<=set(r.get('verified_resolutions',[])),'Reviewer must verify planned cleanup findings');
        if required_resolutions:
            evidence=r.get('resolution_evidence',{}); require(isinstance(evidence,dict) and required_resolutions<=set(evidence) and all(isinstance(evidence[x],str) and evidence[x].strip() for x in required_resolutions),'Each resolved finding needs independent resolution evidence')
        require(t.get('graph') and (t['graph']['status']=='PASS' or t['graph'].get('manual_evidence')),'CGC evidence or documented manual fallback required')
        if t.get('sensitive'):
            from .evidence import bind_deep
            bind_deep(root,i,t,r,snap)
    r={**r,'at':now(),'findings_ids':ids,'diff':snap,'verification_hash':(t.get('verification') or {}).get('record_hash')}; t['reviews'].append(r); t['status']='BLOCKED' if r['result']=='BLOCKED' else 'ACTIVE'; t['override']=None
    if s['version']==2:
        from .review_policy import blocked
        if r['result']!='PASS' and blocked(t): t['status']='BLOCKED'
    return r

def approval(t,snap):
    from .evidence import valid_hash, deep_record_valid
    from .unified import enabled,review_valid
    o=t.get('override'); r=t['reviews'][-1] if t['reviews'] else {}
    if not enabled(t) and o and o.get('diff')==snap and isinstance(o.get('reason'),str) and o['reason'].strip() and o.get('authorization')=='owner explicit approval': return 'OVERRIDE_PASS'
    if (r.get('review_payload') and r.get('result')=='PASS' and r.get('diff')==snap and r.get('diff_hash')==snap['hash'] and r.get('acceptance')==t['acceptance'] and r.get('reviewer','').strip() and r['reviewer'].strip().casefold()!=t['implementer'].strip().casefold() and r.get('session','').strip() and r['session'].strip().casefold()!=t['implementer'].strip().casefold() and not any(f.get('classification')=='BLOCKING' for f in r.get('findings',[])) and (snap['paths'] or no_change_allowed(t)) and t.get('graph') and (t['graph'].get('status')=='PASS' or t['graph'].get('manual_evidence')) and valid_hash((r.get('review_artifact') or {}).get('sha256')) and r.get('verification_hash')==(t.get('verification') or {}).get('record_hash') and verification_ok(t,snap) and deep_record_valid(t,r,snap) and review_valid(t,r,t.get('verification') or {})):
        return 'PASS'
    return None

def complete(root,s,i):
    t=task(s,i); from .mission_policy import ready; ready(s,t); snap=current(root,t); a=__import__('core.evidence',fromlist=['local_approval']).local_approval(root,t,snap); require(a,'No valid review/override for current diff'); graph_integrity(root); t['status']='READY'; t['approval']=a; return a

def stage_and_commit(root,s,i,description=None,coauthor=None,subject=None):
    t=task(s,i); from .mission_policy import ready; ready(s,t); require(t['status']=='READY','Complete the task first'); snap=current(root,t); require(__import__('core.evidence',fromlist=['local_approval']).local_approval(root,t,snap)==t.get('approval'),'Approval stale or evidence changed')
    from .commit_message import build
    delivery={**t,**({'delivery_subject':subject} if subject is not None else {})}
    message=build(delivery,i,snap,description,coauthor)
    require(not any(protected(p) and not record_path(p) for p in paths(root,True)),'Unrelated protected files staged')
    graph_integrity(root)
    if snap['paths']: git(root,'add','-A','--',*snap['paths'])
    require(current(root,t,True)==snap,'Staged snapshot differs (filters/mode/partial staging); resolve explicitly')
    # Commit a final registry record without a circular dependency on its own commit SHA.
    previous=json.loads(json.dumps(s)); t.update(status='COMMITTED',delivery=snap,committed_at=now(),commit_message=message)
    if subject is not None: t['delivery_subject']=subject
    if t['approval']=='OVERRIDE_PASS':
        for f in s['findings'].values():
            if i in f['tasks'] and f['status']=='OPEN' and f['classification']=='BLOCKING': f['accepted_risk']=True
    if t['approval']=='PASS':
        for fid in t.get('blocking_resolutions',[]): s['findings'][fid].update(status='RESOLVED',resolved_by=i)
        if t.get('resolves'): resolve(root,s,i,t['resolves'])
        for fid in t.get('strict_resolutions',[]): s['findings'][fid].update(status='RESOLVED',resolved_by=i)
    if t.get('strict_lifecycle') and t.get('phase')=='final':
        from .mission_policy import close
        mid=t['mission']; close(s,mid); s['missions'][mid].update(status='CLOSED',closed_at=now())
    save(root,s)
    from .records import stage
    try:
        stage(root)
        git(root,'commit','--cleanup=verbatim','-m',message)
    except (subprocess.CalledProcessError,ValueError,OSError):
        # Restore prior state and remove new generated entries from the index.
        new_paths={p for p in paths(root,True) if record_path(p)}
        save(root,previous)
        for p in new_paths:
            if not (root/p).exists(): git(root,'add','-A','--',p,check=False)
        stage(root); raise
    result={'id':i,'commit':git(root,'rev-parse','HEAD').decode().strip(),'push':'NOT_RUN'}
    return result

def validate(s):
    require(s.get('version') in (1,2),'Unsupported registry version')
    require(len(active(s))<=1,'Multiple active tasks')
    for i,t in s['tasks'].items():
        require(re.fullmatch(r'(?:M\d{3,}-T\d{3,}|TOR\d{3,})',i),'Invalid task ID: '+i)
        require(t.get('id')==i and t.get('type')==('MISSION' if t.get('mission') else 'TOR') and t.get('phase') in ({'implementation','cleanup','deadcode','final'} if t.get('mission') else {'implementation'}),'Invalid task identity/type/phase')
        require(t['status'] in {'ACTIVE','READY','BLOCKED','COMMITTED','CANCELLED'},'Invalid status')
        from .adaptive import original,check_amendments,check_verification_history,enabled
        check_amendments(t)
        if enabled(t): check_verification_history(t)
        from .unified import validate_exceptions
        validate_exceptions(t)
        if t.get('mission'):
            require(t['mission'] in s['missions'],'Unknown mission')
            if t.get('phase')=='implementation':
                plan=s['missions'][t['mission']].get('plan') or {}
                approved=next((x for x in plan.get('tasks',[]) if x['id']==t.get('ticket')),None)
                require(approved and ticket_contract(approved)==ticket_contract(original(t)),'Task differs from approved mission contract: '+i)
            elif t.get('phase')=='final': require(ticket_contract(s['missions'][t['mission']]['plan']['final'])==ticket_contract(original(t)),'Final task differs from approved integration contract')
        from .guard import removal_policy
        removal_policy(t)
        if t['status']=='COMMITTED':
            require(t.get('approval') in {'PASS','OVERRIDE_PASS'} and t.get('delivery') and approval(t,t['delivery'])==t['approval'],'Missing or inconsistent delivery approval')
    if s['version']==2:
        from .planning_v2 import check_task,check_mission
        from .adaptive import check_mission_amendments
        for m in s['missions'].values():
            if m.get('plan_review'): check_mission(m)
            check_mission_amendments(m)
        for t in s['tasks'].values():
            if t.get('steps'): check_task(s,t)
    for f in s['findings'].values(): require(not protected(f['path']),'Protected finding')
    from .mission_policy import validate as strict_validate
    strict_validate(s)
    return {'status':'PASS','tasks':len(s['tasks']),'missions':len(s['missions'])}

def cleanup_candidates(s,mid):
    if s['missions'][mid].get('strict_lifecycle'):
        from .mission_policy import open_findings
        return open_findings(s,mid)
    return [f for f in s['findings'].values() if f['status']=='OPEN' and not any(s['tasks'][i].get('approval')=='OVERRIDE_PASS' and f['classification']=='BLOCKING' and s['tasks'][i]['status']=='COMMITTED' for i in f['tasks']) and any(s['tasks'][i].get('mission')==mid for i in f['tasks']) and f.get('mission_disposition',{}).get(mid)!='DEFERRED']

def resolve(root,s,i,ids):
    t=s['tasks'][i]; require(t['status']=='COMMITTED' and t.get('approval')=='PASS','Resolution requires independently approved committed task'); require(all(x in t.get('resolves',[]) for x in ids),'Finding was not in task plan')
    require(set(ids)<=set(t['reviews'][-1].get('verified_resolutions',[])),'Missing reviewer resolution evidence')
    for x in ids:
        f=s['findings'][x]; f['status']='RESOLVED'; f['resolved_by']=i

def manifest(root):
    return {p.relative_to(root/'workflow').as_posix():hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted((root/'workflow/codegraph').rglob('*')) if p.is_file() and '__pycache__' not in p.parts} | {'state.py':hashlib.sha256((root/'workflow/state.py').read_bytes()).hexdigest()}

def graph_integrity(root):
    expected=json.loads((root/'workflow/CGC_SHA256.json').read_text()); require(manifest(root)==expected,'CGC protected files differ from original archive')

def graph(root):
    graph_integrity(root)
    cmd=[sys.executable,str(root/'workflow/codegraph/code_tools.py'),'--root',str(root),'update']
    try: r=subprocess.run(cmd,cwd=root,capture_output=True,timeout=3600)
    except (OSError,subprocess.TimeoutExpired) as exc: return {'status':'UNAVAILABLE','output':str(exc)}
    return {'status':'PASS' if r.returncode==0 else 'UNAVAILABLE','output':(r.stdout+r.stderr).decode(errors='replace')[-6000:]}

def msg_is_task(message_file,root):
    from .commit_message import task_id
    return task_id(P(message_file).read_text(encoding='utf-8')) in load(root)['tasks']

def hook(root,message_file):
    staged=paths(root,True); app=[p for p in staged if not protected(p)]
    if not app and not msg_is_task(message_file,root):
        graph_integrity(root)
        from .maintenance import status as suspension_status
        suspended=suspension_status(root).get('status')=='SUSPENDED'
        require(not active(load(root)) or (suspended and all(protected(p) and not p.startswith('workflow/records/') for p in staged)), 'Do not commit unrelated metadata during an active application task'); return {'status':'PASS','note':'Metadata-only commit; no application review claimed'}
    require(all(not protected(p) or record_path(p) for p in staged),'Do not mix workflow maintenance with application changes')
    from .commit_message import task_id, validate as validate_message
    msg=P(message_file).read_text(encoding='utf-8'); i=task_id(msg); s=load(root); require(i in s['tasks'],'Commit requires a registered task ID'); t=s['tasks'][i]
    snap=current(root,t,True); require(t['status']=='COMMITTED' and t.get('delivery')==snap and __import__('core.evidence',fromlist=['local_approval']).local_approval(root,t,snap)==t.get('approval'),'Use work.py commit after approved review'); validate_message(msg,t,i,snap); from .records import at,check_tree
    require(at(root,'INDEX')==s,'Stage exact registry'); check_tree(root,'INDEX',s); graph_integrity(root); return {'status':'PASS'}
