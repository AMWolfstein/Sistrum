"""Maintenance Mode: one approved, tested, independently reviewed commit to workflow files.

Independent of Missions and TORs: no IDs, no records under workflow/tasks/. State is runtime-only.
"""
import hashlib, json, os, pathlib, re, subprocess, sys

def require(ok, msg):
    if not ok: raise SystemExit('Maintenance: ' + msg)

def path_of(runtime): return runtime / 'maintenance.json'

def session(runtime):
    p = path_of(runtime)
    return json.loads(p.read_text()) if p.exists() else None

def save(runtime, s):
    p = path_of(runtime); t = p.with_suffix('.tmp'); t.write_text(json.dumps(s, indent=2)); t.replace(p)

def permitted(path):
    """Hard ceiling. No approval or config can widen it."""
    parts = path.split('/')
    if '\\' in path or any(x in ('', '.', '..') for x in parts): return False
    if path == 'AGENTS.md': return True
    if parts[:2] == ['.github', 'workflows']: return len(parts) == 3 and parts[2].endswith(('.yml', '.yaml'))
    return parts[0] == 'workflow' and len(parts) > 1 and parts[1].lower() not in ('tasks', 'runtime')

def valid_allow(entry):
    if entry == 'workflow/': return True
    return permitted(entry.rstrip('/') + '/x' if entry.endswith('/') else entry)

def covered(path, allow):
    return permitted(path) and any(path == a or (a.endswith('/') and path.startswith(a)) for a in allow)

def fingerprint(git, s):
    tree = git('write-tree').decode().strip()
    data = {'base': s['base'], 'tree': tree, 'message': s['message'], 'approval': s['approval'], 'allow': s['allow']}
    return hashlib.sha256(json.dumps(data, sort_keys=True).encode()).hexdigest(), tree

def validate_index(cli, s):
    git = cli.git
    require(not (cli.R / 'active.json').exists(), 'a Mission or TOR is active')
    require(cli.E.head(git) == s['base'], 'HEAD moved since the session started')
    require(not git('diff', '--name-only', '-z') and not git('ls-files', '--others', '--exclude-standard', '-z'), 'stage all changes; unstaged or untracked files present')
    fields = git('diff', '--cached', '--raw', '--no-renames', '-z', 'HEAD').decode().split('\0')[:-1]
    require(fields, 'nothing staged')
    for meta, path in zip(fields[::2], fields[1::2]):
        require(covered(path, s['allow']), 'path is outside the approved maintenance scope: ' + path)
        require(meta.split()[1] in ('000000', '100644', '100755'), 'symlinks and submodules are not allowed: ' + path)

def add_parser(sub):
    m = sub.add_parser('maintenance').add_subparsers(dest='action', required=True)
    q = m.add_parser('start'); q.add_argument('--approval', required=True); q.add_argument('--message', required=True); q.add_argument('--allow', action='append', required=True)
    for name in ('check', 'fingerprint', 'status', 'abort'): m.add_parser(name)
    q = m.add_parser('review'); q.add_argument('--evidence', required=True); q.add_argument('--reviewer', required=True); q.add_argument('--author', required=True); q.add_argument('--result', choices=['PASS', 'NEEDS_FIXES'], required=True)

def command(a, cli):
    R, git = cli.R, cli.git
    s = session(R)
    if a.action == 'start':
        import git_guard, advanced
        require(not s, 'a session is already open')
        require(git_guard.installed(), 'Git hooks are not installed; run python workflow/git_guard.py install')
        require(not (R / 'active.json').exists(), 'a Mission or TOR is active')
        require(not any(v['status'] == 'ACTIVE' for v in advanced.records(cli.W).values()), 'a committed Mission is active; recover and close it first')
        require(cli.E.clean(git), 'start from a clean committed tree')
        require(a.approval.strip(), 'explicit approval text is required')
        require(a.message.strip() and '\n' not in a.message and '\r' not in a.message, 'message must be one nonempty line')
        for entry in a.allow: require(valid_allow(entry), 'this path can never be allowed in maintenance: ' + entry)
        save(R, {'base': cli.E.head(git), 'approval': a.approval.strip(), 'message': a.message.strip(), 'allow': sorted(set(a.allow))})
        print('Maintenance session open for one commit: ' + a.message.strip()); return 0
    if a.action == 'status':
        print(json.dumps(s, indent=2) if s else 'No maintenance session'); return 0
    require(s, 'no open session')
    if a.action == 'abort':
        path_of(R).unlink(); print('Maintenance session closed; no files were changed'); return 0
    validate_index(cli, s)
    fp, tree = fingerprint(git, s)
    if a.action == 'fingerprint': print(fp); return 0
    if a.action == 'check':
        s.pop('checked', None); s.pop('review', None); save(R, s)
        env = {k: v for k, v in os.environ.items() if not k.startswith('GIT_')}
        r = subprocess.run([sys.executable, '-B', '-m', 'unittest', 'discover', '-s', 'workflow/tests', '-v'], cwd=cli.ROOT, env=env, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        print(r.stdout)
        ran = re.search(r'^Ran ([0-9]+) test', r.stdout, re.M)
        require(r.returncode == 0 and ran and int(ran[1]) > 0, 'workflow regression tests did not pass')
        validate_index(cli, s)
        require(fingerprint(git, s)[0] == fp, 'staged changes moved while tests ran')
        s['checked'] = fp; save(R, s); print('Maintenance fingerprint: ' + fp); return 0
    if a.action == 'review':
        require(s.get('checked') == fp, 'run maintenance check on the current staged changes first')
        require(a.author.strip() and a.reviewer.strip() and a.author.strip().casefold() != a.reviewer.strip().casefold(), 'independent reviewer required')
        src = pathlib.Path(a.evidence).resolve()
        require(src.is_file() and not src.is_relative_to(cli.ROOT.resolve()), 'review report must be a file outside the repository')
        raw = src.read_bytes(); text = raw.decode('utf-8')
        for key, value in {'Maintenance': fp, 'Reviewer': a.reviewer, 'Verdict': a.result}.items():
            require(re.findall(r'^' + key + r': (.*)$', text, re.M) == [value], 'review report mismatch: ' + key)
        require(text.strip().endswith('Verdict: ' + a.result), 'the verdict must be the last line')
        (R / 'maintenance-review.md').write_bytes(raw)
        s['review'] = {'fingerprint': fp, 'tree': tree, 'result': a.result, 'author': a.author, 'reviewer': a.reviewer, 'report_hash': hashlib.sha256(raw).hexdigest()}
        save(R, s); return int(a.result != 'PASS')

def guard(cli, message=None):
    s = session(cli.R)
    validate_index(cli, s)
    fp, _ = fingerprint(cli.git, s)
    r = s.get('review') or {}
    require(s.get('checked') == fp, 'workflow tests have not passed on these exact staged changes')
    require(r.get('result') == 'PASS' and r.get('fingerprint') == fp, 'no independent PASS review for these exact staged changes')
    p = cli.R / 'maintenance-review.md'
    require(p.is_file() and hashlib.sha256(p.read_bytes()).hexdigest() == r.get('report_hash'), 'review report was modified or removed')
    if message is not None:
        lines = pathlib.Path(message).read_text(encoding='utf-8').splitlines()
        require(lines and lines[0] == s['message'], 'commit subject differs from the approved message')

def finish(cli):
    """post-commit: close the session once the reviewed commit exists."""
    s = session(cli.R)
    if not s or not s.get('review'): return
    git = cli.git
    parents = git('log', '-1', '--format=%P').decode().split()
    tree = git('rev-parse', 'HEAD^{tree}').decode().strip()
    subject = git('log', '-1', '--format=%s').decode().strip()
    if parents == [s['base']] and tree == s['review']['tree'] and subject == s['message']:
        path_of(cli.R).unlink()
        print('Maintenance complete; normal workflow protection is active again')
