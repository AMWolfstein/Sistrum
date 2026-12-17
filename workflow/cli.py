import enforce as E
import integration as I
import advanced as A
import legacy as L
import quality as Q
import debt as D
import contextlib, fnmatch
import maintenance as M
import re, argparse, hashlib, json, os, pathlib, subprocess, sys, time
W=pathlib.Path(__file__).resolve().parent; ROOT=W.parent; R=W/'runtime'; CFG={**json.loads((W/'config.default.json').read_text()),**(json.loads((W/'config.json').read_text()) if (W/'config.json').is_file() else {})}; MODES=['migration','feature','fix','refactor','audit','performance','update']
def git(*a): return subprocess.check_output(['git',*a],cwd=ROOT)
def snapshot():
    h=hashlib.sha256(); h.update(git('rev-parse','HEAD'))
    names=set(git('diff','--name-only','--no-renames','-z','HEAD').split(b'\0')) | set(git('ls-files','--others','--exclude-standard','-z').split(b'\0'))
    for name in sorted(names):
        if not name or (name.startswith(b'workflow/tasks/') or name.startswith(b'workflow/runtime/')): continue
        p=ROOT/os.fsdecode(name); h.update(name+b'\0')
        if p.is_symlink(): h.update(b'L'+os.fsencode(os.readlink(p)))
        elif p.is_file(): h.update(b'F'+str(p.stat().st_mode & 0o111).encode()+hashlib.sha256(p.read_bytes()).digest())
        else: h.update(b'D')
    return h.hexdigest()
def mission_snapshot(d, task):
    h=hashlib.sha256(); h.update(snapshot().encode())
    folder=plan_path(d).parent
    for p in sorted(folder.rglob('*')):
        if not p.is_file(): continue
        rel=p.relative_to(folder).as_posix()
        if rel in ('STATE.json',f'evidence/{task}.json',f'evidence/{task}-review.md'): continue
        data=p.read_bytes()
        if rel=='PLAN.md': data=re.sub(rb'^- \[x\] (T[0-9]+) ',rb'- [ ] \1 ',data,flags=re.M)
        h.update(rel.encode()+b'\0'+hashlib.sha256(data).digest())
    return h.hexdigest()
def review_valid(d,task):
    r=d.get('review_evidence',{}); p=plan_path(d).parent/'evidence'/f'{task}-review.md'
    return p.is_file() and r.get('result')=='PASS' and hashlib.sha256(p.read_bytes()).hexdigest()==r.get('report_hash') and r.get('snapshot')==mission_snapshot(d,task)
def registry(d,status):
    # Runtime cache only; never rewrite historical mission records.
    p=R/'registry.json'; data=json.loads(p.read_text()) if p.exists() else {}
    data[d['id']]={**d,'status':status}; t=p.with_suffix('.tmp'); t.write_text(json.dumps(data,indent=2)); t.replace(p)
def save_state_record(d):
    registry(d,'ACTIVE')
@contextlib.contextmanager
def lock():
    R.mkdir(exist_ok=True); p=R/'cli.lock'
    with p.open('a+b') as f:
        if os.name=='nt':
            import msvcrt
            f.seek(0); f.write(b'0'); f.flush(); f.seek(0); msvcrt.locking(f.fileno(),msvcrt.LK_NBLCK,1)
        else:
            import fcntl
            fcntl.flock(f,fcntl.LOCK_EX|fcntl.LOCK_NB)
        yield
def load():
    p=R/'active.json'
    if not p.exists(): raise SystemExit('No active task')
    return json.loads(p.read_text())
def save(d):
    R.mkdir(exist_ok=True); p=R/'active.json'; t=p.with_suffix('.tmp'); t.write_text(json.dumps(d,indent=2)); t.replace(p); save_state_record(d)
def run(args,cwd=ROOT,env=None):
    try: return subprocess.run(args,cwd=cwd,env=env,timeout=CFG.get('timeout_seconds',1800)).returncode
    except (OSError,subprocess.TimeoutExpired) as e: print(e,file=sys.stderr); return 124

TASK = re.compile(r'^- \[([ x])\] (T[0-9]{3,}) — (.+)$', re.M)
def plan_path(d): return W/'tasks'/d['id']/'PLAN.md'
def plan_rows(d):
    p=plan_path(d); content=p.read_text(encoding="utf-8"); rows=list(TASK.finditer(content))
    if not rows or len({m[2] for m in rows})!=len(rows): raise SystemExit('Plan requires unique task IDs')
    if [int(m[2][1:]) for m in rows]!=sorted(int(m[2][1:]) for m in rows): raise SystemExit('Task IDs must be ordered')
    if any(m[1]=='x' for m in rows[next((i for i,m in enumerate(rows) if m[1]==' '),len(rows)):]): raise SystemExit('Completed tasks must precede pending tasks')
    if [m[2] for m in rows if m[1]=='x']!=d.get('completed_tasks',[]): raise SystemExit('Checkboxes must be updated via task-done')
    return content,rows
def plan_hash(content): return hashlib.sha256(content.encode()).hexdigest()
def design_hash(d):
    folder=plan_path(d).parent/'design'; return plan_hash(json.dumps([(p.relative_to(folder).as_posix(),hashlib.sha256(p.read_bytes()).hexdigest()) for p in sorted(folder.rglob('*')) if p.is_file()]))
def ready(d):
    content,rows=plan_rows(d)
    E.require(not d.get('design_hash') or d['design_hash']==design_hash(d),'Approved design changed')
    if d.get('plan_hash')!=plan_hash(content): raise SystemExit('Run plan-ready after plan edits')
    return content,rows
def main():
    if len(sys.argv)>1 and sys.argv[1]=='setup': return run([sys.executable,str(W/'setup.py'),*sys.argv[2:]])
    p=argparse.ArgumentParser(); s=p.add_subparsers(dest='cmd',required=True)
    for c in ['doctor','status','check','complete','plan-ready','next','resume','registry','recover','graph-context','fingerprint','knowledge']: s.add_parser(c)
    q=s.add_parser('debt'); q.add_argument('--path',action='append',default=[]); q.add_argument('--archive',action='store_true')
    q=s.add_parser('migrate-legacy'); q.add_argument('--apply',action='store_true')
    q=s.add_parser('record-knowledge'); q.add_argument('source')
    for c in ['setup','graph']: s.add_parser(c).add_argument('args',nargs=argparse.REMAINDER)
    q=s.add_parser('abort'); q.add_argument('--reason',required=True)
    q=s.add_parser('plan-amend'); q.add_argument('--reason',required=True)
    q=s.add_parser('start'); q.add_argument('mode',choices=MODES); q.add_argument('title'); q.add_argument('--tor',action='store_true'); M.add_parser(s)
    q=s.add_parser('commit-message'); q.add_argument('kind',choices=['feat','fix','refactor','perf','test','docs','build','chore']); q.add_argument('scope'); q.add_argument('subject'); q.add_argument('--planning',action='store_true'); q.add_argument('--final',action='store_true')
    q=s.add_parser('task-done'); q.add_argument('task_id')
    q=s.add_parser('unstick'); q.add_argument('--report',required=True)
    q=s.add_parser('review'); q.add_argument('--evidence',required=True); q.add_argument('--reviewer',required=True); q.add_argument('--author',required=True); q.add_argument('--result',choices=['PASS','NEEDS_FIXES'],required=True)
    a=p.parse_args(); R.mkdir(exist_ok=True)
    if a.cmd=='maintenance': return M.command(a,sys.modules[__name__])
    if a.cmd=='setup': return run([sys.executable,str(W/'setup.py'),*a.args])
    if a.cmd=='migrate-legacy':
        records=L.scan(W)
        print(json.dumps({'missions':len(records),'tasks':sum(v['task_count'] for v in records.values()),'records':records},indent=2))
        if a.apply:
            E.require(not (R/'active.json').exists(),'Close the active mission using the old workflow first')
            E.require(not any(v['status']=='ACTIVE' for v in A.records(W).values()),'Recover and close active mission first')
            E.require(not git('status','--porcelain','--untracked-files=all','--','workflow/tasks').strip(),'Commit legacy records using the old workflow first')
            E.require(all(v['status']=='COMPLETED' for v in records.values()),'Unresolved legacy missions: finish using the old workflow; no records imported')
            A.write(R/'legacy-import.json',records)
        return int(any(v['status']!='COMPLETED' for v in records.values()))
    if a.cmd=='debt':
        records=D.committed(git); contracts={}
        if (R/'active.json').exists():
            active=load(); cp=plan_path(active).parent/'checks.json'
            if cp.exists(): contracts={active['id']+'-'+k:v for k,v in json.loads(cp.read_text()).items() if isinstance(v,dict) and k not in active.get('completed_tasks',[])}
        items=D.views(R,records,contracts)
        if a.archive: items=json.loads((R/'TECHNICAL_DEBT_ARCHIVE.json').read_text())
        elif a.path: items=D.relevant({v['id']:v for v in items},a.path)
        print(json.dumps(items,indent=2)); return 0
    if a.cmd=='registry':
        print(json.dumps({**(json.loads((R/'registry.json').read_text()) if (R/'registry.json').exists() else {}),**A.records(W)},indent=2)); return 0
    if a.cmd=='recover':
        E.require(not (R/'active.json').exists(),'Active mission exists')
        d=A.recover(W,git); E.boundary(d,git); save(d); return 0
    if a.cmd=='doctor':
        import git_guard
        missing=[]
        if not git_guard.installed():
            print('MISSING Git hooks; run python workflow/git_guard.py install'); missing.append('hooks')
        else: print('OK Git hooks')
        gradle=[ROOT/CFG['gradle_root']/'gradlew'] if CFG['checks'] or any(CFG['profiles'].values()) else []
        for path in [*gradle,W/'codegraph/cgc_adapter.py',R/'venv',W/'SKILLS.md']:
            print(('OK ' if path.exists() else 'MISSING ')+str(path))
            if not path.exists(): missing.append(path)
        for name,version in A.analyzer_probe(W).items(): print(('OK '+name+' '+version) if version else 'OPTIONAL MISSING '+name)
        return int(bool(missing))
    if a.cmd=='graph':
        py=R/'venv'/('Scripts/python.exe' if os.name=='nt' else 'bin/python'); env={**os.environ,'CGC_PYTHON':str(py),'CGC_PARSER_CACHE':str(R/'parsers')}
        return run([str(py),str(W/'codegraph'/('code_tools.py' if a.args and a.args[0] in ('update','query','tests','lsp') else 'cgc_adapter.py')),*a.args],env=env)
    if a.cmd=='start':
        if (R/'active.json').exists(): raise SystemExit('Active task exists')
        E.require(not M.session(R),'Maintenance session is open; finish or abort it first')
        E.require(not any(v['status']=='ACTIVE' for v in A.records(W).values()),'Committed active mission exists; recover it first')
        E.require(not any(v['status']=='LEGACY_UNRESOLVED' for v in L.scan(W).values()),'Unresolved legacy mission; finish using old workflow before starting')
        E.require(E.clean(git),'Start from a clean committed baseline'); existing=[int(x.name[1:]) for x in (W/'tasks').glob('M[0-9]*') if x.is_dir() and re.fullmatch(r'M[0-9]+',x.name)]; existing += [int(k[1:]) for k in json.loads((R/'registry.json').read_text()) if re.fullmatch(r'M[0-9]+',k)] if (R/'registry.json').exists() else []; ident=f'M{max(existing,default=0)+1:03d}';
        if a.tor:
            ids=set(A.records(W)) | {p.name for p in (W/'tasks').glob('TOR*')}; ident=f'TOR{max([int(k[3:]) for k in ids if re.fullmatch(r"TOR[0-9]+",k)],default=0)+1:03d}'
        d={'id':ident,'mode':a.mode,'title':a.title,'tor':a.tor,'base':git('rev-parse','HEAD').decode().strip()}; save(d)
        folder=W/'tasks'/ident; folder.mkdir(parents=True,exist_ok=True); (folder/'design').mkdir(); (folder/'PLAN.md').write_text('# '+a.title+'\n\n## Objective and requirements\n\n## Design references\n\n## Execution tasks\n\n<!-- Replace with ordered checklist lines: - [ ] T001 — Task title. Under each: dependencies, files, steps/references, tests, acceptance criteria. -->\n\n## Final acceptance\n\n## Decisions and evidence\n',encoding='utf-8'); print(ident); print('Planning: run debt --path <planned path/glob>; assign related IDs in checks.json debt_ids or document deferral.',file=sys.stderr); return 0
    if a.cmd=='knowledge':
        for p in sorted((W/'tasks').glob('*/KNOWLEDGE.json')): print(p.parent.name, p.read_text())
        return 0
    d=load()
    if a.cmd=='record-knowledge':
        A.collect(plan_path(d).parent,a.source); return 0
    if a.cmd=='abort':
        E.require(E.clean(git),'Commit approved work or restore uncommitted changes before abort'); E.boundary(d,git); d['abort_reason']=a.reason; d['awaiting_commit']=d['id']+'-ABORT'; d['abort_pending']=True; A.checkpoint(plan_path(d).parent,d,'CANCELLED'); save(d); print('Commit STATE.json with suffix ['+d['awaiting_commit']+'] then run complete'); return 0
    if a.cmd=='resume': a.cmd='next'
    if a.cmd=='status': print(json.dumps(d,indent=2)); return 0
    if a.cmd=='commit-message':
        if not re.fullmatch(r'[a-zA-Z0-9_-]+',a.scope) or not a.subject.strip() or '\n' in a.subject or '\r' in a.subject: raise SystemExit('Invalid commit scope or subject')
        if a.planning and a.final: raise SystemExit('Choose planning or final, not both')
        if d.get('abort_pending'): print(f'chore(workflow): abort [{d["id"]}-ABORT]'); return 0
        if d.get('tor') and (a.planning or a.final): raise SystemExit('TOR uses one delivery commit')
        if a.planning: suffix=f'[{d["id"]}]'
        elif a.final:
            _, rows=ready(d)
            if any(m[1]==' ' for m in rows): raise SystemExit('Unfinished tasks')
            suffix=f'[{d["id"]}-FINAL]'
        else:
            done=d.get('completed_tasks',[])
            if not done: raise SystemExit('No completed task')
            suffix=f'[{d["id"]}]' if d.get('tor') else f'[{d["id"]}-{done[-1]}]'
        print(f'{a.kind}({a.scope}): {a.subject.strip()} {suffix}'); return 0
    if a.cmd=='plan-ready':
        E.require(not d.get('last_commit') and not d.get('plan_hash'),'Planning already approved')
        E.require(d.get('tor') or len(list((plan_path(d).parent/'design').glob('*.md')))>=2,'Superpowers design and implementation documents required')
        E.require(not d.get('completed_tasks') and not d.get('awaiting_commit'),'Approved plan is locked; use a new project for scope changes')
        content,rows=plan_rows(d)
        E.require(not d.get('tor') or len(rows)==1,'TOR requires exactly one task')
        if d['mode']=='migration':
            for name in ('REFERENCE.md','PARITY.md'):
                f=plan_path(d).parent/name
                if not f.is_file() or not f.read_text(encoding='utf-8').strip() or name not in content: raise SystemExit('Migration requires populated and linked '+name)
        
        for m in rows: E.contract(plan_path(d).parent,m[2],d['mode']=='migration')
        if not d.get('tor'): E.contract(plan_path(d).parent,'FINAL',d['mode']=='migration')
        # Baseline is reconstructed from the committed base during verification.
        d['design_hash']=design_hash(d); d['fixtures']=json.loads((plan_path(d).parent/'checks.json').read_text()).get('fixtures',[]); d['contract_hash']=plan_hash((plan_path(d).parent/'checks.json').read_text()); d['plan_hash']=plan_hash(content); d['awaiting_commit']=None if d.get('tor') else d['id']; d.pop('checked',None); d.pop('reviewed',None);
        if not d.get('tor'): A.checkpoint(plan_path(d).parent,d,'ACTIVE')
        save(d); print('Plan ready; TOR may implement immediately' if d.get('tor') else 'Plan ready; commit planning documents before next; attempt push'); return 0
    boundary_pending=bool(d.get('awaiting_commit'))
    E.boundary(d,git); save(d)
    if boundary_pending:
        # Delivery is best-effort; never block local progress on remote failure.
        try:
            branch=git('symbolic-ref','--short','HEAD').decode().strip()
            remote=subprocess.run(['git','config','--get',f'branch.{branch}.remote'],cwd=ROOT,capture_output=True,text=True).stdout.strip() or 'origin'
            result=subprocess.run(['git','push','-u',remote,'refs/heads/'+branch+':refs/heads/'+branch],cwd=ROOT,env={**os.environ,'GIT_TERMINAL_PROMPT':'0','GCM_INTERACTIVE':'Never'},timeout=60).returncode
        except (OSError,subprocess.SubprocessError): result=1
        d['delivery']={'commit':d['last_commit'],'status':'PENDING' if result else 'PUSHED'}; save(d)
        if result: print('Push pending; continuing locally. Retry after next approved commit.',file=sys.stderr)

    if d.get('abort_pending'):
        E.require(a.cmd=='complete','Abort commit recorded; run complete'); registry(d,'CANCELLED'); (R/'active.json').unlink(); return 0
    if d.get('final_pending'):
        E.require(a.cmd=='complete','Final commit recorded; run complete'); (R/'last-delivery.json').write_text(json.dumps(d.get('delivery',{}),indent=2)); registry(d,'COMPLETED'); (R/'active.json').unlink(); print('Complete locally; '+d.get('delivery',{}).get('status','UNKNOWN')); return 0
    if a.cmd=='plan-amend':
        E.require(not d.get('tor'),'TOR plan amendment requires abort and restart')
        E.require(not d.get('awaiting_commit') and d.get('plan_hash'),'No approved plan')
        E.require(d.get('design_hash')==design_hash(d),'Design changes require separate approval'); old=git('show','HEAD:'+plan_path(d).relative_to(ROOT).as_posix()).decode(); content,rows=plan_rows(d)
        def completed_blocks(text):
            ms=list(TASK.finditer(text)); return [text[m.start():ms[i+1].start() if i+1<len(ms) else len(text)] for i,m in enumerate(ms) if m[1]=='x']
        E.require(completed_blocks(old)==completed_blocks(content),'Completed task content changed')
        oldchecks=json.loads(git('show','HEAD:'+ (plan_path(d).parent/'checks.json').relative_to(ROOT).as_posix())); newchecks=json.loads((plan_path(d).parent/'checks.json').read_text())
        E.require(all(oldchecks.get(k)==newchecks.get(k) for k in ['fixtures',*d.get('completed_tasks',[])]),'Completed contracts changed')
        for m in rows: E.contract(plan_path(d).parent,m[2],d['mode']=='migration')
        E.contract(plan_path(d).parent,'FINAL',d['mode']=='migration')
        d['plan_hash']=plan_hash(content); d['contract_hash']=plan_hash((plan_path(d).parent/'checks.json').read_text()); d['awaiting_commit']=d['id']; d.setdefault('amendments',[]).append(a.reason); (plan_path(d).parent/'AMENDMENTS.json').write_text(json.dumps(d['amendments'],indent=2)); A.checkpoint(plan_path(d).parent,d,'ACTIVE'); d.pop('checked',None); d.pop('reviewed',None); save(d); return 0
    content,rows=ready(d)
    E.require(d['contract_hash']==plan_hash((plan_path(d).parent/'checks.json').read_text()),'Approved checks changed')
    pending=next((m for m in rows if m[1]==' '),None)
    task=pending[2] if pending else 'FINAL'
    c=E.contract(plan_path(d).parent,task,d['mode']=='migration')
    if a.cmd=='unstick':
        E.require(d.get('unstick_required'),'No recovery gate pending')
        E.require(sum(r['task']==task for r in d.get('recovery',[]))<2,'Two recovery rounds failed; user direction required')
        report=json.loads(pathlib.Path(a.report).read_text(encoding='utf-8'))
        E.require(all(isinstance(report.get(k),str) and report[k].strip() for k in ('attempts','assumption','probe','result','new_strategy','reason')),'Incomplete ds-unstick report')
        d.setdefault('recovery',[]).append({'task':task,'report':report}); d['unstick_required']=False; d['failures']=0; d.pop('checked',None); d.pop('reviewed',None); save(d); return 0
    E.require(not d.get('unstick_required'),'Read ds-unstick/SKILL.md and run unstick --report before continuing')
    if a.cmd=='fingerprint': print(mission_snapshot(d,task)); return 0
    if a.cmd in ('next','graph-context'):
        print(pending[0] if pending else 'All tasks complete; final verification and review required')
        print(json.dumps({'task':task,'skills':I.route(c.get('paths',[]),d['mode']),'paths':c.get('paths',[]),'profile':c.get('profile','legacy')},indent=2))
        if a.cmd=='next':
            records=D.committed(git); D.views(R,records)
            related=D.relevant(records,c.get('paths',[])+I.paths(git)); print('Related debt:',json.dumps(related)); print('Assigned debt:',json.dumps(D.assigned(c,records)))
            for kp in sorted((W/'tasks').glob('*/KNOWLEDGE.json')):
                if kp.parent.name!=d['id']: print('Prior knowledge:',kp.read_text())
        if a.cmd=='graph-context': print(json.dumps(I.graph(ROOT,R,I.paths(git)),indent=2))
        return 0
    if a.cmd=='task-done':
        if not pending or pending[2]!=a.task_id: raise SystemExit('Only the first pending task can be completed')
        if d.get('checked')!=mission_snapshot(d,task) or not review_valid(d,task): raise SystemExit('Missing or stale checks/review')
        E.protect(d,git,CFG,c); E.evidence(plan_path(d).parent,task,d); d['awaiting_commit']=d['id'] if d.get('tor') else d['id']+'-'+task
        content=content[:pending.start(1)]+'x'+content[pending.end(1):]; plan_path(d).write_text(content,encoding='utf-8'); d.setdefault('completed_tasks',[]).append(a.task_id); d['failures']=0; d.setdefault('task_evidence',{})[a.task_id]={'snapshot':d['checked'],'checks':d['checks'],'review':d['review_evidence']}; d['plan_hash']=plan_hash(content); d.pop('checked',None); d.pop('reviewed',None); 
        if d.get('tor'): d['final_pending']=True
        A.checkpoint(plan_path(d).parent,d,'COMPLETED' if d.get('tor') else 'ACTIVE'); save(d); print('Task complete; commit before next; attempt push'); return 0
    if a.cmd=='check':
        E.application_boundary(d,git)
        E.protect(d,git,CFG,c);
        final=task=='FINAL' or d.get('tor')
        base=d['base'] if final else 'HEAD'
        quality=Q.verify(ROOT,R,git,base,CFG['quality'],full=final and d['mode'] in ('audit','refactor'))
        A.write(plan_path(d).parent/'evidence'/f'{task}-quality.json',quality)
        print('Desloppify: '+quality['status']+'; review evidence/'+task+'-quality.json')
        before=mission_snapshot(d,task); cwd=ROOT/CFG['gradle_root']; wrapper='gradlew.bat' if os.name=='nt' else './gradlew'; results={}
        if c.get('paths'): E.require(all(any(fnmatch.fnmatchcase(p,pat) for pat in c['paths']) for p in I.paths(git)),'Changed path outside task scope')
        profile=c.get('profile','legacy'); E.require(profile=='legacy' or profile in CFG['profiles'],'Unknown test profile')
        baseline=CFG['checks'] if profile=='legacy' else CFG['profiles'][profile]
        if task=='FINAL' or d.get('tor'): baseline=CFG['profiles']['full']
        if profile=='docs': E.require(not I.paths(git) or all(p.endswith('.md') for p in I.paths(git)),'Docs profile cannot cover code changes')
        for target in baseline: results[target]=run([wrapper,target],cwd)
        d['graph']=I.graph(ROOT,R,I.paths(git)) if I.paths(git) else {'status':'NOT_NEEDED'}
        for cmd in c['commands']: results[json.dumps(cmd)]=run(cmd,ROOT)
        print('Review snapshot: '+before); d['checks']=results; d['checked']=before if not any(results.values()) and before==mission_snapshot(d,task) else None; d.pop('reviewed',None); save(d); return int(not d['checked'])
    if a.cmd=='review':
        E.require(a.evidence.strip(),'Evidence required')
        if d.get('checked')!=mission_snapshot(d,task): raise SystemExit('Run checks on current changes first')
        if not a.evidence.strip(): raise SystemExit('Evidence required')
        E.require(a.author.strip() and a.reviewer.strip() and a.author.strip().casefold()!=a.reviewer.strip().casefold(),'Independent reviewer required')
        source=pathlib.Path(a.evidence); E.require(source.is_file(),'Review report file required'); raw=source.read_bytes(); report=raw.decode('utf-8'); snap=mission_snapshot(d,task)
        expected={'Task':d['id']+'-'+task,'Reviewer':a.reviewer,'Snapshot':snap,'Verdict':a.result}
        for key,value in expected.items(): E.require(re.findall(r'^'+key+r': (.*)$',report,re.M)==[value],'Review report mismatch: '+key)
        E.require(report.strip().endswith('Verdict: '+a.result),'Final verdict required')
        records=D.committed(git)
        related=D.relevant(records,c.get('paths',[])+I.paths(git))
        review_contract={**c,'debt_ids':sorted(set(D.assigned(c,records)) | {v['id'] for v in related})}
        D.validate(report,a.result,records,review_contract)
        dest=plan_path(d).parent/'evidence'/f'{task}-review.md'; dest.parent.mkdir(exist_ok=True); dest.write_bytes(raw)
        d['review_evidence']={'debt_schema':1,'author':a.author,'reviewer':a.reviewer,'result':a.result,'evidence':dest.relative_to(ROOT).as_posix(),'report_hash':hashlib.sha256(raw).hexdigest(),'snapshot':snap}; d['reviewed']=snap if a.result=='PASS' else None
        if a.result=='NEEDS_FIXES':
            d['failures']=d.get('failures',0)+1
            if d['failures']>=2: d['unstick_required']=True
        save(d); return int(a.result!='PASS')
    if a.cmd=='complete':
        if pending: raise SystemExit('Unfinished plan tasks')
        if not review_valid(d,task) or d.get('checked')!=mission_snapshot(d,task): raise SystemExit('Missing or stale checks/review')
        E.protect(d,git,CFG,c); E.evidence(plan_path(d).parent,'FINAL',d); d['awaiting_commit']=d['id']+'-FINAL'; d['final_pending']=True; A.checkpoint(plan_path(d).parent,d,'COMPLETED'); save(d); print('Commit final evidence, attempt push, then run complete again'); return 0
if __name__=='__main__':
    with lock(): sys.exit(main())
