"""Deterministic routing of complete local skills; byte targets are advisory."""
import hashlib, json, re, uuid
from pathlib import Path
from . import engine as e
STAGES={'planning','implementation','verification','review','deep-review','recovery','health','maintenance'}
LIMIT=12000
LANG={'.dart':'dart','.rs':'rust','.kt':'kotlin','.kts':'kotlin','.java':'kotlin','.py':'python','.c':'cpp','.h':'cpp','.cpp':'cpp','.cc':'cpp','.hpp':'cpp','.cxx':'cpp','.lua':'lua','.sql':'sqlite','.cmake':'build','.gradle':'build','.js':'javascript','.jsx':'javascript','.ts':'typescript','.tsx':'typescript','.go':'go','.swift':'swift','.cs':'csharp','.rb':'ruby','.php':'php'}

def select(stage,task,planning_kind,role):
    """Choose a small set of complete, authoritative documents, not every reference."""
    mission=planning_kind=='mission' or (planning_kind=='auto' and bool((task or {}).get('mission')))
    if stage=='planning':
        phases={'brainstorming':'superpowers-local/brainstorming/SKILL.md','decomposition':'matt-pocock/skills/engineering/to-tickets/SKILL.md','writing':'superpowers-local/writing-plans/SKILL.md','plan-review':'gstack/plan-eng-review/SKILL.md','architecture':'cursor/harness/pstack/claude-code/skills/architect/SKILL.md'}
        if role in phases: return [phases[role]]
        paths=['superpowers-local/brainstorming/SKILL.md']
        if mission: paths+=['matt-pocock/skills/engineering/to-tickets/SKILL.md']
        paths+=['superpowers-local/writing-plans/SKILL.md']
        if mission: paths+=['gstack/plan-eng-review/SKILL.md']
        if role=='architecture': paths+=['cursor/harness/pstack/claude-code/skills/architect/SKILL.md']
        return paths
    if (task or {}).get('engineering_policy')=='unified-v1' and stage in {'implementation','verification','review'}:
        return ['unified/'+{'implementation':'implementation','verification':'testing','review':'review'}[stage]+'/SKILL.md']
    if stage=='implementation':
        paths=['ponytail/skills/ponytail/SKILL.md','karpathy/skills/karpathy-guidelines/SKILL.md']
        if (task or {}).get('adaptive_policy')!='adaptive-v1' or role=='tdd' or (task or {}).get('change_kind') in {'feature','behavior'}: paths.append('matt-pocock/skills/engineering/tdd/SKILL.md')
        return paths
    if stage=='verification': return ['ecc/skills/verification-loop/SKILL.md']
    if stage=='review': return ['gstack/review/SKILL.md','code-review/SKILL.md'] if (task or {}).get('phase')=='final' else ['code-review/SKILL.md']
    if stage=='deep-review':
        return ['bug-hunter/skills/'+role+'/SKILL.md'] if role in {'hunter','skeptic','referee','recon'} else ['bug-hunter/SKILL.md']
    if stage=='recovery':
        routes={'functional':'matt-pocock/skills/engineering/diagnosing-bugs/SKILL.md','architecture':'superpowers-local/systematic-debugging/SKILL.md','agent':'recovery-local/agent-introspection/SKILL.md','resume':'recovery-local/context-resume/SKILL.md','strategy':'deepseek/skills/ds-unstick/SKILL.md','contract':'deepseek/skills/ds-unstick/SKILL.md'}
        return [routes.get(role,routes['strategy'])]
    if stage=='health': return ['gstack/health/SKILL.md','ponytail/skills/ponytail-audit/SKILL.md']
    return ['gstack/complexity-killer/SKILL.md']

def packet(root,stage,task=None,task_id=None,limit=LIMIT,record=True,reference=None,planning_kind='auto',role=None):
    e.require(stage in STAGES,'Unknown stage'); e.require(type(limit)==int and limit>0,'Context target must be a positive UTF-8 byte count')
    e.require(planning_kind in {'auto','tor','mission'},'Unknown planning kind')
    base=e.safe(root,'workflow/skills'); guide=base/(stage+'.md'); raw=guide.read_bytes().decode('utf-8'); main=raw.split('## Full bundled skills',1)[0].strip()
    if '## Native Android verification' in raw: main+='\n\n## Native Android verification'+raw.split('## Native Android verification',1)[1]
    refs=[x for x in re.findall(r'\]\(([^)]+)\)',raw) if x!='LOCAL-INTEGRATION.md' and (base/x).is_file() and (base/x).resolve().is_relative_to(base.resolve())]
    langs=sorted({LANG[Path(x).suffix.lower()] for x in (task or {}).get('scope',[]) if Path(x).suffix.lower() in LANG})
    if task:
        langs=sorted(set(langs)|{LANG[Path(x).suffix.lower()] for x in e.paths(root) if not e.protected(x) and e.in_scope(x,task['scope']) and Path(x).suffix.lower() in LANG})
    if 'dart' in langs and (root/'pubspec.yaml').is_file() and 'flutter:' in (root/'pubspec.yaml').read_text(errors='replace'): langs.append('flutter')
    if stage in {'implementation','review','verification'}:
        refs.extend('specialist/'+x+'.md' for x in langs if (base/'specialist'/ (x+'.md')).is_file())
    selected=select(stage,task,planning_kind,role)
    if (task or {}).get('engineering_policy')=='unified-v1' and stage in {'implementation','verification','review'}:
        refs.extend(selected)
        main='Unified engineering: use the selected unified local skill as the stage instructions. It supersedes earlier numeric budget, repeated verification and review routing examples. Original references remain optional; existing scope, acceptance, historical records, CGC, recovery and closing gates are binding.'
    if stage=='implementation' and (role=='architecture' or ((task or {}).get('engineering_policy')!='unified-v1' and (task or {}).get('change_kind') in {'feature','refactor','integration','mixed'})):
        design='matt-pocock/skills/engineering/codebase-design/SKILL.md'
        if (base/design).is_file():
            refs.append(design); selected.append(design)
    if stage=='implementation' and (task or {}).get('engineering_policy')=='unified-v1':
        design='matt-pocock/skills/engineering/codebase-design/SKILL.md'
        if (base/design).is_file(): refs.append(design)
    e.require(all(x in refs for x in selected),'Missing required full skill in stage route')
    if reference:
        reference=reference.removeprefix('workflow/skills/')
        e.require(reference in refs,'Reference is not in this stage route')
        selected.append(reference)
    selected=list(dict.fromkeys(selected))
    policy='Read all selected full skills below, without abbreviation. The local role policy and owner-approved gates override conflicting upstream instructions. Read optional companions or specialist references only when relevant; never load all skills or execute upstream setup, advisory network scans, browser QA or unauthorized commands. Application analysis excludes workflow and metadata. Delivery is not proof of reading or compliance.'
    full={}; manifests=[]
    for x in selected:
        path='workflow/skills/'+x; content=e.safe(root,path).read_bytes(); full[path]=content.decode('utf-8'); manifests.append({'path':path,'bytes':len(content),'sha256':hashlib.sha256(content).hexdigest()})
    profiles={}
    if stage in {'implementation','review','deep-review','health'}:
        from .quality_profiles import select_profiles
        profiles=select_profiles(task,langs)
    docs={'role':main,'policy':policy,'full_skills':full,**({'technology_profiles':profiles} if profiles else {})}
    size=len(json.dumps(docs,ensure_ascii=False).encode()); result={'stage':stage,'role':role,'planning_kind':planning_kind,'task_id':task_id,'instructions':docs,'selected_skills':manifests,'optional_full_references':['workflow/skills/'+x for x in dict.fromkeys(refs) if x not in selected],'languages':langs,'instruction_bytes':size,'budget_bytes':limit,'budget_status':'ABOVE_TARGET' if size>limit else 'WITHIN_TARGET','guide_sha256':hashlib.sha256(raw.encode()).hexdigest(),'packet_sha256':hashlib.sha256(json.dumps(docs,ensure_ascii=False,sort_keys=True).encode()).hexdigest(),'full_reference':reference,'reference_count':len(selected),'note':'Advisory target measures delivered instruction JSON bytes, not actual model tokens. Selected documents are never truncated or rejected due to the target.'}
    if record:
        folder=e.safe(root,'.work/telemetry/context'); e.atomic(folder/(uuid.uuid4().hex+'.json'),{k:v for k,v in result.items() if k!='instructions'}|{'at':e.now()})
    return result

def telemetry(root,task_id=None):
    s=e.load(root); folder=e.safe(root,'.work/telemetry/context'); events=[json.loads(p.read_text()) for p in folder.glob('*.json')] if folder.exists() else []
    if task_id: events=[x for x in events if x.get('task_id')==task_id]
    tasks={i:{'reviews':len(t['reviews']),'failed_reviews':sum(x['result']!='PASS' for x in t['reviews']),'verification_seconds':sum(x.get('seconds',0) for x in (t.get('verification') or {}).get('results',[])),'guard':t.get('implementation_guard')} for i,t in s['tasks'].items() if not task_id or task_id==i}
    return {'context_packets':len(events),'instruction_bytes_delivered':sum(x['instruction_bytes'] for x in events),'full_references_delivered':sum(x.get('reference_count',0) for x in events),'events':events,'tasks':tasks,'note':'Local packet bytes, not measured model tokens or confirmed reading.'}


def task_view(t):
    """Avoid injecting every historical review/verification into each new host context."""
    keys=(*e.TICKET_FIELDS,'test_removals','steps','budget_rationale','change_kind','engineering_policy','id','type','implementer','mission','phase','ticket','status','base','resolves','notes','graph','implementation_guard','guard_approval','recovery')
    result={k:t[k] for k in keys if k in t}
    if t.get('steps'):
        for key in ('implementation_guard','guard_approval'):
            if isinstance(result.get(key),dict):
                v=result[key]; result[key]={k:v[k] for k in ('status','counts','budget','blocking','reason','at') if k in v}
    for key in ('verification','baseline'):
        value=t.get(key)
        if value: result[key]={k:value.get(k) for k in ('diff','results','record_hash','checks_hash','at')}
    if t.get('review_policy')=='progress-v1':
        from .review_policy import status
        result['review_progress']=status(t); result['recovery_history']=t.get('recovery_history',[])
        result['prior_findings']=list({fid:{'id':fid,'last_reported_round':n,'finding':f} for n,r in enumerate(t.get('reviews',[]),1) for fid,f in zip(r.get('findings_ids',[]),r.get('findings',[]))}.values())
    if t.get('adaptive_policy')=='adaptive-v1':
        from .adaptive import risk,verification_state,all_reviews
        result['prior_findings']=list({fid:{'id':fid,'last_reported_round':n,'finding':f} for n,r in enumerate(all_reviews(t),1) for fid,f in zip(r.get('findings_ids',[]),r.get('findings',[]))}.values()); result['review_level']=risk(t); result['verification_progress']=verification_state(t); result['prior_epoch_review_count']=len(all_reviews(t))-len(t.get('reviews',[])); result['amendments']=[{k:a[k] for k in ('action','reason','at','before_hash','after_hash')} for a in t.get('amendments',[])]
    if t.get('engineering_policy')=='unified-v1':
        from .unified import exceptions
        result['check_exceptions']=exceptions(t,t.get('verification') or {})
    result['review_count']=len(t.get('reviews',[])); result['latest_review']={k:v for k,v in t['reviews'][-1].items() if k not in {'review_payload','signed_review','diff','chunk_reviews'}} if t.get('reviews') else None
    return result
