"""Local lifecycle guards. Evidence is auditable, not proof of reviewer identity."""
import json, re, subprocess, pathlib, hashlib

def require(ok, msg):
    if not ok: raise SystemExit(msg)

def head(git): return git('rev-parse','HEAD').decode().strip()
def clean(git): return not git('status','--porcelain','--untracked-files=normal').strip()
def boundary(d,git):
    expected=d.get('awaiting_commit')
    if not expected:
        require(head(git)==d.get('last_commit',d['base']), 'Unexpected HEAD change')
        return
    require(clean(git),'Commit the current boundary before continuing')
    require(git('rev-list','--count',d.get('last_commit',d['base'])+'..HEAD').strip()==b'1','Exactly one boundary commit required')
    require(git('log','-1','--format=%P').decode().strip()==d.get('last_commit',d['base']),'Unexpected commit parent')
    subject=git('log','-1','--format=%s').decode().strip()
    require(re.fullmatch(r'[a-z]+\([\w-]+\): .+ '+re.escape('['+expected+']'),subject),'Incorrect commit subject')
    paths=git('diff-tree','--no-commit-id','--name-only','-r','-z','HEAD').decode().split('\0')[:-1]
    prefix='workflow/tasks/'+d['id']+'/'
    require(all(not p.startswith('workflow/') or p.startswith(prefix) for p in paths),'Unrelated workflow changes in commit')
    if d.get('abort_pending'): require(paths==[prefix+'STATE.json'],'Abort commit may contain only state')
    elif expected==d['id'] and not d.get('tor'): require(all(p.startswith(prefix) for p in paths),'Planning commit must contain planning only')
    else: require(prefix+'evidence/'+(d['completed_tasks'][-1] if d.get('tor') else expected.split('-')[-1])+'.json' in paths,'Missing committed task evidence')
    d['last_commit']=head(git); d.pop('awaiting_commit')

def contract(folder, task, migration):
    p=folder/'checks.json'; require(p.is_file(),'Missing checks.json')
    data=json.loads(p.read_text()); c=data.get(task,{})
    require(isinstance(c.get('commands'),list) and c['commands'],'Task requires test commands')
    for cmd in c['commands']: require(isinstance(cmd,list) and cmd and all(isinstance(x,str) and x for x in cmd),'Commands must be argv arrays')
    if 'paths' in c: require(isinstance(c['paths'],list) and all(isinstance(x,str) and x for x in c['paths']),'Invalid paths')
    if migration:
        require(all(isinstance(c.get(k),str) and c[k].strip() for k in ('reference','parity','acceptance')),'Missing reference/parity/acceptance mapping')
    return c

def protect(d,git,cfg,c):
    if d['mode']!='migration': return
    paths=cfg['reference']+d.get('fixtures',[])
    changed=[p for p in (git('diff','--name-only','-z',d['base'],'--',*paths)+git('ls-files','--others','--exclude-standard','-z','--',*paths)).decode().split('\0') if p]
    # Reference deletion is allowed only in a separately approved cleanup task.
    allowed=c.get('cleanup_approval')
    if changed:
        require(allowed and c.get('cleanup') is True,'Pinned reference or fixture modified')
        require(all(p not in d.get('fixtures',[]) for p in changed),'Golden fixtures cannot be changed')
        require(not git('diff','--diff-filter=ACMRTUXB','--name-only',d['base'],'--',*cfg['reference']).strip(),'Reference cleanup may only delete files')

def evidence(folder,task,d):
    p=folder/'evidence'/f'{task}.json'; p.parent.mkdir(exist_ok=True)
    p.write_text(json.dumps({'task':task,'base':d['base'],'snapshot':d['checked'],'checks':d['checks'],'graph':d.get('graph',{}),'review':d['review_evidence'],'recovery':[r for r in d.get('recovery',[]) if r['task']==task]},indent=2),encoding='utf-8')


def application_boundary(d, git):
    """Reject control-plane edits before application verification, not just at commit."""
    prefix='workflow/tasks/'+d['id']+'/'
    names=(git('diff','--no-renames','--name-only','-z','HEAD')+git('ls-files','--others','--exclude-standard','-z')).decode().split('\0')
    require(all(not p or p.startswith(prefix) or (not p.startswith('workflow/') and p!='AGENTS.md') for p in names), 'Workflow internals are excluded from application tasks; use approved maintenance')
