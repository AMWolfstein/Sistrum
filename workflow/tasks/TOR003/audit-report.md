# TOR003 test-code audit report

- **Date:** 2026-12-18
- **Scope:** test sources only under `mobile/`: `**/src/test/**`, `**/src/androidTest/**`, `mobile/tools/**` test helpers (fixtures and resources not judged).
- **Snapshot:** `main` at `00faafd`, working tree clean except the untracked `workflow/tasks/TOR003/` folder.
- **Mode:** report only. No test, app, build or workflow file was edited, deleted or disabled; nothing was staged, committed or pushed.
- **Desloppify runs:** read-only on a temporary copy under `/tmp/opencode/tor003/copy` (repo not touched; mirror copy under `workflow/` filtered out because it is not real test code).

## 1. Headline counts

| Item | Count |
|---|---|
| Kotlin test files | 271 (171 app unit, 77 app instrumented, 23 shared unit) |
| `@Test` methods found | 1,736 (app unit 1,184, androidTest 383, shared unit 169; the device suite reports 385 runs, e.g. parameterised cases) |
| Direct assertion calls in test bodies | 7,156 (median 17 lines per test, mean 20.3) |
| Desloppify Kotlin findings in test files | **5,021** in 242 files: ktlint 4,993, structural 26, flat_dirs 2 |
| Desloppify C++ findings in test/C++ helper files | **9** (5 cppcheck informational/likely false positives, 2 orphaned helpers, 2 test-coverage noise) |
| `Thread.sleep` sites | 83 in 25 files: 25 bounded polling loops, 15 iteration-budget loops, 43 fixed waits |
| `delay()` calls in tests | 54 sites in 27 files (many are bounded polls or fake-clock/test-scheduler delays; fixed waits listed in 3.2) |
| Tests longer than 60 lines | 38 (largest 127 lines) |
| Test classes | 12 files with more than 25 tests; 26 files over 500 LOC |
| Duplicated wait helpers | 37 helper definitions in 7 shapes (`await` 21, `idle` 7, `awaitCondition` 3, `settle` 2, `awaitState` 2, `awaitReady`, `awaitListening`) |
| Tests skipped by `assumeNotNull` | 9 (3 files) |
| Disabled/ignored tests (`@Ignore`, `@Disabled`, commented-out `@Test`, Gradle excludes) | 0 found |
| Tests with zero assertions after resolving helpers | 0 (40 tests have no inline assert but delegate to asserting helpers) |

Headline judgement: the suite is large and assertion-dense, not thin. The dominant risk is **timing**, split into two classes under the severity key below: a **high** fixed wait or tight time bound directly gates a **positive** assertion and can flake on a slow CI runner; a fixed wait before a **"stays the same" / negative** check cannot make a slow runner fail, but can let a broken test pass falsely (medium). None of these are the already-fixed TOR001/TOR002 races; those patterns are not left elsewhere (see 3.8). The Desloppify bulk is formatting noise (ktlint).

**Top 5 risks (after round-1 review):**
1. **Tight wall-clock bounds in `LyricsPluginsParityTest` (T-19)**: asserts `< 150 ms` at `:542` and `< 2 s` at `:311, :327, :382`, each after a fixed `sleep(50)` to let a worker thread start. The sharpest flake candidate in the suite.
2. **Positive-gating fixed waits and iteration budgets (high)**: `StorageMigrationTest.kt:659` `delay(100)` before an awaited emission (T-20); budget loops before positive assertions in `InsightRefreshPathTest.kt:188, 229`, `ArtistArtworkDatabaseParityTest.kt:417, 440, 452, 462`, `MetadataEditViewModelTest.kt:300` (T-11/T-12/T-13); `PlaybackCrossfadeTest.kt:1220` `sleep(350)` before `assertTrue(isCrossfading())` (T-01).
3. **"Stays the same" fixed waits that can pass falsely (medium)**: 19 sites in `PlaybackCrossfadeTest.kt` (still playing "a", attempts stay 3, no retry, still Paused), plus `PlaybackQueueSettingParityTest.kt:195`, `MetadataPlaybackParityTest.kt:338, 409`, `PlaybackLyricsParityTest.kt:319`, and other negative/guard waits (T-02, T-05, T-06, T-07 and the medium timing rows).
4. **Environment-dependent tests and silent skips (medium)**: `NativeTagLibPinTest.kt:114-189` downloads TagLib with `curl` and runs `cmake` in a unit test; 6 test files depend on `git show e03ae81:...`; 9 Lua host tests silently skip through `assumeNotNull` when `-PlyricsHostLibrary` is absent (E-01..E-03).
5. **Shared process-wide state (medium)**: `MetadataEditParityTest.kt:375, 390` mutates production `MetadataEditRegistry` with hardcoded `/tmp` paths and no reset on failure; `PlaybackService` globals are reset by hand in each class (S-01, S-02).

## 2. Part 1: Desloppify

### 2.1 Kotlin scan (scope `mobile/`)

Command (in the copy): `python -m desloppify --lang kotlin scan --path /tmp/opencode/tor003/copy --state /tmp/opencode/tor003/state.json --skip-slow`. Completed, 24,842 open issues overall; filtered to test paths. Findings under `workflow/runtime/codegraph/cgc/mirror/mobile/...` were discarded as a copy of the same files.

| Detector | Findings | Files | Tier |
|---|---|---|---|
| `ktlint_violation` | 4,993 | 242 | 2 |
| `structural` | 26 | 26 | 3 |
| `flat_dirs` | 2 | 2 | 3 |
| **Total** | **5,021** | **242** | |

There were no `security`, `signature` or other detector findings in Kotlin test files.

**ktlint top rules (58 distinct rules, 4,993 findings):**

| Rule | Count |
|---|---|
| A multiline expression should start on a new line | 1,770 |
| Function name should start with a lowercase letter (except factory methods) and use camel case | 621 |
| Expected newline before `.` | 599 |
| Expected a blank line for this declaration | 293 |
| Argument should be on a separate line (unless all arguments can fit on a single line) | 237 |
| Newline expected before closing parenthesis | 236 |
| Exceeded max line length (140) | 227 |
| Imports must be ordered lexicographically without empty lines, `java`/`javax`/`kotlin` last | 180 |
| Replace `;` with newline | 117 |
| Missing spacing after `,` | 104 |
| Unexpected indentation (0) (should be 12) | 89 |
| First line of body expression fits on same line as function signature | 81 |
| Missing newline before `)` | 60 |
| Expected newline before `?.` | 42 |
| Missing newline after `(` | 40 |
| Missing space between declarations/annotations | 39 |
| Missing trailing comma before `)` | 37 |
| Other 41 rules | 221 |

Notes:
- 621 "function name should start lowercase" hits are the intentional parity test names starting with requirement codes (`D_ANL_...`, `U_SET_...`, `G_...`) in 108 files. This rule is a false positive for this naming convention unless names are changed.
- Largest ktlint files: `PlaybackCrossfadeTest.kt` 231, `StorageMigrationTest.kt` 165, `LyricsPluginsParityTest.kt` 161, `AppNavigationTest.kt` 127, `MetadataEditParityTest.kt` 126, `FullScreenPlayerTest.kt` 115, `ArtistArtworkParityTest.kt` 108, `PlaylistScreenParityTest.kt` 103, `ArtistArtworkDatabaseParityTest.kt` 98, `SmartPlaylistParityTest.kt` 92.

**structural (26):** one finding per file, `Large file: large (<N> LOC)`:

| File | LOC | | File | LOC |
|---|---|---|---|---|
| `androidTest/.../parity/device/DeviceValidationTest.kt` | 936 | | `test/.../parity/artwork/ArtworkPipelineParityTest.kt` | 913 |
| `androidTest/.../AppNavigationTest.kt` | 1,070 | | `test/.../parity/audio/PlaybackCrossfadeTest.kt` | 1,431 |
| `androidTest/.../ui/navigation/FullScreenPlayerTest.kt` | 1,136 | | `test/.../parity/browse/LibraryBrowseParityTest.kt` | 566 |
| `androidTest/.../ui/navigation/AdaptivePlayerTest.kt` | 941 | | `test/.../parity/browse/LibraryBrowserActionsParityTest.kt` | 707 |
| `test/.../parity/analysis/AnalysisServiceParityTest.kt` | 929 | | `test/.../parity/edit/MetadataEditParityTest.kt` | 1,264 |
| `test/.../parity/listening/ListeningParityTest.kt` | 738 | | `test/.../parity/playback/PlaybackServiceCommandTest.kt` | 936 |
| `test/.../parity/playlists/PlaylistParityTest.kt` | 928 | | `test/.../parity/playlists/PlaylistScreenParityTest.kt` | 875 |
| `test/.../parity/plugins/ArtistArtworkDatabaseParityTest.kt` | 521 | | `test/.../parity/plugins/LyricsPluginsParityTest.kt` | 843 |
| `test/.../parity/scan/LibraryServiceScanTest.kt` | 982 | | `test/.../parity/search/SearchParityTest.kt` | 841 |
| `test/.../parity/settings/PlaybackQueueSettingParityTest.kt` | 540 | | `test/.../parity/shell/ShellMediaResumptionParityTest.kt` | 586 |
| `test/.../parity/smart/SmartPlaylistParityTest.kt` | 777 | | `test/.../parity/standalone/StandaloneParityTest.kt` | 1,187 |
| `test/.../parity/storage/StorageMigrationTest.kt` | 1,294 | | `test/.../parity/tags/ArtworkParityTest.kt` | 636 |
| `sharedLogic/src/test/.../parity/domain/DomainPolicyTest.kt` | 646 | | `sharedLogic/src/test/.../parity/lyrics/LyricsParserParityTest.kt` | 521 |

**flat_dirs (2):**
- `mobile/androidApp/src/test/kotlin/com/amwolfstein/sistrum`: Directory overload: 13 files, 7 child dirs (combined 34).
- `mobile/androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/components`: Directory overload: 22 files, 0 child dirs.

Assessment: treat the ktlint block as one low-severity hygiene item (formatting, mostly auto-fixable). What matters for reliability is the manual audit below.

### 2.2 C++ scan (`--lang cxx`)

Command: same copy, state `/tmp/opencode/tor003/state-cxx.json`, `--skip-slow`. 891 open issues overall; test/helper files only:

| File | Detector | Summary | Assessment |
|---|---|---|---|
| `mobile/androidApp/src/test/cpp/offline_output.cpp` | cppcheck_issue | "Found an exit path from function with non-void return type that has missing return statement" (×2, error) | Likely false positive: the TU `#include`s `ffmpeg_player.cpp`; the two flagged functions are JNI `void` handlers at lines 24 and 30. Not a defect, but worth excluding this pattern from cppcheck if it runs in CI. |
| `mobile/androidApp/src/test/cpp/offline_output.cpp` | cppcheck_issue | style: `slot` can be declared as reference to const | Informational |
| `mobile/androidApp/src/test/cpp/audio_vectors.cpp` | cppcheck_issue | information: limiting analysis of branches | Informational |
| `mobile/tools/parity/tag_main.cpp` | cppcheck_issue / orphaned / test_coverage | information; "orphaned file (137 LOC)"; "untested module" | False positive: standalone harness binary built by `build.sh`, not imported by Kotlin. |
| `mobile/tools/parity/analyzer_main.c` | orphaned / test_coverage | "orphaned file (80 LOC)"; "untested module" | Same as above: standalone harness entry point. |

C++ verdict: no real defect in the C++ test helpers. `shellcheck` on `tools/parity/build.sh`, `generate.sh` and `tools/provision.sh` gives one SC2054 warning (`build.sh:204`) on the intentional comma-separated FFmpeg configure list; `finish_tags.py` compiles cleanly.

## 3. Part 2: Manual audit

Method: scripted pass over all 271 test files (test boundaries, length, assertion count, sleep/delay presence), then manual reading of every sleep/delay context, static mutable state, `assume`/ignore markers, helper definitions, and the largest tests. Severity key (restated after round-1 review): **high** = a fixed wait or tight time bound directly gates a **positive** assertion, so it can flake on a slow runner and must be fixed first; **medium** = a fixed wait before a **negative / "stays the same"** assertion (can pass falsely when work is merely late, but cannot flake on a slow machine), a limited retry budget that can time out under load, or duplicated/global-state risk; **low** = deterministic held-state sleep, bounded polling helper (CPU cost/consistency), meta/weak assertion, or cosmetic cleanup.

### 3.1 Timing findings (flake-prone first)

| ID | File:line | Class | Severity | Suggested fix |
|---|---|---|---|---|
| T-01 | `test/.../parity/audio/PlaybackCrossfadeTest.kt:1220` | Fixed `Thread.sleep(350)` after `seek("a")` before positive assertions on crossfade state (`assertTrue(isCrossfading())`, `assertEquals(0L, positionMs())`) | **high** | Replace the sleep with a deadline-bounded condition wait on `isCrossfading()` (the class already has `await`/`awaitListening`), then assert position. |
| T-05 | `test/.../parity/settings/PlaybackQueueSettingParityTest.kt:195, 276` | `Thread.sleep(300)` before asserting saved/queue value is unchanged (`:195`); `:276` is a setup wait before `setMaxQueueSize(1_000)` | **medium** | Wait on a signal that the subscriber/service really reached the held point (gate, `entered.await()`), then assert. |
| T-06 | `test/.../parity/edit/MetadataPlaybackParityTest.kt:338, 409` | `Thread.sleep(200)` then `assertFalse(hasOpenDecoderForTest())` (decoder stays closed) | **medium** | Wait for decoder-release signal/idle counter, then assert. |
| T-07 | `test/.../parity/lyrics/PlaybackLyricsParityTest.kt:319` | `Thread.sleep(100)` then assert old lyric stays shown | **medium** | Signal that the stale intent has been delivered and drained, then assert. |
| T-09 | `test/.../parity/scan/LibraryScanServiceTest.kt:182, 207` | Fixed sleeps 300 ms / 30 ms then `assertTrue(scanner.currentSnapshot().busy)` while `extractor.blocked = true` and after `eventually { extractor.active.get() > 0 }` | **low** | Deterministic held-busy check: the blocked extractor cannot complete the scan, so the sleep only slows the test. Optional clean-up: assert busy from the observed active signal instead of sleeping. |
| T-11 | `test/.../parity/listening/InsightRefreshPathTest.kt:188, 229` | `repeat(30) { advanceUntilIdle; idle(); Thread.sleep(10) }` before period assertions (300 ms budget) | **high** | Wait until the UI state reaches the expected library/listening periods (condition with generous deadline) before asserting. |
| T-12 | `test/.../parity/plugins/ArtistArtworkDatabaseParityTest.kt:417, 440, 452, 462` | Iteration-capped loops (`0 until 100` / `200`, `Thread.sleep(10)`) then positive asserts on thumbnails/errors/draft/saved | **high** | Keep a wait-for-condition with a real deadline; remove the sleep-only budget or make the condition the gate. |
| T-13 | `test/.../parity/edit/MetadataEditViewModelTest.kt:300` | `repeat(20) { testScheduler.advanceUntilIdle(); Thread.sleep(10) }` before `assertArrayEquals(newer, draft.artwork)` | **high** | Advance the test scheduler until the state condition holds (bounded by deadline), not a fixed 200 ms budget. |
| T-19 | `test/.../parity/plugins/LyricsPluginsParityTest.kt:311, 327, 382, 542` with start sleeps `:323, 386, 539` | Elapsed-time bounds asserted (`< 150 ms` at :542, `< 2 s` at :311/327/382) after a fixed 50 ms "thread started" sleep | **high** | Instrument completion instead of sleeping: have the worker signal when it is actually in `send`/blocked, then cancel/measure. Widen or drop the 150 ms wall-clock bound (assert ordering/termination rather than latency). |
| T-20 | `test/.../parity/storage/StorageMigrationTest.kt:659` | `delay(100)` "let the collector subscribe" before `recordSession`, then 5 s `withTimeout` on the emission | **high** | Use `launch(start = UNDISPATCHED)` or a subscribed signal; record only after the collector is confirmed active. |
| T-21 | `test/.../parity/listening/ListeningParityTest.kt:424` | `delay(100)` after launching collector on `Dispatchers.Default`, before `recordSession`, then `withTimeout(5_000)` await | **medium** | Start the collector undispatched or await a "collecting" signal before writing. |
| T-08 | `test/.../parity/playback/PlaybackServiceCommandTest.kt:395, 608` | `Thread.sleep(300)` before restore/session assertions; `settle()` = 30 × (10 ms sleep + idle) | **medium** | Wait for the restore completion/queue state condition; drain idle until quiescent (`advanceUntilIdle`-style) instead of fixed 300 ms. |
| T-10 | `test/.../parity/scan/LibraryTimerOwnerTest.kt:122, 142` | `Thread.sleep(300)` before asserting timer requests stay at 3 / pending empty | **medium** | Advance the fake clock/scheduler and assert after a known scheduler point; for "does not happen" checks wait on a completed job or counter. |
| T-14 | `test/.../parity/edit/MetadataEditParityTest.kt:404, 1000` | Sleep(100)/`delay(300)` then `assertFalse(editing.isCompleted)` / `assertFalse(recovery.isCompleted)` | **medium** | Use an entered-signal (gate/latch) to prove the operation is blocked, then assert the negative. |
| T-15 | `test/.../parity/settings/LogPrivacyPathsParityTest.kt:94` | `repeat(200) { ... Thread.sleep(10) }` (2 s budget) then `assertTrue(...)` | **medium** | Convert to deadline-based `eventually`-style wait with a generous timeout. |
| T-16 | `test/.../parity/settings/RotatingLogFileParityTest.kt:160` | `repeat(150) { ... Thread.sleep(20) }` (3 s budget) then `assertTrue(...)` | **medium** | Same: wait on the file writer condition with a deadline. |
| T-17 | `test/.../parity/shell/ShellPlayerServiceParityTest.kt:418` | `repeat(40) { idle(); Thread.sleep(10) }` before `assertNull(...)` notification checks | **medium** | Wait on notification-manager state drain (or a posted-work completion) instead of a fixed 400 ms. |
| T-18 | `test/.../parity/shell/ShellWidgetProcessDeathParityTest.kt:185` | `Thread.sleep(80)` before asserting elapsed label is frozen | **low** | The ticker period is longer than 80 ms, so this passes regardless; assert against a time source or wait for a would-be tick window with a controlled clock. |
| T-23 | `test/.../parity/analysis/AnalysisServiceParityTest.kt:206, 357, 471, 535, 559, 586, 694` | `delay(50–100)` after starting/awaiting service events before negative checks (and `:357` before `Done` assertion) | **medium** | For the `:357` positive assertion, wait for `Done` with `eventually`. For the others, prefer signals (job completion, drain gate) over fixed grace periods. |
| T-24 | `test/.../parity/analysis/AnalysisPowerParityTest.kt:66` | `delay(50)` then assert no worker was started | **medium** | Assert after the held gate is released/drained, or after a recorded admission signal, not after a fixed delay. |
| T-25 | `test/.../parity/analysis/NativeAnalysisParityTest.kt:212` (+ time asserts `:203, 220`) | `delay(30)` to let analysis start before cancel; asserts native run finished in `< 5 s` | **medium** | Wait for the native "started" callback before cancelling; replace 5 s wall-clock bounds with generous CI-safe bounds or ordering signals. |
| T-28 | `test/.../parity/plugins/ArtistArtworkParityTest.kt:358, 469, 473` | `delay(300)` after request headers before cancelling; `delay(30)` in preference fakes | **medium** | Signal when the client is blocked reading the body before `job.cancel()`; the fake delays are harmless but should be a controlled gate if ordering matters. |
| T-22 | `test/.../parity/search/SearchScreenStateTest.kt:221` | `delay(50)` after releasing the old search before asserting the new query | **low** | Assert after the job completes or a recorded emission instead of a grace delay. |
| T-30 | `test/.../parity/search/SearchParityTest.kt:694` | `delay(100)` after emitting a busy snapshot before assertions | **low** | Wait for the view model state condition. |
| T-26 | `test/.../parity/edit/MetadataPlaybackParityTest.kt:394` | Wall-clock assert `< 5 s` for teardown | **low** | Keep as a hang guard only if generous; prefer timeout on the underlying await. |
| T-33 | `androidTest/.../parity/audio/AudioDeviceTest.kt:75` | `Thread.sleep(200)` then assert paused position is unchanged | **medium** | Wait for pause state (position stops changing) rather than sleeping; assert position equal to the last observed value. |
| T-34 | `androidTest/.../parity/device/DeviceValidationTest.kt:277, 515, 890, 468` | `sleep(1_200)`/`sleep(1_500)` before checking playback advances >250/400 ms; `sleep(300)` after synthetic tap; shell cleanup loop sleeps 200 ms | **medium** | Use the class's `waitUntil` on `positionMs` thresholds; for tap effects, poll on the resulting state rather than sleeping once. |
| T-04 | `test/.../parity/audio/PlaybackCrossfadeTest.kt:1027` | `delay(300)` inside a test hook (simulated slow library event) | **low** | Intentional delay injection; keep, but prefer a gate if it is meant to order two events. |
| T-27 | `test/.../parity/lyrics/LocalLyricsParityTest.kt:272` | `beforeLyricsSettingsWrite = { delay(75) }` to overlap two writes | **low** | Deterministic version: use a `CompletableDeferred` gate the test opens after the second write is launched. |
| T-29 | `test/.../parity/integrations/MusicBrainzParityTest.kt:82, 210` | `delay(100)` inside a local test HTTP server handler | **low** | Probably intentional slow-server simulation; fine, but a named constant would document intent. |
| T-31 | `test/.../parity/playlists/PlaylistScreenParityTest.kt:219` | `delay(5)` with test scheduler virtual time | **low** | Virtual time only; harmless. |
| T-32 | `sharedLogic/src/test/.../lyrics/LyricsPluginServiceTest.kt:69, 83, 131, 135, 168` | `delay(20)` / `delay(10)` inside provider fakes and coroutine test | **low** | Virtual time in coroutine tests; harmless unless switched to real dispatchers. |
| T-35 | Polling helpers with deadline (25 `Thread.sleep` sites): `PlaybackCrossfadeTest.kt:115, 190, 222`; `ArtworkPipelineParityTest.kt:665`; `PlaybackServiceCommandTest.kt:100`; `StartupLifecycleTest.kt:57, 138`; `PlaybackLyricsParityTest.kt:404, 423`; `MetadataEditViewModelTest.kt:391`; `MetadataPlaybackParityTest.kt:492`; `PlaybackQueueSettingParityTest.kt:536`; `ShellMediaResumptionParityTest.kt:116`; `ShellPlayerServiceParityTest.kt:95`; `ShellWidgetFavoriteParityTest.kt:112, 121`; `ShellWidgetParityTest.kt:81`; `ShellWidgetProcessDeathParityTest.kt:92, 101`; `DeviceValidationTest.kt:905, 914`; `PlaybackDeviceTest.kt:222, 230`; `ShellDeviceFixture.kt:129`; `AudioDeviceTest.kt:36` | Bounded polling loops | **low** | These are the safer pattern (condition + deadline). Clean-up only: share one implementation, use a consistent exception message, keep sleeps small (5–20 ms). |
| T-36 | `test/.../parity/shell/ShellWidgetNoPlacementParityTest.kt:47` | `await(job)` is `job.join()` with no timeout after the TOR001 fix (carried N1) | **low** | Add a `withTimeout` around `join()` so a stuck job fails fast with a clear message instead of hitting the Gradle test timeout. |
| T-02 | `test/.../parity/audio/PlaybackCrossfadeTest.kt:277, 479, 713, 744, 801, 830, 848, 877, 906, 970, 1011, 1054, 1057, 1075, 1169, 1203, 1266, 1316, 1321` | Fixed `Thread.sleep(80–1500)` before negative / "stays the same" assertions (still playing "a", dailyAttempts stays 3, rankCalls stays 2 "must not retry", queue unchanged, radio off, still Paused); `:970` is a setup wait with no direct assertion, and `:1266` is mixed (largely negative `assertFalse(hasPreloaded())` after `exited.await`) | **medium** | These do not flake but can pass falsely when the async effect is late. Wait for the in-flight job/event to complete (or for a recorded counter to stop changing within a controlled gate), then assert the negative. Replace the setup sleep at `:970` with the existing condition wait (it only adds runtime). |
| T-03 | `test/.../parity/audio/PlaybackCrossfadeTest.kt` overall | 23 sleep sites in one file: 1 positive-gating site counted in T-01, 19 pass-falsely/setup sites in T-02, 3 poll-helper sites; slowest suite | **medium** | Fold into the T-01/T-02 fix; the file also dominates ktlint noise (231 findings) and is the largest test file (1,431 LOC, 57 tests). |

Remaining fixed/loop-budget `Thread.sleep` sites not in their own row: `PlaybackQueueSettingParityTest.kt:236` (200×2 ms preload loop, low), `:283/:433/:491` (repeats of 10 ms, medium, same fix as T-05), `MetadataPlaybackParityTest.kt:387` (8 s watchdog that releases a gate, low), `:431` (500×5 ms preload loop, low), `InsightRefreshPathTest.kt:188/229` (counted in T-11), `LyricsPluginsParityTest.kt:768` (30 ms pause in fake streaming output, low).

### 3.2 Other timing findings in `delay()` (non-sleep)

Already listed above as T-11, T-13, T-14, T-20, T-21, T-22, T-23, T-24, T-25, T-27, T-28, T-29, T-30, T-31, T-32. No other fixed `delay` was found outside bounded polling loops or test-scheduler virtual time.

### 3.3 Shared static / global state

| ID | File:line | Class | Severity | Suggested fix |
|---|---|---|---|---|
| S-01 | `test/.../parity/edit/MetadataEditParityTest.kt:375, 390` using production `internal object MetadataEditRegistry` (`main/.../MetadataEditService.kt:41`) | Process-wide singleton with `editing` set and monotonically growing `epochs` map, addressed by hardcoded `/tmp/epoch-track.flac` and `/tmp/epoch-lock-track.flac`; no reset hook and no cleanup on failure | **medium** | Add a test-only `reset()`/unique per-test temp path, and `try/finally` `finishEdit` so a failed assertion cannot leak a locked path into later tests in the same JVM. |
| S-02 | `test/.../parity/audio/PlaybackCrossfadeTest.kt:53-108`, `test/.../parity/playback/PlaybackServiceCommandTest.kt:73-89`, `test/.../parity/shell/ShellWidgetParityTest.kt:60-75`, and the other shell/widget/service tests | Production singletons (`PlaybackService.state`, `queueState`, `moodRadioActive`, `moodRadioBackendOverride`, session store) are mutated and reset by hand in each class's `@Before`/`@After` | **medium** | Extract a shared JUnit rule/base helper that resets all process-wide playback state after every test (including on failure), so a new global cannot be forgotten by one class. |
| S-03 | `test/.../parity/shell/ShellMediaResumptionParityTest.kt:576-592` | `RecordingMediaSessionShadow` companion has mutable `@Volatile` fields | **clean** | It has `reset()` called in `@Before` (line 83) and `@After` (line 104); keep it and consider `@Synchronized` if tests ever run in parallel. |
| S-04 | `androidApp/build.gradle.kts:275` | `unitTests.isReturnDefaultValues = true` | **low** | Framework calls that are not shadowed silently return defaults (0/null/false) instead of throwing, which can make unit tests pass against unimplemented framework behavior. Leave as is for Robolectric-heavy suite, but be aware when adding tests that depend on new framework calls. |

No top-level mutable `var` and no mutable state in test `object` singletons other than S-03 were found. `Version13Database`/`Version15Database` are immutable schema fixtures; `DeviceClock`/`DeviceTree` are stateless.

### 3.4 Environment-dependent and conditionally skipped tests

| ID | File:line | Class | Severity | Suggested fix |
|---|---|---|---|---|
| E-01 | `test/.../parity/tags/NativeTagLibPinTest.kt:114-189` (`D_DEP_03_cmake_only_builds_a_taglib_tree_tied_to_the_verified_archive`) | Runs `bash mobile/NativeTagLib/fetch.sh`, which downloads TagLib from taglib.org with `curl` when the cache is missing, then runs `cmake` configure in a unit test | **medium** | Move to an integration/pinned-dependency suite or gate on `assumeTrue(cachePresent)`; unit tests should not need network or cmake. |
| E-02 | `NativeAnalysisParityTest.kt:236, 264`; `MetadataEditParityTest.kt:792, 1113`; `ReferenceHarnessTest.kt:21, 39-98, 192`; `SettingsTranslationParityTest.kt:45, 117`; `SmartPlaylistParityTest.kt:736, 760`; `NativeTagLibPinTest.kt:70-80, 202` | Tests in 6 files run `git show e03ae81:...` against real history | **medium** | CI uses `fetch-depth: 0` (`android-ci.yml:46-49`), so it works there; a shallow clone, source tarball or detached export fails. Either mention this in contributor docs or cache the reference text as a fixture under `src/test/resources`. |
| E-03 | `AndroidLyricsPluginsTest.kt:237, 262, 323, 355`; `ArtistArtworkParityTest.kt:229, 257`; `LyricsPluginsParityTest.kt:174, 204, 548` | 9 tests call `assumeNotNull(System.getProperty("sistrum.lyrics.hostLibrary"))` | **medium** | They are silently skipped whenever the build is not given the provisioned host Lua library (`-PlyricsHostLibrary=...`, `androidApp/build.gradle.kts:92-95`). GitHub CI does pass it (`android-ci.yml:120-122`), so they run there; a plain local `./gradlew test` skips them without saying so. Consider making the property required in the main test task, or print an explicit skip count, so a missing native Lua build is not mistaken for green coverage. |
| E-04 | `NativeAnalysisParityTest.kt:52, 255, 264` and `test/.../tags/*` | Spawns `python3`, `readelf`, `git` and host binaries | **low** | Expected for parity tools; document tool prerequisites in the mobile README and ensure the test task fails loudly (it does: `check(process.waitFor() == 0)`) when tools are absent. |

### 3.5 Giant files and giant tests

- **Files:** the 26 files in 2.1 (500–1,431 LOC). Worst: `PlaybackCrossfadeTest.kt` (1,431 LOC, 57 tests), `StorageMigrationTest.kt` (1,294, 34), `MetadataEditParityTest.kt` (1,264, 37), `StandaloneParityTest.kt` (1,187), `FullScreenPlayerTest.kt` (1,136, 28), `AppNavigationTest.kt` (1,070, 42), `LibraryServiceScanTest.kt` (982, 30), `AdaptivePlayerTest.kt` (941), `DeviceValidationTest.kt` (936), `PlaybackServiceCommandTest.kt` (936), `AnalysisServiceParityTest.kt` (929, 29), `PlaylistParityTest.kt` (928), `ArtworkPipelineParityTest.kt` (913), `PlaylistScreenParityTest.kt` (875), `LyricsPluginsParityTest.kt` (843), `SearchParityTest.kt` (841, 27).
- **Giant test methods (>60 lines, 38 total):** top are `DeviceValidationTest.kt` `M001_realFolders` 127, `StandaloneParityTest.kt` `D_DOM_31_..._D_SYN_28` 123, `ShellMediaResumptionParityTest.kt` `D_03_D_24_media_browser_discovery...` 112, `ArtistArtworkDatabaseParityTest.kt` `G_24_editor_results_bind...` 103, `DeviceValidationTest.kt` `M001_upgradeKeepsData` 100, `SmartPlaylistParityTest.kt` `D_DOM_20_D_PLN_10_D_TST_04_decodes_desktop_json...` 99, `PlaybackDeviceTest.kt` `D_PLAY_35_service_publishes_a_media_session_token` 94, `SmartPlaylistParityTest.kt` `D_DOM_21_..._where_clause` 90, `SearchParityTest.kt` `G_09_local_search_ids...` 89, `DatabaseAnchorMigrationTest.kt` `D_DB_33_v15_anchor_table...` 85, `LibrarySettingsDeviceTest.kt` `U_SET_05_library_folders...` 84.
- **Suggested fix:** split the largest classes by scenario group (crossfade vs mood radio; widget vs service; tags vs artwork) and extract setup/fakes into fixtures; break the >100-line tests into arrange/act/assert helpers without reducing assertions. Medium severity, mostly maintainability and test-failure diagnosis cost.

### 3.6 Duplicated helpers

| ID | Duplication | Locations | Severity | Suggested fix |
|---|---|---|---|---|
| G-04 | Wait helpers: 37 definitions, 7 shapes | `await` (21 defs) e.g. `PlaybackCrossfadeTest.kt:110`, `MetadataPlaybackParityTest.kt:487`, `ShellWidgetFavoriteParityTest.kt:107`, `AudioDeviceTest.kt:32`, `PlaybackDeviceTest.kt:226`, `ShellDeviceFixture.kt:125`; `idle` (7) e.g. `PlaybackServiceCommandTest.kt:93`, `StartupLifecycleTest.kt:50`; `awaitCondition` (3); `awaitState` (2); `settle` (2: `PlaybackLyricsParityTest.kt:400`, `PlaybackServiceCommandTest.kt:606`); `awaitReady`; `awaitListening`; plus `eventually` (`ScanTestSupport.kt:234`) and local `awaitDetails` (`SearchParityTest.kt:683`) | **medium** | Move one deadline-based `await(condition, timeout, message)` and one `idleMainLooper()` into a shared `test/.../parity/support/` file; make the current helpers delegate to it. |
| G-05 | `repoRoot()` duplicated | 11 files: `NativeAnalysisParityTest.kt:63`, `MetadataEditParityTest.kt:1122`, `MetadataEditViewModelTest.kt:396`, `ReferenceHarnessTest.kt:203`, `SettingsTranslationParityTest.kt:126`, `LyricsPluginsParityTest.kt:739`, `SmartPlaylistParityTest.kt:769`, `StandaloneParityTest.kt:1070`, `DescriptorAccessTest.kt:42`, `NativeTagLibPinTest.kt:210`, `TagLibParityTest.kt:276` | **low** | One shared helper. |
| G-06 | `sha256()` / `gitText()` / `gitBytes()` duplicated | `sha256` in 4 files (`ArtworkPipelineParityTest.kt:911`, `StandaloneParityTest.kt:1055`, `ArtworkParityTest.kt:634`, `TagLibParityTest.kt:271`); `gitText` in 4 (`MetadataEditParityTest.kt:1113`, `ReferenceHarnessTest.kt:192`, `SettingsTranslationParityTest.kt:117`, `SmartPlaylistParityTest.kt:760`) plus `gitBytes` in `NativeTagLibPinTest.kt:202` | **low** | Shared reference-git helper and shared hashing helper. |

### 3.7 Weak or meta assertions and naming

| ID | File:line | Class | Severity | Suggested fix |
|---|---|---|---|---|
| W-01 | `MetadataEditParityTest.kt:790-798` (`D_TST_03_metadata_edit_test_inventory_ports_the_desktop_cases`) | Only asserts that the three Kotlin test files exist and that the old Swift file contains `"func test"`; does not verify the port inventory its name claims | **low** | Either check a concrete inventory (e.g. mapping of desktop test names to Kotlin tests) or rename/remove the meta test. |
| W-02 | `ListeningParityTest.kt:322-331` (`D_TST_13_listening_tests_use_a_deterministic_clock_and_never_sleep`) | Name says tests never sleep; the body only checks two trackers produce equal timestamps for the same fixed `t0` | **low** | Rename to what it asserts (e.g. "tracker sessions are deterministic for a fixed clock") or add the actual source scan if that was the intent. |
| W-03 | `ShellWidgetProcessDeathParityTest.kt:183-187` | "Elapsed label stays frozen" is checked after only 80 ms while the ticker is slower, so the assertion cannot catch a tick within the window | **low** | Advance a controlled clock past a tick boundary and assert the label, after T-18. |
| W-04 | `AnalysisServiceParityTest.kt:796-819` (`D_ANL_21_analysis_is_local_only`) | Asserts on source file text (forbidden words like `java.net`, `sync_`) rather than behavior | **low** | Acceptable as an architecture guard; consider moving all such source-text guards to one tagged architecture test so a formatting refactor does not cause unrelated failures. |
| W-05 | `androidTest/.../DeviceValidationTest.kt:887-891` | `clickUiLabel` falls back to `shell("input tap ...")`, then sleeps 300 ms and returns `true` regardless of whether the tap had any effect | **low** | Return success only when the target state changes, or let the caller's `waitUntil` own the check (it mostly does). |

No assertion-free tests, tautological assertions (`assertTrue(true)`, `assertEquals(x, x)`, constant-only checks) or tests whose only assertion is a non-null constant were found. The 40 tests with no inline assert call all call asserting helpers (verified by resolving each helper definition).

### 3.8 What was checked and is clean

- **TOR001 pattern (shared widget scope/DataStore):** fixed in production, and all four widget test classes now either poll with a deadline or, in `ShellWidgetNoPlacementParityTest.kt:47`, `join()` then `idle()`; the only residue is T-36 (no timeout on `join`).
- **TOR002 pattern (gate registered after `setEnabled(true)`):** the four gates in `AnalysisServiceParityTest.kt:506, 527, 607, 665` are all registered before starting/enabling; the class documents the rule at `:665`. None remain in the other analysis test classes.
- **Disabled tests:** no `@Ignore`, `@Disabled`, `@SdkSuppress`, commented-out `@Test`, Gradle `exclude` for tests, or early `return` skips were found.
- **Android framework fallback:** `unitTests.isReturnDefaultValues = true` exists (S-04); noted, not a defect.

## 4. Findings summary (manual audit)

| Class | High | Medium | Low | Total rows |
|---|---|---|---|---|
| Timing (T-xx) | 6 | 18 | 12 | 36 (covering 83 sleep sites + 54 delay sites) |
| Shared state (S-xx) | 0 | 2 | 1 | 3 (plus S-03 clean note) |
| Environment / conditional skips (E-xx) | 0 | 3 | 1 | 4 |
| Giant files / tests | 0 | 1 | 0 | 1 (26 files, 38 tests) |
| Duplicated helpers (G-xx) | 0 | 1 | 2 | 3 |
| Weak/meta assertions (W-xx) | 0 | 0 | 5 | 5 |
| **Total** | **6** | **25** | **21** | **52** |

High rows (6): T-01 (`PlaybackCrossfadeTest:1220` only), T-11, T-12, T-13, T-19, T-20. Round-1 relabels: T-05, T-06, T-07 high → medium (unchanged-state / "stays the same" checks); T-09 high → low (deterministic held-busy check); the seven other `PlaybackCrossfadeTest` sites previously in T-01 moved to T-02 (medium).

Desloppify adds 5,021 Kotlin findings (4,993 ktlint, 26 large-file, 2 flat_dirs) and 9 C++ findings (all informational or false positives).

## 5. Recommended order of follow-up TORs (most flake-prone first)

| Order | Proposed TOR | Scope | Why first | Acceptance idea |
|---|---|---|---|---|
| 1 | **Flake: positive-gating timing bounds and fixed waits (high)** | T-19 (`LyricsPluginsParityTest` 150 ms bound + 2 s bounds after thread-start sleeps), T-20 (`StorageMigrationTest:659`), T-11 (`InsightRefreshPathTest:188, 229`), T-12 (`ArtistArtworkDatabaseParityTest:417, 440, 452, 462`), T-13 (`MetadataEditViewModelTest:300`), T-01 (`PlaybackCrossfadeTest:1220`) | These are the only rows where a fixed wait or tight wall-clock bound gates a **positive** assertion, so they can fail on a slow or loaded runner. T-19 (150 ms) is the sharpest; the budget loops are next. | Each listed line replaced by a condition/signal wait with a generous deadline; no wall-clock threshold tighter than a test timeout unless justified; affected classes pass repeated runs (≥20, some under CPU load) |
| 2 | **Flake: "stays the same" / negative waits that can pass falsely (medium)** | T-02 (19 `PlaybackCrossfadeTest` sites: 277, 479, 713, 744, 801, 830, 848, 877, 906, 970, 1011, 1054, 1057, 1075, 1169, 1203, 1266, 1316, 1321), T-03, T-05, T-06, T-07; other negative/guard waits T-08, T-10, T-14, T-15, T-16, T-17, T-21, T-23, T-24, T-25, T-28 | Same fixed-wait pattern but before negative or unchanged-state assertions: cannot flake on a slow runner, yet can pass falsely when async work is merely late. Separate batch so it does not displace the real highs. | Each wait replaced by a completion/gate signal or condition wait; negative assertion kept; `PlaybackCrossfadeTest` still has 3 bounded poll helpers only |
| 3 | **Device timing waits and low timing clean-up** | T-33 (`AudioDeviceTest:75`), T-34 (`DeviceValidationTest:277, 515, 890, 468`), plus T-09 (deterministic held-busy sleep), T-18, T-22, T-26, T-27, T-29, T-30, T-31, T-32, T-35, T-36 (polling helpers, unbounded `join()`, virtual-time/fake delays) | Device sleeps remain medium flake candidates on slow hardware; the rest are low-cost clean-ups (`await(job)` without timeout can hang until Gradle timeout) | `waitUntil` conditions on `positionMs` instead of one-shot sleeps; bounded `join()`; device suite rerun on phone; harmless delays documented |
| 4 | **Test isolation: global singletons** | S-01, S-02 (MetadataEditRegistry fixed `/tmp` paths; manual PlaybackService resets) | Failures can leak state to later tests in the same JVM, causing hard-to-trace order-dependent flakes | Reset hook/unique paths; shared reset rule; tests pass in reverse/random order |
| 5 | **Environment & silent skips** | E-01..E-04 (network/cmake in unit test, git e03ae81 history in 6 files, 9 `assumeNotNull` tests) | Tests that depend on downloads/history/tooling fail or silently vanish outside the happy path | `NativeTagLibPinTest` dependency test moved or gated; CI explicitly provisions `lyricsHostLibrary` so the 9 tests run (or they are documented skips); dependency documented |
| 6 | **Giant files/tests split** | 26 large files, 38 tests >60 lines | Maintainability and slow failure diagnosis; splitting also makes the timing fixes reviewable | Target files under ~500 LOC where practical; no assertion removed |
| 7 | **Duplicated helpers** | G-04..G-06 (37 wait helpers, 11 repoRoot, 4 sha256, 4 gitText) | Reduces the chance that the next fix misses one copy (exactly how a stale `await` survived before TOR001) | One shared support file; duplicates delegate or deleted |
| 8 | **Weak/meta assertions & naming** | W-01..W-05 | Low impact, mostly honesty of test names | Renamed or strengthened as listed |
| 9 | **ktlint hygiene on test sources** | 4,993 findings in 242 files (D-01) | Cosmetic; can be auto-formatted in one pass, but would conflict with the fixes above if done first | `ktlintFormat` on test files or baseline; decide policy for the 621 code-style test names |

Optional C++ housekeeping (can fold into order 9): document or suppress cppcheck's `offline_output.cpp` include false positive and the standalone `tag_main.cpp`/`analyzer_main.c` "orphaned" reports.

## 6. What could not be checked

- **No tests were run**, by design (TOR003 is report-only; no Gradle or device commands executed). Severity is based on code reading, not on observing failures; no run was attempted under CPU load to reproduce the fixed-wait sites.
- **Desloppify state was not written into the repo**; the `evidence/T001-quality.json` referenced in the design is expected to be produced by the workflow `check`, and I did not run `cli.py` or write evidence.
- **Round-1 review applied:** Anubis reviewed the first version and required severity corrections: fixed waits before "stays the same" checks moved from high to medium, the deterministic held-busy check moved from high to low, the 6th git-dependent file added, and `sharedLogic/src/test` paths corrected. A second review is pending.
- **Static analysis is heuristic**: assertion counts include helper calls only after manual resolution; tests that are weak without being tautological (e.g. asserting only non-emptiness) and runtime-only behavior (actual flake rate, real device timings, network/cmake availability on CI) were not measured.
- **C++ cppcheck false-positive determination** is from reading `offline_output.cpp`; I did not run an exhaustive cppcheck pass to confirm zero real warnings.
- **Device-test flake behavior** was judged from code only; the 385-test device run passed earlier in M002, so device timings on other hardware are unknown.
