"""Application-only measured health reports. Original CGC remains unchanged."""
import json, sys, subprocess
from pathlib import Path
from core import engine as e, evidence as ev
from . import metrics
WEIGHTS={'static_graph':20,'test_execution':15,'test_quality':15,'test_coverage':10,'architecture':15,'simplicity':10,'reliability_safety':15}
ASSESSED={'architecture','test_quality','reliability_safety'}
def score(assessment,audit_complete,automatic=None):
    categories={}; automatic=automatic or {}
    for name,weight in WEIGHTS.items():
        v=assessment.get(name,{}) if name in ASSESSED else automatic.get(name,{})
        value=v.get('score'); evidence=v.get('evidence',[])
        e.require(value is None or (type(value) in (int,float) and 0<=value<=100 and isinstance(evidence,list) and bool(evidence) and all(isinstance(x,str) and x.strip() for x in evidence)),'Invalid score/evidence: '+name)
        if name=='static_graph' and not audit_complete: value=None
        categories[name]={'score':value,'weight':weight,'evidence':evidence,'source':'independent reviewer assessment' if name in ASSESSED else v.get('source','not measured')}
    complete=all(v['score'] is not None for v in categories.values())
    return {'categories':categories,'composite':round(sum(v['score']*v['weight']/100 for v in categories.values()),2) if complete else None,'coverage_weight':sum(v['weight'] for v in categories.values() if v['score'] is not None),'definition':'Measured proxies and architecture assessment; not proof of correctness/security.'}
def run_checks(root,filename):
    data=json.loads(Path(filename).read_text()); checks=data.get('checks'); e.require(isinstance(checks,list) and checks,'Nonempty owner-approved health checks required')
    folder=e.safe(root,'.work/health/checks'); folder.mkdir(parents=True,exist_ok=True); tag=ev.digest(e.now())[:16]; rows=[]
    for i,c in enumerate(checks):
        argv=c.get('argv'); e.require(isinstance(argv,list) and argv and all(isinstance(x,str) and x for x in argv) and c.get('name'),'Invalid health check')
        coverage_name=c.get('coverage_output'); coverage_path=None
        if coverage_name is not None:
            e.require(isinstance(coverage_name,str) and coverage_name.startswith('.work/health/coverage/') and coverage_name.endswith('.info'),'Coverage output must be a new .work/health/coverage/*.info path')
            coverage_path=e.safe(root,coverage_name); e.require(not coverage_path.exists(),'Coverage output must not already exist; choose a fresh path')
            coverage_path.parent.mkdir(parents=True,exist_ok=True)
        e.require(not any((e.protected(x) or set(Path(x.replace('\\','/')).parts)&{'workflow','.work','.agents','.specify','.git'}) and x!=coverage_name for x in argv),'Health checks must not target workflow/ or metadata')
        cwd=c.get('cwd','.'); e.require(not e.protected(cwd),'Protected cwd'); cwd=e.safe(root,cwd); limit=c.get('timeout',900); e.require(type(limit) in (int,float) and 0<limit<=3600,'Invalid health check timeout')
        from core.commands import execute
        outcome,output=execute(argv,cwd,limit)
        log=folder/f'{tag}-{i}.log'; log.write_bytes(output); row={'name':c['name'],'argv':argv,**outcome,'log':str(log.relative_to(root)),'sha256':ev.file_hash(log)}
        if coverage_path is not None:
            artifact=e.safe(root,coverage_name)
            fresh=outcome['status']=='PASS' and artifact.is_file() and artifact.stat().st_size<=50*1024*1024
            row['coverage_output']={'status':'GENERATED' if fresh else 'UNAVAILABLE','path':coverage_name,'sha256':ev.file_hash(artifact) if fresh else None}
        rows.append(row)
    return {'checks_hash':ev.digest(checks),'results':rows,'note':'Owner-approved commands, not test-case coverage.'}
def measured_coverage(root,checks,expected,paths,languages):
    """Fresh LCOV from an executed approved check, complete audited source inventory only."""
    from . import quality
    expected=set(expected or [])
    if not expected: return {}, []
    reports=[]
    for row in checks.get('results',[]):
        out=row.get('coverage_output') or {}
        if out.get('status')!='GENERATED' or row.get('status')!='PASS': continue
        try:
            p=e.safe(root,out['path']); e.require(ev.file_hash(p)==out['sha256'],'Coverage output changed after the check')
            report=quality.lcov(root,out['path'],paths,languages,strict=True,source_scope=expected)
            e.require(ev.file_hash(p)==out['sha256'],'Coverage output changed during ingestion')
            if set(report['source_files'])!=expected or not report['line']['total']:
                report['status']='INCOMPLETE_SCOPE'; report['missing_files']=sorted(expected-set(report['source_files']))
            else:
                report['status']='MEASURED_FROM_APPROVED_CHECK'; report['note']='Line coverage reported by the owner-approved check for all selected source files; not proof of branch or behavior coverage.'
            reports.append({**report,'check':row['name'],'sha256':out['sha256'],'check_log_sha256':row['sha256']})
        except (OSError,ValueError,TypeError,KeyError) as exc: reports.append({'status':'UNAVAILABLE','path':out.get('path'),'reason':str(exc)})
    # Do not choose the highest of competing measurements. Require exactly one eligible report.
    eligible=[r for r in reports if r['status']=='MEASURED_FROM_APPROVED_CHECK']
    if len(eligible)!=1: return {},reports
    r=eligible[0]
    return {'score':r['line']['percent'],'source':'Fresh owner-approved LCOV line coverage','evidence':[f"{r['line']['hit']}/{r['line']['total']} reported executable lines in {len(expected)} selected source files",f"{r['path']} sha256:{r['sha256']}",f"check log sha256:{r['check_log_sha256']}"]},reports

def static_result(data):
    files={p for group in data.get('file_list',{}).values() for p in group if not e.protected(p) and not metrics.is_test(Path(p))}; affected={f['path'] for f in data.get('findings',[]) if f['path'] in files and set(f.get('categories',[]))&{'dead-code','optimization','simplifier','architecture'}}
    return {'score':round(100*(1-len(affected)/len(files)),2) if files else None,'source':'CGC/native audit: fraction of audited files without classified code findings','evidence':[f'{len(affected)}/{len(files)} audited files have classified code findings']}
def candidate_id(f): return 'H-'+ev.digest({k:f.get(k) for k in ('path','code','line','message')})[:20]
def run(root,a):
    for p in a.path:
        e.require(not e.protected(p) and p!='.' and not Path(p).is_absolute() and '..' not in Path(p).parts,'Protected/invalid health scope'); e.safe(root,p)
    e.graph_integrity(root); scope={'paths':a.path,'languages':a.lang,'kind':a.kind,'level':getattr(a,'level','full')}; input_hash=ev.digest(ev.manifest(root)) if not a.backlog_only else None
    result={'status':'REPORT_ONLY','backlog':[f for f in e.load(root)['findings'].values() if f['status']=='OPEN' and not e.protected(f['path'])],'analysis':'NOT_RUN','scope':scope,'input_hash':input_hash,'note':'Candidates require independent verification; no automatic deletion or fake score.'}
    complete=False; automatic={}; data={}; candidates=[]
    level=scope['level']
    if not a.backlog_only and level!='quick':
        cmd=[sys.executable,str(root/'workflow/codegraph/audit.py'),'--root',str(root),'--kind',a.kind,'--record']
        for p in a.path: cmd+=['--path',p]
        if a.lang: cmd+=['--lang',*a.lang]
        try:
            r=subprocess.run(cmd,cwd=root,capture_output=True,text=True,timeout=3600)
            try: report=json.loads(r.stdout)
            except ValueError: report={'status':'INCOMPLETE','error':r.stderr[-2000:]}
        except (OSError,subprocess.TimeoutExpired) as exc: report={'status':'INCOMPLETE','error':str(exc)}
        result['analysis']=report
        if report.get('report'):
            p=Path(report['report']).with_suffix('.json'); p=p if p.is_absolute() else root/p
            if p.exists() and p.resolve().is_relative_to((root/'.work/audit').resolve()):
                data=json.loads(p.read_text()); candidates=[f for f in data.get('findings',[]) if not e.protected(f['path'])]; result.update(coverage_gaps=data.get('gaps',[]),tools=data.get('tools',{}),file_list=data.get('file_list'),report_hash=ev.file_hash(p)); complete=data.get('status') in {'PASS','FINDINGS'} and not data.get('gaps') and a.kind=='all' and bool(data.get('file_list')); automatic['static_graph']=static_result(data)
        selected={p for group in (data.get('file_list') or {}).values() for p in group} if data.get('file_list') else None
        m=metrics.collect(root,a.path,selected); structural=[f for f in candidates if f.get('code') in {'duplicate_body','oversized_function','oversized_class','high_fan_out'}]; m['cgc_structural_findings']=structural; affected=set(m.get('simplicity_flagged_files',[]))|{f['path'] for f in structural if f['path'] in m['sources']}; m['simplicity_score']=round(100*(1-len(affected)/len(m['sources'])),2) if m['sources'] and not m['coverage_gaps'] else None; m['definition']+=' Includes CGC structural flags where graph evidence exists.'; result['measurements']=m; result['guard_inventory']=metrics.guard_inventory(root); candidates.extend(m['findings']); automatic['simplicity']={'score':m['simplicity_score'],'source':'Mechanical clone and complexity/size proxies','evidence':[m['definition'],f"{m['duplicate_lines']} duplicate-window lines; {m['complex_file_count']} flagged files"]}
        if getattr(a,'checks',None):
            checks=run_checks(root,a.checks); result['test_run']=checks; rows=checks['results']; passed=sum(x['status']=='PASS' for x in rows); automatic['test_execution']={'score':round(100*passed/len(rows),2) if not any(x['status']=='UNAVAILABLE' for x in rows) else None,'source':'Measured check-command pass rate','evidence':[f'{passed}/{len(rows)} commands passed; not test-case coverage']}
        if a.kind=='all' and selected and result.get('test_run'):
            expected={p for p in selected if not metrics.is_test(Path(p))}
            automatic['test_coverage'],result['measured_coverage_reports']=measured_coverage(root,result['test_run'],expected,a.path,a.lang)
        result['dependency_security']='NOT_RUN — advisory network scanning removed'
        e.require(input_hash==ev.digest(ev.manifest(root)),'Application changed during health measurement; discard results'); result['status']='REPORT_ONLY' if complete and not m['coverage_gaps'] else 'INCOMPLETE'
    if not a.backlog_only:
        from . import quality
        from core.incremental import reliability
        if level=='quick':
            e.require(not getattr(a,'checks',None),'Quick audit does not execute checks; use full/deep with owner-approved --checks')
            result['analysis']={'status':'NOT_RUN','reason':'Quick uses source-only quality signals and mechanical metrics; compiler/CGC audit not executed'}
            chosen,_,_=quality.selected(root,a.path,a.lang); m=metrics.collect(root,a.path,{p for p,_ in chosen}); result['measurements']=m; result['guard_inventory']=metrics.guard_inventory(root); candidates.extend(m['findings']); result['status']='INCOMPLETE'
        additional=quality.scan(root,a.path,a.lang,a.kind,level); result['quality_audit']=additional; candidates.extend(additional['findings'])
        if level=='deep' and a.kind in {'all','code','tests'}:
            from .semantic_audit import prepare
            result['semantic_audit']=prepare(root,a.path,a.lang,a.kind, support={'diagnostic_report':result.get('analysis'), 'report_hash':result.get('report_hash'), 'quality_candidates':additional['findings'], 'quality_gaps':additional['coverage_gaps']})
        result['coverage_reports']=[]
        for name in getattr(a,'coverage_report',[]):
            try: result['coverage_reports'].append(quality.lcov(root,name,a.path,a.lang))
            except (OSError,ValueError,TypeError) as exc: result['coverage_reports'].append({'status':'UNAVAILABLE','path':name,'reason':str(exc)})
        result['junit_reports']=quality.junit(root,getattr(a,'junit_report',[]))
        from . import runtime_reports
        result['mutation_reports']=runtime_reports.reports(root,getattr(a,'mutation_report',[]),runtime_reports.mutation)
        result['benchmark_reports']=runtime_reports.reports(root,getattr(a,'benchmark_report',[]),runtime_reports.benchmark)
        state=e.load(root); result['mixed_verification_outcomes']=[{'task':i,**x} for i,t in state['tasks'].items() for x in reliability(t,root)]
        result['runtime_safety']={'status':'NOT_RUN','note':'Sanitizers, mutation, devices and benchmarks require explicit approved commands and actual tools/hardware. If --checks is supplied, results are command execution evidence only, not inferred safety or mutation metrics. Run mutation tools in a disposable isolated worktree, never the active source tree.'}
        e.require(input_hash==ev.digest(ev.manifest(root)),'Application changed during health measurement; discard results')
    assessment=json.loads(Path(a.assessment).read_text()) if a.assessment else {}; result['score']=score(assessment,complete,automatic); result['ignored_manual_categories']=sorted(set(assessment)-ASSESSED); result['candidates']=[{**f,'id':candidate_id(f)} for f in candidates if not e.protected(f['path'])]; result['at']=e.now(); result['head']=e.git(root,'rev-parse','HEAD').decode().strip()
    history=e.safe(root,'.work/health'); history.mkdir(parents=True,exist_ok=True); old=history/'latest.json'
    anchor=history/'guard-baseline.json'
    if not a.backlog_only:
        guard=result['guard_inventory']; previous=json.loads(anchor.read_text()) if anchor.exists() else None; flags=metrics.anti_gaming(previous.get('inventory') if previous else None,guard); result['anti_gaming']=flags
        if guard.get('coverage_gaps'): result['anti_gaming_coverage_gaps']=guard['coverage_gaps']
        if not flags and not guard.get('coverage_gaps'): e.atomic(anchor,{'inventory':guard,'at':e.now(),'reason':'No new guard violations'})
        if flags or guard.get('coverage_gaps'): result['provisional_composite']=result['score']['composite']; result['score']['composite']=None; result['status']='INCOMPLETE'
    if old.exists() and not a.backlog_only:
        prev=json.loads(old.read_text()); same=prev.get('scope')==scope and set(prev.get('score',{}).get('categories',{}))==set(result['score']['categories']); flags=result['anti_gaming']
        comparable=same and not flags and prev.get('file_list')==result.get('file_list') and prev.get('score',{}).get('composite') is not None and result['score']['composite'] is not None and set(prev.get('tools',{}))==set(result.get('tools',{})) and prev.get('test_run',{}).get('checks_hash')==result.get('test_run',{}).get('checks_hash')
        if comparable: result['score_delta']=round(result['score']['composite']-prev['score']['composite'],2)
        else: result['trend']='Not comparable: scope, inventory, tool/check coverage or anti-gaming guard differs'
    e.atomic(history/(result['at'].replace(':','-')+'.json'),result)
    if not a.backlog_only: e.atomic(old,result)
    return result
def promote(root,s,candidate,plan,owner_approved=False):
    p=e.safe(root,'.work/health/latest.json'); data=json.loads(p.read_text()); e.require(data.get('input_hash')==ev.digest(ev.manifest(root)),'Stale health report; rescan'); f=next((x for x in data.get('candidates',[]) if x['id']==candidate),None); e.require(f is not None,'Unknown health candidate'); e.require(not e.protected(f['path']) and e.in_scope(f['path'],plan.get('scope',[])),'Candidate outside task scope')
    key='F-'+ev.digest({'health_candidate':candidate})[:16]; existing=s['findings'].get(key)
    if existing: e.require(existing['status']=='OPEN','Health candidate already closed')
    else: s['findings'][key]={'id':key,'classification':'NON_BLOCKING','path':f['path'],'description':f['message'],'evidence':f"Health {candidate}, {f.get('code')} at line {f.get('line')}, report {ev.file_hash(p)}",'fix':'Independently verify candidate and make justified behavior-preserving improvement','tasks':[],'status':'OPEN','at':e.now(),'accepted_risk':False,'source':'CODE_HEALTH'}
    plan={**plan,'resolves':sorted(set(plan.get('resolves',[])+[key]))}; i=e.new_task(root,s,plan,owner_approved=owner_approved); s['findings'][key]['tasks'].append(i); return {'id':i,'finding':key,'status':'ACTIVE','note':'Normal verification and independent review required; no code changed.'}


def rebaseline(root,reason):
    e.require(reason.strip(),'Explicit baseline-change reason required'); e.require(sys.stdin.isatty(),'Owner must confirm in interactive terminal')
    inventory=metrics.guard_inventory(root); e.require(not inventory['coverage_gaps'],'Guard coverage incomplete; cannot reset baseline')
    code='REBASELINE '+ev.digest(inventory)[:12]; print('Owner: type '+code+' after reviewing test/configuration changes.',file=sys.stderr); e.require(input().strip()==code,'Cancelled')
    folder=e.safe(root,'.work/health'); folder.mkdir(parents=True,exist_ok=True); previous=folder/'guard-baseline.json'; record={'inventory':inventory,'at':e.now(),'reason':reason,'authorization':'interactive owner confirmation; identity not cryptographically verified'}
    if previous.exists(): e.atomic(folder/('guard-previous-'+record['at'].replace(':','-')+'.json'),json.loads(previous.read_text()))
    e.atomic(previous,record); return {'status':'PASS','reason':reason,'note':'Baseline changed explicitly; prior report history retained. Rescan required.'}
