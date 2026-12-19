# Fix flaky AnalysisSettingsParityTest G_18_G_19 (GitHub CI failure on b0476ad)

## Objective and requirements
GitHub CI "Test Android app" failed once: `AnalysisSettingsParityTest > G_18_G_19_toggle_busy_guard_failures_retry_and_progress` AssertionError (reported at line 86, the runBlocking lambda). Same test file passed in the local full check. Hypothesis: the "every command is ignored while one runs" asserts (`assertFalse(model.retry())`, `assertFalse(model.saveWorkerChoice())`) race with `setEnabled(true)` finishing and clearing `busy` (AnalysisSettingsModel.command in AnalysisSettingsViewModel.kt:106-120). Make the busy window deterministic in the TEST (hold the command with a gate/deferred until the guard asserts are done), without weakening any assertion. Do not change production code unless the investigation proves a real production bug.

## Design references
- design/01-design.md

## Execution tasks
- [x] T001 — Reproduce, fix and stress the flaky test; scan sibling tests for the same pattern.
  - Dependencies: none.
  - Files: `mobile/androidApp/src/test/.../AnalysisSettingsParityTest.kt` (and its support), other tests only if the same race is proven.
  - Steps: design/01-design.md; first confirm which assertion fails by reproducing under CPU load (loop 50+ runs, capture the assertion message); fix; prove the fixed test fails under a temporary mutation of src/main (e.g. command ignores busy) and the mutation is reverted byte-for-byte; run the class 50x under load; grep other parity tests for assertFalse-on-busy-guard patterns racing a completing command.
  - Tests: full dev and prod unit suites, 1203 tests unchanged.
  - Acceptance: 0 failures in 50 runs under load; no assertion removed or weakened.

## Final acceptance
Independent review PASS bound to the fingerprint, full check green, one commit `test(app): fix flaky analysis settings busy guard test [TOR010]`, pushed.

## Decisions and evidence
Evidence: `evidence/T001-notes.md`. CI log: logs_136240080372.zip (kept in /home/amwolfstein/OpenBot/Shared/Transfers/0ecf7bc3-9a32-4a1a-b329-5932fce16131/).
