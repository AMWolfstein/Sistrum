"""Install dependencies for bundled sources; never clone or download repositories."""
import argparse, json, os, pathlib, subprocess, sys, venv, shutil
W=pathlib.Path(__file__).resolve().parent; R=W/'runtime'
def python(v): return v/('Scripts/python.exe' if os.name=='nt' else 'bin/python')
def run(*args,**kw): return subprocess.check_output([str(a) for a in args],text=True,**kw)
def main():
 p=argparse.ArgumentParser(); p.add_argument('--offline',action='store_true'); p.add_argument('--skills',action='store_true',help='Compatibility flag: skills are already bundled'); p.add_argument('--desloppify',action='store_true'); p.add_argument('--analyzers',action='store_true'); a=p.parse_args()
 if sys.version_info<(3,11): raise SystemExit('Python 3.11+ required')
 R.mkdir(exist_ok=True); v=R/'venv'; py=python(v)
 if not py.exists():
  if a.offline: raise SystemExit('Offline setup requires existing environment')
  venv.EnvBuilder(with_pip=True).create(v)
 if not a.offline: print(run(py,'-m','pip','install','--no-deps','-r',W/'codegraph/requirements.txt'))
 env={**os.environ,'CGC_PYTHON':str(py),'CGC_PARSER_CACHE':str(R/'parsers')}
 for cmd in ['compat', 'parsers' if a.offline else 'prefetch']:
  result=json.loads(run(py,W/'codegraph/cgc_adapter.py',cmd,env=env,cwd=W.parent)); print(json.dumps(result,indent=2))
  if result.get('compatible') is False or result.get('ready') is False or result.get('missing') or result.get('cgc_available') is False: raise SystemExit('CGC setup incomplete')
 if a.desloppify:
  d=R/'desloppify-venv'; dp=python(d)
  if not dp.exists() and a.offline: raise SystemExit('Offline setup requires existing Desloppify environment')
  if not dp.exists(): venv.EnvBuilder(with_pip=True).create(d)
  args=[dp,'-m','pip','install','--no-deps']; args+=['--no-index','--no-build-isolation'] if a.offline else []
  print(run(*args,W/'vendor/desloppify')); print(run(dp,'-m','desloppify','--help'))
 if a.analyzers:
  import advanced
  advanced.install_analyzers(W,a.offline)
 import git_guard
 git_guard.install()
 print('Setup complete; bundled skills available in workflow/skills.')
if __name__=='__main__': main()
