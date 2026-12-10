#!/usr/bin/env python3
"""Optional language-server confirmation of the CGC call graph.

CGC resolves calls from syntax. Where a language server for the language is installed, its call hierarchy
answers "who calls what" from types, which fixes the guesses CGC marks as heuristic (same-named functions, for
example ``text.trim()`` bound to an unrelated ``trim()``) and finds calls CGC missed.

* ``extract`` asks the server for the outgoing calls of every function of changed files only (per-file results
  are cached by content hash, so an unchanged file never costs a server request).
* ``apply_edges`` merges the cached results into a copy of the published graph:
  an existing edge the server also reports becomes ``lsp:confirmed``, an edge in a processed file that it does
  not report becomes ``lsp:unconfirmed`` (kept, never deleted), and a call only the server found is added as
  ``lsp:added``. It is plain SQL on the published tables and needs no server, so it is cheap to repeat after
  every index.

Nothing is downloaded or installed here: a server is used only if it is already on PATH or named by
``WORKFLOW_LSP_<LANGUAGE>`` (a command line). A missing or failing server leaves the CGC graph untouched.
"""
from __future__ import annotations

import json
import os
import queue
import re
import shlex
import shutil
import sqlite3
import subprocess
import threading
import tempfile
import time
from pathlib import Path

FUNCTION_KINDS = {6, 9, 12}  # LSP SymbolKind: Method, Constructor, Function
LINE_TOLERANCE = 4           # CGC and servers can disagree on the line of a decorated/multi-line signature
LANGUAGES = {
    'dart': {'extensions': ('.dart',), 'command': ['dart', 'language-server', '--protocol=lsp']},
    'rust': {'extensions': ('.rs',), 'command': ['rust-analyzer']},
    'cpp': {'extensions': ('.c', '.cc', '.cpp', '.cxx', '.h', '.hh', '.hpp', '.hxx'),
            'command': ['clangd', '--background-index', '--log=error']},
    'python': {'extensions': ('.py',), 'command': ['pyright-langserver', '--stdio']},
    'go': {'extensions': ('.go',), 'command': ['gopls']},
    'kotlin': {'extensions': ('.kt', '.kts'), 'command': ['kotlin-lsp', '--stdio']},
    'swift': {'extensions': ('.swift',), 'command': ['sourcekit-lsp']},
    'lua': {'extensions': ('.lua',), 'command': ['lua-language-server']},
    'java': {'extensions': ('.java',), 'command': ['jdtls']},
}
LANGUAGE_ID = {'cpp': 'cpp', 'python': 'python', 'dart': 'dart', 'rust': 'rust', 'go': 'go', 'kotlin': 'kotlin',
               'java': 'java', 'swift': 'swift', 'lua': 'lua'}


class LspError(RuntimeError):
    pass


class ConfigError(ValueError):
    """WORKFLOW_LSP_<LANGUAGE> is set but is not a usable command line."""


def server_command(language, strict=False):
    """Command line of the server for ``language``, or None when it is not installed."""
    override = os.environ.get(f'WORKFLOW_LSP_{language.upper()}')
    try:
        command = shlex.split(override) if override else list(LANGUAGES[language]['command'])
    except ValueError as error:  # an unbalanced quote in the setting
        if strict:
            raise ConfigError(f'WORKFLOW_LSP_{language.upper()} is not a valid command line: {error}') from error
        return None
    return command if command and shutil.which(command[0]) else None


def available():
    return {language: bool(server_command(language)) for language in LANGUAGES}


def language_of(path):
    suffix = Path(path).suffix.lower()
    return next((name for name, spec in LANGUAGES.items() if suffix in spec['extensions']), None)


# ------------------------------------------------------------------ LSP client

class Client:
    """Minimal JSON-RPC client over stdio (one request in flight per call, replies matched by id)."""

    def __init__(self, command, root, log):
        self.root = Path(root).resolve()
        self.process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log,
                                        cwd=self.root, start_new_session=(os.name != 'nt'))
        self.counter, self.waiting, self.notes = 0, {}, queue.Queue()
        self.write_lock = threading.Lock()
        threading.Thread(target=self._read, daemon=True).start()
        capabilities = {'textDocument': {'callHierarchy': {},
                                         'documentSymbol': {'hierarchicalDocumentSymbolSupport': True},
                                         'definition': {}, 'references': {}},
                        'window': {'workDoneProgress': True}, 'workspace': {'workspaceFolders': True}}
        self.request('initialize', {'processId': None, 'rootUri': self.root.as_uri(), 'capabilities': capabilities,
                                    'workspaceFolders': [{'uri': self.root.as_uri(), 'name': 'workspace'}]}, 300)
        self.notify('initialized', {})

    def _read(self):
        stream = self.process.stdout
        while True:
            length = 0
            try:
                while True:
                    line = stream.readline()
                    if not line:
                        return
                    line = line.strip()
                    if not line:
                        break
                    if line.lower().startswith(b'content-length'):
                        length = int(line.split(b':')[1])
                message = json.loads(stream.read(length))
            except (OSError, ValueError):
                return
            if 'id' in message and 'method' not in message:
                waiter = self.waiting.pop(message['id'], None)
                if waiter:
                    waiter[1].append(message)
                    waiter[0].set()
            elif 'id' in message:  # server-to-client request (progress, configuration): acknowledge
                self._send({'jsonrpc': '2.0', 'id': message['id'], 'result': None})
            else:
                self.notes.put(message)

    def _send(self, message):
        body = json.dumps(message).encode()
        with self.write_lock:
            self.process.stdin.write(b'Content-Length: %d\r\n\r\n' % len(body) + body)
            self.process.stdin.flush()

    def request(self, method, params, timeout=120):
        self.counter += 1
        number, event = self.counter, (threading.Event(), [])
        self.waiting[number] = event
        self._send({'jsonrpc': '2.0', 'id': number, 'method': method, 'params': params})
        if not event[0].wait(timeout):
            self.waiting.pop(number, None)
            raise LspError(f'{method} timed out after {timeout}s')
        reply = event[1][0]
        if 'error' in reply:
            raise LspError(f"{method}: {reply['error']}")
        return reply.get('result')

    def notify(self, method, params):
        self._send({'jsonrpc': '2.0', 'method': method, 'params': params})

    def uri(self, relative):
        return (self.root / relative).as_uri()

    def settle(self, quiet=6, cap=600):
        """Wait until the server stops sending notifications (it has finished loading the workspace)."""
        started = time.time()
        while time.time() - started < cap:
            try:
                self.notes.get(timeout=quiet)
            except queue.Empty:
                return
        return

    def close(self):
        try:
            self.request('shutdown', None, 20)
            self.notify('exit', {})
        except (LspError, OSError):
            pass
        try:
            self.process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            self.process.kill()


def functions(symbols, found=None):
    found = [] if found is None else found
    for symbol in symbols or []:
        if symbol.get('kind') in FUNCTION_KINDS:
            found.append(symbol)
        functions(symbol.get('children'), found)
    return found


def relative_uri(root, uri):
    from urllib.parse import unquote, urlparse
    path = Path(unquote(urlparse(uri).path)).resolve()
    try:
        return path.relative_to(Path(root).resolve()).as_posix()
    except ValueError:
        return None


def file_edges(client, root, relative, language):
    """Outgoing calls of every function in one file."""
    text = (Path(root) / relative).read_text(encoding='utf-8', errors='replace')
    client.notify('textDocument/didOpen', {'textDocument': {'uri': client.uri(relative), 'version': 1, 'text': text,
                                                            'languageId': LANGUAGE_ID.get(language, language)}})
    symbols = functions(client.request('textDocument/documentSymbol', {'textDocument': {'uri': client.uri(relative)}}, 180))
    edges = []
    for symbol in symbols:
        start = symbol['selectionRange']['start']
        items = client.request('textDocument/prepareCallHierarchy',
                               {'textDocument': {'uri': client.uri(relative)}, 'position': start}, 90) or []
        for item in items[:1]:
            for call in client.request('callHierarchy/outgoingCalls', {'item': item}, 90) or []:
                target = call['to']
                target_file = relative_uri(root, target['uri'])
                if target_file:
                    edges.append({'from': symbol['name'], 'from_line': start['line'] + 1, 'to_file': target_file,
                                  'to': target['name'], 'to_line': target['selectionRange']['start']['line'] + 1,
                                  'sites': sorted({r['start']['line'] + 1 for r in call.get('fromRanges', [])})})
    client.notify('textDocument/didClose', {'textDocument': {'uri': client.uri(relative)}})
    return edges, len(symbols)


# ------------------------------------------------------------------ cache + extraction

def cache_file(store_dir, language):
    return Path(store_dir) / 'lsp' / f'{language}.json'


def _refuse_links(*paths):
    for path in paths:
        if Path(path).is_symlink():
            raise LspError(f'refusing to follow a symbolic link: {path}')


def _valid_entry(entry):
    """A cache entry written by this module: a hash and a list of call records with the keys the merge reads."""
    if not isinstance(entry, dict) or not isinstance(entry.get('hash'), str) or not isinstance(entry.get('edges'), list):
        return False
    return all(isinstance(e, dict) and isinstance(e.get('from'), str) and isinstance(e.get('to'), str)
               and isinstance(e.get('to_file'), str) and isinstance(e.get('from_line'), int)
               and isinstance(e.get('to_line'), int) for e in entry['edges'])


def load_cache(store_dir, language):
    """The cached results of one language; a missing, unreadable, linked or malformed cache is simply empty."""
    path = cache_file(store_dir, language)
    try:
        _refuse_links(path.parent, path)
        descriptor = os.open(path, os.O_RDONLY | getattr(os, 'O_NOFOLLOW', 0))
        with os.fdopen(descriptor, encoding='utf-8') as handle:
            data = json.load(handle)
    except (OSError, ValueError, LspError):
        return {'files': {}}
    if not isinstance(data, dict) or not isinstance(data.get('files'), dict):
        return {'files': {}}
    data['files'] = {rel: entry for rel, entry in data['files'].items() if isinstance(rel, str) and _valid_entry(entry)}
    return data


def save_cache(store_dir, language, data):
    path = cache_file(store_dir, language)
    _refuse_links(Path(store_dir), path.parent, path)
    path.parent.mkdir(parents=True, exist_ok=True)
    descriptor, name = tempfile.mkstemp(prefix=f'{language}.', suffix='.tmp', dir=path.parent)  # unique, created exclusively
    try:
        with os.fdopen(descriptor, 'w', encoding='utf-8') as handle:
            json.dump(data, handle)
        os.replace(name, path)
    except BaseException:
        try:
            os.unlink(name)
        except OSError:
            pass
        raise


def identity(command):
    """Who produced a result: the command and its reported version. A different server invalidates the cache."""
    try:
        done = subprocess.run([command[0], '--version'], capture_output=True, text=True, timeout=10)
        text = (done.stdout or done.stderr).strip()
        if done.returncode != 0 or not text:
            raise LspError(f'{command[0]} --version failed (exit {done.returncode}) or printed nothing')
        version = text.splitlines()[:1]
    except LspError:
        raise
    except (OSError, ValueError, subprocess.SubprocessError) as error:  # ValueError: undecodable output
        raise LspError(f'cannot read the version of {command[0]}: {error}'[:200]) from error  # not the same as "changed"
    return ' '.join([*command, *version])[:300]


def _save(store_dir, language, cache, report):
    try:
        save_cache(store_dir, language, cache)
    except (OSError, LspError) as error:
        report['errors'].append(f'cache not saved: {error}'[:200])
        report['status'] = 'failed'


def _dependencies(root, relative, language, known):
    """Local import dependencies whose content can change an unchanged file's semantic answers."""
    text = (Path(root) / relative).read_text(encoding='utf-8', errors='replace')
    found = set()
    if language == 'dart':
        for value in re.findall(r"^\s*import\s+['\"]([^'\"]+)", text, re.M):
            if value.startswith('package:'):
                package = value.split(':', 1)[1]
                if '/' in package:
                    found.add('lib/' + package.split('/', 1)[1])
            elif not value.startswith('dart:'):
                found.add(value)
    elif language == 'python':
        for value in re.findall(r'^\s*from\s+(\.+)([\w.]*)\s+import', text, re.M):
            depth, module = len(value[0]), value[1].replace('.', '/')
            base = Path(relative).parent
            for _ in range(max(0, depth - 1)):
                base = base.parent
            found.add(str((base / (module + '.py')) if module else (base / '__init__.py')))
        for value in re.findall(r'^\s*from\s+([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)\s+import', text, re.M):
            found.add(str(Path(relative).parent / (value.replace('.', '/') + '.py')))
    elif language in ('c', 'cpp'):
        for value in re.findall(r'^\s*#\s*include\s+"([^"]+)"', text, re.M):
            found.add(str(Path(relative).parent / value))
    elif language == 'rust':
        for value in re.findall(r'^\s*(?:pub\s+)?mod\s+(\w+)\s*;', text, re.M):
            base = Path(relative).parent
            found.add(str(base / (value + '.rs')))
            found.add(str(base / value / 'mod.rs'))
    result = {}
    for value in found:
        path = Path(value).as_posix()
        while '/./' in path:
            path = path.replace('/./', '/')
        if path.startswith('./'):
            path = path[2:]
        if path in known:
            result[path] = known[path]
    return result


def extract(root, store_dir, language, hashes, budget=3000, log_path=None):
    """Refresh the cached call hierarchy of ``language`` files; only files whose hash changed hit the server.

    ``hashes`` maps repository-relative path -> content hash for the files in scope. Returns a report."""
    command = server_command(language)
    if not command:
        return {'language': language, 'status': 'unavailable', 'reason': f'no {language} language server installed'}
    wanted = {rel: digest for rel, digest in hashes.items() if language_of(rel) == language}
    try:
        who = identity(command)
    except LspError as error:
        return {'language': language, 'status': 'failed', 'reason': str(error), 'errors': [str(error)]}
    cache = load_cache(store_dir, language)
    if cache.get('server') != who:  # another server or version: its answers are not reusable
        cache = {'files': {}}
    cache['files'] = {rel: entry for rel, entry in cache['files'].items() if rel in wanted}  # dropped files go away
    todo = []
    for rel, digest in sorted(wanted.items()):
        entry = cache['files'].get(rel, {})
        stale = entry.get('hash') != digest
        if not stale:
            stale = any(hashes.get(dep) != dep_hash for dep, dep_hash in (entry.get('deps') or {}).items())
        if stale:
            todo.append(rel)
    report = {'language': language, 'status': 'complete', 'files': len(wanted), 'extracted': 0, 'cached': len(wanted) - len(todo),
              'errors': []}
    if not todo:
        _save(store_dir, language, cache, report)
        return report
    log = subprocess.DEVNULL
    if log_path:
        try:
            _refuse_links(log_path)
            log = os.fdopen(os.open(log_path, os.O_WRONLY | os.O_APPEND | os.O_CREAT | getattr(os, 'O_NOFOLLOW', 0), 0o600), 'ab')
        except (OSError, LspError):
            log = subprocess.DEVNULL
    started, client = time.time(), None
    try:
        client = Client(command, root, log)
        client.settle()
        for relative in todo:
            if time.time() - started > budget:
                report['status'] = 'partial'
                report['errors'].append(f'time budget of {budget}s reached')
                break
            try:
                edges, count = file_edges(client, root, relative, language)
                cache['files'][relative] = {'hash': wanted[relative], 'symbols': count, 'edges': edges,
                                            'deps': _dependencies(root, relative, language, wanted)}
                report['extracted'] += 1
            except (LspError, OSError) as error:
                report['errors'].append(f'{relative}: {error}'[:200])
                cache['files'].pop(relative, None)
    except (LspError, OSError) as error:
        report.update(status='failed', reason=str(error)[:300])
    finally:
        if client:
            client.close()
        if log is not subprocess.DEVNULL:
            log.close()
    if report['errors'] and report['status'] == 'complete':
        report['status'] = 'partial'
    cache['server'] = who
    _save(store_dir, language, cache, report)
    report['seconds'] = round(time.time() - started, 1)
    return report


# ------------------------------------------------------------------ merge into the graph

def _index_functions(connection, prefix):
    """{relative path: {name: [(line, node id)]}} of the Function nodes."""
    found = {}
    for node_id, name, path, line in connection.execute(
            "SELECT id,name,path,line_number FROM nodes WHERE label='Function'"):
        path = (path or '').replace('\\', '/')
        relative = path[len(prefix):] if path.startswith(prefix) else path
        found.setdefault(relative, {}).setdefault(name, []).append((line or 0, node_id))
    return found


def _match(index, relative, name, line):
    best = None
    for candidate_line, node_id in index.get(relative, {}).get(name, ()):
        distance = abs(candidate_line - line)
        if distance <= LINE_TOLERANCE and (best is None or distance < best[0]):
            best = (distance, node_id)
    return best[1] if best else None


def strip_edges(database, mirror, languages=None):
    """Undo the overlay marks in ``database`` (a private copy), for ``languages`` only (default: all): added calls
    go, CGC's own edges get their method back. A mark belongs to the language of its caller's file."""
    prefix = Path(mirror).as_posix().rstrip('/') + '/'
    connection = sqlite3.connect(database)
    try:
        language_of_node = {}
        for node_id, path in connection.execute("SELECT id,path FROM nodes WHERE label='Function'"):
            language_of_node[node_id] = language_of((path or '').replace('\\', '/'))
        rows = connection.execute("SELECT id,src,props FROM rels WHERE type IN ('CALLS','HEURISTIC_CALLS')").fetchall()
        for rid, src, props in rows:
            if languages is not None and language_of_node.get(src) not in languages:
                continue
            data = json.loads(props or '{}')
            if data.get('source') == 'lsp':
                connection.execute('DELETE FROM rels WHERE id=?', (rid,))
            elif str(data.get('resolution_method', '')).startswith('lsp:'):
                original = data.pop('cgc_method', '')
                if original:
                    data['resolution_method'] = original
                else:
                    data.pop('resolution_method', None)
                connection.execute('UPDATE rels SET props=? WHERE id=?', (json.dumps(data, sort_keys=True), rid))
        connection.commit()
    finally:
        connection.close()


def apply_edges(database, mirror, stores):
    """Merge cached call hierarchies into ``database`` (a private copy of the published graph), in place.

    ``stores`` maps language -> cache dict from :func:`load_cache`. Returns counts per language."""
    prefix = Path(mirror).as_posix().rstrip('/') + '/'
    connection = sqlite3.connect(database)
    report = {}
    try:
        index = _index_functions(connection, prefix)
        paths = {}
        for node_id, path in connection.execute("SELECT id,path FROM nodes WHERE label='Function'"):
            path = (path or '').replace('\\', '/')
            paths[node_id] = path[len(prefix):] if path.startswith(prefix) else path
        next_id = max(connection.execute('SELECT max(id) FROM nodes').fetchone()[0] or 0,
                      connection.execute('SELECT max(id) FROM rels').fetchone()[0] or 0) + 1
        existing = {}
        for rid, src, dst, kind, props in connection.execute(
                "SELECT id,src,dst,type,props FROM rels WHERE type IN ('CALLS','HEURISTIC_CALLS')"):
            existing.setdefault((src, dst), []).append((rid, kind, json.loads(props or '{}')))
        for language, cache in stores.items():
            counts = {'confirmed': 0, 'unconfirmed': 0, 'added': 0, 'removed': 0, 'unmatched': 0}
            processed = {rel for rel in cache.get('files', {}) if rel in index}
            reported = {}
            for rel, entry in cache.get('files', {}).items():
                for edge in entry.get('edges', []):
                    caller = _match(index, rel, edge['from'], edge['from_line'])
                    callee = _match(index, edge['to_file'], edge['to'], edge['to_line'])
                    if caller is None or callee is None:
                        counts['unmatched'] += 1
                        continue
                    if caller != callee:
                        reported.setdefault((caller, callee), edge)
            for (src, dst), rows in sorted(existing.items()):
                if paths.get(src) not in processed or dst not in paths:
                    continue
                for rid, kind, props in rows:
                    method = props.get('resolution_method') or ''
                    if props.get('source') == 'lsp':
                        if (src, dst) not in reported:
                            connection.execute('DELETE FROM rels WHERE id=?', (rid,))
                            counts['removed'] += 1
                        continue
                    state = 'lsp:confirmed' if (src, dst) in reported else 'lsp:unconfirmed'
                    if method != state:
                        props.setdefault('cgc_method', method)  # what CGC said, so the marks can be removed again
                        props['resolution_method'] = state
                        connection.execute('UPDATE rels SET props=? WHERE id=?', (json.dumps(props, sort_keys=True), rid))
                    counts['confirmed' if state == 'lsp:confirmed' else 'unconfirmed'] += 1
            for (src, dst), edge in sorted(reported.items()):
                if (src, dst) in existing:  # CGC already has this edge (now marked) or a previous run added it
                    continue
                site = (edge.get('sites') or [edge['from_line']])[0]
                props = {'args': [], 'args_key': '[]', 'called_name': edge['to'], 'confidence': 1.0,
                         'confidence_label': 'EXTRACTED', 'full_call_name': edge['to'], 'line_number': site,
                         'resolution_method': 'lsp:added', 'resolution_tier': 0, 'source': 'lsp'}
                connection.execute('INSERT INTO rels VALUES (?,?,?,?,?)',
                                   (next_id, 'CALLS', src, dst, json.dumps(props, sort_keys=True)))
                existing.setdefault((src, dst), []).append((next_id, 'CALLS', props))
                next_id += 1
                counts['added'] += 1
            report[language] = counts
        connection.commit()
    finally:
        connection.close()
    return report
