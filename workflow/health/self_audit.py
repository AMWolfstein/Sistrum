"""Explicit maintenance-only audit. Application audit exclusion remains unchanged."""
import ast
import collections
from pathlib import Path
from core import engine as e, evidence as ev
from . import quality, semantic_audit


def inventory(root):
    base=e.safe(root,'workflow'); paths=[base/'work.py',base/'state.py']
    for name in ('core','health','codegraph','tests'):
        paths.extend(p for p in (base/name).rglob('*.py') if '__pycache__' not in p.parts)
    paths.extend((base/'health').glob('*.cjs'))
    return {p.relative_to(root).as_posix():ev.file_hash(e.safe(root,p.relative_to(root))) for p in sorted(set(paths)) if p.is_file()}


def run(root):
    e.graph_integrity(root); files=inventory(root); gaps=[]; findings=[]; modules=[]
    for path in files:
        if not path.endswith('.py'): continue
        try:
            text=e.safe(root,path).read_text(encoding='utf-8'); tree=ast.parse(text)
        except (OSError,UnicodeError,SyntaxError,RecursionError) as exc:
            gaps.append({'path':path,'reason':str(exc)[:250]}); continue
        test=path.startswith('workflow/tests/') or (path.startswith('workflow/codegraph/test_') and Path(path).name not in {'test_checks.py','test_relationships.py'}); imports=[]; names={n.id for n in ast.walk(tree) if isinstance(n,ast.Name) and isinstance(n.ctx,ast.Load)}
        for node in tree.body:
            if isinstance(node,(ast.Import,ast.ImportFrom)):
                imports.extend((n.asname or n.name.split('.')[0],node.lineno) for n in node.names)
        # Exported and dynamic references are possible; do not automatically delete imports.
        for name,line in imports:
            if name not in names and name not in {'annotations','*'}:
                findings.append(quality.candidate(path,line,'import_reference_not_seen',f'No direct AST name load for {name}; check exports/dynamic uses.','architecture'))
        defs=collections.defaultdict(list)
        for n in tree.body:
            if isinstance(n,(ast.FunctionDef,ast.AsyncFunctionDef,ast.ClassDef)): defs[n.name].append(n.lineno)
        for name,lines in defs.items():
            if len(lines)>1: findings.append(quality.candidate(path,lines[0],'repeated_top_level_definition',f'{name} is defined at {lines}; inspect intentional replacement.','architecture'))
        if test:
            _,rows,_=quality.python_tests(path,text); findings.extend(rows)
        modules.append({'path':path,'lines':len(text.splitlines()),'test':test,'protected_cgc':path.startswith('workflow/codegraph/') or path=='workflow/state.py'})
    clones,parse_gaps,_=semantic_audit.candidates(root,[(p,'python') for p in files if p.endswith('.py')]); findings.extend(clones); gaps.extend(parse_gaps)
    e.require(files==inventory(root),'Workflow changed during self audit')
    result={'status':'INCOMPLETE' if gaps else 'REVIEW_REQUIRED','input_hash':ev.digest(files),'files':files,'modules':modules,'findings':findings,'gaps':gaps,'protected_cgc_integrity':'PASS','note':'Source audit candidates, not a clean bill of health or independent reviewer verdict. Bundled skills are retained; CGC protected files are read-only. Run workflow-maintenance and independent Hunter/Skeptic/Referee review separately.'}
    path=e.safe(root,'.work/health/workflow-self-audit.json'); e.atomic(path,result); return {**result,'report':str(path.relative_to(root))}
