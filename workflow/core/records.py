"""Storage adapter: historical v1/v2 indices remain readable; compact layout 3 is current."""
import json, os, tempfile, uuid
from pathlib import Path
from . import records_legacy as legacy, compact_records as compact
from .records_legacy import REG,PREFIX,REF,SECTIONS,raw,sha,identifier,ticket_md,review_md

def archive_path(p):
    return p.startswith(PREFIX+'evidence-archive/') or (p.startswith(PREFIX) and len(Path(p).parts)>4 and Path(p).parts[2] in {'missions','tors'} and Path(p).parts[4]=='evidence')

def managed(p):
    return legacy.managed(p) and not archive_path(p)

def task_dir(i,t): return compact.task_dir(i,t)
def render(state,read_existing=None): return compact.render(state,read_existing=read_existing)
def decode(index,read):
    return compact.decode(index,read) if index.get('layout')==compact.LAYOUT else legacy.decode(index,read)

JOURNAL='.work/records-journal/pending.json'

def ensure_consistent(root):
    from . import engine as e
    e.require(not e.safe(root,JOURNAL).exists(),'Interrupted records transaction; run work records recover before loading state')

def disk_index(root):
    from . import engine as e
    ensure_consistent(root); p=e.safe(root,REG)
    return json.loads(p.read_bytes()) if p.exists() else e.empty()

def load(root):
    from . import engine as e
    idx=disk_index(root)
    return decode(idx,lambda x:e.safe(root,x).read_bytes())

def active_id(root):
    idx=disk_index(root)
    if idx.get('layout')!=compact.LAYOUT:
        from . import engine as e
        active=e.active(load(root)); return active[0] if active else None
    active=[]
    for mid,row in idx['missions'].items():
        current=row.get('current_task')
        if current: active.append(mid+'-'+current.split('-')[0])
    active += [i for i,t in idx['tors'].items() if t['status'] in {'ACTIVE','READY','BLOCKED'}]
    if len(active)>1: raise ValueError('Multiple active tasks in registry index; run validate')
    return active[0] if active else None

def task_at_disk(root,i):
    """Decode and verify just the owning mission/TOR for targeted context/history.
    Mutations, hooks and validate still check the full registry."""
    from . import engine as e
    idx=disk_index(root)
    if idx.get('layout')!=compact.LAYOUT: return load(root)['tasks'][i]
    import re
    e.require(isinstance(i,str) and re.fullmatch(r'(?:M\d{3,}-T\d{3,}|TOR\d{3,})',i),'Invalid task ID')
    mid=i.split('-')[0] if i.startswith('M') else None
    selected={**idx,'missions':{mid:idx['missions'][mid]} if mid else {},'tors':{} if mid else {i:idx['tors'][i]}}
    return decode(selected,lambda x:e.safe(root,x).read_bytes())['tasks'][i]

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

def _write(root,p,b):
    from . import engine as e
    q=e.safe(root,p); q.parent.mkdir(parents=True,exist_ok=True)
    if q.exists() and q.read_bytes()==b: return
    with tempfile.NamedTemporaryFile(dir=q.parent,delete=False) as f:
        f.write(b); f.flush(); os.fsync(f.fileno()); temp=Path(f.name)
    temp.replace(q)

def recover(root):
    """Roll back interrupted multi-file writes only if no unrelated edits occurred."""
    from . import engine as e
    marker=e.safe(root,JOURNAL)
    if not marker.is_file(): return {'status':'PASS','recovered':False}
    tx=json.loads(marker.read_bytes()); folder=e.safe(root,tx['folder'])
    e.require(folder.parent==e.safe(root,'.work/records-journal'),'Invalid journal folder')
    for row in tx['rows']:
        p=row['path']; e.require(managed(p),'Unsafe journal path'); q=e.safe(root,p)
        current=sha(q.read_bytes()) if q.is_file() else None
        e.require(current in {row['old'],row['new']},'Unrelated record edit during transaction: '+p)
        if row['old'] is not None:
            from .evidence import valid_hash
            e.require(valid_hash(row['old']) and sha(e.safe(root,(folder/'objects'/row['old']).relative_to(root).as_posix()).read_bytes())==row['old'],'Journal backup corrupt')
    # Restore the old index last so a partial rollback cannot appear authoritative.
    for row in sorted(tx['rows'],key=lambda x:x['path']==REG):
        p=row['path']; q=e.safe(root,p)
        if row['old'] is None:
            if q.is_file(): q.unlink()
        else: _write(root,p,(folder/'objects'/row['old']).read_bytes())
    marker.unlink()
    return {'status':'PASS','recovered':True,'rows':len(tx['rows']),'backup':tx['folder']}

def save(root,state,*,compact_layout=False):
    from . import engine as e
    ensure_consistent(root)
    if state['version']==1: e.atomic(e.safe(root,REG),state); return
    p=e.safe(root,REG); old=json.loads(p.read_bytes()) if p.exists() else {}
    if not compact_layout and old.get('version')==2 and old.get('layout')!=compact.LAYOUT:
        legacy.save(root,state); return
    files=render(state,read_existing=lambda p:e.safe(root,p).read_bytes()); existing=disk_files(root)
    changed={p for p in set(files)|existing if (e.safe(root,p).read_bytes() if p in existing else None)!=files.get(p)}
    if not changed: return
    folder='.work/records-journal/'+uuid.uuid4().hex; rows=[]
    e.safe(root,folder).mkdir(parents=True,exist_ok=False)
    # Backup only touched files, not all historical records. Content-addressed bytes survive a crash.
    for p in sorted(changed):
        oldbytes=e.safe(root,p).read_bytes() if p in existing else None; newbytes=files.get(p)
        oh=sha(oldbytes) if oldbytes is not None else None; nh=sha(newbytes) if newbytes is not None else None
        if oh: _write(root,folder+'/objects/'+oh,oldbytes)
        rows.append({'path':p,'old':oh,'new':nh})
    marker=e.safe(root,JOURNAL); e.atomic(marker,{'folder':folder,'rows':rows,'at':e.now()})
    try:
        for p in sorted(changed,key=lambda x:x==REG):
            if p in files: _write(root,p,files[p])
            else: e.safe(root,p).unlink()
        marker.unlink()
    except BaseException:
        recover(root); raise
    # Successful saves need no rollback backup. The evidence/history lives in records.
    import shutil
    shutil.rmtree(e.safe(root,folder),ignore_errors=True)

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
