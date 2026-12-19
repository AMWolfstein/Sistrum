#!/usr/bin/env python3
"""Sistrum portable workflow v1.0.0 — local CLI; all skills embedded."""
import argparse,json,sys,subprocess,os
from pathlib import Path
from core import engine as e

def read(p): return json.loads(Path(p).read_text(encoding='utf-8'))
def parser():
    p=argparse.ArgumentParser(description=__doc__); p.add_argument('--root',type=Path,default=Path(__file__).resolve().parents[1]); sub=p.add_subparsers(dest='cmd',required=True)
    def add(name): return sub.add_parser(name)
    x=add('context'); x.add_argument('--stage',choices=['planning','implementation','verification','review','deep-review','recovery','health','maintenance'],default='implementation'); x.add_argument('--task'); x.add_argument('--max-bytes',type=int,default=12000); x.add_argument('--reference'); x.add_argument('--planning-kind',choices=['auto','tor','mission'],default='auto'); x.add_argument('--role',choices=['recon','hunter','skeptic','referee','architecture'])
    x=add('telemetry'); x.add_argument('--task')
    x=add('guard'); x.add_argument('id')
    x=add('guard-approve'); x.add_argument('id'); x.add_argument('--reason',required=True); x.add_argument('--signature')
    x=add('setup'); x.add_argument('--offline',action='store_true'); x.add_argument('--reviewer-key'); x.add_argument('--owner-key')
    x=add('runtime'); x.add_argument('action',choices=['status','catalog'])
    for n in ['triage','debt']:
        x=add(n); x.add_argument('--path',action='append',default=[])
    x=add('dependencies'); x.add_argument('--path',action='append',default=[])
    x=add('review-analysis'); x.add_argument('id')
    x=add('bug-evidence'); x.add_argument('id'); x.add_argument('--hunter',required=True); x.add_argument('--skeptic',required=True); x.add_argument('--referee',required=True)
    for n in ['status','doctor','history','graph','health','audit','refactor','memory','validate','workflow-maintenance']:
        x=add(n)
        if n=='graph': x.add_argument('--task'); x.add_argument('--manual-evidence')
        if n in ['health','audit','refactor']: x.add_argument('--path',action='append',default=[]); x.add_argument('--lang',nargs='+',default=[]); x.add_argument('--scan',action='store_true'); x.add_argument('--backlog-only',action='store_true'); x.add_argument('--assessment'); x.add_argument('--checks'); x.add_argument('--kind',default='all',choices=['all','code','dead-code','optimization','simplifier','tests','gaps'])
        if n=='memory': x.add_argument('--add')
        if n=='validate': x.add_argument('--base'); x.add_argument('--history',action='store_true'); x.add_argument('--head',default='HEAD')
    x=add('mission'); a=x.add_subparsers(dest='action',required=True); y=a.add_parser('new'); y.add_argument('--title',required=True)
    y=a.add_parser('approve'); y.add_argument('id'); y.add_argument('--plan',required=True)
    for n in ['status','close']:
        y=a.add_parser(n); y.add_argument('id')
    x=add('task'); a=x.add_subparsers(dest='action',required=True); y=a.add_parser('reserve'); y.add_argument('--plan',required=True); y.add_argument('--mission',required=True); y.add_argument('--phase',choices=['implementation','cleanup','final'],default='implementation')
    for n in ['complete','cancel','override','revoke','recovery']:
        y=a.add_parser(n); y.add_argument('id')
        if n in ['cancel','override']: y.add_argument('--reason',required=True)
        if n=='override': y.add_argument('--signature')
        if n=='recovery': y.add_argument('--record',required=True)
    x=add('tor'); x.add_argument('--plan',required=True)
    x=add('health-promote'); x.add_argument('candidate'); x.add_argument('--plan',required=True)
    x=add('health-rebaseline'); x.add_argument('--reason',required=True)
    for n in ['baseline','verify','review','resume','commit','push']:
        x=add(n); x.add_argument('id')
        if n=='review': x.add_argument('--record'); x.add_argument('--signature')
        if n=='verify': x.add_argument('--reuse',action='store_true')
    x=add('findings'); a=x.add_subparsers(dest='action',required=True); a.add_parser('list'); y=a.add_parser('defer'); y.add_argument('id'); y.add_argument('--mission',required=True); y.add_argument('--reason',required=True); y=a.add_parser('resolve'); y.add_argument('id'); y.add_argument('--task',required=True)
    x=add('hook'); x.add_argument('name',choices=['commit-msg','pre-commit','pre-push']); x.add_argument('message_file',nargs='?')
    return p

def dispatch(root,a):
    c=a.cmd
    if c in {'context','telemetry'}:
        from core import router
        if c=='telemetry': return router.telemetry(root,a.task)
        state=e.load(root); ids=e.active(state); i=a.task or (ids[0] if len(ids)==1 else None); t=e.task(state,i) if i else None
        return router.packet(root,a.stage,t,i,a.max_bytes,reference=a.reference,planning_kind=a.planning_kind,role=a.role)
    if c in {'guard','guard-approve'}:
        from core import guard
        with e.transaction(root) as s:
            t=e.task(s,a.id); snap=e.current(root,t,guard=False); report=guard.inspect(root,t,snap)
            if c=='guard-approve':
                from core.signing import owner_authorize
                e.require(report['blocking'],'No guard violation requires approval')
                auth=owner_authorize(root,t,a.id,snap,'guard',a.reason,a.signature,report)
                if auth.get('status')=='SIGNATURE_REQUIRED': return auth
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
        return install(root,a.offline,a.reviewer_key,a.owner_key)
    if c=='hook':
        from core import gitgate
        if a.name=='pre-commit': return gitgate.precommit(root)
        if a.name=='pre-push': return gitgate.prepush(root,sys.stdin.read())
        return e.hook(root,a.message_file)
    if c=='doctor':
        e.graph_integrity(root); from core.setup import gitpath, agents_current
        agents_ok=agents_current(root); from core.signing import status as signing_status; keys=signing_status(root)
        hooks={n:gitpath(root,'hooks/'+n) for n in ('commit-msg','pre-commit','pre-push')}; hooks_ok=all(h.exists() and 'SISTRUM WORKFLOW V1' in h.read_text() for h in hooks.values()); ci=root/'.github/workflows/workflow-integrity.yml'; ci_ok=ci.exists() and ci.read_bytes()==(root/'workflow/templates/workflow-integrity.yml').read_bytes(); return {'hooks':hooks_ok,'ci':ci_ok,'status':'PASS' if hooks_ok and ci_ok and agents_ok and keys=='READY' else 'INCOMPLETE','agents_md':'CURRENT' if agents_ok else 'MISSING_OR_OUTDATED','cgc_files':'UNCHANGED','skills':'LOCAL','cgc_environment':(root/'.work/code-tools-python').exists(),'runtime':__import__('core.runtime',fromlist=['status']).status(root),'signing_keys':keys}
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
            old=e.git(root,'show',a.base+':workflow/records/registry.json',check=False)
            if old:
                previous=json.loads(old); e.require(set(previous['tasks'])<=set(s['tasks']),'Task history removed'); e.require(all(s['tasks'][i]==t for i,t in previous['tasks'].items() if t['status'] in {'COMMITTED','CANCELLED'}),'Completed history rewritten')
        return result
    if c=='status': return e.load(root)
    if c=='history': return {i:t for i,t in e.load(root)['tasks'].items() if t['status'] in {'COMMITTED','CANCELLED'}}
    if c=='memory' and not a.add: return e.load(root)['memory']
    if c=='findings' and a.action=='list': return e.load(root)['findings']
    with e.transaction(root) as s:
        if c=='health-promote':
            from health.engine import promote
            return promote(root,s,a.candidate,read(a.plan))
        if c=='memory': s['memory'].append({'text':a.add,'at':e.now()}); return {'status':'PASS'}
        if c=='mission':
            if a.action=='new': return {'id':e.mission(s,a.title)}
            m=s['missions'][a.id]
            if a.action=='approve':
                e.require(m['status']=='PLANNING','Mission already approved'); plan=read(a.plan); e.require(all(k in plan for k in ['spec','plan','tasks','decisions','final']) and plan['spec'] and plan['plan'] and isinstance(plan['tasks'],list) and plan['tasks'],'Mission plan requires spec, plan, tasks, decisions and final integration contract'); ids=[x['id'] for x in plan['tasks']]; e.require(len(set(ids))==len(ids),'Duplicate ticket IDs'); done=set()
                for ticket in plan['tasks']:
                    e.validate_ticket(ticket); e.require(set(ticket.get('depends_on',[]))<=done,'Tickets must be ordered by dependencies'); done.add(ticket['id'])
                e.validate_ticket({'id':'final',**plan['final']}); m.update(plan=plan,status='APPROVED'); return m
            if a.action=='status': return {'mission':m,'cleanup':e.cleanup_candidates(s,a.id),'tasks':{i:t['status'] for i,t in s['tasks'].items() if t.get('mission')==a.id}}
            e.require(not e.active(s),'Active task remains'); e.require(not e.cleanup_candidates(s,a.id),'Mission cleanup pending'); e.require(m['status'] in {'ACTIVE','APPROVED'},'Mission not active'); ts=[t for t in s['tasks'].values() if t.get('mission')==a.id]; e.require(ts and ts[-1].get('phase')=='final' and ts[-1]['status']=='COMMITTED','Final integration verification and review task required'); m['status']='CLOSED'; m['closed_at']=e.now(); return m
        if c=='tor' or (c=='task' and a.action=='reserve'):
            plan=read(a.plan); i=e.new_task(root,s,plan,getattr(a,'mission',None),a.phase if c=='task' else 'implementation'); return {'id':i,'next':'graph and implementation','context':__import__('core.router',fromlist=['packet']).packet(root,'implementation',s['tasks'][i],i)}
        if c=='findings':
            f=s['findings'][a.id]
            if a.action=='resolve': e.resolve(root,s,a.task,[a.id]); return f
            e.require(f['classification']=='NON_BLOCKING' and f['status']=='OPEN','Only open non-blocking findings may be deferred'); e.require(any(s['tasks'][i].get('mission')==a.mission for i in f['tasks']),'Finding is not from mission'); e.require(a.reason.strip(),'Deferral reason required'); e.require(not e.in_scope(f['path'],e.mission_scope(s['missions'][a.mission])),'In-scope finding requires mandatory cleanup or independent no-change resolution; cannot defer'); f.setdefault('mission_disposition',{})[a.mission]='DEFERRED'; f.setdefault('deferral_reasons',{})[a.mission]=a.reason; return f
        if c=='push':
            t=s['tasks'][a.id]; e.require(t['status']=='COMMITTED','Task not committed'); e.require(not e.active(s),'Finish active task before retrying push'); r=subprocess.run(['git','-C',str(root),'push'],capture_output=True,text=True); return {'status':'PASS' if r.returncode==0 else 'FAIL','output':r.stdout+r.stderr}
        t=e.task(s,a.id)
        if c=='resume': return {'task':__import__('core.router',fromlist=['task_view']).task_view(t),'current':e.current(root,t,guard=False),'context':__import__('core.router',fromlist=['packet']).packet(root,'implementation',t,a.id)}
        if c=='baseline': return e.baseline(root,s,a.id)
        if c=='verify':
            v=e.verify(root,s,a.id,a.reuse); return {**v,'guard':t['implementation_guard'],'context':__import__('core.router',fromlist=['packet']).packet(root,'verification',t,a.id),'status':'PASS' if e.verification_ok(t,v['diff']) else 'FAIL'}
        if c=='review':
            if a.record:
                from core.signing import import_review
                e.require(a.signature,'Detached reviewer signature required'); snap=e.current(root,t)
                return e.review(root,s,a.id,import_review(root,a.id,t,snap,a.record,a.signature))
            snap=e.current(root,t); return {'id':a.id,'task':__import__('core.router',fromlist=['task_view']).task_view(t),'guard':__import__('core.guard',fromlist=['inspect']).inspect(root,t,snap),'request':__import__('core.signing',fromlist=['request']).request(t,a.id,snap),'diff_hash':snap['hash'],'files':snap['paths'],'diff':e.git(root,'diff','HEAD','--',*snap['paths']).decode(errors='replace') if snap['paths'] else '', 'untracked':[p for p in snap['paths'] if not e.git(root,'ls-files','--',p)],'context':__import__('core.router',fromlist=['packet']).packet(root,'review',t,a.id),'instruction':'Independent reviewer: read-only session, inspect every changed file and log; copy request into review JSON and sign exact file with isolated reviewer key.'}
        if c=='commit': return e.stage_and_commit(root,s,a.id)
        if a.action=='complete': return {'approval':e.complete(root,s,a.id)}
        if a.action=='cancel': t.update(status='CANCELLED',cancel_reason=a.reason); return t
        if a.action=='revoke': t['override']=None; t['status']='ACTIVE'; return t
        if a.action=='recovery':
            r=read(a.record); e.require(all(r.get(k) for k in ['assumption','probe','strategy','verification']),'Incomplete recovery record'); e.require(r['strategy'] not in [x.get('approach') for x in t['reviews']],'Repeated strategy'); t['recovery']={**r,'after_round':len(t['reviews'])}; return t['recovery']
        if a.action=='override':
            from core.signing import owner_authorize
            e.graph_integrity(root); snap=e.current(root,t)
            auth=owner_authorize(root,t,a.id,snap,'override',a.reason,a.signature)
            if auth.get('status')=='SIGNATURE_REQUIRED': return auth
            t['override']={**auth,'diff':snap}; t['status']='ACTIVE'; return t['override']

def main():
    a=parser().parse_args(); root=a.root.resolve()
    try:
        result=dispatch(root,a); print(json.dumps(result,ensure_ascii=False,indent=2)); return 2 if isinstance(result,dict) and (result.get('status') in {'FAIL','INCOMPLETE','UNAVAILABLE','NEEDS_APPROVAL','SIGNATURE_REQUIRED'} or result.get('push')=='FAIL') else 0
    except (ValueError,KeyError,TypeError,OSError,subprocess.SubprocessError) as err:
        print(json.dumps({'status':'ERROR','error':str(err),'detail':(getattr(err,'stderr',b'') or b'').decode(errors='replace') if isinstance(getattr(err,'stderr',b''),bytes) else getattr(err,'stderr',None)}),file=sys.stderr); return 2
if __name__=='__main__': raise SystemExit(main())
