"""Lean plan normalization and local planning recovery. No external runtime.
The review gate enforces structured policy; prose and tool detection are conservative heuristics.
"""
import copy, json, re
from pathlib import PurePosixPath
from . import engine as e
from .evidence import digest

POLICY_CONFLICT = re.compile(r'\b(?:no\s+non[- ]?blocking findings\s+(?:in|for|on)\s+(?:each|every|all|any)\s+(?:implementation\s+)?(?:ticket|task)s?|zero\s+(?:open\s+)?(?:non[- ]?blocking\s+)?findings\s+(?:in|for|on)\s+(?:each|every|all|any)\s+(?:implementation\s+)?(?:ticket|task)s?|all\s+(?:review\s+)?findings\s+must\s+be\s+(?:fixed|resolved)\s+before\s+(?:each|every|any)\s+(?:ticket|task))\b', re.I)
SCRIPT_EXT={'.py','.sh','.bash','.ps1','.cmd','.bat','.js','.mjs','.ts','.rb','.pl'}

def normalize(plan):
    """Expand shared named check profiles before hashing/approval; no command execution."""
    e.require(isinstance(plan,dict),'Plan must be a JSON object')
    if 'verification_profiles' not in plan: return plan
    p=copy.deepcopy(plan); profiles=p.pop('verification_profiles')
    e.require(p.get('lean_planning') is True and isinstance(profiles,dict) and profiles,'Profiles require lean planning and a nonempty object')
    e.require(all(isinstance(k,str) and k.strip() and isinstance(v,list) and v and all(isinstance(x,dict) for x in v) for k,v in profiles.items()),'Each verification profile is a named nonempty list of check commands')
    used=set()
    for t in [*p.get('tasks',[]),p.get('final',{})]:
        checks=t.get('checks',[]); e.require(isinstance(checks,list),'Checks must be a list'); out=[]
        for c in checks:
            if isinstance(c,str):
                e.require(c in profiles,'Unknown verification profile: '+c); used.add(c); out.extend(copy.deepcopy(profiles[c]))
            else:
                e.require(isinstance(c,dict),'Expected check or profile name'); out.append(c)
        t['checks']=out
    e.require(used==set(profiles),'Remove unused verification profiles')
    return p

def strings(x):
    if isinstance(x,str): yield x
    elif isinstance(x,list):
        for v in x: yield from strings(v)
    elif isinstance(x,dict):
        for v in x.values(): yield from strings(v)

def no_conflicts(x):
    e.require(not any(POLICY_CONFLICT.search(s) for s in strings(x)), 'Plan must not prohibit implementation non-blockers; use mandatory Findings Cleanup')

def validate_tools(t):
    rows=t.get('verification_tools',[]); e.require(isinstance(rows,list),'verification_tools must be a list')
    seen=set()
    for row in rows:
        e.require(isinstance(row,dict) and set(row)=={'path','reason','owner_approved'},'Tool exception needs exact path, necessity reason, explicit owner approval')
        p=row['path']; e.require(isinstance(p,str) and p and not any(c in p for c in '*?[]\\') and not PurePosixPath(p).is_absolute() and '..' not in PurePosixPath(p).parts and str(PurePosixPath(p))==p and not e.protected(p) and e.in_scope(p,t['scope']),'Tool exception must name an exact in-scope path')
        e.require(row['owner_approved'] is True and isinstance(row['reason'],str) and row['reason'].strip() and p not in seen,'Tool exception needs a unique path and actual owner permission'); seen.add(p)

def validate_task(t,implementation=False):
    validate_tools(t)
    if implementation:
        no_conflicts({k:t[k] for k in ('acceptance','steps','notes') if k in t})
        e.require(not any(re.fullmatch(r'\s*(?:no|zero)\s+(?:open\s+)?(?:non[- ]?blocking\s+)?(?:review\s+)?findings[.!]?\s*',s,re.I) for s in t.get('acceptance',[])),'Implementation acceptance must not impose zero review findings')
    checks=t.get('checks',[]); signatures=[]
    for c in checks:
        e.require(isinstance(c,dict),'Expanded check object required')
        signatures.append(digest({'argv':c.get('argv'),'cwd':c.get('cwd','.')}))
    e.require(len(signatures)==len(set(signatures)),'Do not repeat an identical command inside one ticket; merge check obligations')

def validate(plan):
    from .planning_v2 import detailed
    e.require(plan.get('lean_planning') is True,'Lean plan marker is required')
    e.require(set(plan)<= {'lean_planning','spec','plan','decisions','tasks','final','planner'},'Unknown lean mission fields (expand profiles first)')
    e.require(isinstance(plan.get('tasks'),list) and plan['tasks'],'At least one implementation ticket required')
    e.require(all(isinstance(plan.get(k),str) and plan[k].strip() for k in ('spec','plan','planner')) and isinstance(plan.get('decisions'),list),'Spec, sequence, planner and decisions list required')
    no_conflicts([plan.get('spec'),plan.get('plan'),plan.get('decisions')])
    done=set()
    for t in plan['tasks']:
        e.validate_ticket(t); detailed(t); validate_task(t,True)
        e.require(t['id'] not in done and isinstance(t.get('depends_on',[]),list) and set(t.get('depends_on',[]))<=done,'Ticket IDs must be unique and dependencies ordered'); done.add(t['id'])
    e.validate_ticket({'id':'final',**plan['final']}); detailed(plan['final']); validate_task(plan['final'])

def report(plan):
    validate(plan)
    from collections import Counter
    ts=[*plan['tasks'],plan['final']]; repeated=Counter(digest({'argv':c['argv'],'cwd':c.get('cwd','.')}) for t in ts for c in t['checks'])
    # Advisory only: semantic granularity and appropriateness are independent review responsibilities.
    return {'status':'PASS','implementation_tickets':len(ts)-1,'mandatory_finishing_tasks':3,'check_invocations':sum(repeated.values()),'unique_commands':len(repeated),'repeated_commands':[{ 'argv':c['argv'],'cwd':c.get('cwd','.'),'tickets':repeated[digest({'argv':c['argv'],'cwd':c.get('cwd','.')})]} for c in {digest({'argv':c['argv'],'cwd':c.get('cwd','.') }):c for t in ts for c in t['checks']}.values() if repeated[digest({'argv':c['argv'],'cwd':c.get('cwd','.')})]>1], 'ticket_metrics':[{'id':t.get('id','final'),'scope_entries':len(t['scope']),'step_file_hints':sum(len(s['files']) for s in t['steps']),'bytes':len(json.dumps(t,ensure_ascii=False).encode()),'approved_verification_tools':len(t.get('verification_tools',[]))} for t in ts], 'note':'Repeated checks may be necessary; reviewer must justify scope and cost. No automatic semantic merge or arbitrary size limit.'}

def new_tool(p,t):
    path=PurePosixPath(p); stem=path.stem.lower()
    if path.suffix.lower() not in SCRIPT_EXT: return False
    if any(part.lower() in {'scripts','tools','ci','bin'} for part in path.parts[:-1]) and re.match(r'^(?:check|verify|validate|audit|lint|scan)(?:[_-]|$)',stem): return True
    for c in t.get('checks',[]):
        for arg in c.get('argv',[]):
            if not isinstance(arg,str) or arg.startswith('-'): continue
            q=PurePosixPath(c.get('cwd','.'),arg).as_posix()
            if q==p or arg==p: return True
    return False

# Planning failures live in ignored .work. Same finding ID is never novel progress after reopening.
def ledger(root,i):
    e.require(isinstance(i,str) and re.fullmatch(r'M\d{3,}',i),'Invalid mission ID')
    p=e.safe(root,'.work/planning/'+i+'/progress.json')
    return p,json.loads(p.read_bytes()) if p.is_file() else {'rounds':[],'recoveries':[],'restarts':[]}

def progress_state(data):
    rounds=data['rounds']; start=data['restarts'][-1]['after_round'] if data['restarts'] else 0
    stalls=0; resolved=set(); previous=set()
    for n,r in enumerate(rounds,1):
        current={f['id'] for f in r['findings']}; new=(previous-current)-resolved
        if n>start: stalls=0 if new or r['result']=='PASS' else stalls+1
        resolved|=previous-current; previous=current
    last_progress=max([0,start,*[n for n,r in enumerate(rounds,1) if r.get('novel_resolutions') or r['result']=='PASS']])
    rec=[r for r in data['recoveries'] if r['after_round']>=last_progress and r['after_round']>start]
    used=sum(r['after_round']<len(rounds) for r in rec)
    blocked=(stalls>=2 and used>=2) or (len(rounds)>start and rounds[-1]['result']=='BLOCKED')
    need=stalls>=2 and not blocked and not any(r['after_round']==len(rounds) for r in rec)
    return {'rounds':len(rounds),'stalled_rounds':stalls,'recovery_required':need,'blocked':blocked,'strategies_since_progress':used}

def review_round(plan,record):
    e.require(isinstance(record,dict) and record.get('plan_hash')==digest(plan),'Planning round must bind exact expanded plan')
    e.require(all(isinstance(record.get(k),str) and record[k].strip() for k in ('reviewer','session','summary')) and record['reviewer'].strip().casefold()!=plan.get('planner','').strip().casefold() and record['session'].strip().casefold()!=plan.get('planner','').strip().casefold(),'Independent planner/reviewer identities required')
    e.require(record.get('result') in {'PASS','NEEDS_FIXES','BLOCKED'} and isinstance(record.get('findings'),list),'Invalid planning round')
    for f in record['findings']:
        e.require(isinstance(f,dict) and all(isinstance(f.get(k),str) and f[k].strip() for k in ('id','description','evidence')),'Planning findings require stable id, description, evidence')
    e.require(len({f['id'] for f in record['findings']})==len(record['findings']),'Duplicate planning finding ID')
    e.require((record['result']=='PASS')==(not record['findings']),'PASS requires zero planning findings; failing review needs a finding')
    if record['result']=='PASS':
        from .planning_v2 import mission_review
        mission_review(plan,record,True,adaptive=True)

def approval_allowed(root,i,plan,review):
    _,data=ledger(root,i); status=progress_state(data)
    e.require(not status['blocked'] and not status['recovery_required'],'Planning recovery/restart required before approval')
    if data['rounds']:
        # A new independently reviewed exact PASS can be recorded as part of approval.
        latest=data['rounds'][-1]
        if latest['result']=='PASS': e.require(latest['plan_hash']==digest(plan) and latest['review_hash']==digest(review),'Approval differs from recorded PASS')
        else: e.require(not any(r['plan_hash']==digest(plan) and r['result']!='PASS' for r in data['rounds']) or review.get('result')=='PASS','Fresh independent PASS required')
    review_round(plan,review)

def progress(root,i,action,plan=None,record=None,reason=None,approved=False):
    p,data=ledger(root,i); state=progress_state(data)
    if action=='status': return state
    if action=='restart':
        e.require(state['blocked'] and approved is True and isinstance(reason,str) and reason.strip(),'Blocked planning and explicit owner reason required')
        data['restarts'].append({'after_round':len(data['rounds']),'reason':reason,'at':e.now()})
    elif action=='recovery':
        e.require(state['recovery_required'] and isinstance(record,dict),'Planning recovery not currently required')
        e.require(all(isinstance(record.get(k),str) and record[k].strip() for k in ('diagnosis','strategy','verification')),'Record diagnosis, a different strategy, and independent verification approach')
        e.require(record['strategy'].strip().casefold() not in {x['strategy'].strip().casefold() for x in data['recoveries']},'Do not repeat failed planning strategy')
        data['recoveries'].append({**record,'after_round':len(data['rounds']),'at':e.now()})
    elif action=='round':
        e.require(not state['blocked'] and not state['recovery_required'],'Planning recovery/restart required')
        e.require(isinstance(plan,dict),'Supply plan for exact review binding'); review_round(plan,record)
        previous={f['id'] for f in data['rounds'][-1]['findings']} if data['rounds'] else set()
        current={f['id'] for f in record['findings']}; prior={fid for r in data['rounds'] for fid in r.get('novel_resolutions',[])}
        e.require(not any(r['review_hash']==digest(record) for r in data['rounds']),'Duplicate planning review')
        data['rounds'].append({**record,'review_hash':digest(record),'novel_resolutions':sorted((previous-current)-prior),'at':e.now()})
    else: raise ValueError('Unknown planning progress action')
    e.atomic(p,data); return progress_state(data)
