"""Explicit maintenance migration. Preserve exact v1 history and local evidence provenance."""
import base64
import json
import os
import shutil
import sqlite3
from pathlib import Path
from . import engine as e, records, compact_records as compact


def references(value):
    """Yield recorded file hashes, not strings guessed to be paths."""
    if isinstance(value,list):
        for x in value: yield from references(x)
    elif isinstance(value,dict):
        p=value.get('log') or value.get('path'); h=value.get('sha256') or value.get('report_sha256')
        if isinstance(p,str) and p.startswith('.work/') and isinstance(h,str) and len(h)==64: yield p,h
        for v in value.values(): yield from references(v)


def collect(root,state,archive,include_raw=False,publish=True):
    """Copy workflow reports locally; publish only verified evidence with explicit opt-in.

    Never force-add .work or copy graph databases, environments, secrets, binaries or caches to Git.
    Raw logs must be inspected by owner before opting into versioned copies.
    """
    archive.mkdir(parents=True,exist_ok=True)
    reconstructed={}
    for t in state['tasks'].values():
        from .adaptive import all_reviews
        for r in all_reviews(t):
            p=(r.get('review_artifact') or {}).get('path'); payload=r.get('review_payload')
            if p and payload:
                b=base64.b64decode(payload,validate=True)
                if records.sha(b)==r['review_artifact']['sha256']: reconstructed[p]=b
    owners={}
    for i,t in state['tasks'].items():
        for ref in references(t): owners.setdefault(ref,compact.owner(t,i))
    refs=sorted(owners); entries=[]
    for p,h in refs:
        folder=owners[(p,h)]; src=e.safe(root,p); data=src.read_bytes() if src.is_file() else None
        original='LOCAL_FILE' if data is not None else 'MISSING'
        if data is None or records.sha(data)!=h:
            if p in reconstructed and records.sha(reconstructed[p])==h: data=reconstructed[p]; original='RECOVERED_FROM_REGISTRY'
        verified=data is not None and records.sha(data)==h
        target=None; tracked=None
        if verified:
            target='verified/'+h+'/'+Path(p).name; q=archive/target; q.parent.mkdir(parents=True,exist_ok=True); q.write_bytes(data)
            # Review payload is already tracked losslessly as an object, not duplicated.
            if include_raw and p not in reconstructed:
                tracked=folder+'/evidence/'+h+'/'+Path(p).name
                q=e.safe(root,tracked); q.parent.mkdir(parents=True,exist_ok=True); q.write_bytes(data)
        entries.append({'path':p,'sha256':h,'status':'VERIFIED' if verified else 'HASH_MISMATCH' if data is not None else 'MISSING','source':original,'archive':target,'tracked':tracked,'embedded':folder+'/objects/'+h+'.review' if verified and p in reconstructed and records.sha(reconstructed[p])==h and (publish or e.safe(root,folder+'/objects/'+h+'.review').is_file()) else None})
    # Preserve auxiliary ignored workflow reports locally, including reports not referenced by registry.
    # No symlink traversal; cache and virtualenv directories are not workflow evidence.
    copied=[]; excluded=[]
    def copy_local(p):
        if p.is_symlink() or not p.is_file(): return
        rel=p.relative_to(root).as_posix()
        if p.name.endswith(('-wal','-shm')): return
        q=archive/'local'/rel; q.parent.mkdir(parents=True,exist_ok=True)
        if p.suffix in {'.sqlite','.db'}:
            try:
                with sqlite3.connect(p.as_uri()+'?mode=ro',uri=True) as src, sqlite3.connect(q) as dest: src.backup(dest)
            except sqlite3.Error:
                if q.exists(): q.unlink()
                excluded.append({'path':rel,'reason':'SQLite backup failed; preserve source manually'}); return
        else: shutil.copy2(p,q)
        copied.append({'path':rel,'sha256':records.sha(q.read_bytes()),'bytes':q.stat().st_size})
    work=e.safe(root,'.work')
    # Include all other workflow-local files (even custom plan/report locations). Do not
    # duplicate caches, transient lock/mirror/venv, graph indices or the migration archive.
    skip={'record-migration','code-tools-python','codegraph','cgc-parsers','mirror','workflow-lock.sqlite','workflow-lock.sqlite-wal','workflow-lock.sqlite-shm','__pycache__','.venv','venv','node_modules','cache','tmp','records-journal','maintenance-suspension.json'}
    if work.is_dir():
        for p in sorted(work.iterdir()):
            if p.name in skip or p.is_symlink():
                excluded.append({'path':p.relative_to(root).as_posix(),'reason':'Rebuildable runtime/cache, lock, symlink or migration archive'}); continue
            if p.is_file(): copy_local(p)
            elif p.is_dir():
                for d,dirs,files in os.walk(p,followlinks=False):
                    base=Path(d)
                    for name in list(dirs):
                        if name in skip or (base/name).is_symlink():
                            excluded.append({'path':(base/name).relative_to(root).as_posix(),'reason':'Runtime/cache or symlink'}); dirs.remove(name)
                    for name in files: copy_local(base/name)
    result={'version':1,'evidence':entries,'local_files':copied,'excluded':excluded,'policy':'Only exact matching hashes are verified. Missing and mismatched files are not recreated, except exact embedded review bytes. Local archive may contain sensitive logs; do not commit it.'}
    e.atomic(archive/'manifest.json',result)
    # Versioned audit manifest: no arbitrary local contents, no absolute paths.
    if publish:
        for folder in sorted(set(owners.values())):
            rows=[x for x in entries if owners[(x['path'],x['sha256'])]==folder]
            e.atomic(e.safe(root,folder+'/evidence/manifest.json'),{'version':1,'evidence':rows,'local_file_count':len(copied),'local_archive':archive.relative_to(root).as_posix(),'policy':result['policy']})
    return result


def migrate(root,include_raw=False):
    from .gitgate import registry_at,history_integrity
    e.require(not e.paths(root),'Commit workflow maintenance first; migration requires a clean tracked/untracked worktree')
    e.graph_integrity(root)
    state=e.load(root); old_index=json.loads(e.path(root).read_bytes()); e.require(state['version']==1 or (state['version']==2 and old_index.get('layout')!=compact.LAYOUT),'Registry already migrated or unsupported')
    e.require(not e.active(state) and all(m['status']=='CLOSED' for m in state['missions'].values()),'Close active tasks and missions before migration')
    e.validate(state)
    head=registry_at(root,'HEAD'); e.require(head==state,'Working registry must match committed registry')
    archive=e.safe(root,'.work/record-migration/'+records.sha(e.path(root).read_bytes())[:16]); archive.mkdir(parents=True,exist_ok=True)
    (archive/'registry-before.json').write_bytes(e.path(root).read_bytes())
    # Plan/payload history is preserved, not retroactively invented.
    new={**state,'version':2}; history_integrity(state,new)
    # Preserve prior published archive rows and raw bytes during V2 layout relocation.
    old_archive=root/'workflow/records/evidence-archive'
    previous_rows=[]
    if old_archive.is_dir():
        records.legacy.check_archive(root,'HEAD')
        previous_rows=json.loads((old_archive/'manifest.json').read_bytes())['evidence']
    result=collect(root,state,archive,include_raw)
    if previous_rows:
        by_ref={ref:compact.owner(t,i) for i,t in sorted(state['tasks'].items(),reverse=True) for ref in references(t)}
        for row in previous_rows:
            folder=by_ref.get((row['path'],row['sha256'])); e.require(folder,'Historical archive owner unknown')
            q=e.safe(root,folder+'/evidence/manifest.json'); data=json.loads(q.read_bytes()); old=dict(row)
            if old.get('tracked'):
                b=e.safe(root,old['tracked']).read_bytes(); e.require(records.sha(b)==old['sha256'],'Historical archive mismatch')
                old['tracked']=folder+'/evidence/'+old['sha256']+'/'+Path(old['path']).name
                target=e.safe(root,old['tracked']); target.parent.mkdir(parents=True,exist_ok=True); target.write_bytes(b)
            if old.get('embedded'): old['embedded']=folder+'/objects/'+old['sha256']+'.review'
            data['evidence']=[r for r in data['evidence'] if (r['path'],r['sha256'])!=(old['path'],old['sha256'])]+[old]
            e.atomic(q,data)
    records.save(root,new,compact_layout=True);
    if old_archive.is_dir(): shutil.rmtree(old_archive)
    e.require(e.load(root)==new,'Migration round-trip failed')
    e.validate(new)
    return {'status':'PASS','missions':len(new['missions']),'tasks':len(new['tasks']),'next_mission':new['next_mission'],'next_tor':new['next_tor'],'registry_bytes':e.path(root).stat().st_size,'verified_evidence':sum(x['status']=='VERIFIED' for x in result['evidence']),'missing_or_mismatched':sum(x['status']!='VERIFIED' for x in result['evidence']),'local_files_collected':len(result['local_files']),'archive':archive.relative_to(root).as_posix(),'note':'Not staged or committed. Inspect archive manifest, then stage only workflow/records.'}
