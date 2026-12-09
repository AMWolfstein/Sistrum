#!/usr/bin/env python3
"""Repeatable TOR-006 identity rename with an explicit allowlist.

Dry-run:  python3 scripts/rename_sistrum.py --dry-run
Apply:    python3 scripts/rename_sistrum.py
The script does not stage or commit anything.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

# Paths whose Mornye/zarz references are attribution, history, workflow or third-party law.
ALLOWLIST = (
    'specs/',
    'TASK_HISTORY.md',
    '.specify/',
    '.agents/',
    'workflow/',
    'LICENSE',
    'COPYING',
    'NOTICE',
    'rust_backend/NOTICE',
    'rust_backend/',
    'third_party/mornye_symbols/LICENSE',
    'upstream-5.5.1.md',
    'CHANGELOG.md',
    'assets/readme/',
    'assets/brand/',
    'scripts/rename_sistrum.py',
    'scripts/check_sistrum_identity.py',
)
SKIP_DIRS = {'.git', 'build', '.dart_tool', '.gradle', '.cxx', '.work', '.idea', '.fvm', 'target', 'node_modules', '__pycache__'}
BINARY_SUFFIXES = {'.png', '.jpg', '.jpeg', '.webp', '.gif', '.ttf', '.otf', '.woff', '.woff2', '.zip',
                   '.so', '.a', '.o', '.jar', '.apk', '.idsig', '.keystore', '.jks', '.dill', '.snapshot',
                   '.sqlite', '.db', '.mp3', '.mp4', '.wav', '.flac'}
PROTECT = (
    'mornye_mobile', 'mornye-bindgen', 'mornye-cast', 'mornye-core', 'mornye-extensions',
    'mornye-network', 'mornye-providers', 'libmornye_mobile', 'com.mornye.backend',
)


def allowed(relative: str) -> bool:
    return any(relative == path.rstrip('/') or relative.startswith(path) for path in ALLOWLIST)


def files() -> list[Path]:
    found = []
    for base, dirs, names in os.walk(ROOT):
        dirs[:] = [name for name in dirs if name not in SKIP_DIRS]
        for name in names:
            found.append(Path(base) / name)
    return found


def rewrite(path: Path, dry: bool) -> bool:
    relative = path.relative_to(ROOT).as_posix()
    if allowed(relative) or path.suffix.lower() in BINARY_SUFFIXES:
        return False
    try:
        raw = path.read_bytes()
    except OSError:
        return False
    if b'\0' in raw:
        return False
    text = raw.decode('utf-8', errors='surrogateescape')
    original = text
    for index, token in enumerate(PROTECT):
        text = text.replace(token, f'\x00TOR006P{index}\x00')
    text = text.replace('mornyeapp/Mornye', 'AMWolfstein/Sistrum')
    text = text.replace('mornyeapp', 'AMWolfstein')
    text = text.replace('com.zarz.mornye', 'com.amwolfstein.sistrum')
    text = text.replace('MORNYE', 'SISTRUM').replace('Mornye', 'Sistrum').replace('mornye', 'sistrum')
    for index, token in enumerate(PROTECT):
        text = text.replace(f'\x00TOR006P{index}\x00', token)
    if text == original:
        return False
    if not dry:
        path.write_bytes(text.encode('utf-8', errors='surrogateescape'))
    return True


def rename_path(path: Path, dry: bool) -> Path | None:
    relative = path.relative_to(ROOT)
    text = relative.as_posix()
    if allowed(text) or path.suffix.lower() in BINARY_SUFFIXES:
        return None
    if text.startswith('android/app/src/') and ('/com/zarz/mornye/' in text or text.endswith('/com/zarz/mornye')):
        target_text = text.replace('/com/zarz/mornye/', '/com/amwolfstein/sistrum/')
    else:
        parts = []
        for part in relative.parts:
            if any(token in part for token in ('mornye_mobile', 'mornye-bindgen', 'mornye-cast', 'mornye-core',
                                               'mornye-extensions', 'mornye-network', 'mornye-providers')):
                parts.append(part)
            else:
                parts.append(part.replace('MORNYE', 'SISTRUM').replace('Mornye', 'Sistrum').replace('mornye', 'sistrum'))
        target_text = '/'.join(parts)
    if target_text == text:
        return None
    target = ROOT / target_text
    if target.exists():
        raise SystemExit(f'Refusing to overwrite {target} from {path}')
    if not dry:
        target.parent.mkdir(parents=True, exist_ok=True)
        path.rename(target)
    return target


def prune_empty(dry: bool) -> None:
    if dry:
        return
    for base, dirs, names in os.walk(ROOT, topdown=False):
        path = Path(base)
        if path == ROOT or path.relative_to(ROOT).as_posix().startswith(('.git', 'build', '.dart_tool')):
            continue
        if not dirs and not names:
            try:
                path.rmdir()
            except OSError:
                pass


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument('--dry-run', action='store_true')
    args = parser.parse_args()
    changed = []
    for path in files():
        if rewrite(path, args.dry_run):
            changed.append(path.relative_to(ROOT).as_posix())
    renamed = []
    for path in sorted(files(), key=lambda item: len(item.parts), reverse=True):
        target = rename_path(path, args.dry_run)
        if target:
            renamed.append((path.relative_to(ROOT).as_posix(), target.relative_to(ROOT).as_posix()))
    prune_empty(args.dry_run)
    print(f'content files: {len(changed)}; renamed paths: {len(renamed)}')
    for old, new in renamed:
        print(f'RENAME {old} -> {new}')


if __name__ == '__main__':
    main()
