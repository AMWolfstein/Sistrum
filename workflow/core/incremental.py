"""Per-command evidence reuse. Unknown inputs, device and side-effectful checks run fresh.

A scoped cache is an explicit, owner-approved assertion of the complete read set,
not an inference from CGC. All cache decisions are local and fail closed.
"""
import os, pathlib, platform, shutil, sys
from . import engine as e, evidence as ev

VERSION='incremental-v1'

def validate_policy(c):
    policy=c.get('cache_inputs')
    if policy is None: return
    e.require(isinstance(policy,dict) and {'paths','external_env','reason','owner_approved'}<=set(policy)<={'paths','external_env','reason','owner_approved','external_tools','artifacts'},'cache_inputs requires paths, external_env, reason, owner_approved')
    e.require(policy['owner_approved'] is True and isinstance(policy['reason'],str) and policy['reason'].strip(),'Scoped reuse needs explicit owner approval and a complete-input rationale')
    paths=policy['paths']; external=policy['external_env']
    e.require(isinstance(paths,list) and paths and all(isinstance(p,str) and p and p!='.' and not pathlib.Path(p).is_absolute() and '..' not in pathlib.Path(p).parts and not e.protected(p) and not any(x in p for x in '*?[]\\') for p in paths),'Cache input paths must be explicit application files/directories')
    e.require(isinstance(external,list) and all(isinstance(p,str) and e.re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]*',p) for p in external),'external_env must name environment variables containing input paths')
    tools=policy.get('external_tools',[])
    e.require(isinstance(tools,list) and all(isinstance(x,str) and e.re.fullmatch(r'[A-Za-z0-9_.+-]+',x) for x in tools),'external_tools must name executable dependencies')
    category=kind(c)
    e.require(category in {'flutter-host','dart-format','dart-analyze','python-host','flutter-apk'},'Only supported direct host commands may use scoped evidence reuse')
    outputs=policy.get('artifacts',[])
    e.require(isinstance(outputs,list) and all(isinstance(x,str) and x.startswith('build/') and x.endswith('.apk') and '..' not in pathlib.Path(x).parts and not any(y in x for y in '*?[]\\') for x in outputs),'Artifacts must be explicit build/ APK paths')
    if category=='flutter-apk':
        e.require(outputs and 'JAVA_HOME' in external and bool({'ANDROID_HOME','ANDROID_SDK_ROOT'}&set(external)),'APK reuse requires explicit outputs and Java/Android SDK input paths')
        e.require({'android','lib','pubspec.yaml','pubspec.lock'}<=set(paths),'APK reuse requires Android, Dart, package and lockfile inputs plus all other actual inputs')
    else: e.require(not outputs,'Artifact policy is only for supported APK builds')


def kind(c):
    argv=c['argv']; exe=pathlib.Path(argv[0]).name.lower(); args=argv[1:]
    if any('integration_test' in x or x in {'-d','--device-id','--web','--update-goldens','--coverage','--machine'} or x.startswith(('--device-id=','--platform=','--reporter=')) for x in args): return None
    if exe in {'flutter','flutter.bat'} and args[:2]==['build','apk'] and '--no-pub' in args and all(x in {'--no-pub','--debug','--profile','--release','--split-per-abi'} or x.startswith(('--dart-define=','--target-platform=')) for x in args[2:]): return 'flutter-apk'
    if exe in {'flutter','flutter.bat'} and len(args)>1 and args[0]=='test' and '--no-pub' in args:
        # Only simple host test invocations. Unknown options may alter execution or outputs.
        if all(x=='--no-pub' or x.startswith('--dart-define=') or (not x.startswith('-') and (x=='test' or x.startswith('test/'))) for x in args[1:]): return 'flutter-host'
    if exe in {'dart','dart.exe','dart.bat'} and args[:1]==['format'] and '--output=none' in args and '--set-exit-if-changed' in args: return 'dart-format'
    if exe in {'flutter','flutter.bat','dart','dart.exe'} and args[:1]==['analyze'] and '--no-pub' in args: return 'dart-analyze'
    if (exe.startswith('python') or exe.startswith('pypy')) and args[:2]==['-m','unittest']: return 'python-host'
    return None


class Inventory:
    """Read actual input bytes, including ignored files under explicitly declared roots.
    Budget exhaustion is a cache MISS, never a partial digest.
    """
    def __init__(self): self.rows={}; self.bytes=0
    def add(self,p):
        p=pathlib.Path(p)
        if p.is_symlink(): raise ValueError('symlink input')
        if not p.exists(): raise ValueError('missing input '+p.name)
        if p.is_dir():
            def fail(error): raise error
            for folder,dirs,files in os.walk(p,followlinks=False,onerror=fail):
                dirs.sort(); files.sort()
                # Git internals are not declared application inputs. Reject other symlinks.
                dirs[:]=[d for d in dirs if d!='.git']
                for d in dirs:
                    if (pathlib.Path(folder)/d).is_symlink(): raise ValueError('symlink input directory')
                for f in files:
                    if f=='.git': continue
                    self.add(pathlib.Path(folder)/f)
            return
        if not p.is_file(): raise ValueError('nonregular input')
        key=str(p.resolve())
        if key in self.rows: return
        st=p.stat(); self.bytes+=st.st_size
        if len(self.rows)>=80000 or self.bytes>3*1024**3: raise ValueError('input fingerprint limit')
        sha=ev.file_hash(p); after=p.stat()
        if (st.st_size,st.st_mtime_ns,st.st_ino)!=(after.st_size,after.st_mtime_ns,after.st_ino): raise ValueError('input changed during hashing')
        self.rows[key]=[sha,st.st_mode & 0o111]


def flutter_inputs(root,exe,inv):
    from urllib.parse import urlparse,unquote
    import json
    sdk=exe.parent.parent
    if not (sdk/'bin/cache/flutter_tools.snapshot').is_file(): raise ValueError('Flutter SDK path not established')
    for p in ('bin/flutter','bin/internal','bin/cache/flutter_tools.snapshot','bin/cache/dart-sdk','bin/cache/engine.stamp'):
        inv.add(sdk/p)
    host={'Linux':'linux','Darwin':'darwin','Windows':'windows'}.get(platform.system()); arch={'x86_64':'x64','AMD64':'x64','aarch64':'arm64','arm64':'arm64'}.get(platform.machine())
    if not host or not arch: raise ValueError('unknown host runtime')
    inv.add(sdk/f'bin/cache/artifacts/engine/{host}-{arch}')
    config=root/'.dart_tool/package_config.json'; inv.add(config)
    for item in json.loads(config.read_text())['packages']:
        uri=item['rootUri']; parsed=urlparse(uri)
        if parsed.scheme=='file' and not parsed.netloc: pkg=pathlib.Path(unquote(parsed.path)).resolve()
        elif not parsed.scheme and not parsed.netloc: pkg=(config.parent/unquote(uri)).resolve()
        else: raise ValueError('unsupported package URI')
        if pkg==root: continue # current project is covered by approved roots and manifest
        inv.add(pkg)


def fingerprint(root,c,manifest):
    """No automatic reuse for commands with unreviewed external or dynamic dependencies."""
    policy=c.get('cache_inputs')
    if not policy: return None
    try:
        validate_policy(c)
        if manifest.get('gaps'): return None
        if c.get('cwd','.')!='.': return None
        exe=shutil.which(c['argv'][0])
        if not exe: return None
        exe=pathlib.Path(exe).resolve(); inv=Inventory(); inv.add(exe)
        for name in policy['paths']: inv.add(e.safe(root,name))
        for name in policy['external_env']:
            if not os.environ.get(name): return None
            inv.add(pathlib.Path(os.environ[name]).resolve())
        for tool in policy.get('external_tools',[]):
            resolved=shutil.which(tool)
            if not resolved: return None
            inv.add(pathlib.Path(resolved).resolve())
        category=kind(c)
        if category in {'flutter-host','dart-analyze','flutter-apk'}:
            flutter_inputs(root,exe,inv)
            # Mandatory basic Dart read set in addition to the owner-approved application inputs.
            for name in (('lib','pubspec.yaml','pubspec.lock') if category=='flutter-apk' else ('lib','test','pubspec.yaml','pubspec.lock')):
                if (root/name).exists(): inv.add(e.safe(root,name))
            if category=='flutter-host' and not (root/'test').is_dir(): return None
        elif category=='dart-format':
            # A formatter can consume package language versions and configuration.
            inv.add(root/'.dart_tool/package_config.json')
            inv.add(exe.parent.parent)
            targets=[x for x in c['argv'][2:] if not x.startswith('-')]
            if not targets or any(x=='.' for x in targets): return None
            for target in targets: inv.add(e.safe(root,target))
        elif category=='python-host':
            # sys.path describes this interpreter, not a different venv or wrapper.
            if exe!=pathlib.Path(sys.executable).resolve() or os.path.abspath(shutil.which(c['argv'][0]))!=os.path.abspath(sys.executable): return None
            # The standard library and site packages can affect unittest behavior.
            for path in sys.path:
                if path and pathlib.Path(path).is_absolute() and pathlib.Path(path).is_dir() and pathlib.Path(path).resolve()!=root:
                    # Avoid scanning the workflow itself or a parent of the project.
                    p=pathlib.Path(path).resolve()
                    if root.is_relative_to(p) or p.is_relative_to(root/'workflow'): continue
                    inv.add(p)
        # Always include project configuration, dependency declarations and lockfiles,
        # even if not listed in the scope. A new configuration file invalidates reuse.
        config={p:h for p,h in manifest['files'].items() if pathlib.Path(p).name in {'analysis_options.yaml','dart_test.yaml','pytest.ini','pyproject.toml','.gitignore','.gitattributes','.metadata','pubspec.yaml','pubspec.lock','Cargo.toml','Cargo.lock','CMakeLists.txt','build.gradle','build.gradle.kts','settings.gradle','settings.gradle.kts','gradle.properties','gradle-wrapper.properties','libs.versions.toml','package.json','package-lock.json','requirements.txt'} or pathlib.Path(p).suffix=='.lock' or pathlib.Path(p).name.endswith('.lockfile')}
        return ev.digest({'version':VERSION,'check':c,'inputs':inv.rows,'config':config,'environment':ev.environment(root,[c]),'platform':platform.uname()._asdict()})
    except (OSError,ValueError,TypeError,KeyError,RuntimeError): return None


def artifact_hash(root,c):
    outputs=(c.get('cache_inputs') or {}).get('artifacts',[])
    if not outputs: return None
    try:
        rows={}
        for name in outputs:
            p=e.safe(root,name)
            if not p.is_file() or e.git(root,'ls-files','--',name): return None
            if not e.git(root,'check-ignore','--',name,check=False): return None
            rows[name]=ev.file_hash(p)
        return ev.digest(rows)
    except (OSError,ValueError): return None


def archived_records(t):
    if t.get('engineering_policy')!='unified-v1': return []
    # Each material amendment retains its old, independently validated epoch.
    # Administrative epochs retain the same history, so skip their duplicate snapshots.
    return [v for a in t.get('amendments',[]) if a.get('action')!='administrative'
            for v in a['before'].get('verification_history',[]) if v.get('diff',{}).get('base')==t.get('base')]


def source_records(t):
    rows=archived_records(t)+list(t.get('verification_history',[]))
    if t.get('verification') and t['verification'] not in rows: rows.append(t['verification'])
    return list({v['record_hash']:v for v in rows}.values())


def cached_row(root,t,c,key):
    if not key: return None
    # Mixed or failed evidence for the same inputs is never eligible for reuse.
    rows=source_records(t)
    if any(r.get('name')==c['name'] and r.get('input_fingerprint')==key and r.get('status')!='PASS' for v in rows+diagnostics(root,t) for r in v.get('results',[])): return None
    for v in reversed(rows):
        if v.get('incremental_version')!=VERSION or (t.get('engineering_policy')!='unified-v1' and v.get('checks_hash')!=ev.digest(t['checks'])): continue
        if not ev.record_valid(v): continue
        for row in v.get('results',[]):
            if row.get('name')!=c['name'] or row.get('argv')!=c['argv'] or row.get('required')!=c.get('required',True) or row.get('input_fingerprint')!=key: continue
            # A newer failure/unknown result for the same inputs must not be hidden by an older PASS.
            if row.get('status')!='PASS' or row.get('returncode')!=0: return None
            if row.get('execution')!='EXECUTED': continue
            if kind(c)=='flutter-apk' and (not row.get('artifact_hash') or artifact_hash(root,c)!=row['artifact_hash']): continue
            try:
                p=e.safe(root,row['log'])
                if pathlib.Path(row['log']).parts[:2]!=('.work','evidence') or ev.file_hash(p)!=row['sha256']: return None
            except (ValueError,KeyError,OSError): return None
            return {**row,'seconds':0,'execution':'REUSED','source_record_hash':v['record_hash'],'original_seconds':row['seconds'],'cache_status':'MATCHED_APPROVED_INPUTS'}
    return None


def local_valid(root,t,v):
    if v.get('incremental_version')!=VERSION: return True
    try:
        manifest=ev.manifest(root)
        if v.get('input_hash')!=ev.digest(manifest): return False
        for c,row in zip(t['checks'],v['results']):
            if kind(c)=='flutter-apk' and row.get('artifact_hash') and artifact_hash(root,c)!=row['artifact_hash']: return False
            if row.get('execution')!='REUSED': continue
            key=fingerprint(root,c,manifest)
            if not key or key!=row.get('input_fingerprint'): return False
            if kind(c)=='flutter-apk' and (not row.get('artifact_hash') or artifact_hash(root,c)!=row['artifact_hash']): return False
            sources=[x for x in source_records(t) if x.get('record_hash')==row.get('source_record_hash')]
            if len(sources)!=1: return False
            source=sources[0]
            if not ev.record_valid(source): return False
            match=next((r for r in source.get('results',[]) if r.get('name')==row['name'] and r.get('execution')=='EXECUTED'),None)
            if not match or any(match.get(k)!=row.get(k) for k in ('argv','status','returncode','required','log','sha256','input_fingerprint','artifact_hash')): return False
        return True
    except (OSError,ValueError,TypeError,KeyError): return False


def diagnostics(root,t):
    folder=e.safe(root,f'.work/evidence/{t["id"]}/diagnostic')
    rows=[]
    if folder.is_dir():
        import json
        for p in sorted(folder.glob('*/record.json')):
            try:
                if not p.resolve().is_relative_to(folder.resolve()): continue
                v=json.loads(p.read_text());
                if v.get('diagnostic_only') is True and v.get('checks_hash')==ev.digest(t['checks']) and ev.verify_logs(root,v): rows.append(v)
            except (OSError,ValueError,TypeError): continue
    return rows

def reliability(t,root=None):
    groups={}
    for v in source_records(t)+(diagnostics(root,t) if root is not None else []):
        for r in v.get('results',[]):
            if r.get('execution')=='REUSED' or r.get('status') not in {'PASS','FAIL'}: continue
            key=(r.get('name'),r.get('input_fingerprint') or ev.digest([v.get('input_hash'),v.get('environment_hash'),v.get('checks_hash')]))
            groups.setdefault(key,[]).append(r)
    return [{'name':name,'status':'MIXED_RESULTS_REVIEW_REQUIRED','passes':sum(r['status']=='PASS' for r in rows),'failures':sum(r['status']=='FAIL' for r in rows)} for (name,_),rows in groups.items() if {r['status'] for r in rows}=={'PASS','FAIL'}]


def validate_history(t,history):
    previous={v['record_hash']:v for v in archived_records(t)}
    for v in history:
        if v.get('incremental_version')==VERSION:
            e.require(not v.get('diagnostic_only'),'Diagnostic evidence cannot authorize delivery')
            e.require(len(v.get('results',[]))==len(t['checks']),'Incomplete incremental verification')
            for c,row in zip(t['checks'],v['results']):
                e.require(row.get('name')==c['name'] and row.get('argv')==c['argv'] and row.get('required')==c.get('required',True) and row.get('execution') in {'EXECUTED','REUSED'},'Incremental check contract mismatch')
                if row['execution']=='REUSED':
                    e.require(t.get('phase')!='final' and c.get('cache_inputs') and row.get('status')=='PASS' and ev.valid_hash(row.get('input_fingerprint')),'Ineligible reused evidence')
                    source=previous.get(row.get('source_record_hash'),{})
                    match=next((x for x in source.get('results',[]) if x.get('name')==row['name'] and x.get('execution')=='EXECUTED'),None)
                    e.require(match and all(match.get(k)==row.get(k) for k in ('argv','required','status','returncode','log','sha256','input_fingerprint','artifact_hash')),'Reused evidence must bind a prior executed check')
        previous[v['record_hash']]=v
