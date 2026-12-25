"""Mission-local V2 storage, layout 3. Registry is a compact execution tracker.
Logical records remain identical for the existing contract/attestation validators.
"""
import base64, collections, gzip, json, zlib
from pathlib import Path
from .records_legacy import REG,PREFIX,REF,SECTIONS,raw,sha,identifier,task_dir as legacy_task_dir

LAYOUT=3
SUFFIX={'cleanup':'-cleanup','deadcode':'-deadcode','final':'-final'}

def owner(t,i):
    return PREFIX+'missions/'+identifier(t['mission'],r'M\d{3,}') if t.get('mission') else PREFIX+'tors/'+identifier(i,r'TOR\d{3,}')

def task_dir(i,t):
    p=legacy_task_dir(i,t)
    # Legacy final is still a final task, not a newly invented cleanup.
    return p+SUFFIX.get(t.get('phase'),'') if t.get('mission') else p

def label(i,t): return task_dir(i,t).rsplit('/',1)[-1]

def scheduled(m):
    plan=m.get('plan') or {}; n=len(plan.get('tasks',[]))
    if not plan: return []
    return [f'T{k:03}' for k in range(1,n+1)]+([f'T{n+1:03}-cleanup',f'T{n+2:03}-deadcode',f'T{n+3:03}-final'] if m.get('strict_lifecycle') else [f'T{n+1:03}-final'])

def tracker(mid,m,ts):
    row={'title':m['title'],'status':m['status']}
    if m['status'] in {'CLOSED','CANCELLED'}:
        row.update(tasks_completed=sum(t['status']=='COMMITTED' for _,t in ts))
        row['closed_at' if m['status']=='CLOSED' else 'cancelled_at']=m.get('closed_at' if m['status']=='CLOSED' else 'cancelled_at')
        return row
    states={k:'PENDING' for k in scheduled(m)}
    for i,t in ts: states[label(i,t)]=t['status']
    row['tasks']=states
    active=[label(i,t) for i,t in ts if t['status'] in {'ACTIVE','READY','BLOCKED'}]
    if active: row['current_task']=active[0]
    return row

def step_doc(steps):
    # JSON-escaped scalars preserve exact original strings while keeping headings readable.
    out=['# Implementation steps','']
    for i,s in enumerate(steps,1):
        out += [f'## Step {i}',*['- '+k+': '+json.dumps(s[k],ensure_ascii=False) for k in ('action','files','verification','expected')],'']
    return '\n'.join(out)+'\n'

def parse_steps(data):
    out=[]
    for line in data.decode().splitlines():
        if line.startswith('## Step '): out.append({})
        elif line.startswith('- '):
            key,value=line[2:].split(': ',1); out[-1][key]=json.loads(value)
    return out

def decision_doc(items):
    return '# Decisions\n\n'+''.join('- '+json.dumps(x,ensure_ascii=False,sort_keys=True)+'\n' for x in items)

def compact_json(v):
    return json.dumps(v,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode()

def rows_json(v):
    return b'{\n'+b',\n'.join(b'  '+compact_json(k)+b': '+compact_json(x) for k,x in sorted(v.items()))+b'\n}\n'

def mission_bytes(body):
    # Keep each contract on its own line, not one line for every file name or argument.
    def plan_bytes(plan):
        return b'{\n'+b',\n'.join(b'    '+compact_json(k)+b': '+(b'[\n'+b',\n'.join(b'      '+compact_json(t) for t in v)+b'\n    ]' if k=='tasks' else compact_json(v)) for k,v in sorted(plan.items()))+b'\n  }'
    return b'{\n'+b',\n'.join(b'  '+compact_json(k)+b': '+(plan_bytes(v) if k=='plan' and isinstance(v,dict) else compact_json(v)) for k,v in sorted(body.items()))+b'\n}\n'

def pack(value,path,read_existing):
    data=compact_json(value)
    # Preserve unchanged compressed bytes across zlib versions/platforms; logical data
    # remains canonical and manifest hashes still bind the exact persisted bytes.
    if read_existing is not None:
        try:
            old=read_existing(path)
            if gzip.decompress(old)==data: return old
        except (OSError,EOFError,KeyError,ValueError,TypeError,zlib.error): pass
    return gzip.compress(data,compresslevel=9,mtime=0)

def task_summary(t):
    from .adaptive import all_reviews
    reviews=all_reviews(t); latest=t.get('reviews',[])[-1] if t.get('reviews') else {}
    v=t.get('verification') or {}; delivery=t.get('delivery') or {}
    return {**{k:t[k] for k in ('id','title','status','phase','ticket','approval','base','created','committed_at') if k in t},**({'check_exceptions':[{k:x[k] for k in ('id','check','classification','reason')} for x in t.get('check_exceptions',[]) if x['verification_hash']==v.get('record_hash')]} if t.get('engineering_policy')=='unified-v1' else {}),'review_rounds':len(reviews),'final_review':{k:latest[k] for k in ('reviewer','session','result','summary') if k in latest},'verification':[{k:x[k] for k in ('name','status','sha256') if k in x} for x in v.get('results',[])], 'verification_hash':v.get('record_hash'),'delivery':{k:delivery[k] for k in ('hash','base') if k in delivery},'changed_file_count':len(delivery.get('paths',[]))}

def render(state,read_existing=None):
    if state.get('version')!=2: raise ValueError('Expected logical version 2')
    files={}; owners={}; groups=collections.defaultdict(list)
    def put(p,v): files[p]=raw(v)
    def text(p,v): files[p]=v.encode()
    def register(p): owners.setdefault(p,{'tasks':{},'findings':[]})
    index={k:v for k,v in state.items() if k not in {'missions','tasks','findings','memory'}}
    index.update(layout=LAYOUT,missions={},tors={},memory_sha256=sha(raw(state['memory'])))
    put(PREFIX+'memory.json',state['memory'])
    for i,t in sorted(state['tasks'].items()): groups[t.get('mission')].append((i,t))
    for mid,m in state['missions'].items():
        folder=PREFIX+'missions/'+identifier(mid,r'M\d{3,}'); register(folder)
        index['missions'][mid]=tracker(mid,m,groups[mid]); body=dict(m)
        if m.get('plan'):
            plan=dict(m['plan']); body['plan']=plan
            for k in ('spec','plan'):
                text(folder+'/'+k+'.md',plan.pop(k))
            if 'decisions' in plan: text(folder+'/decisions.md',decision_doc(plan.pop('decisions')))
            tickets=[]
            for n,t in enumerate(plan['tasks'],1):
                t=dict(t); p=folder+f'/tickets/T{n:03}.md'; steps=t.pop('steps',None)
                if steps is not None: text(p,step_doc(steps)); t['steps']={REF:p,'encoding':'steps'}
                else: text(p,'# Historical ticket\n\nDetailed implementation steps were not recorded. See mission.json for the original contract.\n')
                tickets.append(t)
            plan['tasks']=tickets
            # A shared command catalog is a storage projection, not a second contract.
            if m.get('lean_policy')=='lean-v1':
                plan['final']=dict(plan['final'])
                all_tickets=[*tickets,plan['final']]
                catalog_by_bytes={compact_json(c):c for t in all_tickets for c in t['checks']}
                ids={b:f'C{n:03}' for n,b in enumerate(sorted(catalog_by_bytes),1)}
                catalog={ids[b]:c for b,c in catalog_by_bytes.items()}
                q=folder+'/verification.json'; files[q]=rows_json(catalog)
                for t in all_tickets: t['checks']={REF:q,'encoding':'checks','ids':[ids[compact_json(c)] for c in t['checks']]}
            # Final/cleanup contracts are in mission.json, never duplicated in tickets/.
        if 'plan_review' in body: put(folder+'/plan-review.json',body.pop('plan_review')); body['plan_review']={REF:folder+'/plan-review.json'}
        if 'plan_amendments' in body: put(folder+'/plan-amendments.json',body.pop('plan_amendments')); body['plan_amendments']={REF:folder+'/plan-amendments.json'}
        if m.get('lean_policy')=='lean-v1': files[folder+'/mission.json']=mission_bytes(body)
        else: put(folder+'/mission.json',body)
        put(folder+'/tickets/non-blockers.json',{})
    for i,t in groups[None]:
        folder=owner(t,i); register(folder); index['tors'][i]={'status':t['status']}
    # Scope deduplication to one mission or TOR; exact raw review bytes retained.
    for mid,items in groups.items():
        for i,t in items:
            folder=owner(t,i); register(folder); dest=task_dir(i,t); counts=collections.Counter()
            if t.get('lean_records'):
                p=dest+'/task.json'; q=dest+'/audit.json.gz'; files[q]=pack(t,q,read_existing)
                put(p,{'summary':task_summary(t),'audit':{REF:q,'encoding':'gzip-json'}}); owners[folder]['tasks'][i]=p
                continue
            def count(x):
                if isinstance(x,(dict,list)):
                    b=raw(x)
                    if len(b)>=512: counts[sha(b)]+=1
                    for v in (x.values() if isinstance(x,dict) else x): count(v)
            count(t)
            for r in t.get('reviews',[]):
                if isinstance(r.get('review_payload'),str):
                    b=base64.b64decode(r['review_payload'],validate=True); files[folder+'/objects/'+sha(b)+'.review']=b
            def encode(x,top=False):
                if isinstance(x,(dict,list)):
                    h=sha(raw(x))
                    if not top and counts[h]>1:
                        p=folder+'/objects/'+h+'.json'; put(p,x); return {REF:p}
                    if isinstance(x,list): return [encode(v) for v in x]
                    if REF in x: raise ValueError('Reserved reference key')
                    out={}
                    for k,v in x.items():
                        if k=='review_payload' and isinstance(v,str):
                            b=base64.b64decode(v,validate=True)
                            if base64.b64encode(b).decode()!=v: raise ValueError('Noncanonical review payload')
                            p=folder+'/objects/'+sha(b)+'.review'; files[p]=b; out[k]={REF:p,'encoding':'base64'}
                        else: out[k]=encode(v)
                    return out
                return x
            body={}; sections={}
            for k,v in t.items():
                if k=='reviews' and v:
                    ps=[]
                    for n,r in enumerate(v,1):
                        p=dest+f'/reviews/round-{n:03}.json'
                        if isinstance(r.get('deadcode_report'),dict):
                            reportpath=dest+'/deadcode-report.json' if n==len(v) else dest+f'/reviews/round-{n:03}-deadcode-report.json'
                            put(reportpath,encode(r['deadcode_report'])); body_review=encode({k:x for k,x in r.items() if k!='deadcode_report'},top=True); body_review['deadcode_report']={REF:reportpath}; put(p,body_review)
                        else: put(p,encode(r))
                        ps.append(p)
                    sections[k]=ps
                elif k in SECTIONS+('findings_resolution','deadcode_report','integration_report','deadcode_scan','amendments','verification_history','verification_recoveries','verification_restarts') and v is not None:
                    p=dest+'/'+('guard' if k=='implementation_guard' else 'recovery' if k=='recovery_history' and t.get('review_policy')=='progress-v1' else k.replace('_','-'))+'.json'; put(p,encode(v)); sections[k]=p
                elif k=='steps' and not mid:
                    p=dest+'/plan.md'; text(p,step_doc(v)); body[k]={REF:p,'encoding':'steps'}
                elif k=='steps' and mid and t.get('phase')=='implementation':
                    m=state['missions'][mid]; n=next((n for n,x in enumerate(m['plan']['tasks'],1) if x['id']==t.get('ticket')),None)
                    if n is not None and m['plan']['tasks'][n-1].get('steps')==v: body[k]={REF:folder+f'/tickets/T{n:03}.md','encoding':'steps'}
                    else: body[k]=v
                else: body[k]=v
            # Encode ordinary data without re-encoding the intentional steps reference.
            body={k:(v if isinstance(v,dict) and v.get('encoding')=='steps' and REF in v else encode(v)) for k,v in body.items()}
            p=dest+'/task.json'; put(p,{'record':body,'sections':sections}); owners[folder]['tasks'][i]=p
    lean_findings=collections.defaultdict(dict)
    for fid,f in state['findings'].items():
        identifier(fid,r'F-[0-9a-f]{16}')
        task_ids=sorted(f['tasks']); i=task_ids[0]; folder=owner(state['tasks'][i],i)
        if state['tasks'][i].get('mission') and (f['classification']=='NON_BLOCKING' or f.get('was_non_blocking')):
            p=folder+'/tickets/non-blockers.json'; data=json.loads(files[p]); data[fid]=f; put(p,data)
        elif state['tasks'][i].get('lean_records'):
            lean_findings[folder][fid]=f
        else:
            p=folder+'/findings/'+fid+'.json'; put(p,f); owners[folder]['findings'].append(p)
    for folder,items in lean_findings.items():
        p=folder+'/findings.json'; files[p]=rows_json(items); owners[folder]['findings'].append(p)
    for folder,meta in sorted(owners.items()):
        p=folder+'/integrity.json'; meta['files']={k:sha(v) for k,v in sorted(files.items()) if k.startswith(folder+'/')}; put(p,meta)
        key=folder.rsplit('/',1)[-1]; row=index['missions'].get(key,index['tors'].get(key)); row['integrity']=sha(files[p])
    files[REG]=raw(index); return files

def decode(index,read):
    if index.get('layout')!=LAYOUT: raise ValueError('Unsupported record layout')
    cache={}; manifest={}; stack=set(); owners={}
    def get(p):
        if not isinstance(p,str) or p not in manifest or '..' in Path(p).parts or '\\' in p: raise ValueError('Unregistered record reference: '+str(p))
        if p not in cache:
            b=read(p)
            if sha(b)!=manifest[p]: raise ValueError('Record hash mismatch: '+p)
            cache[p]=b
        return cache[p]
    for kind,pattern in [('missions',r'M\d{3,}'),('tors',r'TOR\d{3,}')]:
        for i,row in index[kind].items():
            folder=PREFIX+kind+'/'+identifier(i,pattern); p=folder+'/integrity.json'; b=read(p)
            if sha(b)!=row['integrity']: raise ValueError('Integrity hash mismatch: '+p)
            meta=json.loads(b)
            for f,h in meta['files'].items():
                if not f.startswith(folder+'/') or f==p or '..' in Path(f).parts or '\\' in f: raise ValueError('Unsafe integrity manifest path')
                manifest[f]=h
            owners[folder]=meta
    def expand(x):
        if isinstance(x,list): return [expand(v) for v in x]
        if isinstance(x,dict):
            if REF in x:
                p=x[REF]; b=get(p)
                if x.get('encoding')=='base64' and set(x)=={REF,'encoding'}: return base64.b64encode(b).decode()
                if x.get('encoding')=='steps' and set(x)=={REF,'encoding'}: return parse_steps(b)
                if x.get('encoding')=='gzip-json' and set(x)=={REF,'encoding'}: return json.loads(gzip.decompress(b))
                if x.get('encoding')=='checks' and set(x)=={REF,'encoding','ids'}:
                    catalog=json.loads(b); return [catalog[i] for i in x['ids']]
                if set(x)!={REF} or p in stack: raise ValueError('Invalid/cyclic record reference')
                stack.add(p)
                try: return expand(json.loads(b))
                finally: stack.remove(p)
            return {k:expand(v) for k,v in x.items()}
        return x
    s={k:v for k,v in index.items() if k not in {'layout','missions','tors','memory_sha256'}}; s.update(missions={},tasks={},findings={})
    manifest[PREFIX+'memory.json']=index['memory_sha256']; s['memory']=json.loads(get(PREFIX+'memory.json'))
    for folder,meta in owners.items():
        if folder.startswith(PREFIX+'missions/'):
            m=expand(json.loads(get(folder+'/mission.json'))); s['missions'][folder.rsplit('/',1)[-1]]=m
            if m.get('plan'):
                for k in ('spec','plan'): m['plan'][k]=get(folder+'/'+k+'.md').decode()
                if folder+'/decisions.md' in manifest: m['plan']['decisions']=[json.loads(l[2:]) for l in get(folder+'/decisions.md').decode().splitlines() if l.startswith('- ')]
            s['findings'].update(json.loads(get(folder+'/tickets/non-blockers.json')))
        for i,p in meta['tasks'].items():
            if i in s['tasks']: raise ValueError('Duplicate task record')
            row=json.loads(get(p))
            if 'audit' in row:
                t=expand(row['audit']); s['tasks'][i]=t; continue
            t=expand(row['record'])
            for k,p in row['sections'].items():
                if k in t: raise ValueError('Duplicate task section')
                t[k]=[expand(json.loads(get(x))) for x in p] if isinstance(p,list) else expand(json.loads(get(p)))
            s['tasks'][i]=t
        for p in meta['findings']:
            f=json.loads(get(p))
            if p==folder+'/findings.json': s['findings'].update(f)
            else: s['findings'][f['id']]=f
    expected=render(s,read_existing=get)
    if json.loads(expected[REG])!=index: raise ValueError('Registry index differs from canonical records')
    for p,b in expected.items():
        if p!=REG and read(p)!=b: raise ValueError('Record hash mismatch or noncanonical record: '+p)
    return s
