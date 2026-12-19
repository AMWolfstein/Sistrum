# TOR010-T001 notes

Scope: root-cause and fix the GitHub CI failure on commit `b0476ad` in `AnalysisSettingsParityTest > G_18_G_19_toggle_busy_guard_failures_retry_and_progress`, then scan sibling parity tests for the same racy pattern. No test was deleted, disabled or weakened; no production code was changed; no staging/commit/push or state-changing `workflow/cli.py` command was run.

Baseline: HEAD `b0476ad` (`chore(app): apply ktlint formatting [TOR009]`); working tree clean except `workflow/tasks/TOR010/`.

## CI failure and reproduction

CI log: `/home/amwolfstein/OpenBot/Shared/Transfers/0ecf7bc3-9a32-4a1a-b329-5932fce16131/logs_136240080372.zip`, file `Test and Build Android/15_Test Android app.txt`. It reported one of 1203 tests failed in the dev unit suite:
```
AnalysisSettingsParityTest > G_18_G_19_toggle_busy_guard_failures_retry_and_progress FAILED
    java.lang.AssertionError at AnalysisSettingsParityTest.kt:86
```
Line 86 is the `runBlocking {` line of the expression-body test. Gradle's console collapses any assertion failure inside an inline `runBlocking` lambda to that lambda's declaration line (verified with a temporary throwaway probe test, removed afterward); the XML stack trace gives the real assertion line.

- **Loaded baseline loop:** I ran the failing test method 60 times from a clean `b0476ad` test/Main state under CPU load: 50 runs with `nice -n 5 yes` CPU-load workers (10 runs with 2 workers, 40 runs with 8 workers) and 10 runs with 16 normal-priority `yes` workers. All 60 passed; the race window is narrow, matching a one-off CI failure.
- **Captured failing assertion:** To confirm the race path without altering production code, I temporarily added a single `Thread.sleep(150)` after `assertTrue(model.setEnabled(true))` in the test (simulating the test thread being preempted after launching the async command). The test failed deterministically; the captured XML stack trace points to the line `assertFalse(model.retry())`. That temporary edit was restored byte-for-byte from a saved copy immediately; the baseline test SHA-256 matched before/after (`2369fa45b77cd3d18f613ad541acdc1b66aaae5f86781a522d688db5906c4019`).
- **Root cause (hypothesis confirmed, no production bug):** `AnalysisSettingsModel.command()` checks `busy`, sets `busy = true` synchronously, launches the operation on `scope` (`Dispatchers.Default`), and clears `busy = false` in `finally` after `service.setEnabled(true)` plus the settings/failures reload complete. The test asserted `assertTrue(model.setEnabled(true))` and immediately called `assertFalse(model.retry())` and `assertFalse(model.saveWorkerChoice())`. If the background coroutine completed `setEnabled(true)` and cleared `busy` before the test thread executed the guard assertions (for example due to CI scheduling/preemption), `retry()`/`saveWorkerChoice()` returned `true` and `assertFalse` failed. The production busy guard itself is correct and unchanged.

## Fix

File changed: `mobile/androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/analysis/AnalysisSettingsParityTest.kt` (test only; 23 insertions, 5 deletions).

In `G_18_G_19_toggle_busy_guard_failures_retry_and_progress`:
- Added a delegated `AnalysisRepository` whose `saveAnalysisSettings` completes `saveStarted: CompletableDeferred<Unit>`, awaits `saveGate: CompletableDeferred<Unit>`, then delegates to `h.repository.saveAnalysisSettings(enabled, workers)`.
- Passed that repository to `h.service(analyzer, repository = gatedRepository)`.
- After `assertTrue(model.setEnabled(true))`, wait with the bounded existing `eventually { saveStarted.isCompleted }` so the command is proven in flight and suspended at the gate (its `finally` cannot clear `busy` until the gate is released). Both existing guard assertions (`assertFalse(model.retry())`, `assertFalse(model.saveWorkerChoice())`) run while the gate is held. A `try/finally` completes `saveGate` even if an assertion fails, then the existing `idle(model)` and all remaining assertions/flow run unchanged.
- All 35 assertion call lines in the test file are an identical multiset before vs after; no assertion was removed or weakened. Later `saveAnalysisSettings` calls (final `setEnabled(false)`) pass through the already-completed gate normally. `h.repository` still owns the `onAnalysisDisabled` callback, so `h.disabledCalls` remains `1`.
- `~/.local/bin/ktlint --reporter=plain <changed test file>` reports 0 findings.

Fixed test SHA-256: `ab20d6cf348b79f4d378ac4a9f2bd1dcb6097a3074bde9cef0b6e2751cdb77b0`.

## Mutation proof (production guard removed, then restored byte-for-byte)

- Saved original `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/AnalysisSettingsViewModel.kt` and SHA-256 `996879ac22d834ffcbe5d7506ae8b4f45f423f70400cb405408d41b5f8c6e7f6` to `/tmp/opencode/tor010/`.
- Temporarily deleted the line `if (_state.value.busy) return false` from `AnalysisSettingsModel.command()`, so commands are accepted while busy.
- Ran the fixed test: it failed (`rc=1`) at the fixed test's line 116, which is `assertFalse(model.retry())` (XML failure text captured in `/tmp/opencode/tor010/mutation-failure.xml`, log in `/tmp/opencode/tor010/mutation-run.log`).
- Restored `AnalysisSettingsViewModel.kt` with `cp`; verified `cmp` identical and SHA-256 `996879ac22d834ffcbe5d7506ae8b4f45f423f70400cb405408d41b5f8c6e7f6` matches the original. `git diff --exit-code -- mobile/androidApp/src/main` is empty (`rc=0`).

## Stress runs after the fix

- Ran `AnalysisSettingsParityTest` (all 5 test methods, including `G_18_G_19_toggle_busy_guard_failures_retry_and_progress`) **50 consecutive times under CPU load** (8 `nice -n 5 yes` workers active throughout; each run used `:androidApp:testDevDebugUnitTest --rerun --tests 'com.amwolfstein.sistrum.parity.analysis.AnalysisSettingsParityTest' -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`). **Result: 50/50 green**, each run `tests="5" failures="0" errors="0" skipped="0"`, 0 failures. (Script log phases: runs 1–25, 26–45, 46–50; the first phase's summary check had a wrong expected count of 6 and marked them FAIL even though its captured XML/log line shows `rc=0 tests="5" failures="0" errors="0"`; the per-run result itself was green and all 5 methods ran.)

## Sibling parity-test scan

Searched `mobile/androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity` and `sharedLogic/src/test` for `assertFalse` on bool-returning guard/command calls, plus `assertFalse` on `busy`/`running`/`loading`/`inFlight`/`pending` state immediately after starting async work, and checked the only Boolean-returning command helper in main (`AnalysisSettingsModel.command`, `LibrarySettingsViewModel.perform`):
- **`AnalysisSettingsParityTest.kt` lines 101–102** (fixed here) was the only test with immediate return-value busy-guard assertions racing an async command's `finally`.
- **`LibrarySettingsViewModel`** callers/tests: no test asserts a Boolean return of `perform()`/`saveSettings()` while a command may finish; `LibraryRelinkRetryTest` holds the service-open or busy-scan condition behind explicit gates and waits for saved state; `LibraryRelinkOutcomeTest` similarly awaits `owner.requests`/repository state.
- **Scheduler/scan tests** (`SearchParityTest`, `LibraryServiceScanTest`, `LibraryScanServiceTest`, `LibraryWorkerTest`, `PlaylistScreenParityTest`) assert `busy == false` only after `waitForSync()`, `eventually`, `advanceUntilIdle`, or explicit completion/join gates, or in synchronous cancel tests (e.g. `SearchParityTest G_09_cancel_before_optimize_registration_releases_busy` where `beforeOptimizeRegistration = { scan.cancel() }` runs synchronously inside `optimizeSearch()` before returning).
- **ViewModel/state tests** (`LyricsPluginSettingsViewModelTest`, `MetadataEditViewModelTest`, `ArtistArtworkDatabaseParityTest`, `SearchScreenStateTest`, `LibrarySettingsStateTest`) use `runCurrent`/`advanceUntilIdle`, wait helpers, or pure state objects; no immediate post-launch busy-guard return assertions.
- No other parity test was changed.

## Verification

- `:androidApp:testDevDebugUnitTest --rerun -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `:androidApp:testProdDebugUnitTest --rerun -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `@Test` counts before/after: **1203 unit / 383 device** unchanged; no test deleted/disabled/weakened.
- `git diff --check`: clean. **0 staged**, no commit/push. Only changed file: `AnalysisSettingsParityTest.kt` + untracked `workflow/tasks/TOR010/` evidence; `src/main` has empty `git diff`.
- Intermediate note: one full dev run failed 2 `PlaylistScreenParityTest` cases with transient `Dispatchers.Main is used concurrently with setting it` (same pre-existing flake seen during TOR009; unrelated to this test's change, which uses `Dispatchers.Default` only); a clean rerun of the full dev suite passed 1203/1203, as did the full prod suite.

## Not run

- Device/instrumentation tests (`connectedDevDebugAndroidTest`); not touched, not run here.
- Full lint/release build, GitHub CI, and official `workflow/cli.py check` (Horus runs the official check).
