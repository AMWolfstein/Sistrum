"""Validate delivery history without requiring workstation-only logs in CI."""
import hashlib, json, os, re, subprocess, sys
from pathlib import Path
from . import engine as e

REG='workflow/records/registry.json'


def registry_at(root,rev):
    raw=e.git(root,'show',f'{rev}:{REG}',check=False)
    return json.loads(raw) if raw else None


def commit_snapshot(root,parent,rev):
    raw=e.git(root,'diff-tree','--no-commit-id','--name-only','--no-renames','-r','-z',parent,rev)
    names=sorted(set(os.fsdecode(x) for x in raw.split(b'\0') if x))
    app=[p for p in names if not e.protected(p)]
    h=hashlib.sha256(); h.update((parent+'\n').encode())
    for name in app:
        h.update(os.fsencode(name)+b'\0')
        entry=e.git(root,'ls-tree','-z',rev,'--',name)
        if entry:
            meta,path=entry[:-1].split(b'\t',1); mode,kind,oid=meta.split()
            e.require(kind==b'blob' and mode in {b'100644',b'100755'},'Unsupported application entry in delivery: '+name)
            h.update(mode+b' '+oid+b' 0\t'+path+b'\0')
    return {'hash':h.hexdigest(),'paths':app,'base':parent},names


def history_integrity(previous,current):
    e.validate(current)
    if previous is None: return
    e.require(set(previous['tasks'])<=set(current['tasks']) and set(previous['missions'])<=set(current['missions']) and set(previous['findings'])<=set(current['findings']),'Registry history removed')
    e.require(current['next_mission']>=previous['next_mission'] and current['next_tor']>=previous['next_tor'],'Registry counters rewound')
    for i,t in previous['tasks'].items():
        if t['status'] in {'COMMITTED','CANCELLED'}: e.require(current['tasks'][i]==t,'Completed task history rewritten: '+i)
        else: e.require(all(current['tasks'][i].get(k)==t.get(k) for k in (*e.TICKET_FIELDS,'id','type','ticket','mission','phase','base','implementer','created','resolves')),'Reserved task contract rewritten: '+i)
    for i,m in previous['missions'].items():
        if m.get('plan') is not None: e.require(current['missions'][i].get('plan')==m['plan'],'Approved mission plan rewritten: '+i)
        e.require(current['missions'][i]['next_task']>=m['next_task'],'Mission task counter rewound')


def key_transition(old,new):
    """Signing-key rules: keys are initialized once, atomically, and then immutable.
    old/new are (reviewer,owner) raw bytes, empty when absent. Registry presence is handled elsewhere."""
    from .signing import public_key
    present=[bool(x) for x in old]
    if any(present): e.require(tuple(new)==tuple(old),'Trusted signing keys cannot change after installation'); return 'UNCHANGED'
    if not any(new): return 'UNCHANGED'
    e.require(all(new),'Both trusted signing keys must be registered together')
    keys=[public_key(x) for x in new]; e.require(keys[0]!=keys[1],'Distinct signing keys required'); return 'INITIALIZED'


def check_commit(root,rev):
    ids=e.git(root,'rev-list','--parents','-n','1',rev).decode().split(); rev=ids[0]; parents=ids[1:]
    current=registry_at(root,rev)
    if not parents:
        e.require(current is None or not current['tasks'],'Initial workflow must have empty task history'); return 'BASELINE'
    previous=registry_at(root,parents[0])
    if previous is None and current is None:
        e.require(not any(registry_at(root,p) is not None for p in parents[1:]),'Workflow removed in merge'); return 'PRE_INSTALL'
    e.require(current is not None,'Workflow registry removed')
    e.require(len(parents)==1,'Merge commits after workflow installation are not supported; use approved linear delivery')
    snap,names=commit_snapshot(root,parents[0],rev)
    # Validate pinned CGC bytes against manifest at that revision, not against the current checkout.
    manifest=json.loads(e.git(root,'show',rev+':workflow/CGC_SHA256.json'))
    if previous is not None:
        e.require(e.git(root,'show',parents[0]+':workflow/CGC_SHA256.json')==e.git(root,'show',rev+':workflow/CGC_SHA256.json'),'CGC manifest modified')
    actual={}
    for name in e.git(root,'ls-tree','-r','--name-only',rev,'--','workflow/codegraph','workflow/state.py').decode().splitlines():
        actual[name.removeprefix('workflow/')]=hashlib.sha256(e.git(root,'show',rev+':'+name)).hexdigest()
    e.require(actual==manifest,'CGC protected files changed in commit')
    if previous is not None:
        from .signing import KEYS
        key_transition([e.git(root,'show',parents[0]+':'+k,check=False) for k in KEYS],[e.git(root,'show',rev+':'+k,check=False) for k in KEYS])
    history_integrity(previous,current)
    if previous is None:
        from .signing import KEYS
        key_transition([b'',b''],[e.git(root,'show',rev+':'+k,check=False) for k in KEYS])  # keys may be registered later, but never partially
        e.require(not snap['paths'] and not current['tasks'] and not current['missions'] and not current['findings'],'Installation must be separate from application changes and start empty'); return 'INSTALL'
    new_deliveries=[(i,t) for i,t in current['tasks'].items() if t['status']=='COMMITTED' and previous['tasks'].get(i,{}).get('status')!='COMMITTED']
    if not snap['paths'] and not new_deliveries: return 'METADATA'
    e.require(len(new_deliveries)==1,'Exactly one newly delivered task required for application commit')
    e.require(all(not e.protected(p) or p==REG for p in names),'Delivery mixes protected metadata with application code')
    i,t=new_deliveries[0]; e.require(t['delivery']==snap and e.approval(t,snap)==t.get('approval'),'Commit tree differs from approved delivery')
    if t['approval']=='PASS':
        from .signing import pinned, check_record
        check_record(pinned(root,rev),t,i,snap,t['reviews'][-1])
    else:
        from .signing import pinned, owner_check
        owner_check(pinned(root,rev,owner=True),t,i,snap,t['override'],'override')
    e.require(all(e.in_scope(p,t['scope']) for p in snap['paths']),'Committed changes outside approved scope')
    e.require(t.get('dependencies_approved') is True or not any(e.dependency_path(p) for p in snap['paths']),'Unapproved dependency changes')
    from .guard import enforce
    enforce(root,t,snap,rev)
    msg=e.git(root,'show','-s','--format=%B',rev).decode()
    e.require(msg.startswith(i+':') and 'Workflow-Diff: '+snap['hash'] in msg.splitlines(),'Missing commit delivery binding')
    return 'DELIVERY'


def validate_range(root,base,head):
    head=e.git(root,'rev-parse',head).decode().strip()
    zero=not base or not base.strip('0')
    if not zero:
        base=e.git(root,'rev-parse',base).decode().strip()
        r=subprocess.run(['git','-C',str(root),'merge-base','--is-ancestor',base,head],capture_output=True)
        e.require(r.returncode==0,'Non-fast-forward history or missing baseline; force push not allowed')
    revs=e.git(root,'rev-list','--reverse',head if zero else base+'..'+head).decode().splitlines()
    counts={}
    for rev in revs:
        kind=check_commit(root,rev); counts[kind]=counts.get(kind,0)+1
    e.require(registry_at(root,head) is not None,'Destination does not contain workflow registry')
    return {'status':'PASS','commits':len(revs),'counts':counts,'note':'Commit-tree and registry consistency only; CI verifies pinned Ed25519 signatures, not OS-level reviewer isolation or local test execution.'}


def precommit(root):
    e.graph_integrity(root)
    staged=e.paths(root,True); app=[p for p in staged if not e.protected(p)]; state=e.load(root)
    if app:
        e.require(all(not e.protected(p) or p==REG for p in staged),'Mixed application/protected changes')
        snap=e.snapshot(root,True)
        candidates=[t for t in state['tasks'].values() if t['status']=='COMMITTED' and t.get('delivery')==snap]
        from .evidence import local_approval
        e.require(len(candidates)==1 and local_approval(root,candidates[0],snap)==candidates[0].get('approval'),'Pre-commit requires current approved task evidence; use work.py commit')
        from .guard import enforce
        enforce(root,candidates[0],snap,'INDEX')
        e.require(e.git(root,'show',':'+REG)==e.path(root).read_bytes(),'Registry must be staged exactly')
    # Catch staged CGC modifications even if working tree was restored.
    if any(p=='workflow/CGC_SHA256.json' or p=='workflow/state.py' or p.startswith('workflow/codegraph/') for p in staged):
        if registry_at(root,'HEAD') is not None: raise ValueError('CGC and its manifest are immutable after installation')
    old=registry_at(root,'HEAD')
    if old is not None:
        from .signing import KEYS
        key_transition([e.git(root,'show','HEAD:'+k,check=False) for k in KEYS],[e.git(root,'show',':'+k,check=False) for k in KEYS])
    else:
        from .signing import KEYS,public_key
        keys=[public_key(e.git(root,'show',':'+k)) for k in KEYS]; e.require(keys[0]!=keys[1],'Distinct signing keys required')
    staged_registry=e.git(root,'show',':'+REG,check=False)
    e.require(staged_registry,'Missing staged registry'); history_integrity(old,json.loads(staged_registry))
    return {'status':'PASS'}


def prepush(root,lines):
    reports=[]
    for line in lines.splitlines():
        if not line.strip(): continue
        local_ref,local_sha,remote_ref,remote_sha=line.split()
        if not remote_ref.startswith('refs/heads/'): continue
        e.require(local_sha.strip('0'),'Remote branch deletion is not permitted by the workflow')
        reports.append(validate_range(root,remote_sha,local_sha))
    return {'status':'PASS','branches':reports}
