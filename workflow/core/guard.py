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
    counts={'files':len(snap['paths']),'lines':0,'new_files':0,'binary_files':0,'added':0,'deleted':0}; flags=[]; warnings=[]
    def flag(code,p,detail): flags.append({'code':code,'path':p,'detail':detail})
    old_windows=collections.Counter(); new_windows=collections.Counter()
    for p in snap['paths']:
        e.require(not e.protected(p),'Protected path in guard')
        old=blob(root,snap['base'],p); new=blob(root,rev,p)
        if old is None and new is not None: counts['new_files']+=1
        if max(len(old or b''),len(new or b''))>2_000_000:
            flag('LARGE_FILE',p,'Changed file exceeds 2 MB inspection limit; explicit review required')
            counts['binary_files']+=1; continue
        a,b=text(old),text(new)
        if a is None or b is None:
            counts['binary_files']+=1; continue
        # Use line edit distance including untracked files, additions and removals.
        for tag,i,j,k,l in SequenceMatcher(None,a.splitlines(),b.splitlines(),autojunk=True).get_opcodes():
            if tag!='equal': counts['deleted']+=j-i; counts['added']+=l-k
        if Path(p).suffix.lower() not in EXT: continue
        added_suppressions=collections.Counter(x.strip() for x in SUPPRESSION.findall(b))-collections.Counter(x.strip() for x in SUPPRESSION.findall(a))
        if added_suppressions: flag('SUPPRESSION_ADDED',p,str(sum(added_suppressions.values()))+' new/changed suppression marker(s)')
        if is_test(Path(p)):
            if old is not None and new is None: flag('TEST_REMOVED',p,'Existing test file deleted')
            elif len(TEST.findall(b))<len(TEST.findall(a)): flag('TEST_COUNT_REDUCED',p,'Recognizable test declarations decreased')
            elif old is not None and old!=new: warnings.append({'code':'TEST_EDIT','path':p,'detail':'Reviewer must verify assertions were not weakened'})
        else:
            old_windows.update(windows(a)); new_windows.update(windows(b))
            delta=len(BRANCH.findall(b))-len(BRANCH.findall(a))
            if delta>=8: warnings.append({'code':'COMPLEXITY_DELTA','path':p,'detail':f'{delta:+} branch/operator markers (heuristic)'})
    counts['lines']=counts['added']+counts['deleted']; limits=budget(t)
    for key in sorted(KEYS):
        if counts[key]>limits[key]: flag('DIFF_BUDGET',key,f'{counts[key]} > {limits[key]}')
    clones=sum(max(0,n-1) for n in new_windows.values())-sum(max(0,n-1) for n in old_windows.values())
    if clones>0: warnings.append({'code':'CLONE_DELTA','path':'changed application files','detail':f'{clones:+} repeated six-line windows (heuristic)'})
    return {'diff':snap['hash'],'counts':counts,'budget':limits,'blocking':flags,'warnings':warnings,'status':'NEEDS_APPROVAL' if flags else 'PASS'}

def enforce(root,t,snap,rev=None):
    report=inspect(root,t,snap,rev)
    if report['blocking']:
        approval=t.get('guard_approval') or {}
        from .signing import owner_check, pinned, task_id
        e.require(approval.get('report')==report,'Implementation guard: '+str(report['blocking'])+'; reduce diff or obtain owner signature for this exact report')
        i=task_id(root,t)
        owner_check(pinned(root,rev if rev and rev!='INDEX' else 'HEAD',owner=True),t,i,snap,approval,'guard',report)

    return report
