"""Validate delivery history without requiring workstation-only logs in CI."""
import hashlib, json, os, subprocess
from . import engine as e, records

REG='workflow/records/registry.json'


def registry_at(root,rev):
    return records.at(root,rev)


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
    e.require(previous['version']<=current['version'],'Registry format downgrade forbidden')
    if previous['version']!=current['version']:
        e.require(previous['version']==1 and current['version']==2 and not e.active(previous) and {**previous,'version':2}==current,'Migration must preserve all v1 history exactly and have no active task')
        return
    e.require(set(previous['tasks'])<=set(current['tasks']) and set(previous['missions'])<=set(current['missions']) and set(previous['findings'])<=set(current['findings']),'Registry history removed')
    e.require(current['next_mission']>=previous['next_mission'] and current['next_tor']>=previous['next_tor'],'Registry counters rewound')
    for i,t in previous['tasks'].items():
        e.require(current['tasks'][i].get('lean_records')==t.get('lean_records'),'Task record policy rewritten')
        if t['status'] in {'COMMITTED','CANCELLED'}: e.require(current['tasks'][i]==t,'Completed task history rewritten: '+i)
        else:
            from .adaptive import check_task_transition
            check_task_transition(t,current['tasks'][i])
    for i,m in previous['missions'].items():
        if m.get('plan') is not None:
            from .adaptive import check_mission_transition
            check_mission_transition(m,current['missions'][i])
            if m.get('plan')!=current['missions'][i].get('plan'):
                from .mission_policy import committed
                delivered=committed(previous,i); n=len(delivered)
                e.require(all(t['phase']=='implementation' for t in delivered) and m['plan']['tasks'][:n]==current['missions'][i]['plan']['tasks'][:n],'Committed ticket prefix is immutable')
        e.require(current['missions'][i]['next_task']>=m['next_task'],'Mission task counter rewound')
        e.require(current['missions'][i].get('strict_lifecycle')==m.get('strict_lifecycle'),'Mission policy rewritten')
        if m['status'] in {'CLOSED','CANCELLED'}: e.require(current['missions'][i]==m,'Closed/cancelled mission history rewritten')
        e.require(current['missions'][i].get('adaptive_policy')==m.get('adaptive_policy'),'Mission adaptive policy rewritten')
        e.require(current['missions'][i].get('lean_policy')==m.get('lean_policy'),'Mission lean policy rewritten')
    if current['version']==2:
        from .planning_v2 import check_mission,check_task
        for i,m in current['missions'].items():
            if m.get('plan') is not None and (i not in previous['missions'] or previous['missions'][i].get('plan') is None): check_mission(m)
        for i,t in current['tasks'].items():
            if i not in previous['tasks']: check_task(current,t)
            elif t.get('steps'): check_task(current,t)


def layout_change(root,old_rev,new_rev,previous,current,names,app):
    old=records.index_at(root,old_rev); new=records.index_at(root,new_rev)
    old_layout=(old or {}).get('layout'); new_layout=(new or {}).get('layout')
    if old is None: return False
    if old_layout==3: e.require(new_layout==3,'Compact registry layout downgrade forbidden')
    changed=new_layout==3 and old_layout!=3
    if changed:
        e.require(not e.active(previous) and all(m['status']=='CLOSED' for m in previous['missions'].values()) and {**previous,'version':2}==current,'Compact migration must preserve closed history exactly')
        e.require(not app and all(p.startswith('workflow/records/') for p in names),'Migration must be a separate records-only commit')
        if old.get('version')==2: compare_archives(root,old_rev,new_rev)
    elif old_layout==3:
        e.require(not any(records.archive_path(p) for p in names),'Migrated evidence archive is immutable')
        # New compact tasks cannot opt out of policy; old commits are grandfathered.
        for i,m in current['missions'].items():
            if i not in previous['missions']:
                e.require(m.get('strict_lifecycle') is True,'New mission must use strict lifecycle')
                version=e.git(root,'show',(':' if new_rev=='INDEX' else new_rev+':')+'workflow/VERSION',check=False).decode().strip()
                if e.supports(version,'adaptive'): e.require(m.get('adaptive_policy')=='adaptive-v1','New mission must use adaptive policy')
                if e.supports(version,'lean'): e.require(m.get('lean_policy')=='lean-v1','New mission must use lean planning')
            if m.get('adaptive_policy')=='adaptive-v1' and m.get('plan'): e.require(m.get('plan_review',{}).get('adaptive_review') is True,'Adaptive plan requires granularity/simplicity review')
        for i,t in current['tasks'].items():
            if i not in previous['tasks']:
                e.require(t.get('strict_lifecycle') is True,'New task must use strict lifecycle')
                version=e.git(root,'show',(':' if new_rev=='INDEX' else new_rev+':')+'workflow/VERSION',check=False).decode().strip()
                if e.supports(version,'progress'): e.require(t.get('review_policy')=='progress-v1','New task must use progress-based recovery')
                if e.supports(version,'adaptive'): e.require(t.get('adaptive_policy')=='adaptive-v1','New task must use adaptive policy')
                if e.supports(version,'lean'): e.require(t.get('lean_records') is True,'New task must use compact audit records')
                if e.supports(version,'unified'): e.require(t.get('engineering_policy')=='unified-v1','New task must use unified engineering policy')
                if e.supports(version,'evidence-first'): e.require(t.get('evidence_first') is True,'New task must use evidence-first review')
        from .mission_policy import check_transition
        check_transition(previous,current)
    elif previous['version']==2:
        e.require(not any(p.startswith('workflow/records/evidence-archive/') for p in names),'Migrated evidence archive is immutable')
    return changed


def compare_archives(root,old_rev,new_rev):
    old_prefix=old_rev+':'
    old= e.git(root,'show',old_prefix+'workflow/records/evidence-archive/manifest.json',check=False)
    if not old: return
    prefix=':' if new_rev=='INDEX' else new_rev+':'
    listing=(e.git(root,'ls-files','-z','--','workflow/records') if new_rev=='INDEX' else e.git(root,'ls-tree','-r','--name-only','-z',new_rev,'--','workflow/records'))
    rows={}
    for p in listing.decode().split('\0'):
        if records.archive_path(p) and p.endswith('/evidence/manifest.json'):
            for r in json.loads(e.git(root,'show',prefix+p))['evidence']: rows[(r['path'],r['sha256'])]=r
    for r in json.loads(old)['evidence']:
        new=rows.get((r['path'],r['sha256'])); e.require(new is not None,'Historical evidence archive row lost')
        e.require({k:v for k,v in r.items() if k not in {'tracked','embedded'}}=={k:v for k,v in new.items() if k not in {'tracked','embedded'}},'Historical evidence archive metadata rewritten')
        for k in ('tracked','embedded'):
            if r.get(k): e.require(new.get(k) and e.git(root,'show',old_prefix+r[k])==e.git(root,'show',prefix+new[k]),'Historical evidence archive bytes lost')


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
    history_integrity(previous,current)
    records.check_tree(root,rev,current)
    compact_migration=layout_change(root,parents[0],rev,previous,current,names,snap['paths'])
    if previous is not None and (previous['version']!=current['version'] or compact_migration):
        e.require(not snap['paths'] and all(p.startswith('workflow/records/') for p in names),'Migration must be a separate records-only commit')
        return 'MIGRATION'
    if previous is None:
        e.require(not snap['paths'] and not current['tasks'] and not current['missions'] and not current['findings'],'Installation must be separate from application changes and start empty'); return 'INSTALL'
    new_deliveries=[(i,t) for i,t in current['tasks'].items() if t['status']=='COMMITTED' and previous['tasks'].get(i,{}).get('status')!='COMMITTED']
    if not snap['paths'] and not new_deliveries: return 'METADATA'
    e.require(len(new_deliveries)==1,'Exactly one newly delivered task required for application commit')
    e.require(all(not e.protected(p) or (e.record_path(p) if current['version']==2 else p==REG) for p in names),'Delivery mixes protected metadata with application code')
    i,t=new_deliveries[0]
    from .adaptive import check_rebases
    check_rebases(root,t)
    e.require(t['delivery']==snap and e.approval(t,snap)==t.get('approval'),'Commit tree differs from approved delivery')
    if t['approval']=='PASS':
        from .attestation import check_record
        check_record(t,i,snap,t['reviews'][-1])
    else:
        from .attestation import owner_check
        owner_check(t,i,snap,t['override'],'override')
    e.require(all(e.in_scope(p,t['scope']) for p in snap['paths']),'Committed changes outside approved scope')
    e.require(t.get('dependencies_approved') is True or not any(e.dependency_path(p) for p in snap['paths']),'Unapproved dependency changes')
    from .guard import enforce
    report=enforce(root,t,snap,rev)
    if t['approval']=='PASS':
        from .guard import check_removal_review
        check_removal_review(report,t['reviews'][-1])
        if current['version']==2 and t.get('steps'):
            from .review_policy import bind,check_coverage,check_history
            check_history(t); check_coverage(bind(root,t,snap,rev),t['reviews'][-1])
    msg=e.git(root,'show','-s','--format=%B',rev).decode()
    from .commit_message import validate as validate_message
    validate_message(msg,t,i,snap)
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
    return {'status':'PASS','commits':len(revs),'counts':counts,'note':'Commit-tree and registry consistency only; CI checks recorded attestations, not reviewer identity or local test execution.'}


def precommit(root):
    e.graph_integrity(root)
    staged=e.paths(root,True); app=[p for p in staged if not e.protected(p)]; state=e.load(root)
    from .maintenance import status as suspension_status
    if suspension_status(root).get('status') in {'PREPARING','SUSPENDED','RESTORED'}:
        e.require(not app and all(e.protected(p) and not p.startswith('workflow/records/') for p in staged),'Suspended task permits workflow-only maintenance commits')
    old_for_delivery=registry_at(root,'HEAD')
    new_delivery=any(t['status']=='COMMITTED' and (old_for_delivery or {}).get('tasks',{}).get(i,{}).get('status')!='COMMITTED' for i,t in state['tasks'].items())
    if app or new_delivery:
        e.require(all(not e.protected(p) or (e.record_path(p) if state['version']==2 else p==REG) for p in staged),'Mixed application/protected changes')
        snap=e.snapshot(root,True)
        candidates=[t for t in state['tasks'].values() if t['status']=='COMMITTED' and t.get('delivery')==snap]
        from .evidence import local_approval
        e.require(len(candidates)==1 and local_approval(root,candidates[0],snap)==candidates[0].get('approval'),'Pre-commit requires current approved task evidence; use work.py commit')
        from .guard import enforce
        from .adaptive import check_rebases
        check_rebases(root,candidates[0]); enforce(root,candidates[0],snap,'INDEX')
        e.require(registry_at(root,'INDEX')==state,'Registry must be staged exactly')
    # Catch staged CGC modifications even if working tree was restored.
    if any(p=='workflow/CGC_SHA256.json' or p=='workflow/state.py' or p.startswith('workflow/codegraph/') for p in staged):
        if registry_at(root,'HEAD') is not None: raise ValueError('CGC and its manifest are immutable after installation')
    old=registry_at(root,'HEAD')
    staged_registry=registry_at(root,'INDEX')
    e.require(staged_registry is not None,'Missing staged registry'); history_integrity(old,staged_registry); records.check_tree(root,'INDEX',staged_registry)
    compact_migration=layout_change(root,'HEAD','INDEX',old,staged_registry,staged,app)
    if old is not None and (old['version']!=staged_registry['version'] or compact_migration):
        e.require(not app and all(p.startswith('workflow/records/') for p in staged),'Migration must be a separate records-only commit')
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
