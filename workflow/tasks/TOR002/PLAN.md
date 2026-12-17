# Stabilize analysis service cancel test

## Objective and requirements
GitHub Android CI failed again (commit a686899) with 1183/1184: `AnalysisServiceParityTest.D_ANL_08_G_19_setting_toggled_during_a_change_is_busy_and_cancel_pauses_the_run` (AssertionError, test starts at line 656). It passes locally. Find the real race and fix its cause. See `design/01-design.md`.

## Design references
- design/01-design.md
- design/02-implementation.md

## Execution tasks
- [x] T001 — Fix the flaky analysis cancel test.
  - Dependencies: none.
  - Files: AnalysisServiceParityTest.kt (and the analysis service only if the race is a real product bug).
  - Steps: design/02-implementation.md.
  - Tests: the test class passes 30 consecutive runs, also under CPU load; full unit suite with host JNI passes.
  - Acceptance: no assertion removed or weakened; root cause recorded with evidence.

## Final acceptance
All checks.json commands pass; independent review PASS; one commit `fix(test): ... [TOR002]`.

## Decisions and evidence
CI log: failure at AnalysisServiceParityTest.kt:657 on GitHub run for a686899. Suspects: `delay(50)` then `assertEquals(3, h.pending(id))`, `assertEquals(1, analyzer.cancelled.get())` right after `cancelRun()`, `service.isPaused()`.
