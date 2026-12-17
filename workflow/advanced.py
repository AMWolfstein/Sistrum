"""Durable lifecycle checkpoints and explicitly verified audit findings."""
import json, pathlib, subprocess, os, hashlib, re, shutil

def write(p,data):
    p.parent.mkdir(parents=True,exist_ok=True); p.write_text(json.dumps(data,indent=2,sort_keys=True)+'\n',encoding='utf-8')

def checkpoint(folder,d,status):
    write(folder/'STATE.json',{'state':d,'status':status})

def records(w):
    import legacy
    result=legacy.scan(w)
    for p in sorted((w/'tasks').glob('*/STATE.json')):
        v=json.loads(p.read_text()); result[p.parent.name]={**v['state'],'status':v['status']}
    return result

def recover(w,git):
    # Read committed state, never trust uncommitted evidence for recovery.
    result=[]
    for name in git('ls-tree','-r','--name-only','HEAD','workflow/tasks').decode().splitlines():
        if not name.endswith('/STATE.json'): continue
        v=json.loads(git('show','HEAD:'+name)); d=v['state']
        if v['status']!='ACTIVE': continue
        expected=d.get('awaiting_commit'); subject=git('log','-1','--format=%s').decode().strip()
        if expected and subject.endswith('['+expected+']'): result.append(d)
    if len(result)!=1: raise SystemExit('No unique committed active boundary; uncommitted work cannot be recovered automatically')
    return result[0]

def collect(folder,source):
    data=json.loads(pathlib.Path(source).read_text()); assert isinstance(data,list)
    p=folder/'KNOWLEDGE.json'; old=json.loads(p.read_text()) if p.exists() else []
    for item in data:
        if item.get('kind') not in ('memory','decision','lesson','debt') or not all(isinstance(item.get(k),str) and item[k].strip() for k in ('text','evidence')): raise SystemExit('Knowledge requires kind, text and evidence')
        if item['kind']=='debt' and not item.get('verification'): raise SystemExit('Debt requires independent verification evidence')
        key=hashlib.sha256((item['kind']+item['text'].strip().casefold()).encode()).hexdigest()[:16]
        if not any(x['id']==key for x in old): old.append({**item,'id':key})
    write(p,old)

def analyzer_commands(w):
    base=w/'runtime/analyzers'; jar=base/'ktlint-1.5.0.jar'; js=base/'node_modules/jscpd/bin/jscpd'
    return {'ktlint': [shutil.which('java'),'-jar',str(jar)] if jar.exists() and shutil.which('java') else [shutil.which('ktlint')], 'jscpd':[shutil.which('node'),str(js)] if js.exists() and shutil.which('node') else [shutil.which('jscpd')], 'cppcheck':[shutil.which('cppcheck')]}

def analyzer_probe(w):
    results={}
    for name,cmd in analyzer_commands(w).items():
        if not all(cmd): results[name]=None; continue
        try:
            r=subprocess.run([*cmd,'--version'],capture_output=True,text=True,timeout=20); results[name]=(r.stdout or r.stderr).strip() if r.returncode==0 else None
        except (OSError,subprocess.TimeoutExpired): results[name]=None
    return results

def install_analyzers(w,offline=False):
    import urllib.request
    base=w/'runtime/analyzers'; base.mkdir(parents=True,exist_ok=True)
    if not offline:
        jar=base/'ktlint-1.5.0.jar'
        if not jar.exists():
            url='https://repo.maven.apache.org/maven2/com/pinterest/ktlint/ktlint-cli/1.5.0/ktlint-cli-1.5.0-all.jar'
            tmp=jar.with_suffix('.tmp')
            with urllib.request.urlopen(url,timeout=60) as src,tmp.open('wb') as dst: shutil.copyfileobj(src,dst)
            tmp.replace(jar)
        subprocess.check_call(['npm','install','--prefix',str(base),'--save-exact','jscpd@4.0.5'])
        if not shutil.which('cppcheck'):
            if shutil.which('brew'): cmd=['brew','install','cppcheck']
            elif shutil.which('winget'): cmd=['winget','install','--id','Cppcheck.Cppcheck','--exact','--accept-package-agreements','--accept-source-agreements']
            elif shutil.which('apt-get'): cmd=([] if hasattr(os,'geteuid') and os.geteuid()==0 else ['sudo'])+['apt-get','install','-y','cppcheck']
            else: raise SystemExit('Unsupported package manager: install cppcheck and rerun setup')
            subprocess.check_call(cmd)
    versions=analyzer_probe(w); print(json.dumps(versions,indent=2))
    if not all(versions.values()): raise SystemExit('Analyzer setup incomplete; check Java, Node and PATH')
    write(base/'versions.json',versions)
