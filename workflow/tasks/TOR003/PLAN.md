# Audit test files with desloppify

## Objective and requirements
Report-only audit of the test code (all test source sets under `mobile/`) so the user can pick what to fix in later TORs. Run Desloppify on the test files and add a manual audit of test quality. No test or app file is changed, deleted or disabled. See `design/01-design.md`.

## Design references
- design/01-design.md

## Execution tasks
- [x] T001 — Produce the test-code audit report.
  - Dependencies: none.
  - Files: `workflow/tasks/TOR003/audit-report.md` only (new).
  - Steps: design/01-design.md.
  - Tests: none to change; `checks.json` verifies the report exists and no other tracked file changed.
  - Acceptance: report lists Desloppify findings for test files grouped by detector, plus manual findings (flaky timing patterns, weak or missing assertions, duplicated helpers, dead tests, oversized tests), each with file:line, severity and a suggested fix; ends with a proposed order of follow-up TORs. Nothing is fixed.

## Final acceptance
Report exists, independent review PASS, one commit `docs(test): ... [TOR003]`.

## Decisions and evidence
Evidence: `evidence/T001-quality.json` (full Desloppify scan of the `mobile` scope; filter to test paths for the report).
