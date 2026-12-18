# Fix TOR003 test findings (orders 1-5, 7, 8)

## Objective and requirements
Fix the test-code findings of `workflow/tasks/TOR003/audit-report.md` section 5, orders 1-5, 7 and 8: flake-prone fixed waits and tight timing bounds, negative waits that can pass falsely, device/low timing clean-up, shared-state isolation, environment-dependent and silently skipped tests, duplicated helpers, weak assertions and naming. No test is deleted, disabled or weakened; every assertion stays or gets stronger. Production code is not changed. Large-file splits (order 6) and ktlint (order 9) are TOR007.

## Design references
- design/01-design.md

## Execution tasks
- [x] T001 — Fix test findings T-01..T-36, S-01, S-02, E-01..E-04, G-04..G-06, W-01..W-05.
  - Dependencies: none.
  - Files: `mobile/androidApp/src/test/**`, `mobile/androidApp/src/androidTest/**`, shared test support; as named per finding in the report.
  - Steps: design/01-design.md; re-verify each cited file:line first (the audit has known line corrections: E-02 is NativeTagLibPinTest:47 and :86, T-02 range is 100-1500 ms); apply in the report's order 1 to 5, 7, 8.
  - Tests: affected classes pass 20 repeated runs, high-risk ones also under CPU load; full unit suite green in dev and prod.
  - Acceptance: every listed finding fixed or, if proven a false positive, listed with evidence in `evidence/T001-notes.md`; no test deleted, disabled or weakened.

## Final acceptance
Independent review PASS bound to the fingerprint, full check green, one commit `test(app): ... [TOR006]`, pushed, GitHub CI green.

## Decisions and evidence
Evidence: `evidence/T001-quality.json`, `evidence/T001-notes.md`.
