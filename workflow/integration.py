"""Optional analysis and deterministic routing; never substitutes for tests."""
import json, pathlib, subprocess, os, shutil

def route(paths, mode):
    skills=['superpowers-main/executing-plans','superpowers-main/test-driven-development','ponytail','deepseek-stack-main/ds-blast-radius']
    if any(p.endswith(('.kt','.kts')) for p in paths): skills += ['ECC-main/kotlin-patterns','ECC-main/kotlin-coroutines-flows','ECC-main/kotlin-testing','ECC-main/android-clean-architecture']
    if any(p.endswith(('.cpp','.c','.h','.hpp')) for p in paths): skills += ['ECC-main/cpp-coding-standards','ECC-main/cpp-testing']
    if mode=='update': skills += ['ECC-main/search-first','ECC-main/documentation-lookup']
    if mode in ('audit','refactor'): skills += ['deepseek-stack-main/ds-design-audit','deepseek-stack-main/ds-sharpen']
    if any('plugin' in p.lower() or 'network' in p.lower() for p in paths): skills += ['ECC-main/security-review']
    return skills

def paths(git):
    return sorted({os.fsdecode(p) for p in (git('diff','--name-only','-z','HEAD')+git('ls-files','--others','--exclude-standard','-z')).split(b'\0') if p and not p.startswith(b'workflow/') and p != b'AGENTS.md'})

def graph(root, runtime, changed):
    py=runtime/'venv'/('Scripts/python.exe' if os.name=='nt' else 'bin/python')
    if not py.exists(): return {'status':'UNAVAILABLE','reason':'Run setup'}
    args=[str(py),str(root/'workflow/codegraph/code_tools.py'),'update']
    # Deleted files require full reconciliation; no partial update in that case.
    if changed and all((root/p).is_file() for p in changed) and (runtime/'codegraph/map.json').exists(): args+=['--paths',*changed]
    try:
        r=subprocess.run(args,cwd=root,capture_output=True,text=True,timeout=600,env={**os.environ,'CGC_PYTHON':str(py),'CGC_PARSER_CACHE':str(runtime/'parsers')})
        return {'status':'OK' if r.returncode==0 else 'FAILED','output':r.stdout[-12000:],'error':r.stderr[-4000:]}
    except (OSError,subprocess.TimeoutExpired) as e: return {'status':'UNAVAILABLE','reason':str(e)}

def tools_status():
    return {n:shutil.which(n) for n in ('ktlint','jscpd','cppcheck')}
