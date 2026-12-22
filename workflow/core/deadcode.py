"""Mission-final audit: original immutable CGC/native scanner, exact-diff evidence.
A scan is not a proof of dead code; independent baseline and dynamic-use checks remain mandatory.
"""
import json, subprocess, sys, uuid
from pathlib import Path
from . import engine as e, evidence as ev


def scan_scope(root,t,request,snap,force_full=False):
    """Use a fresh full graph for direct callers/callees. A deletion, shared-resource
    boundary or incomplete graph conservatively widens to full application audit."""
    changed=set(request['affected_paths'])|set(snap['paths'])
    def full(reason): return {'mode':'FULL','reason':reason,'paths':[]}
    if t.get('adaptive_policy')!='adaptive-v1' or force_full: return full('legacy policy or explicit full audit')
    if not changed: return full('no changed paths to scope; verify baseline')
    # A removed file can make untouched callers/dependencies dead; present graph cannot recover all old edges.
    if any(not e.safe(root,p).is_file() or e.dependency_path(p) or any(x in {'assets','res','l10n'} for x in Path(p).parts) or Path(p).suffix.lower() in {'.xml','.yaml','.yml','.toml','.json','.arb','.gradle','.kts','.sh','.so','.a'} for p in changed):
        return full('deletion or shared resource/dependency/configuration boundary')
    try:
        # The current graph cannot recover links removed from an edited file.
        stats=e.git(root,'--literal-pathspecs','diff','--numstat','--no-renames',request['baseline'],'--',*sorted(changed)).decode(errors='replace')
        if any(row.split('\t',2)[1] not in {'0'} for row in stats.splitlines() if row.count('\t')>=2): return full('removed lines or binary changes may hide former reference edges')
        mp=e.safe(root,'.work/codegraph/map.json'); graph=json.loads(mp.read_bytes()); scope=graph['scope']; mapped=set(scope['files'])
        if (graph.get('tool') or {}).get('stale') or scope.get('selected_only') or scope.get('workflow') or not changed<=mapped: return full('CGC incomplete, stale or missing changed paths')
        if any(e.safe(root,p).is_file() and e.safe(root,p).stat().st_mtime_ns>mp.stat().st_mtime_ns for p in mapped): return full('files newer than graph')
        nodes={n['id']:n['source_file'] for n in graph['nodes']}; related=set(changed)
        for edge in graph['edges']:
            a,b=nodes.get(edge['source']),nodes.get(edge['target'])
            if a in changed or b in changed: related.update(p for p in (a,b) if p)
        for edge in graph.get('resources',{}).get('links',[]):
            a,b=edge.get('from'),edge.get('to')
            if a in changed or b in changed: related.update(p for p in (a,b) if p)
        # Native/FFI and dynamic channels deserve broader search even when one path changed.
        if any(p in related for p in [n['file'] for n in graph.get('native_bindings',[])]+[n['file'] for n in graph.get('platform_channels',[])]): return full('native binding or dynamic channel boundary')
        paths=sorted(p for p in related if not e.protected(p) and e.safe(root,p).is_file())
        if not paths or len(paths)>500: return full('empty or broad related set')
        return {'mode':'SCOPED','reason':'changed files plus direct CGC/resource relationships; independent baseline/global references still required','paths':paths,'graph_sha256':ev.file_hash(mp)}
    except (OSError,ValueError,KeyError,TypeError): return full('CGC missing or unreadable')

def run(root,s,i,force_full=False):
    from .mission_policy import deadcode_request
    t=e.task(s,i); e.require(t.get('strict_lifecycle') and t['phase'] in {'deadcode','final'},'Only mandatory dead-code/final tasks can record this scan')
    e.graph_integrity(root); snap=e.current(root,t); request=deadcode_request(s,t)
    e.require(t.get('graph') and (t['graph'].get('status')=='PASS' or t['graph'].get('manual_evidence')),'Refresh CGC or document manual fallback before dead-code scan')
    selection=scan_scope(root,t,request,snap,force_full)
    argv=[sys.executable,str(root/'workflow/codegraph/audit.py'),'--root',str(root),'--kind','dead-code']
    if selection['mode']=='FULL': argv.append('--all')
    else:
        for p in selection['paths']: argv.extend(['--path',p])
    # Clear the exact previous output so stale data cannot pass if the scanner fails.
    report_path=e.safe(root,'.work/audit/dead-code/report.json')
    if report_path.exists(): report_path.unlink()
    code=None; report=None
    try:
        result=subprocess.run(argv,cwd=root,capture_output=True,timeout=3600); code=result.returncode; output=result.stdout+b'\n'+result.stderr
        if report_path.is_file(): report=json.loads(report_path.read_bytes())
    except (OSError,subprocess.TimeoutExpired,ValueError) as exc: output=str(exc).encode()
    e.require(e.current(root,t)==snap,'Audit changed application files; fix and rerun')
    directory=e.safe(root,f'.work/evidence/{i}/deadcode/'+uuid.uuid4().hex); directory.mkdir(parents=True,exist_ok=False)
    log=directory/'audit.log'; log.write_bytes(output)
    if not isinstance(report,dict) or report.get('kind')!='dead-code' or report.get('scope',{}).get('workflow') is not False or code not in (0,1,2):
        report={'status':'UNAVAILABLE','kind':'dead-code','findings':[],'gaps':['scanner unavailable or invalid output']}
    e.require(all(not e.protected(f['path']) for f in report.get('findings',[])),'Workflow path in application audit')
    reportfile=directory/'audit.json'; e.atomic(reportfile,report)
    row={'request':request,'diff':snap,'status':report['status'],'returncode':code,'log':str(log.relative_to(root)),'sha256':ev.file_hash(log),'report_artifact':{'path':str(reportfile.relative_to(root)),'sha256':ev.file_hash(reportfile)},'report':report,'at':e.now()}
    if t.get('adaptive_policy')=='adaptive-v1':
        row['selection']=selection
        if t.get('deadcode_scan'): t.setdefault('deadcode_history',[]).append(t['deadcode_scan'])
    row['record_hash']=ev.digest(row); t['deadcode_scan']=row
    return {'status':'RECORDED','scan_status':row['status'],'scan_hash':row['record_hash'],'findings':report.get('findings',[]),'gaps':report.get('gaps',[]),'report':row['report_artifact']['path'],'request':request,'selection':selection,'note':'Review must independently classify all candidates and explicitly cover every scanner gap. No automatic deletions.'}


def check(t,snap,request,r):
    scan=t.get('deadcode_scan'); report=r.get('deadcode_report',{})
    e.require(isinstance(scan,dict) and scan.get('diff')==snap and scan.get('request')==request and scan.get('record_hash')==ev.digest({k:v for k,v in scan.items() if k!='record_hash'}),'Missing/stale mandatory dead-code scan')
    e.require(report.get('scan_hash')==scan['record_hash'],'Dead-code review must bind scan hash')
    findings=scan['report'].get('findings',[]); ids={f['id'] for f in findings}
    dispositions=report.get('candidate_dispositions'); e.require(isinstance(dispositions,dict) and set(dispositions)==ids,'Every audit candidate requires independent disposition')
    for x in dispositions.values():
        e.require(isinstance(x,dict) and x.get('status') in {'PREEXISTING','FALSE_POSITIVE','REMOVED'} and isinstance(x.get('evidence'),str) and x['evidence'].strip(),'Unresolved audit candidate or missing baseline/reference evidence')
    gaps=set(scan['report'].get('gaps',[])); coverage=report.get('gap_evidence'); e.require(isinstance(coverage,dict) and set(coverage)==gaps and all(isinstance(v,str) and v.strip() for v in coverage.values()),'Every audit coverage gap requires independent manual evidence')


def local_valid(root,t):
    try:
        row=t['deadcode_scan']; p=row['report_artifact']; raw=e.safe(root,p['path'])
        return ev.file_hash(raw)==p['sha256'] and json.loads(raw.read_bytes())==row['report'] and ev.file_hash(e.safe(root,row['log']))==row['sha256']
    except (ValueError,KeyError,TypeError,OSError): return False
