"""M001 task gate. Usage: python3 workflow/tasks/M001/tools/gate.py T001|...|T025|FINAL|init-status|init-vectors

Checks mobile/parity/status.tsv against ownership.tsv, runs the shared, dev and prod unit tests
(and the connected tests from T022), and rejects evidence that does not name a test method for
that row which really ran and passed. This file, ownership.tsv, PARITY.md and REFERENCE.md are
hash-pinned by checks.json.
"""
import hashlib, json, os, pathlib, re, shutil, subprocess, sys, tempfile, zipfile
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True  # nothing may appear under workflow/ while the gate runs
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from signals import SIGNALS

M = pathlib.Path(__file__).resolve().parents[1]
ROOT = M.parents[2]
MOBILE = ROOT / 'mobile'
BASE = 'e03ae81'
STATE = MOBILE / 'parity'
PACKAGES = {
    'T001': 'harness', 'T002': 'domain', 'T003': 'storage', 'T004': 'tags', 'T005': 'scan',
    'T006': 'artwork', 'T007': 'browse', 'T008': 'playback', 'T009': 'audio', 'T010': 'analysis',
    'T011': 'playlists', 'T012': 'smart', 'T013': 'search', 'T014': 'listening',
    'T015': 'integrations', 'T016': 'lyrics', 'T017': 'plugins', 'T018': 'edit',
    'T019': 'settings', 'T021': 'shell', 'T023': 'standalone',
}
FIRST_DEVICE = 22  # first phone run, before sync removal
SYNC_REMOVAL = 23
CLEANUP = 25
ALLOWED = {
    'port': {'Unverified', 'Device-pending', 'Verified'},
    'difference': {'Unverified', 'Device-pending', 'Verified'},
    'removed': {'Unverified', 'Removed'},
    'dropped': {'Dropped'},
    'reference': {'Reference'},
}
TEST_DIRS = re.compile(r'^mobile/(?!iosApp/).*/src/(test\w*|androidTest\w*|commonTest|androidHostTest)/.*\.(kt|java)$')
GOLDEN = [
    'mobile/androidApp/src/test/resources/parity',
    'mobile/androidApp/src/androidTest/assets/parity',
    'mobile/sharedLogic/src/commonTest/resources/parity',
]
REMOVED_PATHS = [
    'Airmedy', 'AirmedyUITests', 'Airmedy.xcodeproj', 'AppIcon.icon', 'Packages', 'mobile/iosApp',
    'mobile/sharedLogic/src/iosMain', 'mobile/sharedLogic/src/iosTest',
    '.github/actions/setup-ios', '.github/actions/setup-macos',
] + [f'.github/workflows/{os_}-{kind}.yml' for os_ in ('ios', 'macos') for kind in ('build', 'ci', 'release', 'tag')
] + ['scripts/' + name for name in (
    'build-analysis-deps.sh', 'build-aubio-darwin.sh', 'build-ffmpeg-darwin.sh', 'build-fftw3-darwin.sh',
    'build-ios-ipa.sh', 'build-macos.sh', 'bump-ios-version.sh', 'bump-macos-version.cjs',
    'bump-macos-version.test.cjs', 'macos-appcast.cjs', 'package-macos-update.sh', 'setup-sfb.sh')]
LICENSES = {  # kept file -> original at the baseline it must equal (None: must only exist)
    'LICENSE': 'LICENSE',
    'NOTICES': None,
    'mobile/NativeLua/LICENSE-Lua.txt': 'mobile/NativeLua/LICENSE-Lua.txt',
    'mobile/NativeTagLib/COPYING.LGPL': 'Packages/NativeTagLib/COPYING.LGPL',
    'mobile/NativeTagLib/COPYING.MPL': 'Packages/NativeTagLib/COPYING.MPL',
    'mobile/NativeTagLib/COPYING.UTFCPP': 'Packages/NativeTagLib/COPYING.UTFCPP',
}


FIXTURES = 'AirmedyTests/LibraryFixtures.bundle'
# area -> original test file -> test methods whose literals are the vectors (None: the whole file)
VECTORS = {
    'queue': {'PlaybackQueueTests': None},
    'lexorank': {'PlaylistTests': ('testLexoRankMatchesDesktopVectors', 'testOrderingAppendsMovesAndKeepsLexicalOrder')},
    'm3u8': {'PlaylistTests': (
        'testM3U8ExportWritesOrderedUTF8MetadataAndSmartResults', 'testM3U8ExportPreservesDestinationOnFailureOrCancellation',
        'testM3U8ImportPreservesOrderAndValidatesWatchedFiles', 'testM3U8RejectsMissingHeaderAndCancellationDoesNotCreatePlaylist')},
    'mood': {'MoodRadioTests': None, 'AnalysisTests': ('testMoodPercentilesAndFormulas',)},
    'palette': {'ArtworkPaletteTests': None},
    'lyrics': {'LyricsParserTests': None},
    'timeline': {'LyricsTimelineTests': None, 'AudioEngineTests': (
        'testTimelineReportsPositionAndEachEndOnce', 'testTimelineRestartAfterSeekKeepsTrackOffsetAndSkipsFailedEnds',
        'testEqualPowerRampKeepsConstantPowerAndPacksLosslessly', 'testRingWrapsAndPreservesOrder',
        'testRingRefusesOverflowAndDiscardSkipsStaleFrames')},
}
# Sync-screen cases that test library analysis, which stays after sync is removed.
PROTECTED = {('me.misa198.airmedy.ui.screens.SyncContentTest', name) for name in (
    'syncShowsActiveLibraryAnalysisPercentage', 'syncHidesLibraryAnalysisWhenDisabled')}
SWIFT = re.compile(r'(?P<comment>//[^\n]*|/\*.*?\*/)|(?P<string>""".*?"""|#".*?"#|"(?:\\.|[^"\\\n])*")'
                   r'|(?P<word>[A-Za-z_]\w*)'
                   r'|(?P<number>(?:(?<![\w)\]])-(?=\d))?(?:0x[0-9A-Fa-f_]+(?:\.[0-9A-Fa-f]+)?(?:[pP][+-]?\d+)?'
                   r'|0b[01_]+|0o[0-7_]+|\d[\d_]*(?:\.\d+)?(?:[eE][+-]?\d+)?))|(?P<brace>[{}])', re.S)
SCENARIOS = ('M001_cleanInstall', 'M001_upgradeKeepsData', 'M001_airplaneMode', 'M001_realFolders',
             'M001_backgroundPlayback')
# Baseline classes that only exercise sync or pairing and may be removed without a replacement.
OBSOLETE = {'me.misa198.airmedy.' + name for name in (
    'SyncViewModelTest', 'pairing.DefaultNetworkTrackerTest', 'pairing.DiscoveryTokenTest',
    'pairing.PairingDeviceNameTest', 'pairing.MobilePairingUseCaseTest', 'pairing.PairingBroadcastResolverTest',
    'sync.LibrarySyncServiceTest', 'sync.SyncAssetCacheTest', 'sync.LibrarySyncProtocolTest',
    'sync.ListeningSyncTest', 'sync.PlaylistSyncTest', 'sync.SyncCompatibilityTest',
    'ui.screens.SyncContentTest', 'ui.screens.SyncScannerContentTest')}
LOCKED = ['REFERENCE.md', 'PARITY.md', 'checks.json', 'design', 'tools']


def fail(message):
    raise SystemExit('M001 gate: ' + message)


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT, text=True)


def run(args, cwd=ROOT):
    print('+', ' '.join(args), flush=True)
    if subprocess.run(args, cwd=cwd).returncode:
        fail('command failed: ' + ' '.join(args))


def ownership():
    lines = (M / 'tools' / 'ownership.tsv').read_text().splitlines()
    return {f[0]: (f[1], f[2], f[3]) for f in (line.split('\t') for line in lines)}


def init_status():
    path = STATE / 'status.tsv'
    if path.exists():
        fail('status.tsv already exists')
    initial = {'dropped': 'Dropped', 'reference': 'Reference'}
    STATE.mkdir(parents=True, exist_ok=True)
    path.write_text(''.join(f'{i}\t{initial.get(c, "Unverified")}\t\n' for i, (_, c, _) in ownership().items()))


def matrix():
    own, rows = ownership(), {}
    path = STATE / 'status.tsv'
    if not path.is_file():
        fail('mobile/parity/status.tsv is missing (gate.py init-status)')
    for line in path.read_text().splitlines():
        fields = line.split('\t')
        if len(fields) != 3 or fields[0] in rows:
            fail(f'bad or repeated status line: {line[:80]}')
        rows[fields[0]] = (fields[1], fields[2].strip())
    if set(rows) != set(own):
        fail(f'status.tsv rows differ from ownership.tsv: {sorted(set(rows) ^ set(own))[:10]}')
    for ident, (status, _) in rows.items():
        if status not in ALLOWED[own[ident][1]]:
            fail(f'{ident} has status {status}, not allowed for class {own[ident][1]}')
    return {i: (*own[i], *rows[i]) for i in own}  # task, class, suite, status, evidence


def test_methods(path, text):
    """(class, method) -> source set, for every method annotated @Test and not commented out."""
    text = re.sub(r'/\*.*?\*/', '', text, flags=re.S)
    text = re.sub(r'^\s*//.*$', '', text, flags=re.M)
    package = re.search(r'^package\s+([\w.]+)', text, re.M)
    package = package[1] + '.' if package else ''
    kind = 'device' if '/src/androidTest' in path else 'shared' if '/sharedLogic/' in path else 'unit'
    found, current = {}, None
    token = re.compile(r'^(?:[\w@()]+\s+)*?class\s+(\w+)|@(?:org\.junit\.|kotlin\.test\.)?Test\b[\s\S]*?\bfun\s+(`[^`]+`|\w+)', re.M)
    for m in token.finditer(text):
        if m[1]:
            current = m[1]
        elif current:
            found[(package + current, m[2].strip('`'))] = kind
    return found, '@Ignore' in text


def current_tests():
    found = {}
    listed = git('ls-files', '--cached', '--others', '--exclude-standard', '--', 'mobile').splitlines()
    for path in listed:
        if TEST_DIRS.search(path) and (ROOT / path).is_file():
            methods, ignored = test_methods(path, (ROOT / path).read_text())
            if ignored:
                fail(f'@Ignore in {path}')
            found.update(methods)
    return found


def baseline_tests():
    found = {}
    for path in git('ls-tree', '-r', '--name-only', BASE, '--', 'mobile').splitlines():
        if TEST_DIRS.search(path) and '/iosTest/' not in path:
            found.update(test_methods(path, git('show', f'{BASE}:{path}'))[0])
    return found


def required_baseline(number, present):
    """(baseline methods that must still pass, replacement tests that must pass)."""
    listing, removed, replacements = STATE / 'removed-tests.tsv', {}, []
    if listing.exists():
        for line in listing.read_text().splitlines():
            fields = line.split('\t')
            if len(fields) != 3 or not all(f.strip() for f in fields):
                fail(f'removed-tests.tsv needs method, reason, replacement: {line[:80]}')
            removed[tuple(fields[0].split('#', 1))] = fields[2].strip()
    base = baseline_tests()
    for key, replacement in removed.items():
        if number < SYNC_REMOVAL:
            fail(f'baseline test removed before T023: {key}')
        if key not in base:
            fail(f'removed-tests.tsv names an unknown baseline test: {key}')
        if replacement == 'obsolete':
            if key[0] not in OBSOLETE or key in PROTECTED:
                fail(f'{key} still applies after sync removal; it needs a replacement test')
            continue
        found = re.fullmatch(r'(unit|shared|device):([\w.]+)#(\w+)', replacement)
        if not found or found[1] != base[key] or present.get((found[2], found[3])) != found[1]:
            fail(f'replacement for {key} must be an existing {base[key]} test')
        replacements.append((found[1], (found[2], found[3])))
    kept = {k: v for k, v in base.items() if k not in removed}
    gone = [f'{c}#{m}' for (c, m), kind in kept.items() if present.get((c, m)) != kind]
    if gone:
        fail(f'baseline tests missing, moved or no longer @Test: {gone[:8]} ({len(gone)})')
    return kept, replacements


def check_locked():
    folder = str(M.relative_to(ROOT))
    paths = [f'{folder}/{name}' for name in LOCKED]
    commits = git('log', '--diff-filter=A', '--format=%H', '--', f'{folder}/REFERENCE.md').split()
    if not commits:
        fail('the planning commit does not exist yet')
    changed = git('diff', '--name-only', commits[-1], '--', *paths).split()
    changed += [p for p in git('ls-files', '--others', '--exclude-standard', '--', *paths).split()
                if '__pycache__' not in p]
    if changed:
        fail(f'locked planning files changed since the planning commit: {changed[:6]}')


def literals(source, method=None):
    """String and number literals, in source order, of a whole Swift file or of one function."""
    found, depth, state = [], 0, 'seek' if method else 'take'
    previous = ''
    for m in SWIFT.finditer(source):
        kind, text = m.lastgroup, m[0]
        if kind == 'comment':
            continue
        if state == 'seek':
            if previous == 'func' and text == method:
                state = 'take'
            previous = text
            continue
        if kind == 'brace':
            depth += 1 if text == '{' else -1
            if method and depth == 0 and text == '}':
                return found
        elif kind in ('string', 'number'):
            found.append(text)
    if method:
        fail(f'original test method not found: {method}')
    return found


def vectors(area):
    cases = {}
    for name, methods in VECTORS[area].items():
        source = git('show', f'{BASE}:AirmedyTests/{name}.swift')
        for method in methods or (None,):
            cases[f'{name}#{method}' if method else name] = literals(source, method)
    return json.dumps(cases, indent=1, ensure_ascii=False) + '\n'


def init_vectors():
    folder = ROOT / GOLDEN[0] / 'vectors'
    folder.mkdir(parents=True, exist_ok=True)
    for area in VECTORS:
        if (folder / f'{area}.json').exists():
            fail('vector files already exist')
        (folder / f'{area}.json').write_text(vectors(area))


def required_golden():
    names = [pathlib.Path(p).name for p in git('ls-tree', '--name-only', BASE, f'{FIXTURES}/').split()]
    root = GOLDEN[0]
    return ([f'{root}/{kind}/{name}.json' for kind in ('tags', 'analysis') for name in names if name != 'README.md']
            + [f'{root}/analysis/signal-{name}.json' for name in SIGNALS]
            + [f'{root}/vectors/{name}.json' for name in VECTORS])


def check_reproducible():
    with tempfile.TemporaryDirectory(prefix='m001-golden-') as temp:
        run(['bash', 'mobile/tools/parity/generate.sh', temp])
        for kind in ('tags', 'analysis'):
            made, kept = pathlib.Path(temp) / kind, ROOT / GOLDEN[0] / kind
            a = {str(f.relative_to(made)): f.read_bytes() for f in made.rglob('*') if f.is_file()}
            b = {str(f.relative_to(kept)): f.read_bytes() for f in kept.rglob('*') if f.is_file()}
            if a != b:
                fail(f'committed {kind} outputs differ from the original sources')


def check_golden():
    manifest = STATE / 'golden.sha256'
    if not manifest.is_file():
        fail('mobile/parity/golden.sha256 is missing')
    lines = [line for line in manifest.read_text().splitlines() if line.strip()]
    listed = {line.split('  ', 1)[1]: line.split('  ', 1)[0] for line in lines}
    lacking = sorted(set(required_golden()) - set(listed))
    if lacking:
        fail(f'golden manifest lacks required files: {lacking[:6]} ({len(lacking)})')
    present = {str(f.relative_to(ROOT)) for d in GOLDEN for f in (ROOT / d).rglob('*') if f.is_file()}
    if present != set(listed):
        fail(f'golden files and manifest differ: {sorted(present ^ set(listed))[:8]}')
    for path, digest in listed.items():
        if hashlib.sha256((ROOT / path).read_bytes()).hexdigest() != digest:
            fail(f'golden fixture changed: {path}')
    for area in VECTORS:
        if (ROOT / GOLDEN[0] / 'vectors' / f'{area}.json').read_text() != vectors(area):
            fail(f'vectors/{area}.json differs from the original test literals (gate.py init-vectors)')
    name = str(manifest.relative_to(ROOT))
    for commit in git('log', '--format=%H', '--diff-filter=AMR', '--', name).split():
        lost = set(git('show', f'{commit}:{name}').splitlines()) - set(lines) - {''}
        if lost:
            fail(f'golden manifest entries rewritten or removed: {sorted(lost)[:4]}')


def results(folder):
    """(class, method) -> True when it ran at least once and never failed or skipped."""
    found = {}
    for report in folder.rglob('TEST-*.xml'):
        for case in ET.parse(report).getroot().iter('testcase'):
            key = (case.get('classname'), re.split(r'[\[(]', case.get('name'))[0])
            ok = not any(case.find(t) is not None for t in ('failure', 'error', 'skipped'))
            found[key] = found.get(key, True) and ok
    return found


def gradle(tasks, properties=(), cwd=MOBILE):
    run(['./gradlew', *tasks, '--max-workers=2', *properties], cwd)


def unit_tests():
    if not (MOBILE / 'NativeLua/Sources/NativeLua/lua').is_dir():
        run(['bash', 'scripts/fetch-lua.sh', 'mobile'])
    host = MOBILE / 'build' / 'host-jni'
    run(['cmake', '-S', 'mobile/androidApp/src/main/cpp', '-B', str(host)])
    run(['cmake', '--build', str(host), '--parallel', '4'])
    app, shared = MOBILE / 'androidApp/build/test-results', MOBILE / 'sharedLogic/build/test-results'
    for folder in (app, shared):
        shutil.rmtree(folder, ignore_errors=True)
    gradle([':sharedLogic:testAndroidHostTest', ':androidApp:testDevDebugUnitTest',
            ':androidApp:testProdDebugUnitTest', ':androidApp:assembleDevDebugAndroidTest'],
           ['-PlyricsHostLibrary=build/host-jni/libairmedy_lyrics.so', '-PhostJniDir=build/host-jni'])
    return {'shared': results(shared), 'dev': results(app / 'testDevDebugUnitTest'),
            'prod': results(app / 'testProdDebugUnitTest')}


def select_phone():
    adb = os.environ['ANDROID_HOME'] + '/platform-tools/adb'
    listed = subprocess.check_output([adb, 'devices'], text=True)
    serials = [s for s in re.findall(r'^(\S+)\tdevice$', listed, re.M) if not s.startswith('emulator-')]
    wanted = os.environ.get('ANDROID_SERIAL')
    if not wanted or wanted not in serials:
        fail("set ANDROID_SERIAL to the user's phone (connected, USB debugging authorized)")
    serials = [wanted]

    def prop(name):
        return subprocess.check_output([adb, '-s', serials[0], 'shell', 'getprop', name], text=True).strip()

    if prop('ro.kernel.qemu') == '1' or prop('ro.product.cpu.abi') != 'arm64-v8a':
        fail('the device must be a physical arm64 phone')
    os.environ['ANDROID_SERIAL'] = serials[0]


def device_tests():
    select_phone()
    folder = MOBILE / 'androidApp/build/outputs/androidTest-results'
    shutil.rmtree(folder, ignore_errors=True)
    gradle([':androidApp:connectedDevDebugAndroidTest'])
    return results(folder)


def passed(kind, key, ran):
    if kind == 'unit':
        return ran['dev'].get(key) is True and ran['prod'].get(key) is True
    return ran[kind].get(key) is True


def check_evidence(rows, number, present, ran):
    for ident, (owner, _, suite, status, evidence) in rows.items():
        if status not in ('Device-pending', 'Verified', 'Removed'):
            continue
        text = evidence.split('note:')[0]
        items = [i.strip() for i in text.split(';') if i.strip()]
        kinds = set()
        for item in items:
            found = re.fullmatch(r'(unit|shared|device):([\w.]+)#(\w+)', item)
            if not found:
                fail(f'{ident} evidence is not kind:class#method: {item}')
            kind, key = found[1], (found[2], found[3])
            if not re.search(ident.replace('-', '_') + r'(?!\d)', key[1]):
                fail(f'{ident} method {key[1]} does not carry the row ID')
            if present.get(key) != kind:
                fail(f'{ident} test does not exist as a {kind} test: {item}')
            if (kind != 'device' or number >= FIRST_DEVICE) and not passed(kind, key, ran):
                fail(f'{ident} test did not run and pass: {item}')
            kinds.add(kind)
        if suite == 'device':
            if 'device' not in kinds:
                fail(f'{ident} needs a device test')
            if status == 'Verified' and number < FIRST_DEVICE:
                fail(f'{ident} cannot be Verified before a phone run; use Device-pending')
        else:
            if status == 'Device-pending':
                fail(f'{ident} is a host row and cannot be Device-pending')
            if not kinds & {'unit', 'shared'}:
                fail(f'{ident} needs a unit or shared test')


def check_cleanup():
    left = [p for p in REMOVED_PATHS if (ROOT / p).exists()
            and any(f.is_file() for f in [ROOT / p, *(ROOT / p).rglob('*')])]
    left += [str(f.relative_to(ROOT)) for f in (ROOT / 'AirmedyTests').rglob('*')
             if f.is_file() and 'LibraryFixtures.bundle' not in f.parts]
    if left:
        fail(f'desktop or iOS sources still present: {left[:8]}')
    for build in MOBILE.glob('*/build.gradle.kts'):
        if re.search(r'\bios(Arm64|X64|SimulatorArm64|Main|Test)\b', build.read_text()):
            fail(f'iOS target still configured in {build.relative_to(ROOT)}')
    for path, original in LICENSES.items():
        target = ROOT / path
        if not target.is_file() or not target.stat().st_size:
            fail(f'license or notice file missing: {path}')
        if original and target.read_text() != git('show', f'{BASE}:{original}'):
            fail(f'license text changed: {path}')
    lost = set(git('show', f'{BASE}:NOTICES').splitlines()) - set((ROOT / 'NOTICES').read_text().splitlines())
    if lost:
        fail(f'original notices removed: {sorted(lost)[:4]}')
    clean_build()


def clean_build():
    with tempfile.TemporaryDirectory(prefix='m001-clean-') as temp:
        copy = pathlib.Path(temp)
        for name in git('ls-files', '-z', '--cached', '--others', '--exclude-standard').split('\0'):
            if name and not name.startswith('workflow/') and (ROOT / name).is_file():
                (copy / name).parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(ROOT / name, copy / name)
        shutil.copy2(MOBILE / 'local.properties', copy / 'mobile/local.properties')
        run(['bash', 'mobile/tools/provision.sh'], copy)
        gradle([':androidApp:assembleDevDebug', '--no-daemon'], cwd=copy / 'mobile')
        apks = list((copy / 'mobile/androidApp/build/outputs/apk').rglob('*.apk'))
        if not apks:
            fail('clean build produced no APK')
        with zipfile.ZipFile(apks[0]) as apk:
            for path in LICENSES:
                entry = 'assets/licenses/' + pathlib.Path(path).name
                if entry not in apk.namelist() or apk.read(entry) != (ROOT / path).read_bytes():
                    fail(f'APK does not ship {path} at {entry}')


def main():
    if sys.argv[1:] == ['init-status']:
        return init_status()
    if sys.argv[1:] == ['init-vectors']:
        return init_vectors()
    if len(sys.argv) != 2 or not re.fullmatch(r'T0(0[1-9]|1\d|2[0-5])|FINAL', sys.argv[1]):
        fail('usage: gate.py T001..T025|FINAL|init-status|init-vectors')
    task = sys.argv[1]
    number = 99 if task == 'FINAL' else int(task[1:])
    os.environ.setdefault('JAVA_HOME', str(pathlib.Path.home() / '.jdks/temurin-21'))
    os.environ.setdefault('ANDROID_HOME', str(pathlib.Path.home() / 'Android/Sdk'))

    check_locked()
    rows = matrix()
    for ident, (owner, _, _, status, evidence) in rows.items():
        due = int(owner[1:]) <= number
        if due and status == 'Unverified':
            fail(f'{ident} (owner {owner}) is still Unverified')
        if due and number >= FIRST_DEVICE and status == 'Device-pending':
            fail(f'{ident} is still Device-pending')
        if status in ('Device-pending', 'Verified', 'Removed') and not evidence:
            fail(f'{ident} is {status} without evidence')
    present = current_tests()
    baseline, replacements = required_baseline(number, present)
    check_golden()

    ran = unit_tests()
    ran['device'] = device_tests() if number >= FIRST_DEVICE else {}
    for step, package in PACKAGES.items():
        if int(step[1:]) <= number:
            prefix = f'me.misa198.airmedy.parity.{package}.'
            if not any(k[0].startswith(prefix) for suite in ('shared', 'dev') for k in ran[suite]):
                fail(f'no tests ran in {prefix}* (required by {step})')
    for kind in ('unit', 'shared', 'device'):
        if kind == 'device' and number < FIRST_DEVICE:
            continue
        bad = [f'{c}#{m}' for (c, m), k in present.items() if k == kind and not passed(kind, (c, m), ran)
               and (kind == 'device' or (c, m) in baseline or c.startswith('me.misa198.airmedy.parity.'))]
        if bad:
            fail(f'{kind} tests did not run and pass: {bad[:8]} ({len(bad)})')
    check_evidence(rows, number, present, ran)
    broken = [key for kind, key in replacements if not passed(kind, key, ran)]
    if broken:
        fail(f'replacement tests did not run and pass: {broken[:6]}')
    if number >= 24:
        done = {m for (c, m), ok in ran['device'].items() if ok and c.startswith('me.misa198.airmedy.parity.device.')}
        if set(SCENARIOS) - done:
            fail(f'offline acceptance scenarios not proven on the phone: {sorted(set(SCENARIOS) - done)}')
    if number == 1 or task == 'FINAL':
        check_reproducible()
    if number >= CLEANUP:
        check_cleanup()
    print(f'M001 gate: {task} passed')


if __name__ == '__main__':
    main()
