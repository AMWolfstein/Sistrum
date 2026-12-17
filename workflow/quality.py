"""Read-only, advisory Desloppify comparisons against committed code."""
import json, os, pathlib, subprocess, tempfile, shutil

EXT={'kotlin':{'.kt','.kts'},'cxx':{'.c','.cc','.cpp','.cxx','.h','.hh','.hpp','.hxx'}}

def eligible(p,scope):
    under=lambda r: r in ('','.') or p==r.rstrip('/') or p.startswith(r.rstrip('/')+'/')
    if p=='AGENTS.md' or p.startswith('workflow/') or any(under(x) for x in scope['exclude']): return False
    return any(under(r) for r in scope['roots']) and not any(x in pathlib.PurePosixPath(p).parts for x in ('build','.gradle','vendor','third_party')) and any(pathlib.PurePosixPath(p).suffix.lower() in e for e in EXT.values())

def changed(git,base,scope):
    return sorted({os.fsdecode(p) for p in (git('diff','--no-renames','--name-only','-z',base)+git('ls-files','--others','--exclude-standard','-z')).split(b'\0') if p and eligible(os.fsdecode(p),scope)})

def compare(before,after):
    if before.get('status')!='OK' or after.get('status')!='OK': return {'status':'INCOMPLETE','before':before,'after':after}
    a,b=before['issues'],after['issues']
    return {'status':'OK','new':[b[k] for k in sorted(b.keys()-a.keys())],'no_longer_reported':[a[k] for k in sorted(a.keys()-b.keys())],'persistent_count':len(a.keys() & b.keys()),'before_count':len(a),'after_count':len(b)}

def scan(py,workspace,lang):
    state=workspace.parent/'state.json'; state.unlink(missing_ok=True)
    # Fresh state and isolated working directory prevent stale findings or repo writes.
    try:
        r=subprocess.run([str(py),'-m','desloppify','--lang',lang,'scan','--path','.', '--state',str(state)],cwd=workspace,capture_output=True,text=True,timeout=900)
        if r.returncode or not state.is_file(): return {'status':'FAILED','exit':r.returncode,'error':r.stderr[-2000:]}
        raw=json.loads(state.read_text()); issues=raw['work_items'] if 'work_items' in raw else raw['issues']  # state v3 renamed issues
        if not isinstance(issues,dict): raise ValueError('Invalid issues schema')
        return {'status':'OK','issues':{k:{'id':k,**{f:v.get(f) for f in ('file','detector','summary','confidence','tier')}} for k,v in issues.items() if v.get('status','open')=='open'}}
    except (OSError,ValueError,KeyError,TypeError,subprocess.TimeoutExpired) as e: return {'status':'FAILED','error':str(e)}

def verify(root,runtime,git,base,scope,full=False):
    paths=changed(git,base,scope)
    if not paths and not full: return {'status':'NOT_NEEDED','reason':'No supported source changes'}
    py=runtime/'desloppify-venv'/('Scripts/python.exe' if os.name=='nt' else 'bin/python')
    if not py.is_file(): return {'status':'UNAVAILABLE','reason':'Run setup --desloppify','paths':paths}
    old={os.fsdecode(p) for p in git('ls-tree','-r','--name-only','-z',base,'--',*scope['roots']).split(b'\0') if p}
    current={os.fsdecode(p) for p in (git('ls-files','-z','--',*scope['roots'])+git('ls-files','--others','--exclude-standard','-z','--',*scope['roots'])).split(b'\0') if p}
    scopes=sorted({str(pathlib.PurePosixPath(p).parent) for p in paths})
    selected=lambda p: eligible(p,scope) and (full or any(s=='.' or p.startswith(s+'/') for s in scopes))
    results={}
    with tempfile.TemporaryDirectory(prefix='workflow-quality-') as td:
        work=pathlib.Path(td)/'source'
        for lang,ext in EXT.items():
            candidates={p for p in old|current if selected(p) and pathlib.PurePosixPath(p).suffix.lower() in ext}
            if not candidates: continue
            scans=[]
            for previous in (True,False):
                shutil.rmtree(work,ignore_errors=True); work.mkdir()
                for p in sorted(candidates & (old if previous else current)):
                    dest=work/p; src=root/p
                    if not previous and (not src.is_file() or src.is_symlink()): continue
                    dest.parent.mkdir(parents=True,exist_ok=True)
                    if previous: dest.write_bytes(git('show',base+':'+p))
                    else: shutil.copyfile(src,dest)
                scans.append(scan(py,work,lang) if any(p.is_file() for p in work.rglob('*')) else {'status':'OK','issues':{}})
            results[lang]=compare(*scans)
    return {'status':'OK' if all(v['status']=='OK' for v in results.values()) else 'INCOMPLETE','base':base,'scope':'full' if full else 'affected_directories','paths':paths,'results':results,'policy':'Advisory candidates only; reviewer verifies with CGC/compiler/tests; confirmed debt via knowledge command. No score or autofix.'}
