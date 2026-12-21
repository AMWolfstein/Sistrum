"""Local skill runtime adapters. No plugin installation or remote skill loading."""
import hashlib, json, os, re, shutil, subprocess, sys, tempfile
from pathlib import Path
from . import engine as e

ROUTES = {
 'bug-hunter': ('triage/bug-evidence', 'Local triage and schema validation; OpenBot runs roles; no auto-fixer'),
 'gstack': ('health/review/mission approve', 'Local CGC audit/review and mission approval; web-only tooling, upstream telemetry/session machinery disabled'),
 'superpowers-local': ('context --stage planning/recovery','Local design, plan and debugging adapters; no upstream runtime'),
 'recovery-local': ('context --stage recovery','Local agent-introspection and context-resume adapters; OpenBot supplies sessions'),
 'matt-pocock': ('mission/task/verify', 'Local mission tickets only'),
 'cursor': ('graph/review', 'Local CGC; no Cursor integration'),
 'deepseek': ('task recovery/resume/review', 'Local recovery skill; OpenBot manages model selection'),
 'ecc': ('verify/baseline/review', 'Local check runner; no upstream hooks or plugin'),
 'ponytail': ('debt/health', 'Local debt scan, guard and CGC; semantic review remains host-driven'),
 'karpathy': ('task/verify', 'Instruction-only; host implementation'),
 'code-review': ('review-analysis', 'Bundled Python PR analyzer; remote PR operations disabled'),
}

def catalog(root):
    wf=root/'workflow'; entries=[]
    for p in sorted((wf/'skills').rglob('SKILL.md')):
        rel=p.relative_to(wf).as_posix(); source=p.relative_to(wf/'skills').parts[0]
        text=p.read_text(encoding='utf-8'); name=re.search(r'^name:\s*([^\n]+)',text,re.M)
        # Literal script references are inventory candidates, not proof of a required dependency.
        refs=sorted(set(re.findall(r'(?:[\w./-]+/)?[\w.-]+\.(?:cjs|mjs|sh|py|ts|js)\b',text)))
        tools=sorted(set(re.findall(r'\b(?:node|bun|npm|npx|python3?|git|gh|cargo|dart|flutter|rg|jq|curl|shellcheck)\b', '\n'.join(re.findall(r'```(?:bash|sh|shell|zsh|powershell)?\s*\n(.*?)```',text,re.S)))))
        route,limit=ROUTES.get(source,('host guidance','Host reasoning required'))
        local_root=wf/'skills'/source
        script_index={}
        for ref in refs:
            candidates=[q.relative_to(wf).as_posix() for q in local_root.rglob(Path(ref).name) if q.is_file()]
            script_index[ref]={'local_candidates':candidates,'resolution':'BUNDLED_CANDIDATE' if candidates else 'NOT_LOCATED_BY_BASENAME'}
        entries.append({'file':rel,'name':name.group(1).strip() if name else p.parent.name,'source':source,'local_route':route,'limitations':limit,'script_reference_candidates':script_index,'command_candidates':tools,'mode':'LOCAL_ADAPTER_AND_HOST' if source in {'bug-hunter','gstack','ponytail','code-review'} else 'HOST_AND_CORE_CLI'})
    return entries

def status(root):
    node=shutil.which('node'); version=None
    if node:
        try:
            r=subprocess.run([node,'--version'],capture_output=True,text=True,timeout=5); version=r.stdout.strip() if r.returncode==0 else None
        except (OSError,subprocess.TimeoutExpired): pass
    major=re.match(r'v?(\d+)',version or '')
    scripts=['skills/bug-hunter/scripts/triage.cjs','skills/bug-hunter/scripts/source-config.cjs','skills/code-review/scripts/pr-analyzer.py']
    present=all((root/'workflow'/p).is_file() for p in scripts)
    return {'skills':sum(1 for _ in (root/'workflow/skills').rglob('SKILL.md')),'python':sys.version.split()[0],'git':bool(shutil.which('git')),'node':version,'triage':'READY' if present and major and int(major.group(1))>=22 else 'UNAVAILABLE','review_analysis':'READY' if (root/'workflow'/scripts[2]).is_file() else 'UNAVAILABLE','debt':'READY','bug_evidence':'READY' if present and major and int(major.group(1))>=22 and all((root/'workflow/skills/bug-hunter/scripts'/x).is_file() for x in ['schema-validate.cjs','schema-runtime.cjs','schema-catalog.cjs','generated-schema-validators.cjs']) else 'UNAVAILABLE','host_sessions':'REQUIRED_FOR_AI_ROLES','skill_downloads':False,'tool_availability':{x:bool(shutil.which(x)) for x in ['dart','flutter','cargo','ruff','shellcheck','clang-tidy','java']}}

def scoped_files(root, scopes):
    for s in scopes:
        e.require(s and s!='.' and not e.protected(s) and '\\' not in s and not s.startswith('-'),'Invalid or protected runtime scope: '+s)
        e.safe(root,s)
    raw=e.git(root,'ls-files','--cached','--others','--exclude-standard','-z')
    result=[]; skipped=[]
    for p in sorted(set(os.fsdecode(x) for x in raw.split(b'\0') if x)):
        if e.protected(p) or (scopes and not any(p==s.rstrip('/') or p.startswith(s.rstrip('/')+'/') for s in scopes)): continue
        try: q=e.safe(root,p)
        except ValueError: skipped.append({'path':p,'reason':'unsafe/symlink'}); continue
        if q.is_file(): result.append(p)
        elif q.exists(): skipped.append({'path':p,'reason':'not a regular file'})
    return result,skipped

def debt(root, scopes):
    files,skipped=scoped_files(root,scopes); findings=[]
    marker=re.compile(r'(?:#|//|/\*|\*)\s*(?:shortcut|ponytail):\s*(.*)',re.I)
    for p in files:
        q=root/p
        try:
            if q.stat().st_size>2_000_000: skipped.append({'path':p,'reason':'size limit'}); continue
            data=q.read_bytes()
            if b'\0' in data: continue
            for n,line in enumerate(data.decode('utf-8').splitlines(),1):
                m=marker.search(line)
                if m: findings.append({'path':p,'line':n,'comment':m.group(1).strip(),'trigger_needs_review':True})
        except (OSError,UnicodeError): skipped.append({'path':p,'reason':'unreadable text'})
    return {'status':'REPORT_ONLY','findings':findings,'coverage_gaps':skipped,'files_considered':len(files),'note':'Candidate markers only; validate ceiling and upgrade trigger using full Ponytail Debt skill.'}

def triage(root, scopes):
    e.require(status(root)['triage']=='READY','Bug Hunter triage requires Node.js >=22; install Node locally, then rerun doctor. No skills download required.')
    files,skipped=scoped_files(root,scopes)
    folder=e.safe(root,'.work/runtime'); folder.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=folder,prefix='triage-') as temp:
        mirror=Path(temp)/'app'; mirror.mkdir()
        unsupported=[]
        for p in files:
            # Some native/build formats remain outside the adapted triage source list.
            if Path(p).suffix.lower() in {'.kts','.cc','.cxx','.hh','.hxx','.xml','.gradle','.toml'}:
                unsupported.append(p)
            # Never follow symlinks or scan workflow files; copies cannot mutate application.
            source=e.safe(root,p)
            if source.stat().st_size>8_000_000:
                skipped.append({'path':p,'reason':'8 MB per-file triage limit'}); continue
            target=mirror/p; target.parent.mkdir(parents=True,exist_ok=True)
            try: shutil.copyfile(e.safe(root,p),target)
            except (OSError,ValueError): skipped.append({'path':p,'reason':'copy failed'})
        r=subprocess.run([shutil.which('node'),str(root/'workflow/skills/bug-hunter/scripts/triage.cjs'),'scan',str(mirror),'--max-depth','100'],cwd=mirror,capture_output=True,text=True,timeout=300)
        e.require(r.returncode==0,'Bug Hunter triage failed: '+r.stderr[-2000:]); data=json.loads(r.stdout)
        # Paths in the upstream scan order are relative to the isolated mirror.
        data['scanOrder']=[p.replace('\\','/') for p in data['scanOrder']]
        if 'riskMap' in data: data['riskMap']={k:[p.replace('\\','/') for p in v] for k,v in data['riskMap'].items()}
        e.require(all(p in files and not e.protected(p) for p in data['scanOrder']),'Triage returned out-of-scope paths')
        data['target']='application scope'; data['coverageLimitations']=[{**x,'path':str(x.get('path','')).replace(str(mirror),'').lstrip('/\\')} for x in data.get('coverageLimitations',[])]+skipped
        data['unsupported_application_files']=unsupported
        data['coverageLimitations'] += [{'path':p,'reason':'format not supported by upstream triage; use CGC and host review'} for p in unsupported]
        data['coverageComplete']=not data['coverageLimitations']; data['status']='REPORT_ONLY'; data['scope']=scopes or ['application']; data['note']='Deterministic upstream triage only; Hunter/Skeptic/Referee require independent host sessions.'
    e.atomic(folder/'triage.json',data); return data

def review_analysis(root, task_id):
    t=e.task(e.load(root),task_id); snap=e.current(root,t); diff=b''
    if snap['paths']: diff=e.git(root,'--literal-pathspecs','diff','--no-ext-diff','--no-textconv','HEAD','--',*snap['paths'])
    for p in snap['paths']:
        if not e.git(root,'--literal-pathspecs','ls-files','--',p) and (root/p).is_file():
            r=subprocess.run(['git','-C',str(root),'diff','--no-index','--no-ext-diff','--no-textconv','--',os.devnull,p],capture_output=True)
            e.require(r.returncode in (0,1),'Unable to diff new file: '+p); diff+=r.stdout
    folder=e.safe(root,'.work/runtime'); folder.mkdir(parents=True,exist_ok=True)
    script=root/'workflow/skills/code-review/scripts/pr-analyzer.py'
    if not diff: return {'status':'REPORT_ONLY','task':task_id,'diff_hash':snap['hash'],'output':'No application diff.'}
    r=subprocess.run([sys.executable,str(script),'--stats'],input=diff,cwd=root,capture_output=True,timeout=60)
    e.require(r.returncode==0,'PR analyzer failed: '+r.stderr.decode(errors='replace')[-2000:]); e.require(e.current(root,t)==snap,'Application changed during analysis')
    result={'status':'REPORT_ONLY','task':task_id,'diff_hash':snap['hash'],'output':r.stdout.decode(errors='replace'),'note':'Upstream PR analyzer measures diff complexity; not approval or independent review.'}; e.atomic(folder/(task_id+'-review-analysis.json'),result); return result


def bug_evidence(root, task_id, hunter, skeptic, referee):
    e.require(status(root)['bug_evidence']=='READY','Bug Hunter evidence validator requires local Node.js >=22 and bundled validators')
    t=e.task(e.load(root),task_id); snap=e.current(root,t); artifacts={}; values={}
    for role, kind, name in [('hunter','findings',hunter),('skeptic','skeptic',skeptic),('referee','referee',referee)]:
        p=Path(name)
        e.require(not p.is_absolute() and p.parts and p.parts[0]=='.work' and p.suffix=='.json','Evidence must be a JSON file under .work/')
        q=e.safe(root,name); e.require(q.is_file() and q.stat().st_size<=8_000_000,'Evidence file missing or too large')
        raw=q.read_bytes()
        r=subprocess.run([shutil.which('node'),str(root/'workflow/skills/bug-hunter/scripts/schema-validate.cjs'),kind,str(q)],cwd=root,capture_output=True,text=True,timeout=60)
        e.require(r.returncode==0,'Invalid '+role+' evidence: '+(r.stdout+r.stderr)[-3000:]); e.require(q.read_bytes()==raw,'Evidence changed during validation')
        artifacts[role]={'path':name,'sha256':hashlib.sha256(raw).hexdigest(),'schema':kind}; values[role]=json.loads(raw)
    ids={role:[x['bugId'] for x in rows] for role,rows in values.items()}
    e.require(all(len(set(v))==len(v) for v in ids.values()),'Duplicate Bug Hunter IDs')
    e.require(set(ids['hunter'])==set(ids['skeptic'])==set(ids['referee']),'Every claim must have a Skeptic response and Referee verdict')
    app_files,_=scoped_files(root,[])
    for f in values['hunter']:
        e.require(f['file'] in app_files and not e.protected(f['file']),'Finding outside application files: '+f['file'])
    e.require(e.current(root,t)==snap,'Diff changed during evidence validation')
    result={'status':'VALIDATED','task':task_id,'diff_hash':snap['hash'],'artifacts':artifacts,'confirmed_ids':[x['bugId'] for x in values['referee'] if x['verdict']=='REAL_BUG'],'confirmed_paths':{f['bugId']:f['file'] for f in values['hunter'] if f['bugId'] in {x['bugId'] for x in values['referee'] if x['verdict']=='REAL_BUG'}},'unresolved_ids':[x['bugId'] for x in values['referee'] if x['verdict']=='MANUAL_REVIEW'],'note':'Schema and ID consistency only; does not attest independent execution, correctness, coverage or approval.'}
    folder=e.safe(root,'.work/runtime'); folder.mkdir(parents=True,exist_ok=True); e.atomic(folder/(task_id+'-bug-evidence.json'),result); return result
