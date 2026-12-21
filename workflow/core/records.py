"""Storage adapter: historical v1/v2 indices remain readable; compact layout 3 is current."""
import json
from pathlib import Path
from . import records_legacy as legacy, compact_records as compact
from .records_legacy import REG,PREFIX,REF,SECTIONS,raw,sha,identifier,ticket_md,review_md

def archive_path(p):
    return p.startswith(PREFIX+'evidence-archive/') or (p.startswith(PREFIX) and len(Path(p).parts)>4 and Path(p).parts[2] in {'missions','tors'} and Path(p).parts[4]=='evidence')

def managed(p):
    return legacy.managed(p) and not archive_path(p)

def task_dir(i,t): return compact.task_dir(i,t)
def render(state): return compact.render(state)
def decode(index,read):
    return compact.decode(index,read) if index.get('layout')==compact.LAYOUT else legacy.decode(index,read)

def load(root):
    from . import engine as e
    p=e.safe(root,REG)
    return decode(json.loads(p.read_bytes()),lambda x:e.safe(root,x).read_bytes()) if p.exists() else e.empty()

def index_at(root,rev):
    from . import engine as e
    b=e.git(root,'show',(':' if rev=='INDEX' else rev+':')+REG,check=False)
    return json.loads(b) if b else None

def at(root,rev):
    from . import engine as e
    idx=index_at(root,rev); prefix=':' if rev=='INDEX' else rev+':'
    return decode(idx,lambda p:e.git(root,'show',prefix+p)) if idx else None

def disk_files(root):
    return {p.relative_to(root).as_posix() for p in (root/PREFIX).rglob('*') if p.is_file() and managed(p.relative_to(root).as_posix())}

def save(root,state,*,compact_layout=False):
    from . import engine as e
    import os,tempfile
    if state['version']==1: e.atomic(e.safe(root,REG),state); return
    p=e.safe(root,REG); old=json.loads(p.read_bytes()) if p.exists() else {}
    if not compact_layout and old.get('version')==2 and old.get('layout')!=compact.LAYOUT:
        legacy.save(root,state); return
    files=render(state); existing=disk_files(root); backup={p:e.safe(root,p).read_bytes() for p in existing}
    def write(p,b):
        q=e.safe(root,p); q.parent.mkdir(parents=True,exist_ok=True)
        if q.exists() and q.read_bytes()==b: return
        with tempfile.NamedTemporaryFile(dir=q.parent,delete=False) as f:
            f.write(b); f.flush(); os.fsync(f.fileno()); temp=Path(f.name)
        temp.replace(q)
    try:
        for p,b in files.items():
            if p!=REG: write(p,b)
        write(REG,files[REG])
        for p in existing-files.keys(): e.safe(root,p).unlink()
    except BaseException:
        for p,b in backup.items(): write(p,b)
        for p in files.keys()-existing:
            q=e.safe(root,p)
            if q.is_file(): q.unlink()
        raise

def stage(root):
    from . import engine as e
    tracked=set(e.git(root,'ls-files','-z','--','workflow/records').decode().strip('\0').split('\0'))
    paths=sorted(p for p in tracked|disk_files(root) if managed(p))
    if paths: e.git(root,'add','-A','--',*paths)

def check_tree(root,rev,state):
    from . import engine as e
    idx=index_at(root,rev)
    if not idx or idx.get('layout')!=compact.LAYOUT: return legacy.check_tree(root,rev,state)
    names=(e.git(root,'ls-files','-z','--','workflow/records') if rev=='INDEX' else e.git(root,'ls-tree','-r','--name-only','-z',rev,'--','workflow/records'))
    actual={p for p in names.decode().split('\0') if managed(p)}
    if actual!=set(render(state)): raise ValueError('Staged/committed record files differ from manifest')
    check_archive(root,rev)

def check_archive(root,rev):
    from . import engine as e
    prefix=':' if rev=='INDEX' else rev+':'
    names=(e.git(root,'ls-files','-z','--','workflow/records') if rev=='INDEX' else e.git(root,'ls-tree','-r','--name-only','-z',rev,'--','workflow/records'))
    names={p for p in names.decode().split('\0') if archive_path(p)}
    if not names: return
    if any(p.startswith(PREFIX+'evidence-archive/') for p in names): raise ValueError('Central evidence archive must be migrated')
    expected=set()
    for p in sorted(names):
        if not p.endswith('/evidence/manifest.json'): continue
        folder=p.removesuffix('manifest.json'); owner=folder.removesuffix('evidence/')
        data=json.loads(e.git(root,'show',prefix+p)); expected.add(p)
        for row in data['evidence']:
            embedded=row.get('embedded')
            if embedded is not None:
                if embedded!=owner+'objects/'+row['sha256']+'.review' or sha(e.git(root,'show',prefix+embedded))!=row['sha256']: raise ValueError('Embedded review archive mismatch')
            tracked=row.get('tracked')
            if tracked is None: continue
            if not isinstance(tracked,str) or not tracked.startswith(folder) or '..' in Path(tracked).parts or row['status']!='VERIFIED': raise ValueError('Invalid archived evidence reference')
            if sha(e.git(root,'show',prefix+tracked))!=row['sha256']: raise ValueError('Archived evidence hash mismatch: '+tracked)
            expected.add(tracked)
    if names!=expected: raise ValueError('Unexpected evidence archive file')
