import os, pathlib, subprocess, sys, shlex
from . import engine as e

def gitpath(root,name):
    p=pathlib.Path(e.git(root,'rev-parse','--git-path',name).decode().strip()); return p if p.is_absolute() else root/p

def agents_content(root):
    template=(root/'workflow/templates/AGENTS.md').read_text(encoding='utf-8')
    e.require(template.startswith('# Mandatory local development workflow'), 'Invalid AGENTS.md template')
    return template

def install_agents(root):
    path=root/'AGENTS.md'; new=agents_content(root)
    e.require(not path.is_symlink(), 'AGENTS.md is a symlink')
    if path.exists():
        e.require(path.read_text(encoding='utf-8')==new, 'AGENTS.md already exists and differs; fresh installation requires an absent or matching instruction file')
    else:
        path.write_text(new,encoding='utf-8')

def agents_current(root):
    try:
        path=root/'AGENTS.md'
        return not path.is_symlink() and path.is_file() and path.read_text(encoding='utf-8')==agents_content(root)
    except (OSError,ValueError):
        return False

def install(root,offline=False,reviewer_key=None,owner_key=None):
    e.require(pathlib.Path(e.git(root,'rev-parse','--show-toplevel').decode().strip()).resolve()==root,'Run at repository root')
    e.graph_integrity(root)
    ignore=gitpath(root,'info/exclude'); ignore.parent.mkdir(parents=True,exist_ok=True)
    text=ignore.read_text() if ignore.exists() else ''
    if '/.work/' not in text.splitlines(): ignore.write_text(text+'\n/.work/\n')
    e.require(not e.git(root,'ls-files','--','.work'),'Tracked .work files must be removed manually')
    # No import or discovery of previous task registries.
    e.require(not (root/'workflow/records/registry.json').exists() or e.load(root).get('version')==1,'Incompatible registry; install into a clean workflow folder')
    configured=e.git(root,'config','--get','core.hooksPath',check=False).decode().strip()
    e.require(not configured,'Custom core.hooksPath configured; integrate hook manually before setup')
    marker='# SISTRUM WORKFLOW V1'
    hook_names=('pre-commit','commit-msg','pre-push')
    for name in hook_names:
        hook=gitpath(root,'hooks/'+name); hook.parent.mkdir(parents=True,exist_ok=True)
        if hook.exists(): e.require(marker in hook.read_text(errors='replace'), 'Existing custom '+name+' hook; integrate manually')
    from .signing import configure
    configure(root,reviewer_key,owner_key)
    install_agents(root)
    for name in hook_names:
        hook=gitpath(root,'hooks/'+name)
        hook.write_text('#!/bin/sh\n'+marker+'\nroot=$(git rev-parse --show-toplevel) || exit 1\ncd "$root" || exit 1\nexec '+shlex.quote(sys.executable.replace('\\','/'))+' workflow/work.py hook '+name+(' "$1"' if name=='commit-msg' else '')+'\n'); hook.chmod(0o755)
    ci=root/'.github/workflows/workflow-integrity.yml'; template=root/'workflow/templates/workflow-integrity.yml'
    e.require(not ci.is_symlink() and (not ci.exists() or ci.read_bytes()==template.read_bytes()),'Existing different workflow-integrity.yml; do not overwrite')
    ci.parent.mkdir(parents=True,exist_ok=True); ci.write_bytes(template.read_bytes())
    with e.transaction(root) as s: e.validate(s)
    venv=root/'.work/code-tools-python'; py=venv/('Scripts/python.exe' if os.name=='nt' else 'bin/python')
    cgc='NOT_RUN'
    if not offline:
        if not py.exists(): subprocess.run([sys.executable,'-m','venv',str(venv)],check=True,cwd=root)
        subprocess.run([str(py),'-m','pip','install','--no-deps','-r',str(root/'workflow/codegraph/requirements.txt')],check=True,cwd=root)
        subprocess.run([sys.executable,str(root/'workflow/codegraph/cgc_adapter.py'),'--root',str(root),'prefetch'],check=True,cwd=root); cgc='PROVISIONED'
    elif py.exists(): cgc='EXISTING_UNVERIFIED'
    from .runtime import status
    return {'status':'PASS','skills':'LOCAL','cgc':cgc,'runtime':status(root),'review_and_owner_keys':'CONFIGURED','note':'Commit workflow setup separately before application tasks.'}
