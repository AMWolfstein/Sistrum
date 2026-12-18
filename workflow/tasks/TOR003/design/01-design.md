# Design: test code audit

## Scope
Test sources only: `mobile/**/src/test/**`, `mobile/**/src/androidTest/**`, `mobile/tools/**` test helpers, fixtures excluded from judgement but listed. App sources are out of scope.

## Method
1. Desloppify on the repo (the workflow `check` writes `evidence/T001-quality.json`; a manual run with `workflow/runtime/desloppify-venv/bin/python -m desloppify --lang kotlin scan --path <copy> --state <tmp>` in a temporary copy is allowed so the repo is not touched). Keep only findings whose file is a test file.
2. Manual audit of the test files for: fixed `delay`/`Thread.sleep` waits and other timing races (the two CI flakes in TOR001/TOR002 are the model), tests without real assertions, assertions that cannot fail, duplicated helpers, giant tests, shared static state between tests, disabled/ignored tests, names that do not describe behavior.
3. Write `workflow/tasks/TOR003/audit-report.md` with counts, a table of findings (file:line, class, severity, suggested fix) and a recommended order of follow-up TORs (most flaky-prone first).

## Out of scope
Fixing anything, editing or deleting tests, app code, `workflow/` internals, device tests, full lint.
