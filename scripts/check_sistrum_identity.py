#!/usr/bin/env python3
"""Fail when a Mornye identity reference remains outside the TOR-006 allowlist."""
from __future__ import annotations

import subprocess
import sys

ALLOWED_PATHS = (
    'specs/',
    '.specify/',
    '.agents/',
    'workflow/',
    'TASK_HISTORY.md',
    'LICENSE',
    'COPYING',
    'NOTICE',
    'rust_backend/NOTICE',
    'third_party/sistrum_symbols/LICENSE',
    'assets/readme/showcase-',
    'README.md',
    'scripts/rename_sistrum.py',
    'scripts/check_sistrum_identity.py',
)
ALLOWED_LINES = (
    'Based on Mornye by Zarz Eleutherius',
    'Mornye copyright',
    'mornyeapp/Mornye',
    'Mornye](https://github.com/mornyeapp/Mornye',
)


def main() -> int:
    done = subprocess.run(['git', 'grep', '-I', '-n', '-i', '-e', 'mornye', '-e', 'zarz'],
                          capture_output=True, text=True)
    if done.returncode not in (0, 1):
        print(done.stderr, file=sys.stderr)
        return 2
    residual, allowed = [], []
    for line in done.stdout.splitlines():
        path = line.split(':', 1)[0]
        if path.startswith(ALLOWED_PATHS) or 'zarz' in line.lower() or any(text in line for text in ALLOWED_LINES):
            allowed.append(line)
        else:
            residual.append(line)
    print(f'allowlisted: {len(allowed)}; unapproved: {len(residual)}')
    for line in residual:
        print(line)
    return 1 if residual else 0


if __name__ == '__main__':
    raise SystemExit(main())
