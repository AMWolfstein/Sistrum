"""Optional report ingestion. Observations are not current-revision test evidence."""
import collections
import hashlib
import json
import math
from core import engine as e


def read_json(root, name):
    p=e.safe(root,name)
    e.require(p.is_file() and p.stat().st_size<=30*1024*1024, 'Report unavailable or too large')
    raw=p.read_bytes(); data=json.loads(raw)
    e.require(isinstance(data,dict), 'Expected JSON report object')
    return data,hashlib.sha256(raw).hexdigest()


def mutation(root,name):
    """Stryker mutation testing report JSON, without inferring a score from unknown statuses."""
    data,sha=read_json(root,name)
    e.require(isinstance(data.get('files'),dict), 'Expected Stryker mutation report with files')
    rows={}; totals=collections.Counter()
    for path,entry in data['files'].items():
        e.require(isinstance(entry,dict) and isinstance(entry.get('mutants'),list), 'Malformed Stryker mutants')
        counts=collections.Counter()
        for m in entry['mutants']:
            e.require(isinstance(m,dict) and isinstance(m.get('status'),str) and m['status'].strip(), 'Invalid mutant status')
            counts[m['status']]+=1
        rows[path]=dict(counts); totals.update(counts)
    return {'status':'OBSERVED_UNVERIFIED_REVISION','format':'stryker-json','path':name,'sha256':sha,'counts':dict(totals),'by_file':rows,'note':'Reported mutation outcomes only; unknown or unexecuted mutants are not successes. Confirm source, scope, runner and test revision. No health-score credit.'}


def benchmark(root,name):
    """pytest-benchmark JSON: preserve observed seconds, no ungrounded comparison."""
    data,sha=read_json(root,name)
    e.require(isinstance(data.get('benchmarks'),list), 'Expected pytest-benchmark JSON with benchmarks')
    rows=[]
    for b in data['benchmarks']:
        e.require(isinstance(b,dict) and isinstance(b.get('name'),str) and isinstance(b.get('stats'),dict), 'Malformed benchmark')
        stats=b['stats']; values={}
        for key in ('min','max','mean','median','stddev'):
            value=stats.get(key)
            e.require(type(value) in (int,float) and math.isfinite(value) and value>=0, 'Missing/invalid benchmark measurement: '+key)
            values[key]=value
        n=stats.get('rounds'); e.require(type(n) is int and n>0,'Invalid benchmark rounds')
        rows.append({'name':b.get('fullname') or b['name'],'rounds':n,'seconds':values})
    return {'status':'OBSERVED_UNVERIFIED_REVISION','format':'pytest-benchmark-json','path':name,'sha256':sha,'benchmarks':rows,'note':'Existing measurements only. Compare equivalent workloads, commits, configuration, device and environment; no automatic performance verdict or score.'}


def reports(root,names,parser):
    results=[]
    for name in names:
        try: results.append(parser(root,name))
        except (OSError,ValueError,TypeError,OverflowError) as exc: results.append({'path':name,'status':'UNAVAILABLE','reason':str(exc)})
    return results
