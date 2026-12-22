"""Local suspension checkpoint. Never discard a stash or change committed records."""
import json, subprocess, uuid
from . import engine as e
from .evidence import digest, file_hash
from .adaptive import authorized, _event, check_rebases

MARKER='.work/maintenance-suspension.json'

def status(root):
    p=e.safe(root,MARKER)
    return json.loads(p.read_bytes()) if p.is_file() else {'status':'NOT_SUSPENDED'}

def ensure_not_suspended(root):
    e.require(not e.safe(root,MARKER).exists(),'Task suspended for maintenance; finish the workflow-only commit and run maintenance resume')

def fingerprint(root):
    rows={}
    for p in e.paths(root):
        q=e.safe(root,p); rows[p]={'sha256':file_hash(q),'executable':bool(q.stat().st_mode&0o111)} if q.is_file() else None
    staged=e.git(root,'diff','--cached','--binary','--no-ext-diff','--no-textconv')
    import hashlib
    return {'files':rows,'staged_hash':hashlib.sha256(staged).hexdigest()}

def suspend(root,reason,approved):
    authorized(reason,approved)
    with e.locked(root):
        ensure_not_suspended(root); s=e.load(root); ids=e.active(s); e.require(len(ids)==1,'Only a reserved task needs suspension; otherwise commit maintenance on a clean tree')
        i=ids[0]; t=s['tasks'][i]; e.validate(s); e.require(e.snapshot(root)['base']==t['base'],'Task base already differs from HEAD')
        e.require(not any(e.protected(p) and not e.record_path(p) for p in e.paths(root)),'Finish or remove unrelated workflow edits before suspension')
        e.require(subprocess.run(['git','-C',str(root),'check-ignore','-q',MARKER]).returncode==0,'.work must be ignored by Git')
        marker=e.safe(root,MARKER); token=uuid.uuid4().hex
        data={'status':'PREPARING','task':i,'base':t['base'],'state_hash':digest(s),'fingerprint':fingerprint(root),'reason':reason,'owner_approved':True,'at':e.now(),'checkpoint_ref':'refs/workflow/suspensions/'+token,'stash':None}
        e.atomic(marker,data)
        if e.paths(root):
            old=e.git(root,'rev-parse','-q','--verify','refs/stash',check=False).strip()
            e.git(root,'stash','push','--include-untracked','-m','workflow suspension '+token)
            oid=e.git(root,'rev-parse','refs/stash').decode().strip()
            e.require(oid.encode()!=old,'No new stash created; checkpoint marker retained')
            e.git(root,'update-ref',data['checkpoint_ref'],oid)
            data['stash']=oid; e.atomic(marker,data)
        e.require(not e.paths(root),'Suspension did not leave a clean tree; checkpoint retained')
        data['status']='SUSPENDED'; e.atomic(marker,data)
        return {**data,'next':'Apply and commit workflow-only maintenance; do not pop or drop the retained stash'}

def resume(root,reason,approved):
    authorized(reason,approved)
    with e.locked(root):
        data=status(root); e.require(data.get('status') in {'SUSPENDED','RESTORED'},'No complete suspension checkpoint; inspect retained stash and marker manually')
        marker=e.safe(root,MARKER); base=e.git(root,'rev-parse','HEAD').decode().strip()
        probe={'amendments':[{'action':'maintenance-rebase','before':{'base':data['base']},'after':{'base':base}}]}; check_rebases(root,probe)
        if data['status']=='SUSPENDED':
            e.require(not e.paths(root),'Commit maintenance and start resume on a clean tree')
            if data['stash']:
                e.require(e.git(root,'rev-parse',data['checkpoint_ref']).decode().strip()==data['stash'],'Suspension checkpoint ref changed')
                # Apply, never pop. A failed apply leaves the backup and marker for manual recovery.
                e.git(root,'stash','apply','--index',data['stash'])
            e.require(fingerprint(root)==data['fingerprint'],'Restored working/index content differs; retained checkpoint not dropped')
            data['status']='RESTORED'; e.atomic(marker,data)
        s=e.load(root); e.require(digest(s)==data['state_hash'],'Restored logical state differs from suspension')
        t=e.task(s,data['task']); e.require(t['base']==data['base'],'Task base mismatch')
        _event(t,reason,'maintenance-rebase',lambda q:q.update(base=base))
        check_rebases(root,t); e.validate(s); e.save(root,s)
        marker.unlink()
        return {'status':'PASS','task':data['task'],'old_base':data['base'],'new_base':base,'checkpoint_ref':data['checkpoint_ref'],'stash_retained':bool(data['stash']),'next':'refresh graph, verify, request fresh independent review; old evidence remains archived'}
