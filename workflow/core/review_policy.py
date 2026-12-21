"""Progress-based recovery and historical bounded review rounds with deterministic coverage of the exact changed-path set."""
import hashlib
from . import engine as e
from .evidence import digest

PROGRESS_POLICY="progress-v1"
DEFAULT_ROUNDS=3
MAX_RECOVERIES=2
CHUNK_FILES=20
CHUNK_LINES=800


def progress_policy(t): return t.get('review_policy') == PROGRESS_POLICY


def limit(t):
    return None if progress_policy(t) else DEFAULT_ROUNDS+sum(x['extra_rounds'] for x in t.get('review_extensions',[]))


def progress_state(t):
    """Only new, independently attested prior finding resolutions count; no credit for churn.
    Owner restart resets stall counters, not the lifetime set of credited IDs.
    """
    history=t.get('reviews',[]); recoveries={x['after_round'] for x in t.get('recovery_history',[])}
    restarts={x['after_round'] for x in t.get('review_extensions',[])}
    known=set(); credited=set(); failed=set(); milestones=set(); stalls=0; recovery_stalls=0; last_progress=[]
    for n,r in enumerate(history,1):
        if n-1 in restarts: stalls=recovery_stalls=0
        evidence=r.get('progress_evidence',{}); current=set(r.get('findings_ids',[]))
        e.require(isinstance(evidence,dict) and set(evidence)<=known-current and all(isinstance(v,str) and v.strip() for v in evidence.values()),'Progress must cite previously reported, currently absent finding IDs and independent resolution evidence')
        new=set(evidence)-credited; credited.update(new); known.update(current)
        for field,allowed in [('check_progress',{c['name'] for c in t.get('checks',[]) if c.get('required',True)}),('acceptance_progress',set(t.get('acceptance',[])))]:
            entries=r.get(field,{})
            e.require(isinstance(entries,dict) and set(entries)<=allowed,'Unknown progress milestone')
            for key,entry in entries.items():
                e.require(isinstance(entry,dict) and entry.get('status') in {'PASS','FAIL'} and isinstance(entry.get('evidence'),str) and entry['evidence'].strip(),'Progress milestone requires evidence and PASS/FAIL')
                token=field+':'+key
                if entry['status']=='FAIL': failed.add(token)
                elif token in failed and token not in milestones: milestones.add(token); new.add(token)
        last_progress=sorted(new)
        if r['result']=='PASS' or new: stalls=recovery_stalls=0
        else:
            stalls+=1
            if n-1 in recoveries: recovery_stalls+=1
    if len(history) in restarts: stalls=recovery_stalls=0
    explicit=bool(history and history[-1]['result']=='BLOCKED' and len(history) not in restarts)
    repeated=bool(len(history)>=2 and history[-1]['result']!='PASS' and history[-2]['result']!='PASS' and history[-1].get('root_cause') and history[-1].get('root_cause')==history[-2].get('root_cause'))
    need=bool(history and history[-1]['result']!='PASS' and len(history) not in recoveries and (stalls>=2 or repeated))
    return {'policy':PROGRESS_POLICY,'rounds':len(history),'new_progress':last_progress,'credited_findings':sorted(credited),'credited_milestones':sorted(milestones),'stalled_rounds':stalls,'stalled_recoveries':recovery_stalls,'recovery_required':need,'blocked':explicit or recovery_stalls>=MAX_RECOVERIES}



def verify_progress_claims(root,t,r,snap):
    """Check claims against the exact recorded verification at import, not arbitrary logs."""
    claims=r.get('check_progress',{})
    if not claims: return
    from .evidence import verify_logs
    v=t.get('verification') or {}; e.require(v.get('diff')==snap and verify_logs(root,v),'Check progress requires current-diff verification and intact logs')
    actual={x['name']:x.get('status') for x in v.get('results',[])}
    e.require(isinstance(claims,dict) and all(isinstance(x,dict) and actual.get(k)==x.get('status') for k,x in claims.items()),'Check progress contradicts verification results')

def blocked(t):
    if progress_policy(t): return progress_state(t)['blocked']
    return bool(t['reviews'] and t['reviews'][-1]['result']!='PASS' and len(t['reviews'])>=limit(t))


def status(t):
    return progress_state(t) if progress_policy(t) else {'policy':'legacy','limit':limit(t),'rounds':len(t['reviews'])}



def available(t):
    if progress_policy(t):
        state=progress_state(t); e.require(not state['blocked'],'Recovery stalled or reviewer BLOCKED; explicit owner restart required'); e.require(not state['recovery_required'],'Record a materially different recovery before re-review'); return
    e.require(len(t['reviews'])<limit(t),'Review round limit reached; owner extension or explicit override/cancel required')
    e.require(not t['reviews'] or t['reviews'][-1]['result']!='BLOCKED' or any(x['after_round']>=len(t['reviews']) for x in t.get('review_extensions',[])),'Reviewer BLOCKED: owner extension required')


def extend(t,extra,reason,approved):
    e.require(approved is True and type(extra) is int and 1<=extra<=3 and reason.strip(),'Explicit owner approval, reason and 1–3 extra rounds required')
    if progress_policy(t):
        e.require(progress_state(t)['blocked'],'Owner restart is only for a blocked task'); e.require(extra==1,'For progress policy use --rounds 1 to authorize one restart window')
    t.setdefault('review_extensions',[]).append({'extra_rounds':extra,'reason':reason,'owner_approved':True,'after_round':len(t['reviews']),'at':e.now()})
    return status(t) if progress_policy(t) else {'limit':limit(t),'remaining':max(0,limit(t)-len(t['reviews']))}


def recovery(t,r):
    e.require(all(isinstance(r.get(k),str) and r[k].strip() for k in ('assumption','probe','strategy','verification')),'Incomplete recovery record')
    n=len(t['reviews']); h=t.setdefault('recovery_history',[])
    e.require(n>0 and t['reviews'][-1]['result']!='PASS','Recovery requires a failed review')
    e.require(not any(x['after_round']==n for x in h),'Recovery already recorded for this review round')
    since=max((x['after_round'] for x in t.get('review_extensions',[])),default=0)
    if progress_policy(t):
        e.require(not progress_state(t)['blocked'],'Recovery stalled; explicit owner restart required')
        e.require(r.get('category') in {'functional','architecture','agent','strategy'},'Classify recovery category')
        alternatives=r.get('alternatives'); e.require(isinstance(alternatives,list) and len(alternatives)>=3 and all(isinstance(x,str) and x.strip() for x in alternatives) and len({x.strip().casefold() for x in alternatives})==len(alternatives),'Compare at least three distinct alternatives')
    else: e.require(sum(x['after_round']>=since for x in h)<MAX_RECOVERIES,'Recovery limit reached; owner intervention required')
    e.require(r['strategy'].strip().casefold() not in [str(x.get('strategy','')).strip().casefold() for x in h]+[str(x.get('approach','')).strip().casefold() for x in t['reviews']],'Repeated recovery strategy')
    item={**r,'after_round':n,'at':e.now()}; h.append(item)
    if not progress_policy(t): t['recovery']=item
    return item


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
    if progress_policy(t):
        history=t.get('reviews',[]); extensions=t.get('review_extensions',[]); recoveries=t.get('recovery_history',[])
        for x in recoveries:
            n=x.get('after_round'); e.require(type(n) is int and 1<=n<=len(history) and x.get('at'),'Invalid recovery round')
        e.require(len({x['after_round'] for x in recoveries})==len(recoveries),'Duplicate recovery round')
        for x in extensions:
            n=x.get('after_round'); e.require(x.get('owner_approved') is True and type(x.get('extra_rounds')) is int and x.get('extra_rounds')==1 and type(n) is int and 1<=n<=len(history) and isinstance(x.get('reason'),str) and x['reason'].strip() and x.get('at'),'Invalid owner restart')
        e.require(len({x['after_round'] for x in extensions})==len(extensions),'Duplicate owner restart')
        for n in range(1,len(history)+1):
            prev={**t,'reviews':history[:n-1],'review_extensions':[x for x in extensions if x['after_round']<n],'recovery_history':[x for x in recoveries if x['after_round']<n-1]}
            restart=next((x for x in extensions if x['after_round']==n-1),None)
            if restart:
                e.require(progress_state({**prev,'review_extensions':[x for x in prev['review_extensions'] if x is not restart]})['blocked'],'Owner restart without blocked state')
            for x in recoveries:
                if x['after_round']==n-1:
                    recovery(prev,{k:v for k,v in x.items() if k not in {'at','after_round'}})
            available(prev)
        # Validate trailing recovery/restart before next review and all progress evidence.
        n=len(history); tail={**t,'review_extensions':[x for x in extensions if x['after_round']<n],'recovery_history':[x for x in recoveries if x['after_round']<n]}
        for x in extensions:
            if x['after_round']==n: e.require(progress_state(tail)['blocked'],'Owner restart without blocked state'); tail['review_extensions'].append(x)
        for x in recoveries:
            e.require(type(x.get('after_round')) is int and 1<=x['after_round']<=n and x.get('at'),'Invalid recovery round')
            if x['after_round']==n: recovery(tail,{k:v for k,v in x.items() if k not in {'at','after_round'}})
        progress_state(t); return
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
