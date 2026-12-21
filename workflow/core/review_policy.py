"""Bounded review rounds with deterministic coverage of the exact changed-path set."""
import hashlib
from . import engine as e
from .evidence import digest

DEFAULT_ROUNDS=3
MAX_RECOVERIES=2
CHUNK_FILES=20
CHUNK_LINES=800


def limit(t): return DEFAULT_ROUNDS+sum(x['extra_rounds'] for x in t.get('review_extensions',[]))


def available(t):
    e.require(len(t['reviews'])<limit(t),'Review round limit reached; owner extension or explicit override/cancel required')
    e.require(not t['reviews'] or t['reviews'][-1]['result']!='BLOCKED' or any(x['after_round']>=len(t['reviews']) for x in t.get('review_extensions',[])),'Reviewer BLOCKED: owner extension required')


def extend(t,extra,reason,approved):
    e.require(approved is True and type(extra) is int and 1<=extra<=3 and reason.strip(),'Explicit owner approval, reason and 1–3 extra rounds required')
    t.setdefault('review_extensions',[]).append({'extra_rounds':extra,'reason':reason,'owner_approved':True,'after_round':len(t['reviews']),'at':e.now()})
    return {'limit':limit(t),'remaining':max(0,limit(t)-len(t['reviews']))}


def recovery(t,r):
    e.require(all(isinstance(r.get(k),str) and r[k].strip() for k in ('assumption','probe','strategy','verification')),'Incomplete recovery record')
    n=len(t['reviews']); h=t.setdefault('recovery_history',[])
    e.require(n>0 and t['reviews'][-1]['result']!='PASS','Recovery requires a failed review')
    e.require(not any(x['after_round']==n for x in h),'Recovery already recorded for this review round')
    since=max((x['after_round'] for x in t.get('review_extensions',[])),default=0)
    e.require(sum(x['after_round']>=since for x in h)<MAX_RECOVERIES,'Recovery limit reached; owner intervention required')
    e.require(r['strategy'].strip().casefold() not in [str(x.get('strategy','')).strip().casefold() for x in h]+[str(x.get('approach','')).strip().casefold() for x in t['reviews']],'Repeated recovery strategy')
    item={**r,'after_round':n,'at':e.now()}; h.append(item); t['recovery']=item; return item


def chunks(root,snap,rev=None):
    """Partition by subsystem, then size. A single huge file is its own unit, never omitted."""
    from .guard import blob,text
    from pathlib import PurePosixPath
    groups={}
    for p in snap['paths']:
        parts=PurePosixPath(p).parts
        group='/'.join(parts[:2]) if len(parts)>2 else parts[0] if len(parts)>1 else '(root)'
        groups.setdefault(group,[]).append(p)
    result=[]
    def append(group,paths,lines):
        if not paths: return
        result.append({'id':f'C{len(result)+1:03}','group':group,'paths':paths,'estimated_lines':lines,'hash':digest({'diff':snap['hash'],'paths':paths})})
    for group,paths in sorted(groups.items()):
        part=[]; total=0
        for p in sorted(paths):
            a=blob(root,snap['base'],p); b=blob(root,rev,p)
            # Estimate affected reading volume conservatively without quadratic diff computation.
            lines=max((a or b'').count(b'\n')+1,(b or b'').count(b'\n')+1)
            if part and (len(part)>=CHUNK_FILES or total+lines>CHUNK_LINES): append(group,part,total); part=[]; total=0
            part.append(p); total+=lines
        append(group,part,total)
    return result


def bind(root,t,snap,rev=None):
    result=chunks(root,snap,rev)
    # Small single-chunk tasks still use ordinary whole-task review.
    return result if len(snap['paths'])>CHUNK_FILES or sum(x['estimated_lines'] for x in result)>CHUNK_LINES else []


def check_coverage(expected,r):
    if not expected: return
    evidence=r.get('chunk_reviews'); e.require(isinstance(evidence,list) and len(evidence)==len(expected),'Complete chunk coverage required for PASS')
    for c,report in zip(expected,evidence):
        e.require(isinstance(report,dict) and report.get('id')==c['id'] and report.get('hash')==c['hash'] and report.get('paths')==c['paths'] and report.get('result')=='PASS' and isinstance(report.get('evidence'),str) and report['evidence'].strip(),'Missing/stale/failed review chunk '+c['id'])
    e.require(isinstance(r.get('integration_review'),str) and r['integration_review'].strip(),'Cross-chunk integration review required')


def check_history(t):
    """Recheck count, owner extensions and recovery sequencing for persisted new records."""
    history=t.get('reviews',[]); extensions=t.get('review_extensions',[]); recoveries=t.get('recovery_history',[])
    for x in extensions:
        e.require(x.get('owner_approved') is True and type(x.get('extra_rounds')) is int and 1<=x['extra_rounds']<=3 and type(x.get('after_round')) is int and 0<=x['after_round']<=len(history) and isinstance(x.get('reason'),str) and x['reason'].strip() and x.get('at'),'Invalid owner extension')
    seen=set(); strategies=set()
    for x in recoveries:
        n=x.get('after_round'); e.require(type(n) is int and 1<=n<=len(history) and n not in seen and history[n-1]['result']!='PASS','Invalid recovery round')
        e.require(all(isinstance(x.get(k),str) and x[k].strip() for k in ('assumption','probe','strategy','verification')),'Incomplete recovery record')
        strategy=x['strategy'].strip().casefold(); e.require(strategy not in strategies,'Repeated recovery strategy'); strategies.add(strategy); seen.add(n)
        since=max((y['after_round'] for y in extensions if y['after_round']<=n),default=0)
        e.require(sum(since<=y['after_round']<=n for y in recoveries)<=MAX_RECOVERIES,'Recovery limit exceeded')
    for n,r in enumerate(history,1):
        e.require(n<=DEFAULT_ROUNDS+sum(x['extra_rounds'] for x in extensions if x['after_round']<n),'Review round limit exceeded')
        prior=[x for x in history[:n-1] if x['result']!='PASS']
        if len(prior)>=2 and prior[-1].get('root_cause') and prior[-1].get('root_cause')==prior[-2].get('root_cause'):
            e.require(n-1 in seen,'Missing recovery before repeated failure re-review')
        if n>1 and history[n-2]['result']=='BLOCKED': e.require(any(x['after_round']==n-1 for x in extensions),'Blocked review resumed without owner extension')
