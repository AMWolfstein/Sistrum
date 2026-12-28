"""Read-only semantic audit handoff. Mechanical candidates are not confirmed defects."""
import ast
import collections
import copy
import json
from pathlib import Path
from core import engine as e, evidence as ev
from . import quality
from .metrics import is_test

DIMENSIONS = {
    'code': ['semantic_duplication', 'responsibility_boundaries', 'coupling_cycles', 'dead_code_reachability', 'unnecessary_abstraction', 'state_concurrency', 'cross_language_contracts', 'performance'],
    'tests': ['behavioral_duplication', 'assertion_strength', 'mocking', 'missing_behavior', 'flakiness', 'test_cost', 'mutation_evidence'],
}

class NormalizeLocals(ast.NodeTransformer):
    """Only normalize names bound locally; preserve calls, literals, attributes and operators.

    Conservative candidate generation, not equivalence checking. Skip nested scopes.
    """
    def __init__(self, node):
        args = node.args
        names = [a.arg for a in [*args.posonlyargs, *args.args, *args.kwonlyargs]]
        names += [a.arg for a in (args.vararg, args.kwarg) if a]
        names += [x.id for x in ast.walk(node) if isinstance(x, ast.Name) and isinstance(x.ctx, ast.Store)]
        self.names = {name: f'__local_{i}' for i, name in enumerate(dict.fromkeys(names)) if name not in {'self','cls'}}

    def visit_Name(self, node):
        if node.id in self.names:
            return ast.copy_location(ast.Name(id=self.names[node.id], ctx=node.ctx), node)
        return node


def candidates(root, files):
    groups = collections.defaultdict(list)
    rows, gaps, parsed = [], [], []
    for path, lang in files:
        if lang != 'python':
            continue
        try:
            p = e.safe(root, path)
            if p.stat().st_size > 2_000_000:
                raise ValueError('Python AST size limit')
            tree = ast.parse(p.read_text(encoding='utf-8'))
        except (OSError, UnicodeError, SyntaxError, ValueError, RecursionError) as exc:
            gaps.append({'path': path, 'reason': str(exc)[:250]}); continue
        parsed.append(path)
        for node in ast.walk(tree):
            if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                continue
            body = node.body
            if body and isinstance(body[0], ast.Expr) and isinstance(body[0].value, ast.Constant) and isinstance(body[0].value.value, str):
                body = body[1:]
            if not body or sum(1 for stmt in body for _ in ast.walk(stmt)) < 12:
                continue
            if any(isinstance(x, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda, ast.Global, ast.Nonlocal, ast.comprehension)) for stmt in body for x in ast.walk(stmt)):
                continue
            normalized = NormalizeLocals(node).visit(ast.Module(body=copy.deepcopy(body), type_ignores=[]))
            test = is_test(Path(path)) or node.name.startswith('test_')
            signature = ev.digest({'body': ast.dump(normalized, include_attributes=False), 'async': isinstance(node, ast.AsyncFunctionDef), 'test': test})
            groups[signature].append({'path': path, 'line': node.lineno, 'end_line': node.end_lineno, 'symbol': node.name, 'test': test})
    for signature, members in sorted(groups.items()):
        if len(members) < 2:
            continue
        first = members[0]
        code = 'normalized_python_test_clone' if first['test'] else 'normalized_python_code_clone'
        row = quality.candidate(first['path'], first['line'], code, 'Similar normalized Python AST bodies; compare actual inputs, fixtures, side effects, call sites and contracts before consolidation.', 'tests' if first['test'] else 'architecture')
        row.update(id='S-'+signature[:24], source='semantic-ast', locations=members, evidence='Normalized AST body match; not proof of semantic equivalence.')
        rows.append(row)
    return rows, gaps, parsed


def syntax_candidates(root, files):
    from .syntax import inspect
    parsed, gaps = inspect(root, files)
    groups = collections.defaultdict(list)
    langs = dict(files)
    for row in parsed:
        for body in row['bodies']:
            test = is_test(Path(row['path'])) or body['symbol'].startswith('test_')
            key = ev.digest({'provider':row['provider'],'grammar':row['grammar'],'signature':body['signature'],'test':test})
            groups[key].append({'path':row['path'],'line':body['line'],'end_line':body['end_line'],'symbol':body['symbol'],'test':test,'language':langs[row['path']]})
    result=[]
    for signature,members in sorted(groups.items()):
        if len(members)<2: continue
        first=members[0]
        row=quality.candidate(first['path'],first['line'],'normalized_syntax_test_clone' if first['test'] else 'normalized_syntax_code_clone','Similar syntax trees; inspect binding scopes, contracts, calls and behavior before consolidation.','tests' if first['test'] else 'architecture')
        row.update(id='S-'+signature[:24],source='semantic-syntax',locations=members,evidence='Normalized syntax-tree body candidate; not proof of semantic equivalence.')
        result.append(row)
    return result,gaps,[{k:v for k,v in row.items() if k!='bodies'}|{'bodies':len(row['bodies'])} for row in parsed]


def _folder(root):
    return e.safe(root, '.work/health/semantic')


def prepare(root, paths=(), languages=(), kind='all', support=None):
    before = ev.manifest(root)
    config_path=e.safe(root,'workflow/project.json')
    config_hash=ev.file_hash(config_path) if config_path.is_file() else None
    files, gaps, excluded = quality.selected(root, paths, languages)
    # Match the report's code/test selection; unsupported categories are not silently audited.
    if kind == 'tests': files = [(p,l) for p,l in files if is_test(Path(p))]
    elif kind == 'code': files = [(p,l) for p,l in files if not is_test(Path(p))]
    elif kind != 'all': files = []
    # Respect project-specific protected patterns, as the diagnostic audit does.
    import fnmatch
    from core.project import audit_config
    config = audit_config(root, json.loads((root/'workflow/codegraph/audit-config.json').read_text()))
    kept = []
    for p,l in files:
        if any(fnmatch.fnmatchcase(p, pattern) for pattern in config['protected']): excluded.append(p)
        else: kept.append((p,l))
    files = kept
    rows, parse_gaps, parsed = candidates(root, files)
    additional, syntax_gaps, syntax_parsed = syntax_candidates(root, files)
    rows.extend(additional)
    from .boundaries import inventory
    boundaries = inventory(root, files)
    groups = {}
    for p,l in files:
        key = l + (':tests' if is_test(Path(p)) else ':code')
        groups.setdefault(key, {'files': [], 'dimensions': DIMENSIONS[key.split(':')[1]]})['files'].append(p)
    graph = e.safe(root,'.work/codegraph/map.json')
    graph_hash = ev.file_hash(graph) if graph.is_file() else None
    e.require(before == ev.manifest(root), 'Application changed during semantic audit; retry')
    request = {'version': 1, 'input_hash': ev.digest(before), 'scope': {'paths': list(paths), 'languages': list(languages), 'kind': kind}, 'files': {p: before['files'][p] for p,_ in files}, 'groups': groups, 'candidates': rows, 'gaps': before['gaps']+gaps+parse_gaps+boundaries['gaps'], 'excluded': sorted(set(excluded)), 'python_parsed': parsed, 'syntax_parsed':syntax_parsed, 'syntax_gaps':syntax_gaps, 'cross_language':boundaries, 'graph_hash': graph_hash, 'config_hash': ev.file_hash(config_path) if config_path.is_file() else None}
    e.require(config_hash==request['config_hash'], 'Project configuration changed during semantic audit')
    if support is not None: request['support']=support
    key = ev.digest(request)
    folder = _folder(root)
    e.atomic(e.safe(root, f'.work/health/semantic/{key}.request.json'), request)
    template={'request_id':key,'reviewer':'','roles':{k:'' for k in ('hunter','skeptic','referee')},'coverage':{g:{d:{'status':'UNAVAILABLE','reason':''} for d in info['dimensions']} for g,info in groups.items()},'candidates':{c['id']:{'status':'UNCERTAIN','reason':''} for c in rows},'findings':[]}
    template_path=e.safe(root,f'.work/health/semantic/{key}.template.json')
    if not template_path.exists(): e.atomic(template_path,template)
    return {'status':'REVIEW_REQUIRED' if groups else 'NO_SCOPE', 'request_id':key, 'request':str((folder/f'{key}.request.json').relative_to(root)), 'review_template':str(template_path.relative_to(root)), 'mechanical_candidates':rows, 'groups':groups, 'gaps':request['gaps'], 'python_parsed':parsed, 'syntax_parsed':syntax_parsed, 'syntax_gaps':syntax_gaps, 'cross_language':boundaries, 'note':'Read exact files; use CGC/LSP if available and verify freshness. Parser gaps require independent source review, not an automatic clean result. No automatic semantic verdict or score.'}


def _text(value):
    return isinstance(value, str) and bool(value.strip())


def import_review(root, filename):
    p = Path(filename)
    if not p.is_absolute(): p = root/p
    e.require(p.is_file() and p.stat().st_size <= 8_000_000, 'Invalid semantic review file')
    data = json.loads(p.read_text(encoding='utf-8'))
    e.require(isinstance(data,dict), 'Review must be object')
    key = data.get('request_id')
    e.require(ev.valid_hash(key), 'Invalid semantic request ID')
    req = json.loads(e.safe(root,f'.work/health/semantic/{key}.request.json').read_text())
    e.require(ev.digest(req)==key, 'Modified semantic request')
    manifest = ev.manifest(root)
    e.require(req['input_hash']==ev.digest(manifest), 'Stale semantic request; prepare again')
    config = e.safe(root,'workflow/project.json')
    e.require(req['config_hash']==(ev.file_hash(config) if config.is_file() else None), 'Project configuration changed')
    graph=e.safe(root,'.work/codegraph/map.json')
    e.require(req['graph_hash']==(ev.file_hash(graph) if graph.is_file() else None), 'Graph evidence changed; prepare again')
    e.require(_text(data.get('reviewer')), 'Reviewer required')
    roles = data.get('roles')
    e.require(isinstance(roles,dict) and set(roles)=={'hunter','skeptic','referee'} and all(_text(v) for v in roles.values()), 'All three role assessments required')
    coverage = data.get('coverage')
    e.require(isinstance(coverage,dict) and set(coverage)==set(req['groups']), 'Review coverage must address every group')
    incomplete = bool(req['gaps']) or not bool(req['groups'])
    for group, info in req['groups'].items():
        row = coverage[group]
        e.require(isinstance(row,dict) and set(row)==set(info['dimensions']), 'Missing semantic dimensions: '+group)
        for dim, result in row.items():
            e.require(isinstance(result,dict) and result.get('status') in {'REVIEWED','PARTIAL','NOT_APPLICABLE','UNAVAILABLE'} and _text(result.get('reason')), 'Invalid coverage assessment: '+dim)
            incomplete |= result['status'] in {'PARTIAL','UNAVAILABLE'}
    dispositions = data.get('candidates')
    e.require(isinstance(dispositions,dict) and set(dispositions)=={c['id'] for c in req['candidates']}, 'Disposition required for each mechanical candidate')
    for row in dispositions.values():
        e.require(isinstance(row,dict) and row.get('status') in {'CONFIRMED','REJECTED','UNCERTAIN'} and _text(row.get('reason')), 'Invalid candidate disposition')
        incomplete |= row['status']=='UNCERTAIN'
    findings = data.get('findings')
    e.require(isinstance(findings,list), 'Findings must be a list')
    linked = set(); mechanical={c['id']:c for c in req['candidates']}
    for f in findings:
        e.require(isinstance(f,dict) and f.get('status') in {'CONFIRMED','UNCERTAIN'} and all(_text(f.get(k)) for k in ('description','trigger','impact','recommendation','skeptic_evidence')), 'Incomplete semantic finding')
        incomplete |= f['status']=='UNCERTAIN'
        locations = f.get('locations')
        e.require(isinstance(locations,list) and locations, 'Finding needs source locations')
        for loc in locations:
            e.require(isinstance(loc,dict) and loc.get('path') in req['files'] and type(loc.get('line')) is int, 'Finding outside reviewed scope')
            source = e.safe(root,loc['path']); lines = source.read_bytes().splitlines()
            e.require(1 <= loc['line'] <= len(lines) and ev.file_hash(source)==req['files'][loc['path']], 'Invalid/stale source location')
        if f.get('candidate_id') is not None:
            cid=f['candidate_id']; e.require(cid in dispositions and dispositions[cid]['status']==f['status'], 'Inconsistent candidate disposition')
            if f['status']=='CONFIRMED':
                cited={(loc['path'],loc['line']) for loc in locations}
                members={(loc['path'],loc['line']) for loc in mechanical[cid]['locations']}
                e.require(len(cited & members)>=2, 'Confirmed clone must cite at least two matching source locations')
            linked.add(cid)
    e.require({cid for cid,row in dispositions.items() if row['status']=='CONFIRMED'} <= linked, 'Confirmed candidate needs a source-backed finding')
    e.require(manifest==ev.manifest(root), 'Application changed during review import')
    record={'status':'PARTIAL_REVIEW' if incomplete else 'REVIEW_RECORDED', 'request_id':key, 'review':data, 'review_hash':ev.digest(data), 'input_hash':req['input_hash'], 'confirmed_count':sum(f['status']=='CONFIRMED' for f in findings), 'at':e.now(), 'note':'Local reviewer attestation, not authenticated identity or proof of correctness. No score or task gate changed.'}
    e.atomic(e.safe(root,f'.work/health/semantic/{key}.{record["review_hash"]}.review.json'),record)
    return record
