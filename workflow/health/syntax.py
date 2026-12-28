"""Optional multi-language syntax providers; failures remain explicit coverage gaps."""
import json
from pathlib import Path
import shutil
import subprocess
from core import engine as e


def _run(command, items, env=None):
    if not items: return []
    try:
        run=subprocess.run(command,input=json.dumps(items),text=True,capture_output=True,env=env,timeout=120)
        if run.returncode: raise ValueError(run.stderr[-350:] or 'Parser worker failed')
        rows=json.loads(run.stdout)
        if not isinstance(rows,list) or sorted(r['path'] for r in rows)!=sorted(i['path'] for i in items):
            raise ValueError('Incomplete parser worker inventory')
        return rows
    except (OSError,ValueError,TypeError,KeyError,subprocess.TimeoutExpired) as exc:
        return [{'path':i['path'],'status':'UNAVAILABLE','reason':str(exc)[:350]} for i in items]


def inspect(root, files):
    from .syntax_worker import GRAMMARS
    from codegraph import cgc_adapter as cgc
    parsed=[]; gaps=[]; items=[]
    for path,lang in files:
        if lang=='python': continue
        try:
            p=e.safe(root,path)
            if p.suffix.lower() not in GRAMMARS: raise ValueError('No supported syntax grammar')
            if p.stat().st_size>2_000_000: raise ValueError('Syntax size limit')
            items.append({'path':path,'absolute':str(p),'lang':lang})
        except (OSError,ValueError) as exc: gaps.append({'path':path,'status':'UNAVAILABLE','reason':str(exc)})
    worker=Path(__file__).with_name('syntax_worker.py')
    # Use the pinned existing CGC interpreter and cache, without prefetching.
    python=cgc.python_path(root)
    rows=_run([str(python),'-I',str(worker)],items,cgc.parser_environment(root)) if python.is_file() else []
    by_path={r['path']:r for r in rows}
    # Use an already installed TypeScript compiler (not project package discovery).
    tsc=shutil.which('tsc'); node=shutil.which('node')
    module=Path(tsc).resolve().parent.parent/'lib/typescript.js' if tsc else None
    fallback=[i for i in items if i['lang'] in {'javascript','typescript'} and by_path.get(i['path'],{}).get('status')!='PARSED']
    if node and module and module.is_file():
        for r in _run([node,str(Path(__file__).with_name('typescript_worker.cjs')),str(module)],fallback): by_path[r['path']]=r
    for i in items:
        row=by_path.get(i['path'],{'path':i['path'],'status':'UNAVAILABLE','reason':'No cached CGC grammar or supported installed compiler'})
        if row['status']=='PARSED': parsed.append(row)
        else: gaps.append(row)
    return parsed,gaps
