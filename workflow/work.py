#!/usr/bin/env python3
"""Sistrum portable workflow v2.0.0 — local CLI; all skills embedded."""
import argparse,json,sys,subprocess
from pathlib import Path
from core import engine as e

def read(p): return json.loads(Path(p).read_text(encoding='utf-8'))
def parser():
    p=argparse.ArgumentParser(description=__doc__); p.add_argument('--root',type=Path,default=Path(__file__).resolve().parents[1]); sub=p.add_subparsers(dest='cmd',required=True)
    def add(name): return sub.add_parser(name)
    x=add('context'); x.add_argument('--stage',choices=['planning','implementation','verification','review','deep-review','recovery','health','maintenance'],default='implementation'); x.add_argument('--task'); x.add_argument('--max-bytes',type=int,default=12000); x.add_argument('--reference'); x.add_argument('--planning-kind',choices=['auto','tor','mission'],default='auto'); x.add_argument('--role',choices=['recon','hunter','skeptic','referee','architecture','functional','agent','strategy','resume','brainstorming','decomposition','writing','plan-review','tdd','contract'])
    x=add('telemetry'); x.add_argument('--task')
    x=add('guard'); x.add_argument('id')
    x=add('guard-approve'); x.add_argument('id'); x.add_argument('--reason',required=True); x.add_argument('--owner-approved',action='store_true')
    add('project-profile')
    add('workflow-audit')
    x=add('measure'); x.add_argument('--plan',required=True); x.add_argument('--owner-approved',action='store_true')
    x=add('semantic-audit'); x.add_argument('--path',action='append',default=[]); x.add_argument('--lang',nargs='+',default=[]); x.add_argument('--kind',choices=['all','code','tests'],default='all'); x.add_argument('--review')
    x=add('setup'); x.add_argument('--offline',action='store_true')
    x=add('runtime'); x.add_argument('action',choices=['status','catalog'])
    for n in ['triage','debt']:
        x=add(n); x.add_argument('--path',action='append',default=[])
    x=add('dependencies'); x.add_argument('--path',action='append',default=[])
    x=add('review-analysis'); x.add_argument('id')
    x=add('bug-evidence'); x.add_argument('id'); x.add_argument('--hunter',required=True); x.add_argument('--skeptic',required=True); x.add_argument('--referee',required=True)
    for n in ['status','doctor','history','graph','health','audit','refactor','memory','validate','workflow-maintenance']:
        x=add(n)
        if n=='graph': x.add_argument('--task'); x.add_argument('--manual-evidence')
        if n in ['health','audit','refactor']: x.add_argument('--path',action='append',default=[]); x.add_argument('--lang',nargs='+',default=[]); x.add_argument('--scan',action='store_true'); x.add_argument('--backlog-only',action='store_true'); x.add_argument('--assessment'); x.add_argument('--checks'); x.add_argument('--kind',default='all',choices=['all','code','dead-code','optimization','simplifier','tests','gaps']); x.add_argument('--level',choices=['quick','full','deep'],default='full'); x.add_argument('--coverage-report',action='append',default=[]); x.add_argument('--junit-report',action='append',default=[]); x.add_argument('--mutation-report',action='append',default=[]); x.add_argument('--benchmark-report',action='append',default=[])
        if n=='memory': x.add_argument('--add')
        if n in {'status','history'}: x.add_argument('--full',action='store_true')
        if n=='history': x.add_argument('--task')
        if n=='validate': x.add_argument('--base'); x.add_argument('--history',action='store_true'); x.add_argument('--head',default='HEAD')
    x=add('records'); a=x.add_subparsers(dest='action',required=True)
    a.add_parser('stage'); a.add_parser('collect'); a.add_parser('recover'); y=a.add_parser('migrate'); y.add_argument('--include-raw-evidence',action='store_true')
    x=add('plan-hash'); x.add_argument('--plan',required=True)
    x=add('plan-check'); x.add_argument('--plan',required=True)
    x=add('planning-progress'); x.add_argument('id'); x.add_argument('action',choices=['status','round','recovery','restart']); x.add_argument('--plan'); x.add_argument('--record'); x.add_argument('--reason'); x.add_argument('--owner-approved',action='store_true')
    x=add('mission'); a=x.add_subparsers(dest='action',required=True); y=a.add_parser('new'); y.add_argument('--title',required=True)
    y=a.add_parser('approve'); y.add_argument('id'); y.add_argument('--plan',required=True); y.add_argument('--review'); y.add_argument('--owner-approved',action='store_true')
    for n in ['status','close']:
        y=a.add_parser(n); y.add_argument('id')
    for n in ['amend','merge','cancel','cancel-ticket']:
        y=a.add_parser(n); y.add_argument('id'); y.add_argument('--reason',required=True); y.add_argument('--owner-approved',action='store_true')
        if n!='cancel': y.add_argument('--plan',required=True); y.add_argument('--review',required=True)
        if n=='merge': y.add_argument('--tickets',nargs='+',required=True)
        if n=='cancel-ticket': y.add_argument('--ticket',required=True)
    x=add('task'); a=x.add_subparsers(dest='action',required=True); y=a.add_parser('reserve'); y.add_argument('--plan',required=True); y.add_argument('--mission',required=True); y.add_argument('--phase',choices=['implementation','cleanup','deadcode','final'],default='implementation'); y.add_argument('--owner-approved',action='store_true')
    for n in ['complete','cancel','override','revoke','recovery']:
        y=a.add_parser(n); y.add_argument('id')
        if n in ['cancel','override']: y.add_argument('--reason',required=True)
        if n in {'override','cancel'}: y.add_argument('--owner-approved',action='store_true')
        if n=='recovery': y.add_argument('--record',required=True); y.add_argument('--stage',choices=['review','verification'],default='review')
    y=a.add_parser('waive-check'); y.add_argument('id'); y.add_argument('--check',required=True); y.add_argument('--classification',choices=['flaky','preexisting','legacy-only'],required=True); y.add_argument('--reason',required=True); y.add_argument('--evidence',required=True); y.add_argument('--owner-approved',action='store_true')
    for n in ['amend','reassign','restart-verification']:
        y=a.add_parser(n); y.add_argument('id'); y.add_argument('--reason',required=True); y.add_argument('--owner-approved',action='store_true')
        if n=='amend': y.add_argument('--plan',required=True)
        if n=='reassign': y.add_argument('--implementer',required=True)
    y=a.add_parser('extend-review'); y.add_argument('id'); y.add_argument('--rounds',type=int,required=True); y.add_argument('--reason',required=True); y.add_argument('--owner-approved',action='store_true')
    x=add('maintenance'); a=x.add_subparsers(dest='action',required=True); a.add_parser('status')
    for n in ['suspend','resume']:
        y=a.add_parser(n); y.add_argument('--reason',required=True); y.add_argument('--owner-approved',action='store_true')
    x=add('tor'); x.add_argument('--plan',required=True); x.add_argument('--owner-approved',action='store_true')
    x=add('health-promote'); x.add_argument('candidate'); x.add_argument('--plan',required=True); x.add_argument('--owner-approved',action='store_true')
    x=add('health-rebaseline'); x.add_argument('--reason',required=True)
    for n in ['baseline','verify','review','resume','commit','push','deadcode-scan']:
        x=add(n); x.add_argument('id')
        if n=='review':
            group=x.add_mutually_exclusive_group(); group.add_argument('--record'); group.add_argument('--chunk'); group.add_argument('--preflight',action='store_true'); group.add_argument('--preflight-record'); x.add_argument('--preview',action='store_true',help='Read-only draft code review while verification runs; cannot import a verdict')
        if n=='verify':
            x.add_argument('--reuse',action='store_true',help='Reuse eligible evidence (automatic for approved scoped inputs)')
            x.add_argument('--fresh',action='store_true',help='Run every approved check afresh')
            x.add_argument('--only',action='append',help='Diagnostic only: run named approved check; cannot authorize delivery')
        if n=='deadcode-scan': x.add_argument('--full',action='store_true')
        if n=='commit':
            d=x.add_mutually_exclusive_group(required=True); d.add_argument('--description'); d.add_argument('--description-file'); x.add_argument('--co-author'); x.add_argument('--subject',help='Conventional delivery subject; task contract stays unchanged')
    x=add('findings'); a=x.add_subparsers(dest='action',required=True); a.add_parser('list'); y=a.add_parser('defer'); y.add_argument('id'); y.add_argument('--mission',required=True); y.add_argument('--reason',required=True); y=a.add_parser('resolve'); y.add_argument('id'); y.add_argument('--task',required=True)
    x=add('hook'); x.add_argument('name',choices=['commit-msg','pre-commit','pre-push']); x.add_argument('message_file',nargs='?')
    return p

def review_packet(root,s,t,a):
    from core import review_policy
    snap=e.current(root,t); chunks=review_policy.bind(root,t,snap) if s['version']==2 else []
    selected=None
    if a.chunk:
        selected=next((x for x in chunks if x['id']==a.chunk),None); e.require(selected is not None,'Unknown chunk for this diff')
    paths=selected['paths'] if selected else [] if chunks else snap['paths']
    from core.mission_policy import deadcode_request
    from core.unified import review_delta, exceptions
    extra={'deadcode_request':deadcode_request(s,t),'deadcode_scan':t.get('deadcode_scan')} if t.get('phase')=='deadcode' or (t.get('phase')=='final' and t.get('strict_lifecycle') and snap['paths']) else {}
    result={**extra,'id':a.id,'task':__import__('core.router',fromlist=['task_view']).task_view(t),'guard':__import__('core.guard',fromlist=['inspect']).inspect(root,t,snap),'request':__import__('core.attestation',fromlist=['request']).request(t,a.id,snap),'diff_hash':snap['hash'],'files':paths,'total_files':len(snap['paths']),'chunks':chunks if not selected else [],'chunk':selected,'review_limit':review_policy.limit(t) if s['version']==2 else None,'review_progress':review_policy.status(t) if s['version']==2 else None,'diff':e.git(root,'--literal-pathspecs','diff','HEAD','--',*paths).decode(errors='replace') if paths else '', 'untracked':[p for p in paths if not e.git(root,'--literal-pathspecs','ls-files','--',p)],'context':__import__('core.router',fromlist=['packet']).packet(root,'review',t,a.id),'instruction':'Independent reviewer: read-only session. For chunked tasks use work review ID --chunk Cxxx, inspect every old/deleted/new file and logs, submit exact chunk coverage plus integration review; never infer PASS from the packet alone. Copy exact request into review JSON.'}
    result['review_delta']=review_delta(root,t,snap)
    result['check_exceptions']=exceptions(t,t.get('verification') or {})
    result['verification_ready']=e.verification_ok(t,snap)
    if t.get('evidence_first'): result['preliminary_review']=(t.get('verification') or {}).get('preflight')
    if a.preview:
        result.pop('request',None); result['draft_only']=True
        result['instruction']='Draft code review only. Do not import a verdict until verification finishes; refresh the final review request and confirm identical diff, current evidence and required role results.'
    e.require(e.current(root,t)==snap,'Diff changed while preparing review packet')
    return result


def dispatch(root,a):
    c=a.cmd
    if c=='workflow-audit':
        from health.self_audit import run
        return run(root)
    if c=='project-profile':
        from core.project import discover
        return discover(root)
    if c=='maintenance':
        from core import maintenance
        if a.action=='status': return maintenance.status(root)
        return getattr(maintenance,a.action)(root,a.reason,a.owner_approved)
    if c not in {'workflow-maintenance','doctor','validate','hook','status','history','runtime','plan-hash'} and not (c=='records' and a.action=='recover'):
        from core.maintenance import ensure_not_suspended
        ensure_not_suspended(root)
    if c in {'plan-hash','plan-check'}:
        from core.evidence import digest
        from core import lean_planning as lp
        plan=lp.normalize(read(a.plan))
        if c=='plan-check': return lp.report(plan)
        return {'plan_hash':digest(plan)}
    if c=='planning-progress':
        from core import lean_planning as lp
        with e.locked(root):
            m=e.load(root)['missions'][a.id]; e.require(m['status']=='PLANNING','Planning recovery is for unapproved missions')
            return lp.progress(root,a.id,a.action,lp.normalize(read(a.plan)) if a.plan else None,read(a.record) if a.record else None,a.reason,a.owner_approved)
    if c=='records':
        from core import records,migrate_records
        with e.locked(root):
            if a.action=='recover': return records.recover(root)
            if a.action=='stage':
                state=e.load(root); e.require(not e.active(state),'Finish active task through work commit'); e.validate(state); records.stage(root); return {'status':'PASS','scope':'generated registry records only'}
            if a.action=='collect':
                state=e.load(root); e.require(not e.active(state),'Finish active task before collecting evidence'); folder=e.safe(root,'.work/record-migration/collection-preview'); result=migrate_records.collect(root,state,folder,publish=False); return {'status':'PASS','archive':str(folder.relative_to(root)),'evidence_count':len(result['evidence']),'local_files':len(result['local_files']),'missing_or_mismatched':sum(x['status']!='VERIFIED' for x in result['evidence'])}
            return migrate_records.migrate(root,a.include_raw_evidence)
    if c in {'context','telemetry'}:
        from core import router
        if c=='telemetry': return router.telemetry(root,a.task)
        from core import records
        i=a.task or records.active_id(root); t=records.task_at_disk(root,i) if i else None
        role=a.role or ('brainstorming' if a.stage=='planning' else None)
        return router.packet(root,a.stage,t,i,a.max_bytes,reference=a.reference,planning_kind=a.planning_kind,role=role)
    if c in {'guard','guard-approve'}:
        from core import guard
        with e.transaction(root) as s:
            t=e.task(s,a.id); snap=e.current(root,t,guard=False); report=guard.inspect(root,t,snap)
            if c=='guard-approve':
                from core.attestation import owner_authorize
                e.require(report['blocking'],'No guard violation requires approval')
                auth=owner_authorize(root,t,a.id,snap,'guard',a.reason,a.owner_approved,report)
                t['guard_approval']={**auth,'report':report}
                return {**report,'status':'OWNER_APPROVED'}
            return report
    if c=='dependencies':
        from core.dependencies import scan
        e.graph_integrity(root); return scan(root,a.path)
    if c in {'runtime','triage','debt','review-analysis','bug-evidence'}:
        from core import runtime
        if c=='runtime': return runtime.status(root) if a.action=='status' else runtime.catalog(root)
        e.graph_integrity(root)
        if c=='triage': return runtime.triage(root,a.path)
        if c=='debt': return runtime.debt(root,a.path)
        if c=='bug-evidence': return runtime.bug_evidence(root,a.id,a.hunter,a.skeptic,a.referee)
        return runtime.review_analysis(root,a.id)
    if c=='setup':
        from core.setup import install
        return install(root,a.offline)
    if c=='hook':
        from core import gitgate
        if a.name=='pre-commit': return gitgate.precommit(root)
        if a.name=='pre-push': return gitgate.prepush(root,sys.stdin.read())
        return e.hook(root,a.message_file)
    if c=='doctor':
        e.graph_integrity(root); from core.setup import gitpath, agents_current
        agents_ok=agents_current(root)
        hooks={n:gitpath(root,'hooks/'+n) for n in ('commit-msg','pre-commit','pre-push')}; hooks_ok=all(h.exists() and 'SISTRUM WORKFLOW V1' in h.read_text() for h in hooks.values()); ci=root/'.github/workflows/workflow-integrity.yml'; ci_ok=ci.exists() and ci.read_bytes()==(root/'workflow/templates/workflow-integrity.yml').read_bytes(); return {'hooks':hooks_ok,'ci':ci_ok,'status':'PASS' if hooks_ok and ci_ok and agents_ok else 'INCOMPLETE','agents_md':'CURRENT' if agents_ok else 'MISSING_OR_OUTDATED','cgc_files':'UNCHANGED','skills':'LOCAL','cgc_environment':(root/'.work/code-tools-python').exists(),'runtime':__import__('core.runtime',fromlist=['status']).status(root)}
    if c=='graph':
        if not a.task: return e.graph(root)
        with e.transaction(root) as s:
            t=e.task(s,a.task); e.current(root,t)
            if a.manual_evidence:
                e.require(t.get('graph') and t['graph']['status']=='UNAVAILABLE','Run CGC first; manual fallback only after failure'); t['graph']['manual_evidence']=a.manual_evidence
            else: t['graph']={**e.graph(root),'at':e.now()}
            return {**t['graph'],'status':'MANUAL_FALLBACK' if t['graph'].get('manual_evidence') else t['graph']['status']}
    if c=='workflow-maintenance':
        r=subprocess.run([sys.executable,'-m','unittest','discover','-s','workflow/tests','-v'],cwd=root,capture_output=True,text=True); return {'status':'PASS' if r.returncode==0 else 'FAIL','output':r.stdout+r.stderr,'scope':'workflow only; explicit maintenance mode'}
    if c=='measure':
        from health.measure import run
        e.graph_integrity(root)
        return run(root,read(a.plan),a.owner_approved)
    if c=='semantic-audit':
        from health.semantic_audit import prepare, import_review
        e.graph_integrity(root)
        if a.review:
            e.require(not a.path and not a.lang and a.kind=='all','Review import uses the original request scope')
            return import_review(root,a.review)
        return prepare(root,a.path,a.lang,a.kind)
    if c=='health-rebaseline':
        from health.engine import rebaseline
        e.graph_integrity(root); return rebaseline(root,a.reason)
    if c in ['health','audit','refactor']:
        from health.engine import run
        return run(root,a)
    if c=='validate':
        if a.history:
            from core.gitgate import validate_range
            return validate_range(root,a.base,a.head)
        e.graph_integrity(root); s=e.load(root); result=e.validate(s)
        if a.base:
            from core.gitgate import registry_at,history_integrity
            previous=registry_at(root,a.base)
            if previous: history_integrity(previous,s)
        return result
    if c in {'status','history'}:
        from core import records
        if c=='history' and a.task: return records.task_at_disk(root,a.task)
        if c=='status' and not a.full:
            index=records.disk_index(root)
            if index.get('layout')==3: return index
        state=e.load(root)
        if state['version']==2 and not a.full:
            from core.records import task_dir
            index=json.loads(e.path(root).read_bytes()); index.pop('files',None)
            if c=='status': return index
            return {i:{'title':t['title'],'status':t['status'],'approval':t.get('approval'),'phase':t.get('phase'),'path':task_dir(i,t)+'/task.json'} for i,t in state['tasks'].items() if t['status'] in {'COMMITTED','CANCELLED'}}
        return state if c=='status' else {i:t for i,t in state['tasks'].items() if t['status'] in {'COMMITTED','CANCELLED'}}
    if c=='review' and (a.preflight or a.preflight_record):
        from core import preflight
        e.require(not a.preview,'Choose preview or preflight')
        with e.locked(root):
            state=e.load(root); t=e.task(state,a.id)
            e.require(preflight.enabled(root,t),'Preflight requires V2 unified task')
            if a.preflight_record: return preflight.record(root,state,t,read(a.preflight_record))
            req=preflight.request(root,state,t); packet=review_packet(root,state,t,a); packet.pop('request',None); packet['draft_only']=True
            return {'request':req,'review':packet,'template':preflight.template(req),'previous_preflight':preflight.previous(root,t,req),'instruction':'Independent Hunter/Skeptic/Referee: inspect code and evidence for every acceptance and owed finding, identify gaps before full verification; submit READY_FOR_VERIFICATION only when no blocker remains. Runtime checks can be pending; label them explicitly. This is not PASS.'}
    if c=='review' and a.preview:
        e.require(not a.record,'A preview cannot import a verdict')
        state=e.load(root); t=e.task(state,a.id)
        e.require(t.get('engineering_policy')=='unified-v1','Parallel preview requires a unified task')
        return review_packet(root,state,t,a)
    if c=='memory' and not a.add: return e.load(root)['memory']
    if c=='findings' and a.action=='list': return e.load(root)['findings']
    with e.transaction(root) as s:
        if (c=='tor' or c=='health-promote' or (c=='mission' and a.action=='new') or (c=='task' and a.action=='reserve')) and s['version']==2:
            e.require(json.loads(e.path(root).read_bytes()).get('layout')==3,'Run records migrate before starting new work')
        if c=='health-promote':
            from health.engine import promote
            return promote(root,s,a.candidate,read(a.plan),a.owner_approved)
        if c=='memory': s['memory'].append({'text':a.add,'at':e.now()}); return {'status':'PASS'}
        if c=='mission':
            if a.action=='new': return {'id':e.mission(s,a.title,adaptive=True,lean=e.supports((root/'workflow/VERSION').read_text().strip(),'lean'))}
            m=s['missions'][a.id]
            if a.action in {'amend','merge','cancel','cancel-ticket'}:
                from core import adaptive
                if a.action=='cancel': return adaptive.cancel_mission(root,s,a.id,a.reason,a.owner_approved)
                from core.lean_planning import normalize
                return adaptive.amend_mission(root,s,a.id,normalize(read(a.plan)),read(a.review),a.reason,a.owner_approved,getattr(a,'tickets',None),getattr(a,'ticket',None))
            if a.action=='approve':
                from core import lean_planning as lp
                e.require(m['status']=='PLANNING','Mission already approved'); plan=lp.normalize(read(a.plan));
                if m.get('lean_policy')=='lean-v1':
                    e.require(plan.get('lean_planning') is True,'Use lean planning template'); lp.approval_allowed(root,a.id,plan,read(a.review) if a.review else {})
                e.require(all(k in plan for k in ['spec','plan','tasks','decisions','final']) and plan['spec'] and plan['plan'] and isinstance(plan['tasks'],list) and plan['tasks'],'Mission plan requires spec, plan, tasks, decisions and final integration contract'); ids=[x['id'] for x in plan['tasks']]; e.require(len(set(ids))==len(ids),'Duplicate ticket IDs'); done=set()
                for ticket in plan['tasks']:
                    e.validate_ticket(ticket); e.require(set(ticket.get('depends_on',[]))<=done,'Tickets must be ordered by dependencies'); done.add(ticket['id'])
                e.validate_ticket({'id':'final',**plan['final']})
                if s['version']==2:
                    from core.planning_v2 import mission_review
                    e.require(a.review,'Independent plan review JSON required')
                    m['plan_review']=mission_review(plan,read(a.review),a.owner_approved,adaptive=m.get('adaptive_policy')=='adaptive-v1')
                m.update(plan=plan,status='APPROVED'); return m
            if a.action=='status':
                from core import mission_policy as mp
                result={'mission':m,'cleanup':e.cleanup_candidates(s,a.id),'tasks':{i:t['status'] for i,t in s['tasks'].items() if t.get('mission')==a.id}}
                if m.get('strict_lifecycle') and m.get('plan') and m['status'] not in {'CLOSED','CANCELLED'}: result['next_required']=mp.next_step(s,a.id)
                return result
            if m.get('strict_lifecycle'):
                if m['status']=='CLOSED': return m
                from core.mission_policy import close
                e.require(not e.active(s),'Active task remains'); close(s,a.id); m.update(status='CLOSED',closed_at=e.now()); return m
            e.require(not e.active(s),'Active task remains'); e.require(not e.cleanup_candidates(s,a.id),'Mission cleanup pending'); e.require(m['status'] in {'ACTIVE','APPROVED'},'Mission not active'); ts=[t for t in s['tasks'].values() if t.get('mission')==a.id]; e.require(ts and max(ts,key=lambda t:int(t['id'].rsplit('T',1)[-1])).get('phase')=='final' and max(ts,key=lambda t:int(t['id'].rsplit('T',1)[-1]))['status']=='COMMITTED','Final integration verification and review task required'); m['status']='CLOSED'; m['closed_at']=e.now(); return m
        if c=='tor' or (c=='task' and a.action=='reserve'):
            plan=read(a.plan); i=e.new_task(root,s,plan,getattr(a,'mission',None),a.phase if c=='task' else 'implementation',a.owner_approved); return {'id':i,'next':'graph and implementation','context':__import__('core.router',fromlist=['packet']).packet(root,'implementation',s['tasks'][i],i)}
        if c=='findings':
            f=s['findings'][a.id]
            if a.action=='resolve': e.resolve(root,s,a.task,[a.id]); return f
            e.require(not s['missions'][a.mission].get('strict_lifecycle'),'Deferral forbidden for new missions'); e.require(f['classification']=='NON_BLOCKING' and f['status']=='OPEN','Only open non-blocking findings may be deferred'); e.require(any(s['tasks'][i].get('mission')==a.mission for i in f['tasks']),'Finding is not from mission'); e.require(a.reason.strip(),'Deferral reason required'); e.require(not e.in_scope(f['path'],e.mission_scope(s['missions'][a.mission])),'In-scope finding requires mandatory cleanup or independent no-change resolution; cannot defer'); f.setdefault('mission_disposition',{})[a.mission]='DEFERRED'; f.setdefault('deferral_reasons',{})[a.mission]=a.reason; return f
        if c=='push':
            t=s['tasks'][a.id]; e.require(t['status']=='COMMITTED','Task not committed'); e.require(not e.active(s),'Finish active task before retrying push'); r=subprocess.run(['git','-C',str(root),'push'],capture_output=True,text=True); return {'status':'PASS' if r.returncode==0 else 'FAIL','output':r.stdout+r.stderr}
        t=e.task(s,a.id)
        if c=='task' and a.action=='waive-check':
            from core.unified import authorize
            return authorize(root,t,a.check,a.classification,a.reason,a.evidence,a.owner_approved)
        if c=='task' and a.action in {'amend','reassign','restart-verification'}:
            from core import adaptive
            if a.action=='amend': return adaptive.amend_task(root,s,a.id,read(a.plan),a.reason,a.owner_approved)
            if a.action=='reassign': return adaptive.reassign(root,s,a.id,a.implementer,a.reason,a.owner_approved)
            return adaptive.verification_restart(t,a.reason,a.owner_approved)
        if c=='resume':
            from core import router
            progress=t.get('review_policy')=='progress-v1'
            return {'task':router.task_view(t),'current':e.current(root,t,guard=False),'context':router.packet(root,'recovery' if progress else 'implementation',t,a.id,role='resume' if progress else None)}
        if c=='deadcode-scan':
            from core.deadcode import run
            return run(root,s,a.id,a.full)
        if c=='baseline': return e.baseline(root,s,a.id)
        if c=='verify':
            v=e.verify(root,s,a.id,a.reuse,a.fresh,a.only)
            if a.only: return {**v,'status':'PASS' if all(r['status']=='PASS' for r in v['results']) else 'FAIL','note':'Diagnostic only; delivery evidence unchanged'}
            from core.incremental import reliability
            from core.unified import exceptions
            waived=exceptions(t,v)
            return {**v,'reliability':reliability(t,root),'check_exceptions':waived,'guard':t['implementation_guard'],'context':__import__('core.router',fromlist=['packet']).packet(root,'verification',t,a.id),'status':('ACCEPTED_EXCEPTION' if waived else 'PASS') if e.verification_ok(t,v['diff']) else 'FAIL'}
        if c=='review':
            from core import review_policy
            if s['version']==2: review_policy.available(t)
            if a.record:
                from core.attestation import import_review
                snap=e.current(root,t)
                return e.review(root,s,a.id,import_review(root,a.id,t,snap,a.record))
            return review_packet(root,s,t,a)
        if c=='commit':
            body=a.description if a.description is not None else e.safe(root,a.description_file).read_text(encoding='utf-8')
            return e.stage_and_commit(root,s,a.id,body,a.co_author,a.subject)
        if a.action=='complete': return {'approval':e.complete(root,s,a.id)}
        if a.action=='cancel':
            e.require(not (t.get('mission') and t.get('strict_lifecycle')),'Ordered mission task cannot be cancelled/skipped; block and resume or use owner review extension');
            if t.get('adaptive_policy')=='adaptive-v1':
                from core.adaptive import authorized
                authorized(a.reason,a.owner_approved); e.require(not e.snapshot(root)['paths'],'Preserve or explicitly resolve application edits before cancelling a task')
                t['cancelled_at']=e.now(); t['cancel_owner_approved']=True
            t.update(status='CANCELLED',cancel_reason=a.reason); return t
        if a.action=='revoke': t['override']=None; t['status']='ACTIVE'; return t
        if a.action=='extend-review':
            e.require(s['version']==2,'Migrate registry first'); from core.review_policy import extend
            result=extend(t,a.rounds,a.reason,a.owner_approved); t['status']='ACTIVE'; return result
        if a.action=='recovery':
            if a.stage=='verification':
                from core import adaptive
                e.require(adaptive.enabled(t),'Verification recovery requires adaptive task policy')
                return adaptive.verification_recovery(t,read(a.record))
            if s['version']==2:
                from core.review_policy import recovery
                return recovery(t,read(a.record))
            r=read(a.record); e.require(all(r.get(k) for k in ['assumption','probe','strategy','verification']),'Incomplete recovery record'); e.require(r['strategy'] not in [x.get('approach') for x in t['reviews']],'Repeated strategy'); t['recovery']={**r,'after_round':len(t['reviews'])}; return t['recovery']
        if a.action=='override':
            from core.mission_policy import zero_required
            e.require(not zero_required(s,t) and t.get('engineering_policy')!='unified-v1','Whole-task override unavailable for unified tasks; use a narrow check exception and independent review')
            from core.attestation import owner_authorize
            e.graph_integrity(root); snap=e.current(root,t)
            auth=owner_authorize(root,t,a.id,snap,'override',a.reason,a.owner_approved)
            t['override']={**auth,'diff':snap}; t['status']='ACTIVE'; return t['override']

def main():
    a=parser().parse_args(); root=a.root.resolve()
    try:
        result=dispatch(root,a); print(json.dumps(result,ensure_ascii=False,indent=2)); return 2 if isinstance(result,dict) and (result.get('status') in {'FAIL','INCOMPLETE','UNAVAILABLE','NEEDS_APPROVAL'} or result.get('push')=='FAIL') else 0
    except (ValueError,KeyError,TypeError,OSError,subprocess.SubprocessError) as err:
        print(json.dumps({'status':'ERROR','error':str(err),'detail':(getattr(err,'stderr',b'') or b'').decode(errors='replace') if isinstance(getattr(err,'stderr',b''),bytes) else getattr(err,'stderr',None)}),file=sys.stderr); return 2
if __name__=='__main__': raise SystemExit(main())
