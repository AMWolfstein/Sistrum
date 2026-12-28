"""Version 2 disk format; reconstruct the original logical records for existing gates.

Only the index is read directly by callers. Historical v1 commits remain valid.
Generated Markdown is a projection, never a second authority for an approved plan.
"""
import base64
import collections
import hashlib
import json
import re
from pathlib import Path

REG='workflow/records/registry.json'
PREFIX='workflow/records/'
REF='$workflow_record_ref'
SECTIONS=('baseline','verification','reviews','implementation_guard','guard_approval','delivery','graph','recovery','override','review_extensions','recovery_history','plan_approval')


def raw(value):
    return (json.dumps(value,ensure_ascii=False,indent=2,sort_keys=True)+'\n').encode()


def sha(data):
    return hashlib.sha256(data).hexdigest()


def managed(path):
    return path in {REG,PREFIX+'memory.json'} or any(path.startswith(PREFIX+p) for p in ('missions/','tors/','backlog/','objects/'))


def identifier(value,pattern):
    if not isinstance(value,str) or not re.fullmatch(pattern,value):
        raise ValueError('Unsafe record identifier: '+str(value))
    return value


def task_dir(i,t):
    identifier(i,r'(?:M\d{3,}-T\d{3,}|TOR\d{3,})')
    if t.get('mission'):
        mid=identifier(t['mission'],r'M\d{3,}')
        if not i.startswith(mid+'-'): raise ValueError('Task/mission mismatch')
        return PREFIX+f'missions/{mid}/tasks/{i.split("-")[-1]}'
    return PREFIX+'tors/'+i


def md_list(items):
    return '\n'.join('- '+(x if isinstance(x,str) else json.dumps(x,ensure_ascii=False,sort_keys=True)) for x in items) or '- None recorded.'


def ticket_md(t,legacy=False):
    steps=t.get('steps',[])
    out=[f'# {t.get("title","Task")}', '', '## Scope',md_list(t.get('scope',[])), '', '## Dependencies',md_list(t.get('depends_on',[])), '', '## Acceptance',md_list(t.get('acceptance',[])), '', '## Implementation steps']
    if steps:
        for i,x in enumerate(steps,1):
            out += [f'### {i}. {x["action"]}', 'Files: '+', '.join(x['files']), '', 'Verification: '+x['verification'], 'Expected: '+x['expected'], '']
    else: out += ['Historical record: detailed implementation steps were not recorded.' if legacy else 'No detailed steps recorded (legacy or cleanup).','']
    out += ['## Required checks',md_list(t.get('checks',[])),'','## Change budget',json.dumps(t.get('change_budget',{}),sort_keys=True),t.get('budget_rationale','Historical estimate; rationale not recorded.'),'','## Risk', 'Sensitive: '+str(t.get('sensitive',False)), 'Dependency changes approved: '+str(t.get('dependencies_approved',False)), '', '## Approved test removals',md_list(t.get('test_removals',[]))]
    return '\n'.join(out)+'\n'


def review_md(reviews):
    out=['# Recorded review history','']
    if not reviews: out += ['No review recorded.']
    for i,r in enumerate(reviews,1):
        out += [f'## Round {i} — {r.get("result")}',f'Reviewer: {r.get("reviewer")}; session: {r.get("session")}',f'At: {r.get("at")}', '',r.get('summary',''), '', 'Findings:',md_list(r.get('findings',[])), '']
    return '\n'.join(out)+'\n'


def render(state):
    """Pure deterministic encoding. Repeated large values are written once by digest."""
    if state.get('version')!=2: raise ValueError('Expected logical version 2')
    files={}; counts=collections.Counter(); values={}
    def key(x): return sha(raw(x))
    def count(x):
        if isinstance(x,(dict,list)):
            b=raw(x)
            if len(b)>=512:
                h=sha(b); counts[h]+=1; values[h]=x
            for v in (x.values() if isinstance(x,dict) else x): count(v)
    def put(path,value): files[path]=raw(value)
    def text(path,value): files[path]=value.encode()
    def encode(x,top=False):
        if isinstance(x,(dict,list)):
            h=key(x)
            if not top and counts[h]>1:
                p=PREFIX+'objects/'+h+'.json'
                if p not in files: put(p,x)
                return {REF:p}
            if isinstance(x,dict):
                if REF in x: raise ValueError('Reserved reference key in record')
                out={}
                for k,v in x.items():
                    # Exact imported bytes, not a reserialized review. Store once, decode on load.
                    if k=='review_payload' and isinstance(v,str):
                        data=base64.b64decode(v,validate=True)
                        if base64.b64encode(data).decode()!=v: raise ValueError('Noncanonical review payload')
                        p=PREFIX+'objects/'+sha(data)+'.review'; files[p]=data
                        out[k]={REF:p,'encoding':'base64'}
                    else: out[k]=encode(v)
                return out
            return [encode(v) for v in x]
        return x
    index={k:v for k,v in state.items() if k not in {'missions','tasks','findings','memory'}}
    index.update(missions={},tasks={},findings={},memory=PREFIX+'memory.json')
    put(index['memory'],state['memory'])
    for mid,m in state['missions'].items():
        identifier(mid,r'M\d{3,}'); folder=PREFIX+'missions/'+mid
        p=folder+'/mission.json'; put(p,m)
        mt=[t for t in state['tasks'].values() if t.get('mission')==mid]
        index['missions'][mid]={'title':m['title'],'status':m['status'],'next_task':m['next_task'],'total_tickets':len((m.get('plan') or {}).get('tasks',[])),'committed_tasks':sum(t['status']=='COMMITTED' for t in mt),'final_committed':any(t.get('phase')=='final' and t['status']=='COMMITTED' for t in mt),'path':p}
        plan=m.get('plan')
        if plan:
            text(folder+'/spec.md','# '+m['title']+' — specification\n\n'+str(plan['spec'])+'\n\n## Decisions\n'+md_list(plan.get('decisions',[]))+'\n')
            text(folder+'/plan.md','# '+m['title']+' — implementation plan\n\n'+str(plan['plan'])+'\n\n## Tickets\n'+md_list([f'{x["id"]}: {x["title"]} (depends on {", ".join(x.get("depends_on",[])) or "none"})' for x in plan['tasks']])+'\n\n## Final integration\n'+ticket_md(plan['final']))
            for n,t in enumerate(plan['tasks'],1): text(folder+f'/tickets/{n:03}.md',ticket_md(t,not bool(t.get('steps'))))
            pr=m.get('plan_review')
            text(folder+'/plan-review.md','# Planning review\n\n'+(md_list([pr]) if pr else 'Historical plan: no independent planning review artifact recorded.\n'))
        final=[t for t in state['tasks'].values() if t.get('mission')==mid and t.get('phase')=='final' and t.get('status')=='COMMITTED']
        if final: text(folder+'/final-review.md',review_md(max(final,key=lambda t:int(t['id'].rsplit('T',1)[-1])).get('reviews',[])))
    for i,t in sorted(state['tasks'].items()):
        counts.clear(); values.clear(); count(t)
        for review in t.get('reviews',[]):
            if isinstance(review.get('review_payload'),str):
                data=base64.b64decode(review['review_payload'],validate=True); files[PREFIX+'objects/'+sha(data)+'.review']=data
        folder=task_dir(i,t); p=folder+'/task.json'; sections={}; body={}
        for k,v in t.items():
            if k in SECTIONS and v is not None:
                name=folder+'/'+k.replace('_','-')+'.json'; put(name,encode(v)); sections[k]=name
            else: body[k]=v
        put(p,{'record':encode(body),'sections':sections})
        index['tasks'][i]={'title':t['title'],'status':t['status'],'mission':t.get('mission'),'approval':t.get('approval'),'phase':t.get('phase'),'ticket':t.get('ticket'),'review_rounds':len(t.get('reviews',[])),'path':p}
        text(folder+'/plan.md',ticket_md(t,not bool(t.get('steps'))))
        if t.get('reviews'): text(folder+'/review.md',review_md(t['reviews']))
    for i,f in state['findings'].items():
        identifier(i,r'F-[0-9a-f]{16}'); p=PREFIX+'backlog/'+i+'.json'; put(p,f); index['findings'][i]=p
    index['files']={p:sha(data) for p,data in sorted(files.items())}
    files[REG]=raw(index)
    return files


def decode(index,read):
    if index.get('version')==1: return index
    if index.get('version')!=2: raise ValueError('Unsupported registry version')
    manifest=index.get('files',{}); cache={}; stack=set()
    def get(p):
        if not isinstance(p,str) or p not in manifest or not managed(p) or p==REG or '..' in Path(p).parts or '\\' in p: raise ValueError('Unregistered record reference: '+str(p))
        if p not in cache:
            b=read(p)
            if sha(b)!=manifest[p]: raise ValueError('Record hash mismatch: '+p)
            cache[p]=b
        return cache[p]
    def expand(x):
        if isinstance(x,list): return [expand(v) for v in x]
        if isinstance(x,dict):
            if REF in x:
                p=x[REF]
                if x.get('encoding')=='base64' and set(x)=={REF,'encoding'}: return base64.b64encode(get(p)).decode()
                if set(x)!={REF} or p in stack: raise ValueError('Invalid/cyclic record reference')
                stack.add(p)
                try: return expand(json.loads(get(p)))
                finally: stack.remove(p)
            return {k:expand(v) for k,v in x.items()}
        return x
    s={k:v for k,v in index.items() if k not in {'files','missions','tasks','findings','memory'}}
    s['missions']={i:json.loads(get(m['path'])) for i,m in index['missions'].items()}
    s['tasks']={}
    for i,t in index['tasks'].items():
        row=json.loads(get(t['path'])); body=expand(row['record'])
        for k,p in row['sections'].items():
            if k in body or k not in SECTIONS: raise ValueError('Invalid record section')
            body[k]=expand(json.loads(get(p)))
        s['tasks'][i]=body
    s['findings']={i:json.loads(get(p)) for i,p in index['findings'].items()}; s['memory']=json.loads(get(index['memory']))
    # Fail closed on edited projections, summaries, dangling refs and unknown manifest files.
    expected=render(s)
    if json.loads(expected[REG])!=index: raise ValueError('Registry index differs from canonical records')
    for p,b in expected.items():
        if p!=REG and get(p)!=b: raise ValueError('Noncanonical record: '+p)
    return s


def load(root):
    from . import engine as e
    p=e.safe(root,REG)
    return decode(json.loads(p.read_bytes()),lambda x:e.safe(root,x).read_bytes()) if p.exists() else e.empty()


def at(root,rev):
    from . import engine as e
    prefix=':' if rev=='INDEX' else rev+':'
    b=e.git(root,'show',prefix+REG,check=False)
    return decode(json.loads(b),lambda p:e.git(root,'show',prefix+p)) if b else None


def disk_files(root):
    base=root/PREFIX
    return {p.relative_to(root).as_posix() for p in base.rglob('*') if p.is_file() and managed(p.relative_to(root).as_posix())}


def save(root,state):
    from . import engine as e
    if state['version']==1: e.atomic(e.safe(root,REG),state); return
    files=render(state); existing=disk_files(root); backup={p:e.safe(root,p).read_bytes() for p in existing}
    def write(p,b):
        import os,tempfile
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
    # Include deletions of generated object files, but not archive or unrelated infrastructure.
    tracked=set(e.git(root,'ls-files','-z','--','workflow/records').decode().strip('\0').split('\0'))
    paths=sorted(p for p in tracked|disk_files(root) if managed(p))
    if paths: e.git(root,'add','-A','--',*paths)


def check_tree(root,rev,state):
    from . import engine as e
    names=(e.git(root,'ls-files','-z','--','workflow/records') if rev=='INDEX' else e.git(root,'ls-tree','-r','--name-only','-z',rev,'--','workflow/records'))
    actual={p for p in names.decode().split('\0') if managed(p)}
    expected={REG} if state['version']==1 else set(render(state))
    if actual!=expected: raise ValueError('Staged/committed record files differ from manifest')
    check_archive(root,rev)


def check_archive(root,rev):
    from . import engine as e
    prefix=':' if rev=='INDEX' else rev+':'
    folder=PREFIX+'evidence-archive/'
    names=(e.git(root,'ls-files','-z','--',folder) if rev=='INDEX' else e.git(root,'ls-tree','-r','--name-only','-z',rev,'--',folder))
    names={p for p in names.decode().split('\0') if p}
    if not names: return
    manifest=folder+'manifest.json'
    if manifest not in names: raise ValueError('Evidence archive manifest missing')
    data=json.loads(e.git(root,'show',prefix+manifest)); expected={manifest}
    for row in data['evidence']:
        embedded=row.get('embedded')
        if embedded is not None:
            if embedded!=PREFIX+'objects/'+row['sha256']+'.review' or sha(e.git(root,'show',prefix+embedded))!=row['sha256']: raise ValueError('Embedded review archive mismatch')
        p=row.get('tracked')
        if p is None: continue
        if not isinstance(p,str) or not p.startswith(folder) or '..' in Path(p).parts or row['status']!='VERIFIED': raise ValueError('Invalid archived evidence reference')
        if sha(e.git(root,'show',prefix+p))!=row['sha256']: raise ValueError('Archived evidence hash mismatch: '+p)
        expected.add(p)
    if names!=expected: raise ValueError('Unexpected evidence archive file')
