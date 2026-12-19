"""Measured health signals, not proof of dead code or semantic complexity."""
import ast, collections, re
from pathlib import Path
from core import engine as e, evidence as ev, runtime
EXT={'.dart','.rs','.kt','.java','.py','.cpp','.cc','.c','.h','.hpp','.cxx','.sh','.bash'}
CONFIG={'analysis_options.yaml','pubspec.yaml','pubspec.lock','Cargo.toml','Cargo.lock','clippy.toml','pyproject.toml','ruff.toml','.ruff.toml','build.gradle','build.gradle.kts','gradle.properties','gradle.lockfile','settings.gradle','settings.gradle.kts','libs.versions.toml','CMakeLists.txt','.clang-tidy','pytest.ini','dart_test.yaml','native-dependencies.json'}
SUPPRESSION=re.compile(r'(?im)^.*?(?:\bignore_for_file\s*:|\bignore\s*:|\bnoqa\b|#\s*type:\s*ignore|@Suppress(?:Warnings|Lint)?\s*\(|#\s*\[\s*allow\s*\(|\bNOLINT(?:NEXTLINE|BEGIN|END)?\b|shellcheck\s+disable=).*$')
def is_test(p):
    return bool(set(p.parts[:-1]) & {'test','tests','integration_test','androidTest','testFixtures'}) or p.name.startswith('test_') or p.stem.endswith(('_test','Test'))
def collect(root,scopes,selected=None):
    files,gaps=runtime.scoped_files(root,scopes); sources={}; tests={}; markers={}; configs={}; suppressions={}; blocks=collections.defaultdict(list); findings=[]; duplicates=collections.defaultdict(set); complexity=set()
    for name in files:
        p=e.safe(root,name); test=is_test(p)
        if p.name in CONFIG or p.name.endswith('.lockfile'): configs[name]=ev.file_hash(p)
        if p.suffix.lower() not in EXT: continue
        if test: tests[name]=ev.file_hash(p)
        if not test and selected is not None and name not in selected: continue
        if p.stat().st_size>2_000_000: gaps.append({'path':name,'reason':'2 MB text limit'}); continue
        try: text=p.read_text(encoding='utf-8')
        except (OSError,UnicodeError): gaps.append({'path':name,'reason':'Unreadable source'}); continue
        if '\0' in text: gaps.append({'path':name,'reason':'Binary source'}); continue
        suppressions[name]=len(SUPPRESSION.findall(text))
        if test:
            markers[name]=len(re.findall(r'(?:\btest(?:Widgets)?\s*\(|\bdef\s+test_\w+\s*\(|#\s*\[\s*test\s*\]|@Test\b|\bTEST(?:_F)?\s*\()',text)); continue
        lines=[(n,re.sub(r'\s+',' ',line.strip())) for n,line in enumerate(text.splitlines(),1) if line.strip() and not line.lstrip().startswith(('//','# ','/*','*','import ','use ','package ','#include ')) and line.strip() not in {'{','}','};',');',')',']','});','},',';'}]
        sources[name]=len(lines)
        for j in range(len(lines)-7): blocks[tuple(x[1] for x in lines[j:j+8])].append((name,tuple(x[0] for x in lines[j:j+8])))
        if p.suffix=='.py':
            try:
                for node in ast.walk(ast.parse(text)):
                    if not isinstance(node,(ast.FunctionDef,ast.AsyncFunctionDef)): continue
                    def branches(n):
                        if n is not node and isinstance(n,(ast.FunctionDef,ast.AsyncFunctionDef,ast.ClassDef,ast.Lambda)): return 0
                        return int(isinstance(n,(ast.If,ast.For,ast.AsyncFor,ast.While,ast.ExceptHandler,ast.IfExp,ast.Match,ast.comprehension)))+sum(branches(c) for c in ast.iter_child_nodes(n))
                    count=branches(node); span=(node.end_lineno or node.lineno)-node.lineno+1
                    if count>=12 or span>=100: complexity.add(name); findings.append({'path':name,'line':node.lineno,'code':'HEALTH_COMPLEX_FUNCTION','message':f'{node.name}: {count} branch nodes, {span} lines; inspect complexity','categories':['simplicity']})
            except SyntaxError: gaps.append({'path':name,'reason':'Python AST parse failed'})
        if len(lines)>=600: complexity.add(name); findings.append({'path':name,'line':1,'code':'HEALTH_LONG_FILE','message':f'{len(lines)} meaningful lines; inspect cohesion','categories':['simplicity']})
    for places in blocks.values():
        if len(places)<2: continue
        a=places[0]; distinct=[x for x in places[1:] if x[0]!=a[0] or set(a[1]).isdisjoint(x[1])]
        if distinct:
            for name,nums in [a,*distinct]: duplicates[name].update(nums)
    for name,nums in sorted(duplicates.items()): findings.append({'path':name,'line':min(nums),'code':'HEALTH_EXACT_CLONE','message':f'{len(nums)} lines in repeated normalized 8-line windows; inspect intentional similarity','categories':['simplicity']})
    affected=set(duplicates)|complexity; total=sum(sources.values()); duplicate=sum(map(len,duplicates.values()))
    return {'sources':sources,'meaningful_lines':total,'duplicate_lines':duplicate,'duplicate_ratio':round(duplicate/total,4) if total else None,'complex_file_count':len(complexity),'simplicity_flagged_files':sorted(affected),'simplicity_score':round(100*(1-len(affected)/len(sources)),2) if sources and not gaps else None,'tests':tests,'test_declarations_heuristic':markers,'configs':configs,'suppressions':suppressions,'coverage_gaps':gaps,'findings':findings,'definition':'Percent of measured non-test files without exact-clone, large-file or Python AST branch/size flags. Non-Python semantic complexity relies on CGC/native analyzers.'}
def anti_gaming(old,new):
    if not old: return []
    flags=[]
    def add(reason,paths):
        if paths: flags.append({'reason':reason,'paths':sorted(paths)})
    add('Test files removed',set(old.get('tests',{}))-set(new.get('tests',{})))
    add('Existing test files changed; confirm behavior is not weakened',[p for p in set(old.get('tests',{}))&set(new.get('tests',{})) if old['tests'][p]!=new['tests'][p]])
    add('Recognizable test declarations fell',[p for p,n in old.get('test_declarations_heuristic',{}).items() if new.get('test_declarations_heuristic',{}).get(p,0)<n])
    a=old.get('configs',{}); b=new.get('configs',{}); add('Analysis/build/dependency configuration changed',[p for p in set(a)|set(b) if a.get(p)!=b.get(p)])
    add('Suppression markers increased',[p for p,n in new.get('suppressions',{}).items() if n>old.get('suppressions',{}).get(p,0)])
    return flags

def guard_inventory(root):
    """Project-wide guard (regardless of health scan scope), never scans workflow paths."""
    files,gaps=runtime.scoped_files(root,[]); tests={}; configs={}; suppressions={}; markers={}
    for name in files:
        p=e.safe(root,name)
        if p.name in CONFIG or p.name.endswith('.lockfile') or p.name in {'.gitignore','.gitattributes','.editorconfig','lints.yaml','settings.json'}: configs[name]=ev.file_hash(p)
        if p.suffix.lower() not in EXT: continue
        if is_test(p): tests[name]=ev.file_hash(p)
        if p.stat().st_size>2_000_000: gaps.append({'path':name,'reason':'Anti-gaming text limit'}); continue
        try: text=p.read_text(encoding='utf-8')
        except (OSError,UnicodeError): gaps.append({'path':name,'reason':'Unreadable anti-gaming input'}); continue
        suppressions[name]=len(SUPPRESSION.findall(text))
        if is_test(p): markers[name]=len(re.findall(r'(?:\btest(?:Widgets)?\s*\(|\bdef\s+test_\w+\s*\(|#\s*\[\s*test\s*\]|@Test\b|\bTEST(?:_F)?\s*\()',text))
    return {'tests':tests,'configs':configs,'suppressions':suppressions,'test_declarations_heuristic':markers,'coverage_gaps':gaps}
