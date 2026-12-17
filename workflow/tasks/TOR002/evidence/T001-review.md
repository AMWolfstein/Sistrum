# TOR002-T001 independent review

Task: TOR002-T001
Reviewer: Anubis
Snapshot: 0e0cd0ec9fda1d3257ed0dc1249b7caca1e54e23a41a92c18d2ebde4fa3c4ffe
Findings: []

## Scope
- Uncommitted working tree in /home/amwolfstein/Documents/GitHub/Sistrum on HEAD a686899.
- One modified file (+3/−1): `mobile/androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/analysis/AnalysisServiceParityTest.kt`, plus the untracked workflow/tasks/TOR002/.
- I read PLAN.md and design/01-design.md and 02-implementation.md first.
- I worked read-only in the user repo. Every run happened in my own clone with the same diff applied, at /tmp/anubis-tor002.4v8P/c.
- I recomputed the fingerprint with `python workflow/cli.py fingerprint` twice, before and after testing. Both gave 0e0cd0ec…3c4ffe, which matches the checked value.

## 1. The reasoning is correct (checked against the service code)
- **Workers start inside `setEnabled(true)`.** In `AnalysisService.setEnabled` (AnalysisService.kt:147-176), inside `withContext(NonCancellable)`, the order is:
  1. save the setting;
  2. call `onEnabledChanged`;
  3. `startWorkers()` → `admitAndLaunch()`, which runs `workers = List(count) { scope.launch { worker(...) } }` at :330;
  4. `refresh()`;
  5. return.
  So the workers are already launched on the service scope before `enabling.await()` returns to the test.
- **Without a gate, nothing blocks the worker.** `ScriptedAnalyzer.analyze` (AnalysisTestSupport.kt:47-66) only waits on `gates[path]?.await()`.
  - If the worker reaches that line before the test registers the gate, the analysis completes immediately.
  - Then `cancelRun()` → `stopWorkers()` (cancel, then join) has nothing in flight to cancel, so `cancelled` stays 0.
- **Reproduced independently.**
  - I took the HEAD version of the test and inserted `eventually { h.pending(id) == 0 }` before the old gate line, which forces the slow-runner ordering.
  - It fails with `java.lang.AssertionError: expected:<1> but was:<0>` at the `assertEquals(1, analyzer.cancelled.get())` line.
  - The Gradle console reports `AnalysisServiceParityTest.kt:657`, the line where the test method starts. That matches the CI log, so the report line was the test start, not the assertion.
- **The fix removes the race by construction.** The gate is registered before `h.service(...)`, `start()` and `setEnabled(true)`, so no worker can ever see the path un-gated.
- **The gate does not affect `start()`.** At `start()` analysis is still disabled; otherwise `setEnabled(true)` would return early and the test's `entered` signal would never complete. So `start()` launches no workers and the analyzer is not called before enabling.

## 2. Nothing weakened, same behaviour tested
- **Diff contents:** the diff moves one line, `val gate = analyzer.gate("/Music/one.wav")`, and adds a two-line comment.
- **Assertions:** all assertions and their order are byte-identical, including:
  - the busy checks;
  - `isPaused`, `cancelled == 1`, setting still enabled, `pending == 3`, and progress Done;
  - after `gates.clear()` and `gate.complete`, `pending == 3` after `delay(50)`;
  - `resume`, then pending reaches 0.
- **Same scenario:** the busy guard during a settings change, then Cancel pausing an in-flight pass without changing settings or results, then Resume.
- **Stronger now:** it now always exercises a real in-flight cancel. Before, a fast worker could make it test nothing.

## 3. No other changes
- **No production code changed:** the diff touches only the test file.
- **No workflow internals touched:** `git status` shows only that file plus the untracked workflow/tasks/TOR002/, with no tracked workflow/ or AGENTS.md changes.

## My test runs (own clone, host JNI flags)
- **Unloaded:** `AnalysisServiceParityTest` ran once with no load and passed 29 of 29.
- **Under heavy CPU load:** 20 consecutive `--rerun` runs with 12 `yes` busy loops on 8 cores (load average about 16) passed 20 of 20, each 29 tests with 0 failures, 0 errors and 0 skipped.
- **Full suite:** I did not rerun the full 1184 suite for this one-line test change. The 1184/1184 workflow-check result is relayed, not re-verified by me.

## Notes (non-blocking)
- **N1: same pattern elsewhere.** I scanned all analysis tests (Service, Settings, Power, Mood, Native, Normalization) for the gate-after-start pattern. No other occurrence: every `gate(...)` and `holdAll = CompletableDeferred()` is set before `service.start()` / `setEnabled(true)`. That covers:
  - AnalysisServiceParityTest.kt:131, :150, :506, :527, :574, :607;
  - AnalysisSettingsParityTest.kt:87, :144;
  - AnalysisPowerParityTest.kt:49.
  After this fix the package is clean of it.
- **N2: the remaining `delay(50)` cannot cause a flaky failure.** It precedes a check that the pending count stays at 3 after the gate opens. That is a negative check: on a slow runner it can only pass vacuously, never fail spuriously. Also, `cancelRun()` joins the cancelled workers before returning, so nothing can write after it.
- **N3: the root cause is not shown in the CI log itself.** The log gives only the test name and its start line. The failing assertion is identified from the code and the forced-ordering reproduction above. GitHub CI going green after the push is the final confirmation.

## Not run
- Device tests and full lint (out of scope).
- A full-suite rerun by me (see above).
- GitHub CI.

Verdict: PASS
