"""Shared approved direct-command execution; callers own scope and authorization."""
import os
import subprocess
import time


def execute(argv, cwd, timeout):
    start=time.monotonic(); code=None
    try:
        run=subprocess.run(argv,cwd=cwd,capture_output=True,timeout=timeout,
                           env={**os.environ,'PYTHONDONTWRITEBYTECODE':'1'})
        code=run.returncode; output=run.stdout+b'\n'+run.stderr
        status='PASS' if code==0 else 'FAIL'
    except (OSError,subprocess.TimeoutExpired) as exc:
        output=str(exc).encode(); status='UNAVAILABLE'
    return {'status':status,'returncode':code,'seconds':round(time.monotonic()-start,3)},output
