"""Report-only complementary test and technology audit. CGC remains untouched.
Heuristics are candidates, never proofs of correctness or safety.
"""
import ast, collections, hashlib, re
from pathlib import Path
from core import engine as e, runtime
from .metrics import is_test
from core.quality_profiles import PROFILES
LANG={'.py':'python','.dart':'dart','.kt':'kotlin','.java':'java','.rs':'rust','.c':'cpp','.h':'cpp','.cc':'cpp','.cpp':'cpp','.hpp':'cpp','.cxx':'cpp','.lua':'lua','.sql':'sqlite'}
from core.project import EXTENSIONS
LANG.update(EXTENSIONS)
TEST_PATTERNS={
 'weak_assertion':r'\b(?:assert|assertTrue|ASSERT_TRUE|EXPECT_TRUE|expect)\s*\(\s*(?:true|True)\s*(?:,\s*(?:isTrue|true))?\s*\)',
 'fixed_sleep':r'\b(?:Thread\.sleep|time\.sleep|sleep_for|Future(?:<[^>]+>)?\.delayed|os\.execute\s*\(\s*["\']sleep)\s*\(',
 'test_skip':r'\b(?:@Ignore|pytest\.mark\.skip|skip\s*:\s*true|DISABLED_\w+|@Disabled)\b',
}
NATIVE_PATTERNS={
 'native_global_ffmpeg_state':(r'\bav_log_set_(?:callback|level)\s*\(', 'Process-global FFmpeg mutation; verify ownership and concurrent sessions.'),
 'native_manual_resource':(r'\b(?:malloc|calloc|realloc|av_malloc|av_frame_alloc|av_packet_alloc)\s*\(', 'Manual native allocation; trace cleanup, all error paths and callback context.'),
 'native_unsafe_callback':(r'\b(?:onAudioReady|au_render|oboe.*Callback)\s*\(', 'Audio callback or render boundary; inspect real-time safety and ownership, including callees.'),
 'ffi_boundary':(r'\b(?:JNIEXPORT|NativeCallable|Pointer<|asFunction\s*<|DynamicLibrary\.open)', 'Foreign-language boundary; verify ABI, ownership, error handling and callback lifetime.'),
 'lua_host_escape':(r'\b(?:luaL_openlibs|luaL_loadfile|luaL_dofile|os\.execute|io\.popen|package\.loadlib|debug\.getregistry)\b', 'Potential privileged Lua host API; verify sandbox and actual reachability.'),
 'metadata_write':(r'\b(?:TagLib|taglib|writeTags|saveMetadata|setTag)\b', 'Metadata write/read boundary; verify file integrity, unrelated tags and resource lifecycle.'),
}
def candidate(path,line,code,message,category='tests',severity='review'):
    return {'path':path,'line':line,'code':code,'message':message,'severity':severity,'confidence':'CANDIDATE','source':'quality-profile','categories':[category],'evidence':f'Pattern or syntax at {path}:{line}; inspect behavior and callers','recommendation':message,'verification':'Independently inspect source and run affected behavior tests; do not delete or change code from this signal alone.'}

def selected(root,paths,languages):
    files,gaps=runtime.scoped_files(root,paths); result=[]; excluded=[]
    for p in files:
        q=Path(p); lang=LANG.get(q.suffix.lower())
        if not lang or languages and lang not in languages: continue
        if set(q.parts)&{'vendor','vendored','upstream','target','generated','gen'} or q.name.endswith(('.g.dart','.freezed.dart')) or p.startswith('lib/l10n/app_localizations'):
            excluded.append(p); continue
        # A third_party package may contain owned adapters. Skip upstream package trees, but inspect explicitly selected native bridges/tests.
        if p.startswith('third_party/') and not paths:
            if not is_test(q) and not any(x in q.parts for x in ('bridge','bridges','adapter','adapters')):
                excluded.append(p); continue
        result.append((p,lang))
    return result,gaps,excluded

def python_tests(path,text):
    findings=[]; bodies=[]; count=0
    tree=ast.parse(text)
    for node in ast.walk(tree):
        if not isinstance(node,(ast.FunctionDef,ast.AsyncFunctionDef)) or not node.name.startswith('test'): continue
        count+=1
        parts=list(ast.walk(node)); asserts=[x for x in parts if isinstance(x,ast.Assert) or isinstance(x,ast.Call) and isinstance(x.func,ast.Attribute) and (x.func.attr.startswith('assert') or x.func.attr in {'raises','fail'})]
        if not asserts: findings.append(candidate(path,node.lineno,'assertion_not_seen','No direct assertion found in Python test; helper/exception assertions may be valid.'))
        for x in asserts:
            if isinstance(x,ast.Assert) and isinstance(x.test,ast.Constant) and x.test.value is True: findings.append(candidate(path,x.lineno,'constant_assertion','Constant true assertion cannot distinguish correct and incorrect behavior.'))
        body=ast.dump(ast.Module(body=node.body,type_ignores=[]),include_attributes=False)
        if len(node.body)>1: bodies.append((hashlib.sha256(body.encode()).hexdigest(),path,node.lineno))
    return count,findings,bodies

def scan(root,paths=(),languages=(),kind='all',level='full'):
    files,gaps,excluded=selected(root,paths,languages); findings=[]; counts=collections.Counter(); tests=collections.Counter(); parsed=[]; bodies={}; profiles=set();
    for path,lang in files:
        p=e.safe(root,path); test=is_test(Path(path)) or lang=='lua' and Path(path).stem.startswith('test')
        if kind=='tests' and not test: continue
        if kind not in {'all','tests','code','gaps'}: continue
        try:
            if p.stat().st_size>2_000_000: gaps.append({'path':path,'reason':'quality text size limit'}); continue
            text=p.read_text(encoding='utf-8')
        except (OSError,UnicodeError): gaps.append({'path':path,'reason':'quality unreadable text'}); continue
        counts[lang]+=1
        if test and kind in {'all','tests','gaps'}:
            tests[lang]+=1; parsed.append(path)
            if lang=='python':
                try:
                    n,rows,items=python_tests(path,text); findings.extend(rows)
                    for key,where,line in items:
                        if key in bodies: findings.append(candidate(path,line,'duplicate_python_test_body',f'AST-identical test body to {bodies[key][0]}:{bodies[key][1]}; verify fixture and behavior before merging.'))
                        else: bodies[key]=(where,line)
                except SyntaxError: gaps.append({'path':path,'reason':'Python test syntax could not be parsed'})
            for code,pattern in TEST_PATTERNS.items():
                for match in re.finditer(pattern,text):
                    msg={'weak_assertion':'Literal true assertion candidate; inspect whether it proves behavior.','fixed_sleep':'Fixed wait in a test; inspect for timing-dependent failure, not automatically flaky.','test_skip':'Skipped/disabled test marker; verify authorized reason.'}[code]
                    findings.append(candidate(path,text.count('\n',0,match.start())+1,code,msg))
        if not test and kind in {'all','code'} and level!='quick':
            for code,(pattern,msg) in NATIVE_PATTERNS.items():
                if code.startswith('native_') and lang!='cpp' or code=='ffi_boundary' and lang not in {'cpp','dart','kotlin','java','rust'} or code=='lua_host_escape' and lang not in {'cpp','lua','dart','kotlin'}: continue
                match=re.search(pattern,text)
                if match: findings.append(candidate(path,text.count('\n',0,match.start())+1,code,msg,'architecture'))
    from core.quality_profiles import select_profiles
    profiles.update(select_profiles({'scope':[p for p,_ in files]},list(counts)))
    return {'status':'PARTIAL' if gaps else 'REPORT_ONLY','files_by_language':dict(counts),'test_files_by_language':dict(tests),'test_files':parsed,'findings':findings,'coverage_gaps':gaps,'excluded_count':len(excluded),'excluded_examples':excluded[:20],'technology_review_checklist':{k:PROFILES[k] for k in sorted(profiles)},'limitations':['Patterns may match comments or legitimate code; no semantic defect or safety proof.','No automatic mutation testing, sanitizer, device, timing or network execution. Supply approved commands explicitly for runtime evidence.','Third-party source is excluded by default; select owned adapter roots explicitly.','No inference of actual assertion strength, excessive mocking, or complete branch coverage from counts.']}

def lcov(root,name,paths=(),languages=(),strict=False,source_scope=None):
    p=e.safe(root,name); e.require(p.is_file() and p.stat().st_size<=50*1024*1024,'Coverage report unavailable or too large'); selected_files,_,_=selected(root,paths,languages); allowed={x for x,_ in selected_files if not is_test(Path(x))}; lines={}; branches={}; functions={}; current=None
    if source_scope is not None: allowed &= set(source_scope)
    line_counts={}
    for row in p.read_text(encoding='utf-8').splitlines():
        if row.startswith('SF:'):
            q=Path(row[3:]); q=(q if q.is_absolute() else root/q).resolve(); current=q.relative_to(root).as_posix() if q.is_relative_to(root) else None
            if current not in allowed: current=None
        elif row=='end_of_record': current=None
        elif current and row.startswith('DA:'):
            n,h,*_=row[3:].split(','); n,h=int(n),int(h)
            if strict:
                if current not in line_counts: line_counts[current]=len(e.safe(root,current).read_bytes().splitlines())
                e.require(1<=n<=line_counts[current] and h>=0,'Invalid LCOV source line/count')
            key=(current,n); lines[key]=lines.get(key,0)+h
        elif current and row.startswith('BRDA:'):
            n,b,branch,h=row[5:].split(','); key=(current,int(n),b,branch); branches[key]=branches.get(key,0)+(0 if h=='-' else int(h))
        elif current and row.startswith('FNDA:'):
            h,fn=row[5:].split(',',1); key=(current,fn); functions[key]=functions.get(key,0)+int(h)
    def stats(rows): return {'hit':sum(x>0 for x in rows.values()),'total':len(rows),'percent':round(100*sum(x>0 for x in rows.values())/len(rows),2) if rows else None}
    return {'status':'OBSERVED_UNVERIFIED_REVISION','path':name,'line':stats(lines),'branch':stats(branches),'function':stats(functions),'files_in_report':len({x[0] for x in lines}), 'source_files':sorted({x[0] for x in lines}), 'note':'Existing LCOV only, not verified against current source, build flags or test selection; no health-score credit.'}


def junit(root,names):
    import xml.etree.ElementTree as ET
    reports=[]; cases=collections.defaultdict(list)
    for name in names:
        try:
            p=e.safe(root,name); e.require(p.is_file() and p.stat().st_size<=30*1024*1024,'JUnit report absent or exceeds size limit'); raw=p.read_bytes()
            e.require(b'<!DOCTYPE' not in raw.upper() and b'<!ENTITY' not in raw.upper(),'JUnit DTD/entity declarations forbidden')
            doc=ET.fromstring(raw); rows=[]
            for node in doc.iter('testcase'):
                key=(node.get('classname',''),node.get('name','')); seconds=float(node.get('time','0')); e.require(seconds>=0 and seconds<float('inf'),'Invalid JUnit time')
                status='FAIL' if node.find('failure') is not None or node.find('error') is not None else 'SKIPPED' if node.find('skipped') is not None else 'PASS'
                row={'class':key[0],'name':key[1],'seconds':seconds,'status':status}; rows.append(row); cases[key].append(status)
            reports.append({'path':name,'status':'OBSERVED_UNVERIFIED_REVISION','cases':len(rows),'passed':sum(x['status']=='PASS' for x in rows),'failed':sum(x['status']=='FAIL' for x in rows),'skipped':sum(x['status']=='SKIPPED' for x in rows),'slowest':sorted(rows,key=lambda x:x['seconds'],reverse=True)[:20]})
        except (OSError,ValueError,ET.ParseError) as exc: reports.append({'path':name,'status':'UNAVAILABLE','reason':str(exc)})
    return {'reports':reports,'mixed_cases':[{'class':k[0],'name':k[1],'outcomes':v} for k,v in cases.items() if 'PASS' in v and 'FAIL' in v],'note':'Existing XML data may come from different source/flags/devices; mixed cases are not proof of flakiness. Raw output and device attributes are not copied.'}
