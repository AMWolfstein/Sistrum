# Audit the whole app code

## Objective and requirements
Report-only audit of the production code of the app (all non-test sources under `mobile/`: Kotlin app, shared logic, native C++/Lua, build scripts) so every finding can be fixed in one follow-up task. Run Desloppify and add a manual audit. No file outside `workflow/tasks/TOR004/` is changed. See `design/01-design.md`.

## Design references
- design/01-design.md

## Execution tasks
- [x] T001 — Produce the app-code audit report.
  - Dependencies: none.
  - Files: `workflow/tasks/TOR004/audit-report.md` only (new).
  - Steps: design/01-design.md.
  - Tests: none to change; `checks.json` verifies the report exists and no other tracked file changed.
  - Acceptance: report lists Desloppify findings for non-test files grouped by detector, plus manual findings (bugs, race conditions, resource leaks, error handling, dead code, security, duplicated logic, oversized files), each with file:line, severity (high/medium/low, justified) and a suggested fix; ends with a proposed fix order and a fix batch list usable as the plan of a single follow-up fix TOR. Nothing is fixed.

## Final acceptance
Report exists, independent review PASS, one commit `docs(app): ... [TOR004]`.

## Decisions and evidence
Evidence: `evidence/T001-quality.json` (full Desloppify scan of the `mobile` scope; filter to non-test paths).
