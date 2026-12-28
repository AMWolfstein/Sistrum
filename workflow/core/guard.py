"""Application-only change guard. Deterministic working/index/commit comparisons."""
import collections, re
from pathlib import Path
from . import engine as e
from health.metrics import EXT, SUPPRESSION, is_test

DEFAULT={'files':20,'lines':800,'new_files':5,'binary_files':2}
KEYS=set(DEFAULT)
TEST=re.compile(r'(?:\btest(?:Widgets)?\s*\(|\bdef\s+test_\w+\s*\(|#\s*\[\s*test\s*\]|@Test\b|\bTEST(?:_F)?\s*\()')
BRANCH=re.compile(r'\b(?:if|elif|else if|for|while|catch|case|when)\b|&&|\|\|')

def budget(plan):
    b=plan.get('change_budget',DEFAULT)
    e.require(isinstance(b,dict) and set(b)==KEYS and all(type(v) is int and v>=0 for v in b.values()),'change_budget must specify nonnegative integer files, lines, new_files, binary_files')
    return dict(b)

def removal_policy(plan):
    return _removal_entries(plan,plan.get('test_removals',[]))

def _removal_entries(plan,entries):
    e.require(isinstance(entries,list),'test_removals must be a list')
    policy={}
    for row in entries:
        e.require(isinstance(row,dict) and set(row)=={'path','mode','reason'},'Test removal requires path, mode, reason')
        p=row['path']; mode=row['mode']; reason=row['reason']
        e.require(isinstance(p,str) and p and not any(c in p for c in '*?[]\\') and not Path(p).is_absolute() and '..' not in Path(p).parts and str(Path(p))==p and not e.protected(p) and is_test(Path(p)) and e.in_scope(p,plan['scope']),'Test removal must name an exact in-scope application test path')
        e.require(mode in {'file','cases'} and isinstance(reason,str) and reason.strip() and p not in policy,'Test removal requires a unique path, valid mode and feature-specific reason')
        policy[p]=row
    return policy


def check_removal_review(report,review):
    exceeded={x['path'] for x in report.get('warnings',[]) if x['code']=='DIFF_BUDGET'}
    if exceeded:
        evidence=review.get('budget_evidence',{})
        e.require(isinstance(evidence,dict) and exceeded<=set(evidence) and all(isinstance(evidence[k],str) and evidence[k].strip() for k in exceeded),'Independent reviewer must justify each estimated budget overrun')
    planned={x['path'] for x in report.get('warnings',[]) if x['code']=='PLANNED_TEST_REMOVAL'}
    if planned:
        evidence=review.get('test_removal_evidence',{})
        e.require(isinstance(evidence,dict) and planned<=set(evidence) and all(isinstance(evidence[p],str) and evidence[p].strip() for p in planned),'Independent reviewer must explain removed-feature coverage and retained behavior for each planned test removal')


def blob(root,rev,path):
    if rev is None:
        p=e.safe(root,path); return p.read_bytes() if p.is_file() else None
    # Check presence separately: an empty file is not a deletion.
    import subprocess
    spec=(':' if rev=='INDEX' else rev+':')+path
    r=subprocess.run(['git','-C',str(root),'show',spec],capture_output=True)
    return r.stdout if r.returncode==0 else None

def text(raw):
    if raw is None: return ''
    if b'\0' in raw: return None
    try: return raw.decode('utf-8')
    except UnicodeError: return None

def windows(s):
    lines=[re.sub(r'\s+',' ',x.strip()) for x in s.splitlines() if x.strip() and not x.lstrip().startswith(('//','# ','/*','*'))]
    return collections.Counter(tuple(lines[i:i+6]) for i in range(max(0,len(lines)-5)))

def inspect(root,t,snap,rev=None):
    from difflib import SequenceMatcher
    if rev and rev!='INDEX': version=e.git(root,'show',rev+':workflow/VERSION',check=False).decode().strip()
    else: version=(root/'workflow/VERSION').read_text().strip() if (root/'workflow/VERSION').is_file() else ''
    unified=e.supports(version,'unified') and t.get('engineering_policy')=='unified-v1'
    advisory=e.supports(version,'incremental') and t.get('adaptive_policy')=='adaptive-v1'
    categories=collections.defaultdict(lambda:{'files':0,'added':0,'deleted':0,'binary_files':0})
    counts={'files':len(snap['paths']),'lines':0,'new_files':0,'binary_files':0,'added':0,'deleted':0}; flags=[]; warnings=[]
    def flag(code,p,detail): flags.append({'code':code,'path':p,'detail':detail})
    old_windows=collections.Counter(); new_windows=collections.Counter(); policy=removal_policy(t)
    def removal(code,p,detail,mode):
        row=policy.get(p)
        if row and row['mode']==mode:
            warnings.append({'code':'PLANNED_TEST_REMOVAL','path':p,'detail':detail+'; approved feature removal: '+row['reason']})
        else: flag(code,p,detail)
    for p in snap['paths']:
        e.require(not e.protected(p),'Protected path in guard')
        old=blob(root,snap['base'],p); new=blob(root,rev,p)
        path=Path(p); parts=set(path.parts); name=path.name
        category='tests' if is_test(path) else 'generated' if parts&{'generated','gen'} or name.endswith(('.g.dart','.freezed.dart','.gen.dart')) else 'documentation' if path.suffix.lower() in {'.md','.rst','.txt'} else 'vendored' if parts&{'vendor','vendored','upstream'} else 'third_party' if parts&{'third_party','third-party'} else 'production'
        category_counts=categories[category]; category_counts['files']+=1
        if old is None and new is not None:
            counts['new_files']+=1
            if t.get('lean_records'):
                from .lean_planning import new_tool
                if new_tool(p,t) and p not in {x['path'] for x in t.get('verification_tools',[])}:
                    flag('NEW_VERIFICATION_TOOL',p,'Reuse existing project verification tools; new permanent tool requires explicit owner approval')
        if max(len(old or b''),len(new or b''))>2_000_000:
            flag('LARGE_FILE',p,'Changed file exceeds 2 MB inspection limit; explicit review required')
            counts['binary_files']+=1; category_counts['binary_files']+=1; continue
        a,b=text(old),text(new)
        if a is None or b is None:
            counts['binary_files']+=1; category_counts['binary_files']+=1; continue
        # Use line edit distance including untracked files, additions and removals.
        for tag,i,j,k,l in SequenceMatcher(None,a.splitlines(),b.splitlines(),autojunk=True).get_opcodes():
            if tag!='equal':
                counts['deleted']+=j-i; counts['added']+=l-k; category_counts['deleted']+=j-i; category_counts['added']+=l-k
        if Path(p).suffix.lower() not in EXT: continue
        added_suppressions=collections.Counter(x.strip() for x in SUPPRESSION.findall(b))-collections.Counter(x.strip() for x in SUPPRESSION.findall(a))
        if added_suppressions: flag('SUPPRESSION_ADDED',p,str(sum(added_suppressions.values()))+' new/changed suppression marker(s)')
        if is_test(Path(p)):
            if old is not None and new is None: removal('TEST_REMOVED',p,'Existing test file deleted','file')
            elif len(TEST.findall(b))<len(TEST.findall(a)): removal('TEST_COUNT_REDUCED',p,'Recognizable test declarations decreased','cases')
            elif old is not None and old!=new: warnings.append({'code':'TEST_EDIT','path':p,'detail':'Reviewer must verify assertions were not weakened'})
        else:
            old_windows.update(windows(a)); new_windows.update(windows(b))
            delta=len(BRANCH.findall(b))-len(BRANCH.findall(a))
            if delta>=8: warnings.append({'code':'COMPLEXITY_DELTA','path':p,'detail':f'{delta:+} branch/operator markers (heuristic)'})
    counts['lines']=counts['added']+counts['deleted']; limits=budget(t)
    for key in sorted(KEYS) if not unified else ():
        if counts[key]>limits[key]:
            if advisory: warnings.append({'code':'CHANGE_ESTIMATE','path':key,'detail':f'{counts[key]} > {limits[key]}; advisory only, review actual complexity and scope'})
            elif t.get('adaptive_policy')=='adaptive-v1': warnings.append({'code':'DIFF_BUDGET','path':key,'detail':f'{counts[key]} > {limits[key]}; estimate exceeded, independent justification required'})
            else: flag('DIFF_BUDGET',key,f'{counts[key]} > {limits[key]}')
    clones=sum(max(0,n-1) for n in new_windows.values())-sum(max(0,n-1) for n in old_windows.values())
    if clones>0: warnings.append({'code':'CLONE_DELTA','path':'changed application files','detail':f'{clones:+} repeated six-line windows (heuristic)'})
    return {'diff':snap['hash'],'counts':counts,'budget':None if unified else limits,'blocking':flags,'warnings':warnings,'status':'NEEDS_APPROVAL' if flags else 'PASS',**({'change_categories':dict(categories)} if advisory else {})}

def enforce(root,t,snap,rev=None):
    report=inspect(root,t,snap,rev)
    if report['blocking']:
        approval=t.get('guard_approval') or {}
        from .attestation import owner_check, task_id
        e.require(approval.get('report')==report,'Implementation guard: '+str(report['blocking'])+'; reduce diff or obtain explicit owner approval for this exact report')
        i=task_id(root,t)
        owner_check(t,i,snap,approval,'guard',report)

    return report
