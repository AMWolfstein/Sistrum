"""Owner-invoked benchmark/mutation execution in an isolated application copy.
Not an OS sandbox. Only explicit approved commands are run; no tools installed.
"""
import shutil
import tempfile
import uuid
from pathlib import Path
from core import commands, engine as e, evidence as ev
from . import runtime_reports as reports

PARSERS={'mutation':reports.mutation,'benchmark':reports.benchmark}


def plan_checks(plan):
    e.require(isinstance(plan,dict) and set(plan)=={'kind','checks'} and plan['kind'] in PARSERS,'Measurement requires kind mutation or benchmark and checks')
    checks=plan['checks']; e.require(isinstance(checks,list) and checks,'Explicit measurement commands required')
    outputs=set(); names=set()
    for c in checks:
        e.require(isinstance(c,dict) and {'name','argv'}<=set(c)<={'name','argv','cwd','timeout','report'},'Invalid measurement command')
        e.require(isinstance(c['name'],str) and c['name'].strip() and c['name'] not in names,'Unique measurement command name required'); names.add(c['name'])
        e.require(isinstance(c['argv'],list) and c['argv'] and all(isinstance(x,str) and x for x in c['argv']),'Command must be an argv list')
        cwd=c.get('cwd','.'); limit=c.get('timeout',900)
        e.require(isinstance(cwd,str) and not e.protected(cwd) and not Path(cwd).is_absolute() and '..' not in Path(cwd).parts,'Invalid measurement cwd')
        e.require(type(limit) in (int,float) and 0<limit<=3600,'Invalid measurement timeout')
        if 'report' in c:
            name=c['report']; e.require(isinstance(name,str) and name.startswith('.measurement/') and name.endswith('.json') and '..' not in Path(name).parts and '\\' not in name and name not in outputs,'Report must be a unique .measurement/*.json path'); outputs.add(name)
    e.require(outputs,'At least one command must produce a measurement report')
    return checks


def run(root, plan, approved=False):
    e.require(approved is True,'Measurement commands require explicit owner approval')
    checks=plan_checks(plan); manifest=ev.manifest(root); e.require(not manifest['gaps'],'Application input inventory incomplete')
    e.require(not any(p.split('/')[0]=='.measurement' for p in manifest['files']),'Reserved .measurement/ path in application inputs')
    folder=e.safe(root,'.work/health/measurements/'+uuid.uuid4().hex); folder.mkdir(parents=True,exist_ok=False)
    result={'kind':plan['kind'],'plan_hash':ev.digest(plan),'input_hash':ev.digest(manifest),'head':e.git(root,'rev-parse','HEAD').decode().strip(),'results':[],'note':'Explicit commands in disposable application copy; not an OS sandbox. Reports are tool observations, not delivery evidence or health score.'}
    with tempfile.TemporaryDirectory(prefix='app-copy-',dir=folder) as tmp:
        copy=Path(tmp).resolve()
        for name,sha in manifest['files'].items():
            dest=e.safe(copy,name); dest.parent.mkdir(parents=True,exist_ok=True); shutil.copy2(e.safe(root,name),dest)
            e.require(ev.file_hash(dest)==sha,'Application changed while copying: '+name)
        e.require(manifest==ev.manifest(root),'Application changed before measurement')
        (copy/'.measurement').mkdir()
        for n,c in enumerate(checks):
            if 'report' in c:
                report=e.safe(copy,c['report']); e.require(not report.exists(),'Report existed before its generating command'); report.parent.mkdir(parents=True,exist_ok=True)
            environment_hash=ev.environment(copy,[c]); outcome,raw=commands.execute(c['argv'],e.safe(copy,c.get('cwd','.')),c.get('timeout',900))
            log=folder/f'{n:02}.log'; log.write_bytes(raw); row={'name':c['name'],'argv':c['argv'],**outcome,'environment_hash':environment_hash,'log':str(log.relative_to(root)),'sha256':ev.file_hash(log)}
            if 'report' in c:
                try:
                    report=e.safe(copy,c['report']); e.require(report.is_file() and report.stat().st_size<=30*1024*1024,'Fresh measurement report absent or oversized')
                    dest=folder/f'{n:02}.report.json'; shutil.copyfile(report,dest)
                    parsed=PARSERS[plan['kind']](root,str(dest.relative_to(root)))
                    row['report']={**parsed,'provenance':'EXECUTED_IN_DISPOSABLE_COPY','command_status':outcome['status']}
                except (OSError,ValueError,TypeError,KeyError) as exc: row['report']={'status':'UNAVAILABLE','reason':str(exc)}
            result['results'].append(row)
            # A nonzero tool exit can be a useful measurement (e.g. surviving mutants),
            # but do not silently continue a dependent command sequence.
            if outcome['status']!='PASS' or ('report' in c and row['report']['status']=='UNAVAILABLE'): break
        changed=[]
        for name,sha in manifest['files'].items():
            try:
                p=e.safe(copy,name)
                if not p.is_file() or ev.file_hash(p)!=sha: changed.append(name)
            except (OSError,ValueError): changed.append(name)
        result['changed_copy_inputs']=changed
    unchanged=manifest==ev.manifest(root)
    result['source_unchanged']=unchanged
    result['status']='MEASUREMENTS_RECORDED' if unchanged and len(result['results'])==len(checks) and all(r['status']=='PASS' and r.get('report',{}).get('status')!='UNAVAILABLE' for r in result['results']) and not changed else 'INCOMPLETE'
    result['report_path']=str((folder/'result.json').relative_to(root)); e.atomic(folder/'result.json',result)
    return result
