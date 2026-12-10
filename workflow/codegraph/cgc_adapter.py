#!/usr/bin/env python3
"""CodeGraphContext (CGC) adapter: staged, atomically published SQLite graph.

CGC 0.6.13 runs unchanged inside a workflow-owned virtual environment. The workflow
SQLite engine (cgc_sqlite) answers CGC's embedded-database calls, and the verified
speedups/process-pool parsing (cgc_compat) are on by default. The application tree is
never written: only a private hard-linked mirror of the requested files is indexed.

Safety rules:
* a graph is built in a staging directory and published with one atomic rename;
* if indexing fails, times out or is interrupted, the previous valid graph is kept
  and reported stale (state.json records the failed attempt);
* everything lives under .work/ (Git-ignored), so graph artifacts never reach audits,
  task diffs or commits.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import re
import os
import shutil
import signal
import sqlite3
import subprocess
import sys
import time
import uuid
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath

PACKAGE = 'codegraphcontext'
PINNED = '0.6.13'
SCHEMA = 2
HERE = Path(__file__).resolve().parent
# CGC log lines meaning data was skipped although CGC carried on; any blocks publication.
WRITE_FAILURES = (
    'An error occurred during re-indexing', 'Failed to build graph', 'Error indexing file',
    'Failed to write ', 'could not be written to the graph', 'Build graph failed',
    'Mapper parsing failed', 'Post-resolution failed', 'compatibility guard',
    'Failed to persist call relationships', 'DDL failed', 'Schema creation warning',
)


class GraphError(RuntimeError):
    """Indexing or reading the graph failed; the last valid graph (if any) is untouched."""


# ---------------------------------------------------------------- locations

def repository_root():
    return HERE.parents[1]


def confined(root, relative):
    """Create and return a managed output directory; refuse symlinks anywhere on the path or an escape from root."""
    root = Path(root).resolve()
    current = root
    for part in PurePosixPath(relative).parts:
        current = current / part
        if current.is_symlink():
            raise GraphError(f'managed output path must not contain symlinks: {relative}')
        current.mkdir(exist_ok=True)
    if not current.resolve().is_relative_to(root):
        raise GraphError(f'managed output path escapes the repository: {relative}')
    return current


def store_dir(root):
    return Path(os.environ['CGC_STORE']) if os.environ.get('CGC_STORE') else confined(root, 'workflow/runtime/codegraph/cgc')


def python_path(root):
    """Managed interpreter holding CGC; CGC_PYTHON overrides (tests, CI)."""
    if os.environ.get('CGC_PYTHON'):
        return Path(os.environ['CGC_PYTHON'])
    return root / 'workflow/runtime/venv' / ('Scripts/python.exe' if os.name == 'nt' else 'bin/python')


def parser_cache(root):
    """Workflow-local tree-sitter parser cache; CGC_PARSER_CACHE shares one across checkouts (tests, CI)."""
    return Path(os.environ.get('CGC_PARSER_CACHE') or root / 'workflow/runtime/parsers')


def safe_relative(value):
    if not isinstance(value, str) or not value or '\\' in value:
        raise ValueError('invalid corpus path')
    path = PurePosixPath(value)
    if (not path.parts or ':' in value or path.as_posix() != value or path.is_absolute()
            or '..' in path.parts or path.parts[0] in ('.git', '.work')):
        raise ValueError(f'unsafe corpus path: {value}')
    return path


def now():
    return datetime.now(timezone.utc).isoformat(timespec='seconds')


def refuse_symlink(*paths):
    """Managed output files must not be (or sit under) symlinks, or a write would land outside the store."""
    for path in paths:
        if Path(path).is_symlink():
            raise GraphError(f'managed output must not be a symlink: {path}')


def write_managed(path, text):
    """Write a managed output file through a unique temporary name; a symlink at the target is refused."""
    path = Path(path)
    temporary = path.with_name(f'{path.name}.{os.getpid()}.{uuid.uuid4().hex[:8]}.tmp')
    refuse_symlink(path.parent, path, temporary)
    try:
        temporary.write_text(text, encoding='utf-8')
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f'{path.name}.{os.getpid()}.tmp')
    refuse_symlink(path.parent, path, temporary)
    temporary.write_text(json.dumps(data, indent=2))
    os.replace(temporary, path)


def read_json(path):
    path = Path(path)
    if path.is_symlink() or path.parent.is_symlink():
        return {}  # managed files are never read through a symlink
    try:
        return json.loads(path.read_text(encoding='utf-8'))
    except (OSError, ValueError):
        return {}


# ---------------------------------------------------------------- availability

def version(root=None):
    """Installed CGC version in the managed interpreter; never installs anything."""
    root = root or repository_root()
    info = {'schema': SCHEMA, 'package': PACKAGE, 'pinned': PINNED}
    python = python_path(root)
    if not python.is_file():
        return {**info, 'available': False, 'reason': f'CGC interpreter missing: {python}; run setup'}
    try:
        done = subprocess.run([str(python), '-I', '-c',
                               'import importlib.metadata as m; print(m.version("codegraphcontext"))'],
                              capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired) as error:
        return {**info, 'available': False, 'reason': str(error)}
    installed = done.stdout.strip()
    if done.returncode or installed != PINNED:
        return {**info, 'available': False, 'version': installed or None,
                'reason': f'codegraphcontext {installed or "missing"} installed; {PINNED} is pinned; run setup'}
    return {**info, 'available': True, 'version': installed}


def compatibility(root=None):
    """Whether the installed CGC matches the verified source fingerprints the speedups rely on."""
    root = root or repository_root()
    code = ("import importlib.util as u, json; "
            f"s = u.spec_from_file_location('wfc', {str(HERE / 'cgc_compat.py')!r}); m = u.module_from_spec(s); "
            "s.loader.exec_module(m); print(json.dumps(m.check()))")
    try:
        done = subprocess.run([str(python_path(root)), '-I', '-c', code], capture_output=True, text=True, timeout=120)
        if done.returncode:
            return {'compatible': False, 'reasons': [done.stderr.strip()[-300:] or 'check failed']}
        return json.loads(done.stdout.strip().splitlines()[-1])
    except (OSError, subprocess.TimeoutExpired, ValueError, IndexError) as error:
        return {'compatible': False, 'reasons': [f'check could not run: {error}']}


def adapter_version():
    """Identity of the graph code: a change invalidates the no-change fast path."""
    digest = hashlib.sha256()
    for name in ('cgc_adapter.py', 'cgc_sqlite.py', 'cgc_compat.py', 'cgc_speedups.py', 'cgc_parallel.py'):
        digest.update((HERE / name).read_bytes())
    return digest.hexdigest()[:16]


# ---------------------------------------------------------------- parsers (offline after one prefetch)

EXTENSION_LANGUAGES = {'.dart': ('dart',), '.kt': ('kotlin',), '.kts': ('kotlin',), '.java': ('java',), '.rs': ('rust',),
                       '.c': ('c',), '.h': ('c', 'cpp'), '.cc': ('cpp',), '.cpp': ('cpp',), '.cxx': ('cpp',), '.hpp': ('cpp',),
                       '.py': ('python',), '.js': ('javascript',), '.jsx': ('javascript',), '.ts': ('typescript',),
                       '.tsx': ('tsx',), '.swift': ('swift',), '.lua': ('lua',)}
PARSER_LANGUAGES = tuple(sorted({name for names in EXTENSION_LANGUAGES.values() for name in names}))


def needed_languages(paths):
    return {name for rel in paths for name in EXTENSION_LANGUAGES.get(PurePosixPath(rel).suffix, ())}


def parser_environment(root):
    return {**os.environ, 'TREE_SITTER_LANGUAGE_PACK_CACHE_DIR': str(parser_cache(root))}


def cached_languages(root):
    """Parsers already in the local cache (usable offline)."""
    code = 'import json, tree_sitter_language_pack as t; print(json.dumps(sorted(t.downloaded_languages())))'
    try:
        done = subprocess.run([str(python_path(root)), '-I', '-c', code], capture_output=True, text=True,
                              env=parser_environment(root), timeout=120)
        return set(json.loads(done.stdout.strip().splitlines()[-1])) if done.returncode == 0 else set()
    except (OSError, subprocess.TimeoutExpired, ValueError, IndexError):
        return set()


def prefetch(root, languages=PARSER_LANGUAGES):
    """Download missing parsers into the workflow cache (the only network use after setup)."""
    parser_cache(root).mkdir(parents=True, exist_ok=True)
    missing = sorted(set(languages) - cached_languages(root))
    failed = []
    for name in missing:
        code = f'import tree_sitter_language_pack as t; t.download([{name!r}])'
        done = subprocess.run([str(python_path(root)), '-I', '-c', code], capture_output=True, text=True,
                              env=parser_environment(root), timeout=300)
        if done.returncode:
            failed.append(name)
    return {'cache': str(parser_cache(root)), 'downloaded': [n for n in missing if n not in failed], 'failed': failed,
            'ready': not failed}


def ensure_parsers(root, paths):
    """Fail early and clearly when a needed parser is not cached. Indexing never downloads on its own:
    the one download happens in `work.py setup` (set CGC_ALLOW_PARSER_DOWNLOAD=1 to allow it while indexing)."""
    needed = needed_languages(paths)
    missing = needed - cached_languages(root)
    if missing and os.environ.get('CGC_ALLOW_PARSER_DOWNLOAD') == '1':
        prefetch(root, sorted(missing))
        missing = needed - cached_languages(root)
    if missing:
        raise GraphError(f'parsers not cached for {", ".join(sorted(missing))}: run `python workflow/cli.py setup` once '
                         'with network access (indexing then works offline)')


# ---------------------------------------------------------------- mirror

def file_hash(path):
    digest = hashlib.sha256()
    with path.open('rb') as handle:
        for block in iter(lambda: handle.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def scope_hashes(root, paths):
    """Content hash of every requested file; the scope key and incremental updates are both built from it."""
    return {rel: file_hash(root / rel) for rel in paths}


def scope_key(root, paths, settings, hashes=None):
    """Content and configuration that decide what the graph holds."""
    hashes = hashes if hashes is not None else scope_hashes(root, paths)
    digest = hashlib.sha256()
    digest.update(json.dumps([PINNED, adapter_version(), settings], sort_keys=True).encode())
    for rel in paths:
        digest.update(rel.encode() + b'\0' + hashes[rel].encode() + b'\0')
    return digest.hexdigest()[:24]


def build_mirror(root, mirror, paths):
    """Hard-link (or copy) the requested files; CGC then never touches the application tree."""
    refuse_symlink(mirror.parent, mirror)
    if mirror.exists():
        shutil.rmtree(mirror)
    mirror.mkdir(parents=True)
    for rel in paths:
        safe_relative(rel)
        source, target = root / rel, mirror / rel
        if source.is_symlink() or not source.resolve().is_relative_to(root.resolve()):
            raise ValueError(f'symlink/outside-root input: {rel}')
        target.parent.mkdir(parents=True, exist_ok=True)
        try:
            os.link(source, target)
        except OSError:
            shutil.copy2(source, target)
    # The file set is already decided; CGC must not re-apply .gitignore or its own defaults.
    for ignore in list(mirror.rglob('.gitignore')) + list(mirror.rglob('.cgcignore')):
        ignore.unlink()


def launcher(workers, optimize, cache_path, update=None):
    """Code run by the managed interpreter: register the engine, install speedups, run CGC.

    ``update`` = (mirror, changed paths, report file) runs the incremental updater instead of the CGC CLI."""
    def load(name, alias):
        return (f"_s = _u.spec_from_file_location('{alias}', {str(HERE / name)!r}); "
                f"{alias} = _u.module_from_spec(_s); _s.loader.exec_module({alias}); ")
    code = 'import logging, os, sys, importlib.util as _u; '
    # If the adapter process dies, kill this whole group instead of finishing into a staging
    # directory a later run may already be using.
    code += ("import threading as _t, time as _tm, signal as _sg; _pp = os.getppid(); "
             "_t.Thread(target=lambda: [(_tm.sleep(1), os.getppid() != _pp and os.killpg(0, _sg.SIGKILL)) "
             "for _ in iter(int, 1)], daemon=True).start() if os.name != 'nt' else None; ")
    code += load('cgc_compat.py', '_wfc') + '_wfc.register_engine(); '
    code += ("from codegraphcontext.cli.main import app; "
             "logging.getLogger('codegraphcontext').setLevel(logging.INFO); ")
    code += f"_wfc.install(optimize={bool(optimize)}, workers={int(workers)}, parse_cache={str(cache_path)!r}); "
    if update:
        mirror, changed, report = update
        return (code + load('cgc_incremental.py', '_wfi') +
                f"sys.exit(_wfi.run({str(mirror)!r}, {list(changed)!r}, {str(report)!r}, _wfc._STATUS))")
    return code + "sys.argv[0] = 'codegraphcontext'; app()"


def kill_group(process):
    if os.name != 'nt':
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            pass
    elif process.poll() is None:
        process.kill()
    try:
        process.wait(timeout=30)
    except subprocess.TimeoutExpired:
        pass


def workers():
    raw = os.environ.get('CGC_WORKERS', 'auto')
    try:
        return max(1, min(16, int(raw)))
    except ValueError:
        sys.path.insert(0, str(HERE))
        try:
            import cgc_parallel
            return cgc_parallel.default_workers()
        finally:
            sys.path.pop(0)


def optimize_enabled():
    return os.environ.get('CGC_OPTIMIZE', '1') != '0'


# ---------------------------------------------------------------- publication

GENERATION_DB = re.compile(r'db/graph-([0-9a-f]{12})\.sqlite')
GENERATION_MANIFEST = re.compile(r'manifest-([0-9a-f]{12})\.json')


def valid_pointer(data):
    """The pointer dict when it is an object whose database and manifest belong to one generation, else None."""
    if not isinstance(data, dict):
        return None
    database, description = data.get('db'), data.get('manifest')
    if not (isinstance(database, str) and isinstance(description, str)):
        return None
    a, b = GENERATION_DB.fullmatch(database), GENERATION_MANIFEST.fullmatch(description)
    if not (a and b and a.group(1) == b.group(1)):
        return None
    return {'db': database, 'manifest': description, 'generation': a.group(1)}


class Store:
    """One graph per checkout: mirror, staging, published db, manifest and last-attempt state."""

    def __init__(self, root):
        self.root = Path(root).resolve()
        self.dir = store_dir(self.root)
        self.mirror = self.dir / 'mirror'
        self.staging = self.dir / 'staging'
        self.pointer = self.dir / 'current.json'
        self.state_path = self.dir / 'state.json'
        self.log = self.dir / 'index.log'
        self.home = self.dir / 'home'

    def snapshot(self, pointer=None):
        """(database path, manifest path) of ONE published version, from a single read of ``current.json``.

        The pointer must be an object naming this store's own ``db/graph-<gen>.sqlite`` and ``manifest-<gen>.json`` of
        the SAME generation; anything else is ignored, so a damaged or planted pointer can never make a reader open
        another path or pair a database with another version's description."""
        found = valid_pointer(read_json(self.pointer) if pointer is None else pointer)
        if not found:
            return self.dir / 'db/graph.sqlite', self.dir / 'manifest.json'
        return self.dir / found['db'], self.dir / found['manifest']

    def view(self):
        """One consistent read of the published graph: pointer, manifest and last-attempt state belong together.

        The pointer is read before and after the other files; if it moved, the whole read is repeated."""
        stable = False
        for _ in range(5):
            first = read_json(self.pointer)
            database, description = self.snapshot(first)
            manifest = read_json(description) or None
            state = self.state()
            if read_json(self.pointer) == first:
                stable = True
                break
        return {'generation': (valid_pointer(first) or {}).get('generation'), 'database': database,
                'manifest': manifest, 'state': state, 'stable': stable}

    def generation(self):
        return (valid_pointer(read_json(self.pointer)) or {}).get('generation')

    @property
    def db(self):
        return self.snapshot()[0]

    @property
    def manifest_path(self):
        return self.snapshot()[1]

    def manifest(self):
        return read_json(self.snapshot()[1]) or None

    def state(self):
        if not self.state_path.exists():
            return {'status': 'complete' if self.manifest_path.exists() else 'missing'}
        return read_json(self.state_path) or {'status': 'corrupt'}

    def set_state(self, status, **data):
        write_json(self.state_path, {'status': status, 'at': now(), **data})

    @contextmanager
    def lock(self):
        """One build per checkout: concurrent runs would share the mirror and staging area."""
        self.dir.mkdir(parents=True, exist_ok=True)
        try:
            import fcntl
        except ImportError:
            yield
            return
        refuse_symlink(self.dir / 'index.lock')
        with (self.dir / 'index.lock').open('w') as handle:
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError:
                raise GraphError('another graph index is running for this checkout')
            try:
                yield
            finally:
                fcntl.flock(handle, fcntl.LOCK_UN)

    def stale(self, paths, key=None, view=None):
        """(is_stale, reason) of the published graph against the requested inputs."""
        view = view or self.view()
        manifest, state = view['manifest'], view['state']
        if not manifest or not view['database'].exists():
            return True, 'graph index missing'
        if not view.get('stable', True) or (state.get('generation') and state['generation'] != view['generation']):
            return True, 'graph was republished while this was read; run it again'
        if state.get('status') not in ('complete',):
            return True, f"last index attempt {state.get('status')}: {state.get('reason', 'see index.log')}"
        key = key or scope_key(self.root, paths, manifest.get('settings', {}))
        if manifest.get('scope_key') != key:
            return True, 'sources, graph tools or settings changed since the graph was built'
        return False, ''


def validate_staging(store, database, adapter, output):
    """Open the staged graph read-only; it must be complete and consistent before publication."""
    problems, counts = [], {}
    if not database.exists():
        return {'ok': False, 'problems': ['staged database missing'], 'counts': {}}
    markers = [m for m in WRITE_FAILURES if m in output]
    if markers:
        line = next((ln for ln in output.splitlines() if markers[0] in ln), '')
        problems.append(f'CGC skipped data ({", ".join(markers)}): {line.strip()[:200]}')
    if not adapter:
        problems.append('adapter status missing (indexing process did not exit cleanly)')
    errors = (adapter or {}).get('engine_errors') or {}
    if errors.get('count'):
        problems.append(f"{errors['count']} engine error(s) during indexing")
    if adapter and not adapter.get('engine_saves'):
        problems.append('engine did not persist the graph')
    if (adapter or {}).get('engine_unsupported'):
        problems.append(f"{len(adapter['engine_unsupported'])} CGC query shape(s) unsupported by the engine")
    parallel = (adapter or {}).get('parallel') or {}
    if parallel.get('infra_errors'):
        problems.append(f"{parallel['infra_errors']} parse infrastructure error(s)")
    try:
        connection = sqlite3.connect(f'file:{database}?mode=ro', uri=True)
        try:
            if connection.execute('PRAGMA integrity_check').fetchone()[0] != 'ok':
                problems.append('SQLite integrity_check failed')
            for label in ('File', 'Function', 'Class'):
                counts[label] = connection.execute('SELECT count(*) FROM nodes WHERE label=?', (label,)).fetchone()[0]
            for relation in ('CALLS', 'CONTAINS'):
                counts[relation] = connection.execute('SELECT count(*) FROM rels WHERE type=?', (relation,)).fetchone()[0]
        finally:
            connection.close()
    except sqlite3.Error as error:
        problems.append(f'staged database unreadable: {error}')
    mirrored = sum(1 for p in store.mirror.rglob('*') if p.is_file()) if store.mirror.exists() else 0
    if mirrored and counts.get('File', 0) == 0:
        problems.append('no File nodes although the mirror has indexable files')
    return {'ok': not problems, 'problems': problems, 'counts': counts}


RETAIN_SECONDS = 600


def publish(store, staged, manifest):
    """Publish database and manifest as one version: both are written under new names, then ``current.json``
    is switched with one atomic rename. A failure at any earlier step leaves the previous version untouched.
    Returns cleanup warnings (cleanup after the switch is best effort and never fails the publication)."""
    generation = uuid.uuid4().hex[:12]
    previous = valid_pointer(read_json(store.pointer)) or {'db': 'db/graph.sqlite', 'manifest': 'manifest.json'}
    database, description = f'db/graph-{generation}.sqlite', f'manifest-{generation}.json'
    (store.dir / 'db').mkdir(parents=True, exist_ok=True)
    refuse_symlink(store.dir / 'db')
    os.replace(staged, store.dir / database)
    try:
        manifest['generation'] = generation
        write_json(store.dir / description, manifest)
        write_json(store.pointer, {'db': database, 'manifest': description, 'generation': generation})
    except BaseException:
        (store.dir / database).unlink(missing_ok=True)
        (store.dir / description).unlink(missing_ok=True)
        raise
    # The retention clock starts when a version is REPLACED (not when it was written).
    for name in (previous['db'], previous['manifest']):
        target = store.dir / name
        try:
            if not target.is_symlink():  # never touch a file outside the store through a link
                os.utime(target, follow_symlinks=False)  # and not through one that appears between check and call
        except (OSError, NotImplementedError):
            pass
    # Keep the current and previous versions and anything younger than RETAIN_SECONDS: a reader that picked a
    # version just before one or two switches can still finish (readers also re-read when a version vanishes).
    keep = {database, description, previous['db'], previous['manifest']}
    problems, cutoff = [], time.time() - RETAIN_SECONDS
    for old in [*(store.dir / 'db').glob('graph*'), *store.dir.glob('manifest*.json')]:
        try:
            if old.relative_to(store.dir).as_posix() not in keep and old.stat().st_mtime < cutoff:
                old.unlink(missing_ok=True)
        except OSError as error:
            problems.append(f'{old.name}: {error}')
    return problems


def run_indexer(store, root, staged, count, timeout, changed=None):
    """Run CGC in its own process group; returns (exit_code, log_text, adapter_status, seconds)."""
    status_file, parsers = store.staging / 'adapter.json', parser_cache(root)
    parsers.mkdir(parents=True, exist_ok=True)
    store.home.mkdir(parents=True, exist_ok=True)
    pool = workers()
    environment = {**os.environ, 'PARALLEL_WORKERS': str(pool), 'IGNORE_DIRS': '.git', 'HOME': str(store.home),
                   'TREE_SITTER_LANGUAGE_PACK_CACHE_DIR': str(parsers), 'CGC_RUNTIME_DB_TYPE': 'kuzudb',
                   'CGC_RUNTIME_DB_PATH': str(staged), 'WORKFLOW_CGC_ADAPTER_STATUS': str(status_file),
                   'ENABLE_APP_LOGS': 'INFO', 'PYTHONWARNINGS': 'ignore', 'PYTHONUNBUFFERED': '1', 'NO_COLOR': '1'}
    update = (store.mirror, changed, store.staging / 'update.json') if changed is not None else None
    code = launcher(pool, optimize_enabled(), store.dir / 'cache/parse.sqlite', update)
    # Re-include every CGC built-in ignore pattern (build/, dist/ ...): the requested file set decides.
    rules = ("from codegraphcontext.tools.indexing.constants import DEFAULT_IGNORE_PATTERNS as _D; "
             f"_r = ''.join('!' + p.strip() + chr(10) for p in _D if p.strip() and p.strip() != '.git/') + '.git/' + chr(10); "
             f"open({str(store.mirror / '.cgcignore')!r}, 'w').write(_r); "
             f"_g = {str(store.home / '.codegraphcontext/global/.cgcignore')!r}; os.makedirs(os.path.dirname(_g), exist_ok=True); "
             "open(_g, 'w').write(_r); ")
    code = code.replace("sys.argv[0] = 'codegraphcontext'", rules + "sys.argv[0] = 'codegraphcontext'")
    command = [str(python_path(root)), '-c', code, 'index', str(store.mirror), '--no-progress', '--force']
    if update:
        command = [str(python_path(root)), '-c', launcher(pool, optimize_enabled(), store.dir / 'cache/parse.sqlite', update)]
    started = time.time()
    store.log.parent.mkdir(parents=True, exist_ok=True)
    refuse_symlink(store.log.parent, store.log)
    with store.log.open('w', encoding='utf-8') as log:
        log.write(f'# {now()} files={count} workers={pool} optimize={optimize_enabled()} '
                  f'mode={"incremental" if update else "full"}\n')
        log.flush()
        process = subprocess.Popen(command, cwd=str(store.dir), env=environment, stdout=log,
                                   stderr=subprocess.STDOUT, start_new_session=(os.name != 'nt'))
        try:
            code_returned = process.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            kill_group(process)
            raise GraphError(f'CGC indexing timed out after {timeout}s')
        except BaseException:
            kill_group(process)
            raise
        finally:
            kill_group(process)
    output = store.log.read_text(encoding='utf-8', errors='replace')
    return code_returned, output, read_json(status_file), round(time.time() - started, 1)


INCREMENTAL_FILES = 25     # more changed files than this: rebuild
INCREMENTAL_CHAIN = 20     # consecutive incremental updates before a full rebuild bounds any drift
INCREMENTAL_SECONDS = 900


def incremental_plan(seen, hashes, paths, settings, why=None):
    """Changed files when the published graph can be updated in place, else None (full rebuild).

    Allowed only for an unchanged file set, the same CGC/adapter/settings and a few changed files.
    ``why`` (a list) receives the reason a full rebuild was chosen although a graph was published."""
    def no(reason):
        if why is not None:
            why.append(reason)
        return None
    manifest = seen['manifest']
    if not manifest or not seen['database'].exists():
        return None
    if os.environ.get('CGC_INCREMENTAL', '1') == '0':
        return no('in-place update disabled (CGC_INCREMENTAL=0)')
    previous = manifest.get('file_hashes')
    if not isinstance(previous, dict):
        return no('published graph has no file list (built by an older adapter)')
    if seen['state'].get('status') != 'complete':
        return no('previous update did not complete')
    if manifest.get('cgc_version') != PINNED or manifest.get('adapter_version') != adapter_version() \
            or manifest.get('settings') != settings:
        return no('CGC, adapter or settings changed since the published graph')
    if manifest.get('incremental_chain', 0) >= INCREMENTAL_CHAIN:
        return no(f'{INCREMENTAL_CHAIN} in-place updates in a row: rebuilding from scratch')
    if set(previous) != set(paths):
        return no('the set of indexed files changed')
    changed = [rel for rel in paths if previous[rel] != hashes[rel]]
    if not changed:
        return no('no file content changed')
    if len(changed) > min(INCREMENTAL_FILES, max(1, len(paths) // 10)):
        return no(f'{len(changed)} files changed: more than an in-place update handles')
    return changed


def build_staged(store, root, paths, staged, seen, changed, timeout):
    """Run one build into ``staged``; returns (mode, exit code, log, adapter status, seconds, note).

    An in-place update that fails or does not validate falls back to a full rebuild."""
    note = None
    if changed:
        started = time.time()
        try:
            shutil.copy2(seen['database'], staged)
            returned, output, adapter, seconds = run_indexer(store, root, staged, len(paths), min(timeout, INCREMENTAL_SECONDS), changed)
            checked = validate_staging(store, staged, adapter, output) if not returned else {'ok': False, 'problems': [f'exit {returned}']}
            before = (seen['manifest'].get('validation') or {}).get('counts', {})
            if checked['ok'] and checked['counts'].get('File') != before.get('File'):
                checked = {'ok': False, 'problems': ['file count changed during an in-place update']}
            if checked['ok']:
                return 'incremental', returned, output, adapter, round(time.time() - started, 1), None
            note = '; '.join(checked['problems'])[:300]
        except (GraphError, OSError) as error:
            note = f'in-place update failed: {error}'[:300]
        shutil.rmtree(store.staging, ignore_errors=True)
        store.staging.mkdir(parents=True)
    returned, output, adapter, seconds = run_indexer(store, root, staged, len(paths), timeout)
    return 'full', returned, output, adapter, seconds, note


def missing_reference_files(database, mirror, paths):
    """Fail closed if CGC silently skips a requested Swift/Lua source."""
    expected = {p for p in paths if PurePosixPath(p).suffix in ('.swift', '.lua')}
    if not expected:
        return []
    try:
        from contextlib import closing
        with closing(sqlite3.connect(f'file:{database}?mode=ro', uri=True)) as db:
            actual = {to_relative(row[0], mirror) for row in db.execute("SELECT path FROM nodes WHERE label='File'") if row[0]}
    except sqlite3.Error:
        return sorted(expected)
    return sorted(expected - actual)


def index(root, paths, force=False, timeout=3600):
    """Build and publish the graph for ``paths`` (repository-relative); reuse it when unchanged."""
    root = Path(root).resolve()
    paths = sorted(set(paths))
    info = version(root)
    if not info['available']:
        raise GraphError(info['reason'])
    store = Store(root)
    settings = {'optimize': optimize_enabled()}
    with store.lock():
        hashes = scope_hashes(root, paths)
        key = scope_key(root, paths, settings, hashes)
        seen = store.view()
        current = seen['manifest']
        if not force and current and seen['database'].exists() and seen['state'].get('status') == 'complete' \
                and seen['state'].get('generation', seen['generation']) == seen['generation'] \
                and current.get('scope_key') == key:
            needs, warning = overlay_pending(current, store.dir)
            if needs:  # a server was replaced, a setting broke, or a valid cache is not merged yet
                return {**(apply_overlay(store) or current), 'reused': True}
            if warning:
                note_lsp_warning(store, warning)
            return {**current, 'reused': True}
        why = ['full rebuild forced by the caller'] if force and current else []
        changed = None if force else incremental_plan(seen, hashes, paths, settings, why)
        ensure_parsers(root, paths)
        build_mirror(root, store.mirror, paths)
        if store.staging.exists():
            shutil.rmtree(store.staging)
        store.staging.mkdir(parents=True)
        staged = store.staging / 'graph.sqlite'
        store.set_state('building', scope_key=key)
        try:
            mode, returned, output, adapter, seconds, note = build_staged(store, root, paths, staged, seen, changed, timeout)
        except BaseException as error:
            store.set_state('failed', reason=str(error) or type(error).__name__, scope_key=key)
            raise
        tail = '\n'.join(output.splitlines()[-20:])
        if returned:
            store.set_state('failed', reason=f'CGC exit {returned}', scope_key=key)
            raise GraphError(f'CGC indexing failed ({returned}); previous graph kept; log: {store.log}\n{tail}')
        validation = validate_staging(store, staged, adapter, output)
        missing = missing_reference_files(staged, store.mirror, paths)
        if missing:
            validation['ok'] = False
            validation['problems'].append('Swift/Lua files missing from CGC: ' + ', '.join(missing[:20]))
        if key != scope_key(root, paths, settings):
            validation['ok'] = False
            validation['problems'].append('sources changed while indexing; rerun')
        if not validation['ok']:
            store.set_state('failed', reason='staging validation failed', validation=validation, scope_key=key)
            raise GraphError('staged graph failed validation; previous graph kept: ' + '; '.join(validation['problems']))
        manifest = {'schema': SCHEMA, 'cgc_version': PINNED, 'adapter_version': adapter_version(),
                    'backend': 'workflow-sqlite', 'scope_key': key, 'settings': settings, 'indexed_at': now(),
                    'elapsed_seconds': seconds, 'files': len(paths), 'validation': validation,
                    'file_hashes': hashes, 'mode': mode,
                    'incremental_chain': (current or {}).get('incremental_chain', 0) + 1 if mode == 'incremental' else 0,
                    'writer': {'installed': adapter.get('installed', []), 'fallbacks': adapter.get('fallbacks', []),
                               'parallel': adapter.get('parallel'), 'speedups': adapter.get('speedups')}}
        note = note or (why[0] if why else None)
        if note:
            manifest['incremental_fallback'] = note
        if mode == 'incremental' and (current or {}).get('lsp'):
            try:  # the copied graph carries the previous overlay: publish CGC's own graph, then merge again
                lsp_module().strip_edges(staged, store.mirror)
            except (OSError, sqlite3.Error, ValueError) as error:
                store.set_state('failed', reason=f'could not clear the previous overlay: {error}'[:300], scope_key=key)
                raise GraphError(f'could not clear the previous language-server overlay; previous graph kept: {error}')
        try:
            cleanup = publish(store, staged, manifest)
        except BaseException as error:
            store.set_state('failed', reason=f'publication failed: {error}', scope_key=key)
            raise
        store.set_state('complete', scope_key=key, elapsed_seconds=seconds, generation=store.generation(), **({'cleanup_warnings': cleanup} if cleanup else {}))
        shutil.rmtree(store.staging, ignore_errors=True)
        return apply_overlay(store) or manifest


def status(root, paths=None):
    """Graph freshness without building anything; a failed update reports the kept graph stale."""
    root = Path(root).resolve()
    store = Store(root)
    view = store.view()
    manifest, state = view['manifest'], view['state']
    result = {'available': version(root)['available'], 'index_exists': bool(manifest and view['database'].exists()),
              'last_attempt': state}
    if not result['index_exists']:
        return {**result, 'stale': True, 'stale_reason': 'graph index missing'}
    stale, reason = store.stale(paths if paths is not None else [], view=view)
    if paths is None:
        republished = not view['stable'] or (bool(state.get('generation')) and state['generation'] != view['generation'])
        stale = state.get('status') != 'complete' or republished
        reason = ('graph was republished while this was read; run it again' if republished
                  else 'last index attempt did not complete') if stale else ''
    return {**result, 'stale': stale, 'stale_reason': reason, 'indexed_at': manifest.get('indexed_at'),
            'elapsed_seconds': manifest.get('elapsed_seconds'), 'files': manifest.get('files')}


# ---------------------------------------------------------------- graph -> workflow map

SYMBOLS = {'Function': 'function', 'Class': 'class', 'Interface': 'interface', 'Enum': 'enum', 'Struct': 'struct',
           'Object': 'object', 'Mixin': 'mixin', 'Extension': 'extension', 'Macro': 'macro'}
RELATIONS = {'CALLS': 'calls', 'HEURISTIC_CALLS': 'calls', 'IMPORTS': 'imports', 'INHERITS': 'extends',
             'CONTAINS': 'contains', 'COMPANION_OF': 'companion', 'PART_OF': 'part-of'}
CONFIDENCE = {'EXTRACTED': 'EXTRACTED'}


def to_relative(path, mirror):
    prefix = mirror.as_posix() + '/'
    value = (path or '').replace('\\', '/')
    return value[len(prefix):] if value.startswith(prefix) else value


def load_props(text):
    try:
        return json.loads(text or '{}')
    except ValueError:
        return {}


def read_nodes(connection, mirror, requested):
    """Symbol and file nodes of requested files, keyed by CGC row id."""
    nodes, by_id, seen = [], {}, {}
    query = 'SELECT id,label,name,path,line_number,props FROM nodes WHERE label IN (%s) ORDER BY path,line_number,id'
    labels = ['File', *SYMBOLS]
    for row in connection.execute(query % ','.join('?' * len(labels)), labels):
        rel = to_relative(row[3], mirror)
        if rel not in requested:
            continue
        props = load_props(row[5])
        kind = 'file' if row[1] == 'File' else SYMBOLS[row[1]]
        line = row[4] or 1
        base = f'{rel}#{kind}:{row[2]}:{line}'
        seen[base] = seen.get(base, 0) + 1
        identifier = base if seen[base] == 1 else f'{base}~{seen[base]}'
        language = props.get('lang') or props.get('language')
        node = {'id': identifier, 'label': row[2], 'kind': kind, 'source_file': rel, 'source_location': f'L{line}',
                'end_line': props.get('end_line') or line, 'language': language,
                'qualified_name': '.'.join(p for p in (props.get('class_context'), row[2]) if p)}
        by_id[row[0]] = node
        nodes.append(node)
    return nodes, by_id


def read_edges(connection, by_id):
    """Relationships between kept nodes; a call across languages needs an explicit binding, not a shared name."""
    edges, rejected = [], 0
    placeholders = ','.join('?' * len(RELATIONS))
    for source, target, kind, props_text in connection.execute(
            f'SELECT src,dst,type,props FROM rels WHERE type IN ({placeholders})', list(RELATIONS)):
        a, b = by_id.get(source), by_id.get(target)
        if not a or not b:
            continue
        if kind in ('CALLS', 'HEURISTIC_CALLS') and a['language'] != b['language'] and not (
                {a['language'], b['language']} <= {'c', 'cpp'}):
            rejected += 1
            continue
        props = load_props(props_text)
        method = props.get('resolution_method') or ''
        server = method in ('lsp:confirmed', 'lsp:added')  # the language server agrees (or found it itself)
        extracted = server or (kind not in ('HEURISTIC_CALLS',) and props.get('confidence_label', 'EXTRACTED') == 'EXTRACTED')
        context = 'lsp' if server else 'heuristic' if kind == 'HEURISTIC_CALLS' else props.get('confidence_label')
        if method == 'lsp:unconfirmed' and not server:
            context = f'{context}; language server did not report it'
        edges.append({'source': a['id'], 'target': b['id'], 'relation': RELATIONS[kind], 'source_file': a['source_file'],
                      'source_location': f"L{props.get('line_number') or a['source_location'][1:]}",
                      'confidence': 'EXTRACTED' if extracted else 'INFERRED',
                      'context': context,
                      'evidence': {k: props[k] for k in ('full_call_name', 'resolution_tier', 'confidence') if k in props}})
    return edges, rejected


def read_graph(root, requested, generation=None):
    """(nodes, edges, coverage, rejected, manifest) of the published graph, limited to ``requested`` files.

    ``generation`` pins the version an ``index`` call just returned; if it vanished meanwhile the whole read
    (database AND description) is repeated on the version that is current now."""
    store = Store(root)
    for attempt in (0, 1):
        if generation:
            database = store.dir / f'db/graph-{generation}.sqlite'
            description = store.dir / f'manifest-{generation}.json'
        else:
            view = store.view()
            database = view['database']
            description = store.dir / (f"manifest-{view['generation']}.json" if view['generation'] else 'manifest.json')
        refuse_symlink(store.dir / 'db', database, description)
        try:
            if not database.exists():
                raise GraphError('graph index missing; run an index first')
            manifest = read_json(description) or {}
            connection = sqlite3.connect(f'file:{database}?mode=ro', uri=True)
            try:
                nodes, by_id = read_nodes(connection, store.mirror, set(requested))
                edges, rejected = read_edges(connection, by_id)
            finally:
                connection.close()
            break
        except (GraphError, sqlite3.Error):
            if attempt:
                raise
            generation = None  # the pinned version vanished or broke: use whatever is current now
    files = {n['source_file']: n for n in nodes if n['kind'] == 'file'}
    symbols = {}
    for node in nodes:
        if node['kind'] != 'file':
            symbols[node['source_file']] = symbols.get(node['source_file'], 0) + 1
    coverage = []
    for path in sorted(requested):
        node = files.get(path)
        if node is None:
            coverage.append({'file': path, 'status': 'not-indexed', 'errors': [], 'symbols': 0})
        else:
            coverage.append({'file': path, 'language': node['language'], 'status': 'indexed', 'errors': [],
                             'symbols': symbols.get(path, 0)})
    return nodes, edges, coverage, rejected, manifest


# ---------------------------------------------------------------- language-server overlay (optional)

def lsp_module():
    sys.path.insert(0, str(HERE))
    try:
        import lsp_overlay
        return lsp_overlay
    finally:
        sys.path.pop(0)


def overlay_identities(manifest):
    """{language: server identity} the published graph's overlay was built with."""
    recorded = ((manifest or {}).get('lsp') or {}).get('identities')
    return recorded if isinstance(recorded, dict) else {}


def cache_fingerprint(cache):
    """Digest of the cache entries a merge applies (same server, same file hashes, same edges -> same digest)."""
    blob = json.dumps(cache.get('files') or {}, sort_keys=True, default=str)
    return hashlib.sha256(blob.encode('utf-8', 'replace')).hexdigest()


def overlay_decisions(store_dir, manifest):
    """Per language: what the published overlay needs, judged on its own (one server's trouble never decides for another).

    Returns ({language: (action, identity, cache)}, [warnings]). Actions: 'merge' (a valid cache from the installed
    server), 'clear' (the overlay of this language can no longer be trusted: server replaced or setting broken, or
    its cache is gone), 'keep' (the server's version cannot be read right now: change nothing for it)."""
    overlay = lsp_module()
    indexed = (manifest or {}).get('file_hashes') or {}
    recorded = overlay_identities(manifest)
    decisions, warnings = {}, []
    for language in overlay.LANGUAGES:
        cache = overlay.load_cache(store_dir, language)
        # only results for the exact file contents the graph was built from; edited files wait for a new extraction
        cache['files'] = {rel: entry for rel, entry in cache['files'].items() if indexed.get(rel) == entry.get('hash')}
        had = language in recorded
        if not cache['files'] and not had:
            continue
        try:
            command = overlay.server_command(language, strict=True)
            who = overlay.identity(command) if command else cache.get('server')
        except overlay.ConfigError as error:  # a broken setting is not "no server": trust nothing for the language
            warnings.append(str(error)[:200])
            if had:
                decisions[language] = ('clear', None, None)
            continue
        except (overlay.LspError, OSError, ValueError, subprocess.SubprocessError) as error:
            warnings.append(str(error)[:200])
            if had:
                decisions[language] = ('keep', recorded[language], None)
            continue
        if cache['files'] and (command is None or cache.get('server') == who):
            decisions[language] = ('merge', who, cache)  # re-merging the same server's answers is idempotent
        elif had:
            decisions[language] = ('clear', None, None)
    return decisions, warnings


def overlay_pending(manifest, store_dir):
    """(needs_work, warning): True when a published overlay no longer matches the installed servers and caches, or a
    valid cache has not been merged yet (an earlier merge failed or was interrupted)."""
    overlay_state = overlay_identities(manifest)
    decisions, warnings = overlay_decisions(store_dir, manifest)
    needs = False
    applied = (((manifest or {}).get('lsp') or {}).get('fingerprints'))
    applied = applied if isinstance(applied, dict) else {}
    for language, (action, who, cache) in decisions.items():
        if action == 'clear' or (action == 'merge' and (overlay_state.get(language) != who
                                 or applied.get(language) != cache_fingerprint(cache))):
            needs = True
    return needs, ('; '.join(warnings) or None)


def note_lsp_warning(store, text):
    seen = store.view()
    prior = {key: value for key, value in seen['state'].items() if key not in ('status', 'at')}
    store.set_state(seen['state'].get('status') or 'complete', **{**prior, 'lsp_warning': text[:300]})


def apply_overlay(store):
    """Bring the published graph's language-server overlay in line with the installed servers and caches, as a new
    version; None if nothing changed.

    Each language is judged alone (``overlay_decisions``). A cache is merged only when it came from the installed
    server and version (with no server installed it is trusted as recorded: it still describes the same file
    contents). Languages that are cleared or merged first lose their old marks; a language whose server version
    cannot be read is left exactly as published. Caller holds the store lock. Any failure keeps the graph as
    published and is recorded as a warning."""
    overlay = lsp_module()
    seen = store.view()
    manifest = seen['manifest']
    if not manifest or not seen['database'].exists():
        return None
    prior = {key: value for key, value in seen['state'].items() if key not in ('status', 'at')}
    status_before = seen['state'].get('status') or 'complete'  # an overlay never turns a failed CGC attempt into a success
    try:
        decisions, warnings = overlay_decisions(store.dir, manifest)
    except (OSError, ValueError, TypeError, AttributeError, KeyError) as error:
        decisions, warnings = {}, [f'language-server overlay skipped: {error}']
    recorded = overlay_identities(manifest)
    touched = [language for language, (action, _w, _c) in decisions.items() if action in ('clear', 'merge')]
    merged_caches = {language: cache for language, (action, _w, cache) in decisions.items() if action == 'merge'}
    changes = bool(merged_caches) or any(language in recorded for language in touched)
    if warnings:
        prior['lsp_warning'] = '; '.join(warnings)[:300]
    if not changes:
        if warnings:
            store.set_state(status_before, **{**prior, 'generation': seen['generation']})
        return None
    if store.staging.exists():
        shutil.rmtree(store.staging)
    store.staging.mkdir(parents=True)
    staged = store.staging / 'graph.sqlite'
    try:
        shutil.copy2(seen['database'], staged)
        languages_to_reset = {language for language in touched}
        if languages_to_reset:
            overlay.strip_edges(staged, store.mirror, languages_to_reset)
        counts = overlay.apply_edges(staged, store.mirror, merged_caches) if merged_caches else {}
        connection = sqlite3.connect(f'file:{staged}?mode=ro', uri=True)
        try:
            if connection.execute('PRAGMA integrity_check').fetchone()[0] != 'ok':
                raise GraphError('overlay produced an unreadable graph')
        finally:
            connection.close()
        identities = {language: who for language, who in recorded.items()
                      if decisions.get(language, ('keep',))[0] == 'keep'}
        identities.update({language: who for language, (action, who, _c) in decisions.items() if action == 'merge'})
        merged = {key: value for key, value in manifest.items() if key != 'generation'}
        old_lsp = manifest.get('lsp') if isinstance(manifest.get('lsp'), dict) else {}
        old_counts = old_lsp.get('languages') if isinstance(old_lsp.get('languages'), dict) else {}
        old_prints = old_lsp.get('fingerprints') if isinstance(old_lsp.get('fingerprints'), dict) else {}
        kept = {language for language, (action, _w, _c) in decisions.items() if action == 'keep'}
        counts = {**{language: old_counts[language] for language in kept if language in old_counts}, **counts}
        prints = {language: old_prints[language] for language in kept if language in old_prints}
        prints.update({language: cache_fingerprint(cache) for language, cache in merged_caches.items()})
        merged['lsp'] = {'applied_at': now(), 'languages': counts, 'identities': identities, 'fingerprints': prints}
        published = publish(store, staged, merged)
        store.set_state(status_before, **{**prior, 'generation': store.generation(),
                                          **({'cleanup_warnings': published} if published else {})})
        return merged
    except (OSError, sqlite3.Error, ValueError, GraphError, KeyError, TypeError, AttributeError) as error:
        store.set_state(status_before, **{**prior, 'generation': seen['generation'],
                                          'lsp_warning': f'language-server overlay skipped: {error}'[:300]})
        return None
    finally:
        shutil.rmtree(store.staging, ignore_errors=True)


def lsp_extract(root, languages=None, budget=3000):
    """Refresh the language-server results for the published graph's files, then merge them (long-running)."""
    root = Path(root).resolve()
    overlay = lsp_module()
    store = Store(root)
    manifest = store.view()['manifest']
    if not manifest or not isinstance(manifest.get('file_hashes'), dict):
        raise GraphError('no published graph with a file list; build the graph first')
    paths = [rel for rel in sorted(manifest['file_hashes']) if (root / rel).is_file()]
    hashes = scope_hashes(root, paths)
    wanted = languages or sorted({overlay.language_of(rel) for rel in paths} - {None})
    reports = [overlay.extract(root, store.dir, language, hashes, budget, store.dir / 'lsp.log') for language in wanted]
    with store.lock():
        merged = apply_overlay(store)
    return {'extract': reports, 'merged': bool(merged), 'lsp': (merged or {}).get('lsp'),
            'graph_current': not store.stale(paths)[0]}


def extract(request_path, out):
    """Index the requested files and write the nodes/edges/coverage map the workflow tools consume."""
    request = json.loads(Path(request_path).read_text())
    root = Path(request['root']).resolve()
    requested = set(request['files'])
    paths = sorted(requested | set(request.get('auxiliary', [])))
    for rel in paths:
        safe_relative(rel)
    stale = None
    try:
        manifest = index(root, paths)
    except GraphError as error:
        # Keep serving the last valid graph, but say plainly that it is not current.
        seen = Store(root).view()
        manifest = seen['manifest']
        if not manifest or not seen['database'].exists():
            raise
        stale = str(error).splitlines()[0]
    reused, wanted = bool(manifest.get('reused')), manifest.get('generation')
    nodes, edges, coverage, rejected, manifest = read_graph(root, requested, wanted)
    if wanted and manifest.get('generation') != wanted:
        # The version index returned vanished and another one was read: judge freshness from what was actually read.
        reused = False
        try:
            current_key = scope_key(root, paths, manifest.get('settings', {}))
        except OSError:  # a requested file vanished meanwhile: the graph cannot match what was asked for
            current_key = None
        if manifest.get('scope_key') != current_key:
            stale = stale or 'graph was republished while reading and does not cover the requested files'
    result = {'schema': SCHEMA, 'tool': {**version(root), 'reused': reused,
                                         'stale': bool(stale), 'stale_reason': stale},
              'nodes': nodes, 'edges': edges, 'coverage': coverage,
              'stats': {'extracted_sources': sum(c['status'] == 'indexed' for c in coverage),
                        'partial_sources': 0,
                        'unindexed_sources': sum(c['status'] == 'not-indexed' for c in coverage),
                        'rejected_cross_language_calls': rejected,
                        'index_seconds': manifest.get('elapsed_seconds'), 'reused_graph': reused}}
    write_json(Path(out), result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=repository_root())
    sub = parser.add_subparsers(dest='action', required=True)
    sub.add_parser('version')
    sub.add_parser('status')
    sub.add_parser('compat')
    sub.add_parser('prefetch')
    sub.add_parser('parsers')
    lsp = sub.add_parser('lsp')
    lsp.add_argument('step', choices=['status', 'extract', 'apply'])
    lsp.add_argument('--language', action='append')
    lsp.add_argument('--budget', type=int, default=3000)
    command = sub.add_parser('extract')
    command.add_argument('--request', type=Path, required=True)
    command.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.action == 'version':
            print(json.dumps(version(args.root)))
        elif args.action == 'status':
            print(json.dumps(status(args.root)))
        elif args.action == 'parsers':
            have = cached_languages(args.root)
            info = version(args.root)
            print(json.dumps({'cached': sorted(have), 'missing': sorted(set(PARSER_LANGUAGES) - have),
                              'cgc_available': info['available'], 'cgc_reason': info.get('reason')}))
        elif args.action == 'prefetch':
            print(json.dumps(prefetch(args.root)))
        elif args.action == 'compat':
            print(json.dumps(compatibility(args.root)))
        elif args.action == 'lsp':
            overlay = lsp_module()
            if args.step == 'status':
                store = Store(args.root)
                print(json.dumps({'servers': overlay.available(), 'cached': {
                    language: len(overlay.load_cache(store.dir, language)['files']) for language in overlay.LANGUAGES},
                    'merged': (store.view()['manifest'] or {}).get('lsp')}))
            elif args.step == 'apply':
                with Store(args.root).lock():
                    print(json.dumps({'merged': (apply_overlay(Store(args.root)) or {}).get('lsp')}))
            else:
                print(json.dumps(lsp_extract(args.root, args.language, args.budget)))
        else:
            extract(args.request, args.out)
        return 0
    except (OSError, ValueError, KeyError, GraphError, sqlite3.Error) as error:
        print(str(error), file=sys.stderr)
        return 2


if __name__ == '__main__':
    raise SystemExit(main())
