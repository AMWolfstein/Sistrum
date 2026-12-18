# Design: app code audit

## Scope
Non-test sources under `mobile/` (excluding `mobile/iosApp`, build outputs, third-party/vendored code, fixtures). Tests were covered by TOR003.

## Method
1. Desloppify on the repo (workflow `check` writes `evidence/T001-quality.json`); keep only findings in non-test files. A manual run in a temporary copy is allowed.
2. Manual audit by feature area (playback, library, lyrics, analysis, widget, settings, native bridge, build scripts): crashes and logic bugs, race conditions and shared mutable state, resource and coroutine leaks, swallowed errors, security/privacy, dead code, duplicated logic, giant files/functions.
3. Write `workflow/tasks/TOR004/audit-report.md`: counts, table (file:line, class, severity with reason, fix), then a fix order and batches.

## Out of scope
Fixing anything, tests, `workflow/` internals, device tests, full lint.
