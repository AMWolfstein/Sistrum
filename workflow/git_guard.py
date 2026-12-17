"""Local Git gates. Not a security boundary against a user controlling Git."""
import pathlib, subprocess, sys, json, re, os, shlex
import cli, maintenance as M
W=cli.W; ROOT=cli.ROOT
NAMES=('pre-commit','commit-msg','post-commit','pre-push')
def git(*a): return cli.git(*a)
def require(ok,msg):
    if not ok: raise SystemExit('Workflow: '+msg)
def install():
    path=git('config','--get','core.hooksPath').decode().strip() if subprocess.run(['git','config','--get','core.hooksPath'],cwd=ROOT,stdout=subprocess.DEVNULL).returncode==0 else ''
    require(not path or path=='workflow/hooks','Existing core.hooksPath; integrate existing hooks manually')
    default=pathlib.Path(git('rev-parse','--git-path','hooks').decode().strip()); default=ROOT/default if not default.is_absolute() else default
    require(not any((default/n).exists() for n in NAMES) or path=='workflow/hooks','Existing Git hooks; integrate manually rather than overwrite')
    for n in NAMES: (W/'hooks'/n).chmod(0o755)
    subprocess.check_call(['git','config','--local','core.hooksPath','workflow/hooks'],cwd=ROOT)
def installed():
    try: return git('config','--get','core.hooksPath').decode().strip()=='workflow/hooks' and all((W/'hooks'/n).is_file() for n in NAMES)
    except subprocess.CalledProcessError: return False
def staged(): return [os.fsdecode(p) for p in git('diff','--cached','--name-only','-z','--no-renames').split(b'\0') if p]
def blob(p): return git('show',':'+p)
def guard(message=None):
    if M.session(cli.R): return M.guard(cli,message)
    d=cli.load(); expected=d.get('awaiting_commit'); require(expected,'No approved commit boundary; use workflow CLI')
    require(not d.get('unstick_required'),'Recovery required')
    require(cli.E.head(git)==d.get('last_commit',d['base']),'Unexpected HEAD')
    prefix='workflow/tasks/'+d['id']+'/'
    paths=staged(); require(paths,'Nothing staged')
    require(not git('diff','--name-only','-z') and not git('ls-files','--others','--exclude-standard','-z'),'Stage all approved changes; unstaged/untracked changes present')
    require(all(p.startswith(prefix) or (not p.startswith('workflow/') and p!='AGENTS.md') for p in paths),'Unrelated workflow changes')
    if d.get('abort_pending'):
        require(paths==[prefix+'STATE.json'],'Abort commit may contain only state')
        require(json.loads(blob(paths[0]))=={'state':d,'status':'CANCELLED'},'Abort state mismatch')
        if message is not None: require(pathlib.Path(message).read_text().splitlines()[0].endswith('['+expected+']'),'Incorrect abort subject')
        return
    content,_=cli.ready(d)
    require(cli.plan_hash(blob(prefix+'PLAN.md').decode())==d['plan_hash'],'Staged plan mismatch')
    require(cli.plan_hash(blob(prefix+'checks.json').decode())==d['contract_hash'],'Staged contract mismatch')
    if expected==d['id'] and not d.get('tor'):
        require(all(p.startswith(prefix) for p in paths),'Planning-only commit required')
    else:
        task=d['completed_tasks'][-1] if d.get('tor') else expected.split('-')[-1]; ep=prefix+'evidence/'+task+'.json'
        require(ep in paths,'Missing task evidence'); e=json.loads(blob(ep))
        require(e['review']==d.get('review_evidence') and e['checks']==d.get('checks'),'Evidence differs from approved runtime record')
        require(e['snapshot']==cli.mission_snapshot(d,task) and cli.review_valid(d,task) and e['review']['result']=='PASS' and not any(e['checks'].values()),'Stale or failed evidence')
        cli.E.protect(d,git,cli.CFG,cli.E.contract(cli.plan_path(d).parent,task,d['mode']=='migration'))
    if message is not None:
        subject=pathlib.Path(message).read_text(encoding='utf-8').splitlines()[0]
        require(re.fullmatch(r'[a-z]+\([\w-]+\): .+ '+re.escape('['+expected+']'),subject),'Incorrect commit subject')
def push():
    s=M.session(cli.R)
    require(not s or cli.E.head(git)==s['base'],'Unfinished maintenance commit; inspect it, then run maintenance abort')
    if (cli.R/'active.json').exists():
        d=cli.load(); cli.E.boundary(d,git)
        require(cli.E.head(git)==d.get('last_commit'),'Only approved boundary may be pushed')
    require(cli.E.clean(git),'Clean worktree required before pushing')
    branch=git('symbolic-ref','HEAD').decode().strip()
    for line in sys.stdin:
        local,sha,remote,old=line.split()
        require(local==branch and remote==branch and sha==cli.E.head(git),'Only current completed branch may be pushed')
        require(set(old)=={'0'} or subprocess.run(['git','merge-base','--is-ancestor',old,sha],cwd=ROOT).returncode==0,'Non-fast-forward push blocked')
if __name__=='__main__':
    cmd=sys.argv[1]
    if cmd=='install': install()
    elif cmd=='pre-commit': guard()
    elif cmd=='commit-msg': guard(sys.argv[2])
    elif cmd=='post-commit': M.finish(cli)
    elif cmd=='pre-push': push()
