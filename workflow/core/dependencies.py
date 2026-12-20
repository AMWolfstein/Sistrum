"""Offline lockfile inventory; no advisory lookup."""
import json, re, tomllib
from pathlib import Path
from . import engine as e, evidence as ev, runtime

LOCKS={'pubspec.lock','Cargo.lock','gradle.lockfile','native-dependencies.json'}
NATIVE_SUFFIXES={'.so','.a','.dylib','.dll','.aar'}
NATIVE_DIRS={'vendor','vendored','third_party','third-party','jniLibs'}


def pub_packages(text):
    # Pub's generated lockfile format, not a general YAML parser. Fail closed on unrecognized layout.
    if re.search(r'^packages:\s*\{\}\s*$',text,re.M): return [],[]
    start=re.search(r'^packages:\s*$',text,re.M)
    if not start: raise ValueError('Missing generated packages mapping')
    part=text[start.end():]; part=re.split(r'\n[^\s#][^\n]*:',part,maxsplit=1)[0]
    entries=list(re.finditer(r'^  ([a-zA-Z0-9_]+):\s*$',part,re.M)); out=[]; gaps=[]
    if not entries: raise ValueError('No recognized package records')
    for j,m in enumerate(entries):
        body=part[m.end():entries[j+1].start() if j+1<len(entries) else len(part)]
        source=re.search(r'^    source:\s*[\'"]?([\w-]+)',body,re.M)
        version=re.search(r'^    version:\s*[\'"]?([^\s\'"#]+)',body,re.M)
        host=re.search(r'^      url:\s*[\'"]?([^\s\'"#]+)',body,re.M)
        if source and source.group(1)=='sdk': continue
        if not source or source.group(1)!='hosted' or not version or (host and host.group(1).rstrip('/') not in {'https://pub.dev','https://pub.dartlang.org'}):
            gaps.append(f'{m.group(1)}: not a pinned public Pub package'); continue
        out.append({'package':{'ecosystem':'Pub','name':m.group(1)},'version':version.group(1)})
    return out,gaps


def cargo_packages(text,local_packages=()):
    data=tomllib.loads(text); out=[]; gaps=[]
    if not isinstance(data.get('package'),list): raise ValueError('Missing Cargo package table')
    for row in data['package']:
        name=row['name']; version=row['version']; source=row.get('source','')
        if source in {'registry+https://github.com/rust-lang/crates.io-index','sparse+https://index.crates.io/'}:
            out.append({'package':{'ecosystem':'crates.io','name':name},'version':version})
        elif source: gaps.append(f'{name}: non-crates.io source')
        # Source-less packages are workspace/path entries, not known registry packages.
        elif (name,version) not in local_packages: gaps.append(f'{name}: unresolved local/path package (not checked against registry advisories)')
    return out,gaps


def gradle_packages(text):
    out=[]; gaps=[]
    for raw in text.splitlines():
        line=raw.strip()
        if not line or line.startswith('#') or line.startswith('empty='): continue
        match=re.fullmatch(r'([^:=\s]+):([^:=\s]+):([^=\s]+)(?:=.*)?',line)
        if not match or any(ch in match.group(3) for ch in '+[](),') or match.group(3).lower().startswith('latest.'):
            gaps.append('Unrecognized or non-fixed Gradle lock entry'); continue
        group,artifact,version=match.groups()
        out.append({'package':{'ecosystem':'Maven','name':group+':'+artifact},'version':version})
    return out,gaps


def native_packages(root,text):
    data=json.loads(text); e.require(isinstance(data,dict) and isinstance(data.get('libraries'),list),'Native inventory requires libraries array')
    out=[]; gaps=[]; covered=set()
    for item in data['libraries']:
        purl=item.get('purl',''); version=item.get('version',''); paths=item.get('paths',[])
        e.require(isinstance(purl,str) and re.fullmatch(r'pkg:[^\s@?#]+',purl) and isinstance(version,str) and version.strip(),'Native inventory requires unversioned package URL plus fixed version')
        e.require(isinstance(paths,list) and paths and all(isinstance(p,str) and p and p!='.' and not e.protected(p) and e.safe(root,p).exists() for p in paths),'Native inventory requires existing application paths')
        out.append({'package':{'purl':purl},'version':version}); covered.update(paths)
    if not data.get('complete'): gaps.append('Native inventory is not declared complete by owner')
    return out,gaps,covered


def collect(root,scopes):
    files,skipped=runtime.scoped_files(root,scopes); gaps=list(skipped); rows={}; covered=set(); scanned=[]
    local_packages=set()
    for name in files:
        if Path(name).name!='Cargo.toml' or set(Path(name).parts)&NATIVE_DIRS: continue
        try:
            p=tomllib.loads(e.safe(root,name).read_text(encoding='utf-8')).get('package',{})
            if isinstance(p.get('name'),str) and isinstance(p.get('version'),str): local_packages.add((p['name'],p['version']))
        except (OSError,ValueError,UnicodeError): pass
    for name in files:
        basename=Path(name).name
        is_gradle=basename=='gradle.lockfile' or (basename.endswith('.lockfile') and 'dependency-locks' in Path(name).parts)
        if basename not in LOCKS and not is_gradle: continue
        try:
            p=e.safe(root,name); e.require(p.stat().st_size<=16_000_000,'Lockfile size limit'); text=p.read_text(encoding='utf-8')
            if basename=='pubspec.lock': packages,errors=pub_packages(text)
            elif basename=='Cargo.lock': packages,errors=cargo_packages(text,local_packages)
            elif is_gradle: packages,errors=gradle_packages(text)
            else: packages,errors,paths=native_packages(root,text); covered.update(paths)
            scanned.append(name)
            for q in packages:
                key=ev.digest(q); row=rows.setdefault(key,{'id':key,'query':q,'sources':[]}); row['sources'].append(name)
            gaps.extend({'path':name,'reason':x} for x in errors)
        except (ValueError,TypeError,KeyError,OSError,UnicodeError) as exc: gaps.append({'path':name,'reason':str(exc)})
    native=[p for p in files if Path(p).suffix.lower() in NATIVE_SUFFIXES or (set(Path(p).parts)&NATIVE_DIRS and Path(p).suffix.lower() in {'.c','.h','.cpp','.hpp','.cc','.cxx'})]
    for p in native:
        if not any(e.in_scope(p,[x]) for x in covered): gaps.append({'path':p,'reason':'Native library/source identity and version not established; supply native-dependencies.json if third-party'})
    for name in files:
        base=Path(name).name; parent=Path(name).parent
        if base=='pubspec.yaml' and str(parent/'pubspec.lock') not in files: gaps.append({'path':name,'reason':'No pinned Pub lockfile in scope'})
        if base=='Cargo.toml' and not any(Path(p).name=='Cargo.lock' and Path(p).parent in [parent,*parent.parents] for p in scanned): gaps.append({'path':name,'reason':'No Cargo workspace lockfile in scope'})
        if base in {'build.gradle','build.gradle.kts','libs.versions.toml'} and not any((Path(p).name=='gradle.lockfile' or 'dependency-locks' in Path(p).parts) and (Path(p).parent==parent or parent in Path(p).parents or (base=='libs.versions.toml' and parent.parent in Path(p).parents)) for p in scanned): gaps.append({'path':name,'reason':'No resolved Gradle dependency lockfile; catalog/build scripts do not establish transitive versions'})
    return list(rows.values()),gaps,scanned


def scan(root,scopes):
    start=ev.digest(ev.manifest(root)); packages,gaps,lockfiles=collect(root,scopes)
    e.require(start==ev.digest(ev.manifest(root)),'Application changed during dependency inventory')
    result={'status':'REPORT_ONLY' if packages and not gaps else 'INCOMPLETE','at':e.now(),'scope':scopes,'input_hash':start,'packages':packages,'lockfiles':lockfiles,'coverage_gaps':gaps,'advisory_check':'DISABLED','note':'Offline package inventory only; no vulnerability claims or network requests.'}
    e.atomic(e.safe(root,'.work/runtime/dependency-scan.json'),result); return result
