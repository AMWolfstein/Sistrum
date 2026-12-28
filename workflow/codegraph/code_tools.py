#!/usr/bin/env python3
"""Standalone source inventory and navigation. No execution gates or source fingerprints."""
from __future__ import annotations
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import audit
import cgc_adapter as graph
import native_bindings
import resource_index
import test_relationships

SOURCES = {'.dart', '.rs', '.kt', '.kts', '.java', '.c', '.cpp', '.cc', '.cxx', '.h', '.hpp', '.py', '.js', '.ts', '.tsx', '.jsx'}
RESOURCES = resource_index.FORMATS | {'.sh', '.bash'}
EXCLUDED = {'.git', '.work', '.dart_tool', 'node_modules', 'build', 'target', 'vendor', 'third_party', 'third-party',
            'thirdparty', 'Pods', '.gradle', '.cxx', '.venv', '__pycache__'}
NATIVE = {'.c', '.cpp', '.cc', '.cxx', '.h', '.hpp'}
WINDOWS_DIRECTORIES = {'windows', 'win32', 'winrt'}
WINDOWS_SUFFIXES = ('_win', '_windows', '_win32', '-win', '-windows', '.win', '.windows')
WINDOWS_HEADERS = re.compile(r'^\s*#\s*include\s*[<"](?:windows|winsock2|winbase|winuser|shlobj|wincrypt|tchar)\.h[>"]', re.I)
LIMITS = ['Static relationships are not proof of runtime reachability or dead code.',
          'JNI overloads, nested JVM owners, dynamic loading and generated UniFFI require verification.',
          'Platform-channel literals are candidates; computed names and handlers are not resolved.',
          'YAML, Gradle/CMake semantics, assets and other unsupported formats are not resolved.']


def has_link(root, raw):
    parts = Path(raw).parts
    return any((root / Path(*parts[:i])).is_symlink() for i in range(1, len(parts) + 1))


def windows_only(root, raw):
    """True for a C/C++ file only the Windows toolchain builds: a Windows runner directory, a *_win name,
    or a Windows header included with no preprocessor condition anywhere (a guarded file is cross-platform).
    Not applied when the host is Windows or WORKFLOW_INCLUDE_WINDOWS=1: the language server cannot read them elsewhere."""
    path = Path(raw)
    if path.suffix not in NATIVE or sys.platform == 'win32' or os.environ.get('WORKFLOW_INCLUDE_WINDOWS') == '1':
        return False
    if {part.lower() for part in path.parts[:-1]} & WINDOWS_DIRECTORIES or path.stem.lower().endswith(WINDOWS_SUFFIXES):
        return True
    full = root / raw
    if has_link(root, raw) or not full.is_file() or not full.resolve().is_relative_to(root.resolve()):
        return False  # never read through a link or outside the repository; inputs() rejects it afterwards
    try:
        text = full.read_text(errors='replace')
    except OSError:
        return False
    depth = 0
    for line in text.splitlines():
        stripped = line.lstrip()
        if not stripped.startswith('#'):
            continue
        directive = stripped[1:].lstrip()
        if re.match(r'if(def|ndef)?\b', directive):
            depth += 1
        elif re.match(r'endif\b', directive):
            depth = max(0, depth - 1)
        elif depth == 0 and WINDOWS_HEADERS.match(line):
            return True  # a Windows header outside every #if block: the file cannot build elsewhere
    return False


def inputs(root, selected=None, workflow=False):
    if selected is None:
        run = subprocess.run(['git', '-C', str(root), 'ls-files', '-z', '--cached', '--others', '--exclude-standard'],
                             capture_output=True, check=True)
        selected = sorted(set(run.stdout.decode().split('\0')) - {''})
    accepted, excluded = [], []
    for raw in selected:
        graph.safe_relative(raw)
        path = root / raw
        if (any(p in EXCLUDED for p in Path(raw).parts) or path.suffix not in SOURCES | RESOURCES
                or (audit.is_workflow_path(raw) and not workflow) or windows_only(root, raw)):
            excluded.append(raw)
            continue
        if has_link(root, raw) or not path.resolve().is_relative_to(root):
            raise ValueError(f'symlink/outside-root input: {raw}')
        if path.is_file():
            accepted.append(raw)
    return sorted(set(accepted)), excluded


def jvm_symbols(nodes, texts):
    """Supply simple class owners only; ambiguous nested ownership stays unresolved."""
    result, file_owners = [], {}
    for node in nodes:
        file = node['source_file']
        if not file.endswith(('.kt', '.java')):
            continue
        if file not in file_owners:
            code = native_bindings.masked(texts[file])
            offsets, current = [], 0
            for line in code.split('\n'):
                offsets.append(current)
                current += len(line) + 1
            intervals = []
            for header in re.finditer(r'\b(?:class|object)\s+(\w+)[^{\n]*\{', code):
                depth, end = 1, header.end()
                while end < len(code) and depth:
                    depth += (code[end] == '{') - (code[end] == '}')
                    end += 1
                intervals.append((header.end(), end, header.group(1)))
            file_owners[file] = offsets, intervals
        offsets, intervals = file_owners[file]
        number = int(node['source_location'].removeprefix('L'))
        if not 0 < number <= len(offsets):
            continue
        offset = offsets[number-1]
        owners = [owner for start,end,owner in intervals if start <= offset < end]
        if len(owners) == 1:
            result.append({'file': file, 'line': number, 'name': node['label'], 'owner': owners[0]})
    return result


def channels(texts):
    records = []
    for file, text in texts.items():
        if not file.endswith(('.dart', '.kt', '.java')):
            continue
        masked = native_bindings.masked(text)
        pattern = r'\b(MethodChannel|EventChannel|BasicMessageChannel)\s*(?:<[^>]+>)?\s*\('
        for call in re.finditer(pattern, masked):
            # Dart takes the literal first; JVM usually takes a messenger first.
            tail = text[call.end():]
            literal = re.match(r'\s*[\'\"]([^\'\"\n$]+)[\'\"]' if file.endswith('.dart')
                               else r'\s*[\w.]+\s*,\s*[\'\"]([^\'\"\n$]+)[\'\"]', tail)
            records.append({'file': file, 'line': native_bindings.line(text, call.start()),
                            'kind': call.group(1), 'name': literal.group(1) if literal else None,
                            'fact': 'extracted', 'status': 'literal-channel-candidate' if literal else 'unresolved-channel-name'})
    return records


def update(root, selected=None, workflow=False):
    paths, excluded = inputs(root, selected, workflow)
    cache = graph.confined(root, '.work/codegraph')
    request = cache / 'request.json'
    raw = cache / 'graph.json'
    target = cache / 'map.json'
    graph.refuse_symlink(request, raw, target)
    graph_paths = paths
    if selected is not None and target.is_file():
        try:
            previous = json.loads(target.read_text(encoding='utf-8'))
            retained = (previous.get('scope') or {}).get('graph_files') or (previous.get('scope') or {}).get('files') or []
            graph_paths = sorted(set(paths) | {p for p in retained if isinstance(p, str) and (root / p).is_file()})
        except (OSError, ValueError, TypeError):
            graph_paths = paths
    graph.write_managed(request, json.dumps({'root': str(root), 'files': [p for p in graph_paths if Path(p).suffix in SOURCES],
                                             'auxiliary': [p for p in graph_paths if Path(p).suffix in RESOURCES]}))
    graph.extract(request, raw)
    result = json.loads(raw.read_text())
    texts = {p: (root / p).read_text(errors='replace') for p in paths}
    result.update(schema=1, root=str(root), scope={'files': graph_paths, 'selected': paths, 'graph_files': graph_paths,
                                                   'excluded': excluded, 'selected_only': selected is not None,
                                                   'workflow': workflow},
                  resources=resource_index.index(texts, None),
                  native_bindings=native_bindings.inventory(texts, jvm_symbols(result['nodes'], texts)),
                  platform_channels=channels(texts), limitations=LIMITS)
    # Keep an earlier successful map intact if collection or serialization fails.
    with tempfile.NamedTemporaryFile(mode='w', dir=cache, delete=False) as output:
        json.dump(result, output, indent=2)
        temporary = Path(output.name)
    temporary.replace(target)
    return target, result


def query(data, file=None, symbol=None, limit=50):
    nodes = [n for n in data['nodes'] if (not file or n['source_file'] == file)
             and (not symbol or symbol in (n['label'], n.get('qualified_name')))]
    ids = {n['id'] for n in nodes}
    related = {n['source_file'] for n in nodes} | ({file} if file else set())
    edges = [e for e in data['edges'] if e['source'] in ids or e['target'] in ids]
    resources = [e for e in data['resources']['links'] if e['from'] in related or e['to'] in related]
    native = [e for e in data['native_bindings'] if e['file'] in related
              or any(c['file'] in related for c in e.get('candidates', []))]
    channel_names = {e['name'] for e in data['platform_channels'] if e['file'] in related and e['name']}
    channel_records = [e for e in data['platform_channels'] if e['file'] in related or e['name'] in channel_names]
    neighbors = {e[key] for e in edges for key in ('source', 'target')} - ids
    sections = {'symbols': nodes, 'related_symbols': [n for n in data['nodes'] if n['id'] in neighbors],
                'relationships': edges, 'resources': resources,
                'resource_symbols': [n for n in data['resources'].get('symbols', []) if n.get('file') in related],
                'shell': [r for r in data['resources'].get('shell', []) if r.get('file') in related],
                'native_bindings': native,
                'platform_channels': channel_records}
    return {'scope': {'files': len(data['scope'].get('files', [])), 'excluded': len(data['scope'].get('excluded', [])),
                      'selected_only': data['scope'].get('selected_only', False)}, 'notice': 'Saved snapshot; run update after source changes.',
            'totals': {k: len(v) for k,v in sections.items()},
            **{k: v[:limit] for k,v in sections.items()},
            'coverage': [c for c in data['coverage'] if c['file'] in related],
            'resource_coverage': {p:c for p,c in data['resources']['coverage'].items() if p in related},
            'limitations': data['limitations']}


is_test = test_relationships.is_test


def test_links(data, code=None, limit=50):
    """Test file -> application code relationships from the saved map, with evidence strength.

    Rows are ``confirmed`` (language server/ exact CGC call), ``inferred`` (heuristic call),
    ``imports`` (import only), ``indirect`` (through one helper) or ``uncertain`` (channel/native
    candidate). ``code`` gives the reverse view: tests that reach that file. Missing links are
    ``UNVERIFIED``, never proof that no test covers the code.
    """
    relationships = test_relationships.links(data)
    table = relationships['tests']
    if code:
        table = [{'test': row['test'], 'shared': row['shared'],
                  'code': [item for item in row['code'] if item['file'] == code]}
                 for row in table if any(item['file'] == code for item in row['code'])]
    return {'tests': len(table), 'links': sum(len(row['code']) for row in table),
            'summary': relationships['summary'], 'table': table[:limit],
            'affected_by': test_relationships.affected(data, code) if code else None,
            'limitations': ['A test with no row may still cover the code through fixtures, mocks, reflection or inline test modules.',
                            'inferred/imports/indirect/uncertain rows require reading the test and the runtime path before relying on them.',
                            'Absent edges are coverage gaps, not proof that no test exists.']}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=Path.cwd())
    sub = parser.add_subparsers(dest='command', required=True)
    up = sub.add_parser('update');up.add_argument('--paths', nargs='+');up.add_argument('--workflow', action='store_true', help='Include workflow/ and its installed assets (workflow maintenance only)')
    q = sub.add_parser('query');q.add_argument('--file');q.add_argument('--symbol');q.add_argument('--limit', type=int, default=50)
    t = sub.add_parser('tests', help='Test file -> code it calls, from the saved map');t.add_argument('--code');t.add_argument('--limit', type=int, default=50)
    audit.configure_parser(sub.add_parser('audit', help='Report-only code, test-quality and coverage-gap scans'), include_root=False)
    lsp = sub.add_parser('lsp', help='Direct read-only LSP symbols/definition/references on the private mirror')
    lsp.add_argument('operation', choices=['symbols', 'definition', 'references', 'version'])
    lsp.add_argument('--file'); lsp.add_argument('--symbol'); lsp.add_argument('--depth', type=int, default=1)
    lsp.add_argument('--body', action='store_true', help='Include the defining body for definition queries')
    lsp.add_argument('--include-declaration', action=argparse.BooleanOptionalAction, default=True)
    lsp.add_argument('--timeout', type=float, default=120)
    args = parser.parse_args();root = args.root.resolve()
    if args.command == 'update':
        path, data = update(root, args.paths, args.workflow)
        print(json.dumps({'map': str(path), 'symbols': len(data['nodes']), 'relationships': len(data['edges']), 'stats': data['stats'], 'graph': {k: v for k, v in data['tool'].items() if k in ('stale', 'stale_reason')}}))
    elif args.command == 'query':
        if not (args.file or args.symbol) or args.limit < 1: parser.error('query needs --file or --symbol and a positive --limit')
        print(json.dumps(query(json.loads((root / '.work/codegraph/map.json').read_text()),args.file,args.symbol,args.limit), indent=2))
    elif args.command == 'tests':
        print(json.dumps(test_links(json.loads((root / '.work/codegraph/map.json').read_text()), args.code, args.limit), indent=2))
    elif args.command == 'audit':
        try:
            raise SystemExit(audit.execute(args))
        except (ValueError, OSError, subprocess.CalledProcessError) as error:
            parser.error(str(error))
    elif args.command == 'lsp':
        import semantic
        if args.operation == 'version':
            result = semantic.version()
        elif not args.file:
            parser.error('lsp queries need --file')
        elif args.operation == 'symbols':
            result = semantic.symbols(root, args.file, args.depth, args.timeout)
        elif not args.symbol:
            parser.error('lsp definition/references need --symbol')
        elif args.operation == 'definition':
            result = semantic.definition(root, args.file, args.symbol, args.body, args.timeout)
        else:
            result = semantic.references(root, args.file, args.symbol, args.include_declaration, args.timeout)
        print(json.dumps(result, indent=2))

if __name__ == '__main__':
    main()
