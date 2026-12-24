"""New-plan gates. Legacy recorded contracts remain byte-compatible."""
from . import engine as e
from .evidence import digest

FIELDS=('steps','budget_rationale','change_kind','verification_tools')
KINDS={'feature','removal','rename','move','refactor','behavior','build','docs','integration','mixed'}


def detailed(ticket):
    e.require(ticket.get('change_kind') in KINDS,'Classify the change_kind')
    e.require(isinstance(ticket.get('budget_rationale'),str) and ticket['budget_rationale'].strip(),'Explain estimated files/lines/new/binary budget and splitting decision')
    e.require('change_budget' in ticket,'Explicit task-specific change_budget required')
    from .guard import budget
    budget(ticket)
    checks=ticket.get('checks'); e.require(isinstance(checks,list) and checks and all(isinstance(c,dict) and isinstance(c.get('name'),str) and c['name'].strip() and isinstance(c.get('argv'),list) and c['argv'] and all(isinstance(x,str) and x for x in c['argv']) and type(c.get('required',True)) is bool and not e.protected(c.get('cwd','.')) for c in checks),'Invalid detailed check commands')
    from .incremental import validate_policy
    for c in checks: validate_policy(c)
    e.require(any(c.get('required',True) for c in checks) and len({c['name'] for c in checks})==len(checks),'Required checks and unique check names are mandatory')
    e.require('*' not in ticket['scope'],'Use explicit affected paths or subsystem globs, not repository-wide wildcard')
    steps=ticket.get('steps'); e.require(isinstance(steps,list) and steps,'Detailed implementation steps required')
    for step in steps:
        e.require(isinstance(step,dict) and set(step)=={'action','files','verification','expected'},'Step requires action, files, verification and expected result')
        e.require(all(isinstance(step[k],str) and step[k].strip() for k in ('action','verification','expected')),'Step text required')
        e.require(isinstance(step['files'],list) and all(isinstance(p,str) and not e.protected(p) and not any(x in p for x in '*?[]\\') and not e.P(p).is_absolute() and '..' not in e.P(p).parts and e.in_scope(p,ticket['scope']) for p in step['files']),'Step files must be in approved scope')


def mission_review(plan,record,owner_approved,adaptive=False):
    e.require(owner_approved is True,'Explicit owner approval required')
    e.require(all(isinstance(plan.get(k),str) and plan[k].strip() for k in ('spec','plan')) and isinstance(plan.get('decisions'),list),'Written spec, plan and decisions list required')
    for t in [*plan['tasks'],plan['final']]: detailed(t)
    if plan.get('lean_planning') is True:
        from .lean_planning import validate
        validate(plan)
    e.require(isinstance(plan.get('planner'),str) and plan['planner'].strip(),'Identify the planner')
    e.require(isinstance(record,dict) and record.get('plan_hash')==digest(plan),'Independent plan review must bind exact plan hash')
    e.require(all(isinstance(record.get(k),str) and record[k].strip() for k in ('reviewer','session','summary')),'Independent reviewer/session/summary required')
    e.require(record['reviewer'].casefold().strip()!=plan['planner'].casefold().strip() and record['session'].casefold().strip()!=plan['planner'].casefold().strip(),'Independent planning review required')
    e.require(record.get('result')=='PASS' and record.get('findings')==[],'Resolve all plan-review findings before approval')
    required={'requirements','scope','dependencies','architecture','testability','risk','budget','steps','integration'}
    checks=record.get('coverage'); extra={'granularity','simplicity'}
    if plan.get('lean_planning') is True:
        extra|={'verification_cost','policy'}
        e.require(extra<=set(checks or {}),'Lean review requires simplicity, granularity, verification cost and policy evidence')
    e.require(isinstance(checks,dict) and required<=set(checks)<=required|extra and (not adaptive or extra<=set(checks)) and all(isinstance(x,str) and x.strip() for x in checks.values()),'Planning review must document each coverage area, including granularity and simplicity for adaptive plans')
    return {**record,'owner_approved':True,'at':e.now(),**({'adaptive_review':True} if adaptive else {})}


def tor_approval(plan,owner_approved):
    detailed(plan); e.require(owner_approved is True,'Explicit owner approval for TOR required')
    return {'owner_approved':True,'plan_hash':digest(plan),'fields':sorted(plan),'at':e.now()}


def check_mission(m):
    if m.get('lean_policy')=='lean-v1': e.require(m['plan'].get('lean_planning') is True,'New mission requires lean planning policy')
    record=m.get('plan_review') or {}
    # Validate the recorded attestation without changing its original timestamp.
    e.require(record.get('owner_approved') is True and record.get('at'),'Missing owner-approved plan review')
    mission_review(m['plan'],record,True,adaptive=bool(record.get('adaptive_review')))


def check_task(state,t):
    detailed(t)
    if t.get('lean_records'):
        from .lean_planning import validate_task
        validate_task(t,implementation=bool(t.get('mission') and t.get('phase')=='implementation'))
    if t.get('mission') and t.get('phase') in {'implementation','final'}:
        check_mission(state['missions'][t['mission']])
    else:
        approval=t.get('plan_approval') or {}
        # Reconstruct the exact task plan from the originally accepted field set.
        keys=approval.get('fields')
        e.require(approval.get('owner_approved') is True and approval.get('at') and isinstance(keys,list) and set(keys)<=set(t),'Missing owner-approved task plan')
        plan={k:t[k] for k in keys}; e.require(approval.get('plan_hash')==digest(plan),'Task plan approval hash differs')
    from .review_policy import check_history
    check_history(t)
    if t.get('review_policy')=='progress-v1':
        from .attestation import check_progress_review_history
        check_progress_review_history(t)
