#!/usr/bin/env python3
"""Direct read-only LSP queries over the private indexed mirror.

Covers the three semantic read operations needed by the workflow without a second MCP server:

* ``symbols``   - hierarchical ``textDocument/documentSymbol`` with a depth limit.
* ``definition``- exact symbol definition, optionally with the defining body.
* ``references``- workspace-wide ``textDocument/references`` including the declaration when asked.

A missing server, a file absent from the mirror, a timeout or an unmappable result is reported as
``UNAVAILABLE`` or ``PARTIAL``; an empty success is never used as a silent "no references". The
application tree is never opened for writing and the server runs in the private mirror.
"""
from __future__ import annotations

import hashlib
import json
import os
import subprocess
from pathlib import Path

import lsp_overlay

CACHE_VERSION = 1


def mirror_for(root):
    import cgc_adapter as graph
    return graph.Store(root).mirror


def _result(status, operation, file=None, **fields):
    return {'status': status, 'operation': operation, 'file': file, **fields}


def _cache_dir(root):
    path = Path(root) / 'workflow/runtime/codegraph/semantic'
    for parent in (path.parent, path):
        if parent.is_symlink():
            raise ValueError(f'managed semantic cache is a symlink: {parent}')
    return path


def _cache_path(root, language):
    return _cache_dir(root) / f'{language}.json'


def _load_cache(root, language):
    path = _cache_path(root, language)
    try:
        if path.is_symlink():
            return {}
        data = json.loads(path.read_text(encoding='utf-8'))
        return data if isinstance(data, dict) and data.get('version') == CACHE_VERSION else {}
    except (OSError, ValueError):
        return {}


def _save_cache(root, language, data):
    path = _cache_path(root, language)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f'{path.name}.{os.getpid()}.tmp')
    if path.is_symlink() or temporary.is_symlink():
        raise ValueError('managed semantic cache is a symlink')
    try:
        temporary.write_text(json.dumps(data, sort_keys=True), encoding='utf-8')
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def _file(mirror, relative):
    if not isinstance(relative, str) or not relative or '\\' in relative:
        raise ValueError('file must be a repository-relative POSIX path')
    target = (Path(mirror) / relative).resolve()
    if not target.is_relative_to(Path(mirror).resolve()) or target.is_symlink() or not target.is_file():
        raise ValueError(f'file is missing from the private indexed mirror: {relative}')
    return target


def _open(client, mirror, relative, language):
    text = (Path(mirror) / relative).read_text(encoding='utf-8', errors='replace')
    client.notify('textDocument/didOpen', {'textDocument': {'uri': client.uri(relative), 'version': 1, 'text': text,
                                                            'languageId': lsp_overlay.LANGUAGE_ID.get(language, language)}})
    return text


def _range(symbol):
    start = symbol.get('selectionRange', symbol.get('range', {})).get('start', {})
    end = symbol.get('range', {}).get('end', start)
    return {'line': start.get('line', 0) + 1, 'column': start.get('character', 0) + 1,
            'end_line': end.get('line', start.get('line', 0)) + 1,
            'end_column': end.get('character', start.get('character', 0)) + 1}


def _tree(symbols, depth, level=1):
    result = []
    for symbol in symbols or []:
        entry = {'name': symbol.get('name'), 'kind': symbol.get('kind'), **_range(symbol)}
        children = symbol.get('children') or []
        if children and (depth <= 0 or level < depth):
            entry['children'] = _tree(children, depth, level + 1)
        result.append(entry)
    return result


def _find(symbols, name):
    """First symbol whose exact name (or final segment of a slash/dot name path) matches."""
    wanted = str(name or '').replace('\\', '/').replace('.', '/').split('/')[-1].strip()
    if not wanted:
        raise ValueError('symbol name is empty')
    for symbol in symbols or []:
        if symbol.get('name') == wanted:
            return symbol
        found = _find(symbol.get('children') or [], wanted)
        if found:
            return found
    return None


def _locations(mirror, result):
    """Normalize Location | LocationLink | list into repo-relative locations."""
    locations, unmapped = [], []
    for item in result if isinstance(result, list) else [result] if result else []:
        if not isinstance(item, dict):
            continue
        uri = item.get('uri') or item.get('targetUri')
        target_range = item.get('range') or item.get('targetSelectionRange') or item.get('targetRange') or {}
        start = target_range.get('start', {})
        relative = lsp_overlay.relative_uri(mirror, uri) if uri else None
        if not relative:
            unmapped.append(uri)
            continue
        locations.append({'file': relative, 'line': start.get('line', 0) + 1,
                          'column': start.get('character', 0) + 1})
    return locations, unmapped


def symbols(root, file, depth=1, timeout=120):
    """Hierarchical document symbols of one mirrored file."""
    mirror = mirror_for(root)
    _file(mirror, file)
    language = lsp_overlay.language_of(file)
    if not language:
        return _result('UNAVAILABLE', 'symbols', file, reason='unsupported file language')
    command = lsp_overlay.server_command(language)
    if not command:
        return _result('UNAVAILABLE', 'symbols', file, language=language, reason=f'no {language} language server installed')
    try:
        who = lsp_overlay.identity(command)
    except lsp_overlay.LspError as error:
        return _result('UNAVAILABLE', 'symbols', file, language=language, reason=str(error))
    digest = hashlib.sha256((Path(mirror) / file).read_bytes()).hexdigest()
    cache = _load_cache(root, language)
    entry = ((cache.get('symbols') or {}).get(file) or {})
    if entry.get('server') == who and entry.get('hash') == digest and entry.get('depth') == depth:
        return _result('PASS', 'symbols', file, language=language, cached=True, symbols=entry['symbols'])
    client = None
    try:
        client = lsp_overlay.Client(command, mirror, subprocess.DEVNULL)
        client.settle()
        _open(client, mirror, file, language)
        raw = client.request('textDocument/documentSymbol', {'textDocument': {'uri': client.uri(file)}}, timeout)
        tree = _tree(raw, depth)
        cache.setdefault('version', CACHE_VERSION)
        cache.setdefault('symbols', {})[file] = {'server': who, 'hash': digest, 'depth': depth, 'symbols': tree}
        _save_cache(root, language, cache)
        return _result('PASS', 'symbols', file, language=language, cached=False, symbols=tree)
    except (lsp_overlay.LspError, OSError, ValueError) as error:
        return _result('PARTIAL', 'symbols', file, language=language, reason=str(error)[:300], symbols=[])
    finally:
        if client:
            client.close()


def _position(client, mirror, file, language, symbol, timeout):
    _open(client, mirror, file, language)
    raw = client.request('textDocument/documentSymbol', {'textDocument': {'uri': client.uri(file)}}, timeout)
    found = _find(_tree(raw, 0), symbol)
    if not found:
        raise LookupError(f'symbol not found in {file}: {symbol}')
    return {'textDocument': {'uri': client.uri(file)},
            'position': {'line': found['line'] - 1, 'character': found['column'] - 1}}


def _body(client, mirror, language, location, timeout):
    """Body of the smallest symbol whose range contains the definition location."""
    target = Path(mirror) / location['file']
    try:
        _open(client, mirror, location['file'], lsp_overlay.language_of(location['file']))
        raw = client.request('textDocument/documentSymbol', {'textDocument': {'uri': client.uri(location['file'])}}, timeout)
        tree = _tree(raw, 0)
        candidates = []

        def walk(items):
            for item in items:
                if item['line'] <= location['line'] <= item['end_line']:
                    candidates.append(item)
                walk(item.get('children') or [])

        walk(tree)
        chosen = min(candidates, key=lambda item: item['end_line'] - item['line']) if candidates else None
        lines = target.read_text(encoding='utf-8', errors='replace').splitlines()
        start = (chosen['line'] if chosen else location['line']) - 1
        end = chosen['end_line'] if chosen else location['line']
        return '\n'.join(lines[start:end])[:8000]
    except (OSError, lsp_overlay.LspError):
        return None


def definition(root, file, symbol, include_body=False, timeout=120):
    """Definition location(s) of an exact symbol in one mirrored file."""
    mirror = mirror_for(root)
    _file(mirror, file)
    language = lsp_overlay.language_of(file)
    if not language:
        return _result('UNAVAILABLE', 'definition', file, symbol=symbol, reason='unsupported file language')
    command = lsp_overlay.server_command(language)
    if not command:
        return _result('UNAVAILABLE', 'definition', file, symbol=symbol, language=language,
                       reason=f'no {language} language server installed')
    client = None
    try:
        client = lsp_overlay.Client(command, mirror, subprocess.DEVNULL)
        client.settle()
        position = _position(client, mirror, file, language, symbol, timeout)
        raw = client.request('textDocument/definition', position, timeout)
        locations, unmapped = _locations(mirror, raw)
        if include_body:
            for location in locations:
                location['body'] = _body(client, mirror, language, location, timeout)
        status = 'PARTIAL' if unmapped else 'PASS'
        return _result(status, 'definition', file, symbol=symbol, language=language, definitions=locations,
                       reason=f'{len(unmapped)} result(s) outside the mirror' if unmapped else '')
    except LookupError as error:
        return _result('PARTIAL', 'definition', file, symbol=symbol, language=language, reason=str(error), definitions=[])
    except (lsp_overlay.LspError, OSError, ValueError) as error:
        return _result('PARTIAL', 'definition', file, symbol=symbol, language=language, reason=str(error)[:300], definitions=[])
    finally:
        if client:
            client.close()


def references(root, file, symbol, include_declaration=True, timeout=120):
    """Workspace-wide references of an exact symbol in one mirrored file."""
    mirror = mirror_for(root)
    _file(mirror, file)
    language = lsp_overlay.language_of(file)
    if not language:
        return _result('UNAVAILABLE', 'references', file, symbol=symbol, reason='unsupported file language')
    command = lsp_overlay.server_command(language)
    if not command:
        return _result('UNAVAILABLE', 'references', file, symbol=symbol, language=language,
                       reason=f'no {language} language server installed')
    client = None
    try:
        client = lsp_overlay.Client(command, mirror, subprocess.DEVNULL)
        client.settle()
        position = _position(client, mirror, file, language, symbol, timeout)
        raw = client.request('textDocument/references',
                             {**position, 'context': {'includeDeclaration': bool(include_declaration)}}, timeout)
        locations, unmapped = _locations(mirror, raw)
        status = 'PARTIAL' if unmapped else 'PASS'
        return _result(status, 'references', file, symbol=symbol, language=language, references=locations,
                       reason=f'{len(unmapped)} result(s) outside the mirror' if unmapped else '')
    except LookupError as error:
        return _result('PARTIAL', 'references', file, symbol=symbol, language=language, reason=str(error), references=[])
    except (lsp_overlay.LspError, OSError, ValueError) as error:
        return _result('PARTIAL', 'references', file, symbol=symbol, language=language, reason=str(error)[:300], references=[])
    finally:
        if client:
            client.close()


def version():
    """Availability and reported version of every configured language server."""
    servers = {}
    for language in lsp_overlay.LANGUAGES:
        command = lsp_overlay.server_command(language)
        if not command:
            servers[language] = {'available': False, 'reason': 'not on PATH'}
            continue
        try:
            servers[language] = {'available': True, 'command': command, 'version': lsp_overlay.identity(command)}
        except lsp_overlay.LspError as error:
            servers[language] = {'available': False, 'command': command, 'reason': str(error)}
    return {'status': 'PASS' if any(item['available'] for item in servers.values()) else 'UNAVAILABLE',
            'servers': servers,
            'note': 'Only servers already on PATH are used; nothing is downloaded or installed.'}

