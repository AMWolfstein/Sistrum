import enforce as E
import re, argparse, hashlib, json, os, pathlib, subprocess, sys, time
W=pathlib.Path(__file__).resolve().parent; ROOT=W.parent; R=W/'runtime'; CFG=json.loads((W/'config.json').read_text()); MODES=['migration','feature','fix','refactor','audit','performance','update']
def git(*a): return subprocess.check_output(['git',*a],cwd=ROOT)
def snapshot():
    h=hashlib.sha256(); h.update(git('rev-parse','HEAD')); h.update(git('diff','--binary','HEAD','--','.',':(exclude)workflow',':(exclude)AGENTS.md'))
    for name in sorted(git('ls-files','--others','--exclude-standard','-z').split(b'\0')):
        if not name or name.startswith(b'workflow/') or name == b'AGENTS.md': continue
        p=ROOT/os.fsdecode(name); h.update(name); h.update(os.readlink(p).encode() if p.is_symlink() else p.read_bytes())
    return h.hexdigest()
def load():
    p=R/'active.json'
    if not p.exists(): raise SystemExit('No active task')
    return json.loads(p.read_text())
def save(d):
    R.mkdir(exist_ok=True); p=R/'active.json'; t=p.with_suffix('.tmp'); t.write_text(json.dumps(d,indent=2)); t.replace(p)
def run(args,cwd=ROOT,env=None): return subprocess.run(args,cwd=cwd,env=env).returncode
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
def ready(d):
    content,rows=plan_rows(d)
    if d.get('plan_hash')!=plan_hash(content): raise SystemExit('Run plan-ready after plan edits')
    return content,rows
def main():
    if len(sys.argv)>1 and sys.argv[1]=='setup': return run([sys.executable,str(W/'setup.py'),*sys.argv[2:]])
    p=argparse.ArgumentParser(); s=p.add_subparsers(dest='cmd',required=True)
    for c in ['doctor','status','check','complete','plan-ready','next']: s.add_parser(c)
    for c in ['setup','graph']: s.add_parser(c).add_argument('args',nargs=argparse.REMAINDER)
    q=s.add_parser('start'); q.add_argument('mode',choices=MODES); q.add_argument('title')
    q=s.add_parser('commit-message'); q.add_argument('kind',choices=['feat','fix','refactor','perf','test','docs','build','chore']); q.add_argument('scope'); q.add_argument('subject'); q.add_argument('--planning',action='store_true'); q.add_argument('--final',action='store_true')
    q=s.add_parser('task-done'); q.add_argument('task_id')
    q=s.add_parser('unstick'); q.add_argument('--report',required=True)
    q=s.add_parser('review'); q.add_argument('--evidence',required=True); q.add_argument('--reviewer',required=True); q.add_argument('--author',required=True); q.add_argument('--result',choices=['PASS','NEEDS_FIXES'],required=True)
    a=p.parse_args(); R.mkdir(exist_ok=True)
    if a.cmd=='setup': return run([sys.executable,str(W/'setup.py'),*a.args])
    if a.cmd=='doctor':
        import git_guard
        missing=[]
        if not git_guard.installed():
            print('MISSING Git hooks; run python workflow/git_guard.py install'); missing.append('hooks')
        else: print('OK Git hooks')
        for path in [ROOT/CFG['gradle_root']/'gradlew',W/'codegraph/cgc_adapter.py',R/'venv',W/'SKILLS.md']:
            print(('OK ' if path.exists() else 'MISSING ')+str(path))
            if not path.exists(): missing.append(path)
        return int(bool(missing))
    if a.cmd=='graph':
        py=R/'venv'/('Scripts/python.exe' if os.name=='nt' else 'bin/python'); env={**os.environ,'CGC_PYTHON':str(py),'CGC_PARSER_CACHE':str(R/'parsers')}
        return run([str(py),str(W/'codegraph'/('code_tools.py' if a.args and a.args[0] in ('update','query','tests') else 'cgc_adapter.py')),*a.args],env=env)
    if a.cmd=='start':
        if (R/'active.json').exists(): raise SystemExit('Active task exists')
        E.require(E.clean(git),'Start from a clean committed baseline'); existing=[int(x.name[1:]) for x in (W/'tasks').glob('M[0-9]*') if x.is_dir() and re.fullmatch(r'M[0-9]+',x.name)]; ident=f'M{max(existing,default=0)+1:03d}'; d={'id':ident,'mode':a.mode,'title':a.title,'base':git('rev-parse','HEAD').decode().strip()}; save(d)
        folder=W/'tasks'/ident; folder.mkdir(parents=True,exist_ok=True); (folder/'design').mkdir(); (folder/'PLAN.md').write_text('# '+a.title+'\n\n## Objective and requirements\n\n## Design references\n\n## Execution tasks\n\n<!-- Replace with ordered checklist lines: - [ ] T001 — Task title. Under each: dependencies, files, steps/references, tests, acceptance criteria. -->\n\n## Final acceptance\n\n## Decisions and evidence\n',encoding='utf-8'); print(ident); return 0
    d=load()
    if a.cmd=='status': print(json.dumps(d,indent=2)); return 0
    if a.cmd=='commit-message':
        if not re.fullmatch(r'[a-zA-Z0-9_-]+',a.scope) or not a.subject.strip() or '\n' in a.subject or '\r' in a.subject: raise SystemExit('Invalid commit scope or subject')
        if a.planning and a.final: raise SystemExit('Choose planning or final, not both')
        if a.planning: suffix=f'[{d["id"]}]'
        elif a.final:
            _, rows=ready(d)
            if any(m[1]==' ' for m in rows): raise SystemExit('Unfinished tasks')
            suffix=f'[{d["id"]}-FINAL]'
        else:
            done=d.get('completed_tasks',[])
            if not done: raise SystemExit('No completed task')
            suffix=f'[{d["id"]}-{done[-1]}]'
        print(f'{a.kind}({a.scope}): {a.subject.strip()} {suffix}'); return 0
    if a.cmd=='plan-ready':
        E.require(not d.get('last_commit') and not d.get('plan_hash'),'Planning already approved')
        E.require(len(list((plan_path(d).parent/'design').glob('*.md')))>=2,'Superpowers design and implementation documents required')
        E.require(not d.get('completed_tasks') and not d.get('awaiting_commit'),'Approved plan is locked; use a new project for scope changes')
        content,rows=plan_rows(d)
        if d['mode']=='migration':
            for name in ('REFERENCE.md','PARITY.md'):
                f=plan_path(d).parent/name
                if not f.is_file() or not f.read_text(encoding='utf-8').strip() or name not in content: raise SystemExit('Migration requires populated and linked '+name)
        
        for m in rows: E.contract(plan_path(d).parent,m[2],d['mode']=='migration')
        E.contract(plan_path(d).parent,'FINAL',d['mode']=='migration')
        d['fixtures']=json.loads((plan_path(d).parent/'checks.json').read_text()).get('fixtures',[]); d['contract_hash']=plan_hash((plan_path(d).parent/'checks.json').read_text()); d['plan_hash']=plan_hash(content); d['awaiting_commit']=d['id']; d.pop('checked',None); d.pop('reviewed',None); save(d); print('Plan ready; commit planning documents before next; attempt push'); return 0
    boundary_pending=bool(d.get('awaiting_commit'))
    E.boundary(d,git); save(d)
    if boundary_pending:
        # Delivery is best-effort; never block local progress on remote failure.
        try:
            branch=git('symbolic-ref','--short','HEAD').decode().strip()
            remote=subprocess.run(['git','config','--get',f'branch.{branch}.remote'],cwd=ROOT,capture_output=True,text=True).stdout.strip() or 'origin'
            result=subprocess.run(['git','push','-u',remote,'HEAD:refs/heads/'+branch],cwd=ROOT,env={**os.environ,'GIT_TERMINAL_PROMPT':'0','GCM_INTERACTIVE':'Never'},timeout=60).returncode
        except (OSError,subprocess.SubprocessError): result=1
        d['delivery']={'commit':d['last_commit'],'status':'PENDING' if result else 'PUSHED'}; save(d)
        if result: print('Push pending; continuing locally. Retry after next approved commit.',file=sys.stderr)

    if d.get('final_pending'):
        E.require(a.cmd=='complete','Final commit recorded; run complete'); (R/'last-delivery.json').write_text(json.dumps(d.get('delivery',{}),indent=2)); (R/'active.json').unlink(); print('Complete locally; '+d.get('delivery',{}).get('status','UNKNOWN')); return 0
    content,rows=ready(d)
    E.require(d['contract_hash']==plan_hash((plan_path(d).parent/'checks.json').read_text()),'Approved checks changed')
    pending=next((m for m in rows if m[1]==' '),None)
    task=pending[2] if pending else 'FINAL'
    c=E.contract(plan_path(d).parent,task,d['mode']=='migration')
    if a.cmd=='unstick':
        E.require(d.get('unstick_required'),'No recovery gate pending')
        report=json.loads(pathlib.Path(a.report).read_text(encoding='utf-8'))
        E.require(all(isinstance(report.get(k),str) and report[k].strip() for k in ('attempts','assumption','probe','result','new_strategy','reason')),'Incomplete ds-unstick report')
        d.setdefault('recovery',[]).append({'task':task,'report':report}); d['unstick_required']=False; d['failures']=0; d.pop('checked',None); d.pop('reviewed',None); save(d); return 0
    E.require(not d.get('unstick_required'),'Read ds-unstick/SKILL.md and run unstick --report before continuing')
    if a.cmd=='next': print(pending[0] if pending else 'All tasks complete; final verification and review required'); return 0
    if a.cmd=='task-done':
        if not pending or pending[2]!=a.task_id: raise SystemExit('Only the first pending task can be completed')
        if d.get('checked')!=snapshot() or d.get('reviewed')!=snapshot(): raise SystemExit('Missing or stale checks/review')
        E.protect(d,git,CFG,c); E.evidence(plan_path(d).parent,task,d); d['awaiting_commit']=d['id']+'-'+task
        content=content[:pending.start(1)]+'x'+content[pending.end(1):]; plan_path(d).write_text(content,encoding='utf-8'); d.setdefault('completed_tasks',[]).append(a.task_id); d['failures']=0; d.setdefault('task_evidence',{})[a.task_id]={'snapshot':d['checked'],'checks':d['checks'],'review':d['review_evidence']}; d['plan_hash']=plan_hash(content); d.pop('checked',None); d.pop('reviewed',None); save(d); print('Task complete; commit before next; attempt push'); return 0
    if a.cmd=='check':
        E.protect(d,git,CFG,c); before=snapshot(); cwd=ROOT/CFG['gradle_root']; wrapper='gradlew.bat' if os.name=='nt' else './gradlew'; results={}
        for task in CFG['checks']: results[task]=run([wrapper,task],cwd)
        for cmd in c['commands']: results[json.dumps(cmd)]=run(cmd,ROOT)
        d['checks']=results; d['checked']=before if not any(results.values()) and before==snapshot() else None; d.pop('reviewed',None); save(d); return int(not d['checked'])
    if a.cmd=='review':
        E.require(a.evidence.strip(),'Evidence required')
        if d.get('checked')!=snapshot(): raise SystemExit('Run checks on current changes first')
        if not a.evidence.strip(): raise SystemExit('Evidence required')
        E.require(a.author.strip() and a.reviewer.strip() and a.author!=a.reviewer,'Independent reviewer required'); d['review_evidence']={'author':a.author,'reviewer':a.reviewer,'result':a.result,'evidence':a.evidence}; d['reviewed']=snapshot() if a.result=='PASS' else None;
        if a.result=='NEEDS_FIXES':
            d['failures']=d.get('failures',0)+1
            if d['failures']>=3: d['unstick_required']=True
        save(d); return int(a.result!='PASS')
    if a.cmd=='complete':
        if pending: raise SystemExit('Unfinished plan tasks')
        if d.get('reviewed')!=snapshot() or d.get('checked')!=snapshot(): raise SystemExit('Missing or stale checks/review')
        E.protect(d,git,CFG,c); E.evidence(plan_path(d).parent,'FINAL',d); d['awaiting_commit']=d['id']+'-FINAL'; d['final_pending']=True; save(d); print('Commit final evidence, attempt push, then run complete again'); return 0
if __name__=='__main__': sys.exit(main())
