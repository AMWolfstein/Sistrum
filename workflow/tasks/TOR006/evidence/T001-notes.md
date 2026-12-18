# TOR006-T001 notes

Scope: TOR003 test audit findings, orders 1-5, 7, 8 in `workflow/tasks/TOR003/audit-report.md`.
No test was deleted, disabled or weakened; test count stays 1203 unit tests (166 suites) in both variants.
No production code under `src/main` was changed.

## Findings

### T-01 (PlaybackCrossfadeTest:1220)
Fixed. Replaced the fixed `Thread.sleep(350)` after the dropped seek with `await { withPlayer { isCrossfading() } }`; the position/crossfade assertions stay. A captured command job can now also be joined for ordering.

### T-02 / T-03 (PlaybackCrossfadeTest, 19 negative waits + overall 23 sleep sites)
Fixed. Every fixed wait before a negative or unchanged-state assertion was replaced by a completion signal:
- mood-radio start/refill tests capture the launched command/refill/preload jobs through the service scope and join them bounded after releasing their gates (start, cancel, analysis flip, library change, failure, finished queue, superseded preload);
- the repeat-all broken-file pass joins the captured play command job;
- the ticker retry test runs explicit `pollAudio()` ticks under `commandMutex` (three periods) and joins a spawned refill job if any instead of sleeping 1500 ms; the crossfade/paused/last-400 ms tests run explicit poll ticks instead of 450/400 ms sleeps;
- the refill commit hook releases the hook through a deferred and joins the refill job instead of sleeping 150 ms;
- the lyrics reread loop is a deadline-bounded condition loop over `render(96_000)`;
- `await` and `awaitListening` now delegate to the shared `awaitCondition` helper.
Remaining fixed sleeps in this file: only the shared polling helper (10 ms) and the intentional simulated slow event at `startStationWithRefillHook` (`delay(300)`, T-04).

### T-04 (PlaybackCrossfadeTest slow library event)
Verified and kept: `delay(300)` inside the simulated slow library-event hook is intentional delay injection; it now runs while the test holds the hook open with a deferred and joins the job.

### T-05 (PlaybackQueueSettingParityTest)
Fixed. Removed the two 300 ms waits after the service had already reached the `beforeSessionLoad` gate; replaced the 50×10 ms and two 20×10 ms loops with positive state/read signals (`BreakableStore.reads`, `maxQueueSize == 1_000 && queue size == 150`); converted the preload render loop from a 200×2 ms budget to a 10 s deadline loop.

### T-06 (MetadataPlaybackParityTest)
Fixed. `tear()` now accepts an `entered` deferred signalled by the recovery gate; both torn-file and restored-session tests wait for the recovery wait to be entered before asserting the decoder is still closed.

### T-07 (PlaybackLyricsParityTest:319)
Fixed. The stale-track refresh command is sent while holding `commandMutex`, its launched job is captured and joined bounded; then the old lyric is asserted. The old `settle()` 2 s sleep was removed: both selection tests now wait for the service observer's reload-start signal and reload completion before asserting.

### T-08 (PlaybackServiceCommandTest)
Fixed. Removed `settle()` (30×10 ms); every former call now waits on a deterministic signal: captured slow/play command jobs are joined, the restore job is captured and joined, the restore-validation gate (`gateEntered`) replaces setup sleeps, the stale-tap test gates the missing lookup and waits for both tap jobs, and the saved-controls test waits for the merged session condition. `awaitCondition`/`idle` delegate to shared helpers.

### T-09 (LibraryScanServiceTest)
Fixed. Removed the 300 ms and 30 ms sleeps after `extractor.active > 0`; the held-busy assertion is made immediately while the blocked extractor cannot finish.

### T-10 (LibraryTimerOwnerTest)
Fixed. The timer-tick test now proves the timer pass completed and re-armed the next interval before asserting that the user run and request count were untouched. The refused foreground test joins the scheduler job via reflection instead of sleeping 300 ms.

### T-11 (InsightRefreshPathTest)
Fixed. Added a dispatch-counting main dispatcher wrapper. Both stale-read tests now wait for the exact main-dispatcher dispatch (and second state-build dispatch) of the stale coroutine and drain the scheduler before asserting, instead of 30×10 ms / 200 ms sleeps. `awaitState` uses the shared suspend condition wait.

### T-12 (ArtistArtworkDatabaseParityTest)
Fixed. Replaced all four 100/200-iteration sleep loops with the shared `awaitTestScheduler` deadline condition wait on the editor state (`thumbnails`, `error`, `draft`, `saved`). The fake provider delays are virtual time advanced by the test scheduler.

### T-13 (MetadataEditViewModelTest:300)
Fixed. The 20×10 ms fixed budget was replaced with a dispatch-counting dispatcher wait for the older read's continuation on the main test dispatcher, then a scheduler drain. The local `await` helper delegates to `awaitTestScheduler`.

### T-14 (MetadataEditParityTest)
Fixed. The registry critical-section edit is started with `CoroutineStart.UNDISPATCHED` so it is suspended on the mutex before `assertFalse(editing.isCompleted)`; the recovery test starts `recover()` with `Dispatchers.IO, UNDISPATCHED` so it suspends on the edit mutex before `assertFalse(recovery.isCompleted)`. No fixed sleeps remain in these tests.

### T-15 (LogPrivacyPathsParityTest)
Fixed. `waitFor` now uses a 10 s deadline condition loop instead of a 200×10 ms budget.

### T-16 (RotatingLogFileParityTest)
Fixed. `waitFor` now uses a 10 s deadline condition loop instead of a 150×20 ms budget.

### T-17 (ShellPlayerServiceParityTest)
Fixed. The 40×10 ms notification wait was replaced by `awaitCommandLockIdle()`, which acquires/releases `commandMutex` with a 5 s timeout so any in-flight transition/notification work has finished. `await` delegates to shared.

### T-18 / W-03 (ShellWidgetProcessDeathParityTest)
Fixed. The 80 ms sleep was replaced by advancing Robolectric's controlled clock by 10 s (`ShadowSystemClock.advanceBy`) and idling the main looper past the would-be tick window; the elapsed label must stay frozen.

### T-19 (LyricsPluginsParityTest)
Fixed. Replaced thread-start sleeps and tight wall-clock bounds:
- stalled write cancel: a wrapping socket output stream signals `writeEntered` when the write starts; the test waits on that latch before cancelling;
- name-resolution cancel: the resolver signals `secondResolving` when the second resolve starts; cancel waits on it;
- rate limiter independence: the waiter is held for a 5 s host interval; the test waits until its thread is parked (`TIMED_WAITING`/`WAITING`/`BLOCKED`), then requires the other host to complete within a generous 2 s (actual is ms) while the waiter is still parked, then interrupts and joins it;
- removed the 150 ms latency bound; widened 2 s time bounds to 10 s and joins to 5 s.

### T-20 (StorageMigrationTest:659)
Fixed. Replaced `delay(100)` with an `onEach { subscribed.complete(Unit) }` first-emission gate awaited with a 5 s timeout before `recordSession`; the second emission is still awaited with 5 s.

### T-21 (ListeningParityTest:424)
Fixed. Same first-emission subscription gate via `onEach { subscribed.complete(Unit) }` instead of `delay(100)` before recording the live session.

### T-22 (SearchScreenStateTest:221)
Fixed. The old provider signals `oldFinished` in a `finally` when cancellation releases it; the test awaits that signal instead of `delay(50)`.

### T-23 (AnalysisServiceParityTest)
Fixed all seven delay sites:
- 206 removed: `stopping.await()` is the completion signal before releasing the new run gate;
- 357 (positive) replaced by `eventually { progress.state == Done }`;
- 491 replaced by `eventually { releases == 1 }`;
- 555 captures the worker jobs, joins them after the deleted-track pass and then asserts no rows;
- 579 captures workers, waits for Done and joins workers before asserting the failed track was not re-picked;
- 606 replaced by asserting exactly two worker jobs launched and `maximum == 2` while two are active;
- 714 removed: `cancelRun()` already joined the cancelled workers; stale gate completion cannot restart them.

### T-24 (AnalysisPowerParityTest:66)
Fixed. `delay(50)` replaced by asserting the service launched no worker jobs while throttled and settings toggles were applied.

### T-25 (NativeAnalysisParityTest)
Fixed. `delay(30)` replaced by polling live thread stacks with a 5 s deadline until an `IO` worker is inside `NativeAnalysisBridge.nativeAnalyze`, then cancelling. The 5 s elapsed assertions were widened to 20 s (generous hang guard).

### T-26 (MetadataPlaybackParityTest:394)
Fixed. Removed the `< 5 s` wall-clock assertion. Teardown must return while the recovery `release` deferred is still incomplete (`!release.isCompleted`); the watchdog remains only as a hang guard and is released/joined after.

### T-27 (LocalLyricsParityTest:272)
Fixed. `beforeLyricsSettingsWrite = { delay(75) }` replaced by an `entered`/`release` deferred gate; the second update is launched `UNDISPATCHED` while the first transaction is held.

### T-28 (ArtistArtworkParityTest)
Fixed. The 300 ms wait before cancelling a body read was replaced by an OkHttp `EventListener.responseBodyStart` latch; the test waits for the body-read start before cancelling. The fake settings' `delay(30)`s were removed and replaced by an `entered`/`release` gate exercised by two `UNDISPATCHED` concurrent `setEnabled` calls.

### T-29 (MusicBrainzParityTest)
Fixed. Both 100 ms waits after service construction were replaced by awaiting the service's init-time cache-cleanup job (`serviceJob` children joined with a 5 s timeout). Current cited lines were re-verified as creation-side-effect guards (not handler delays).

### T-30 (SearchParityTest:694)
Fixed. The busy snapshot is filtered by `LocalDetailSnapshots`; instead of `delay(100)`, the test updates a favorite so a fresh snapshot is emitted, waits for that new emission, and keeps the tracks-preserved assertion.

### T-31 (PlaylistScreenParityTest:219)
Fixed. The local scheduler loop now delegates to the shared `awaitSchedulerConditionSuspend` (10 s bounded, scheduler advanced, 5 ms poll).

### T-32 (sharedLogic LyricsPluginServiceTest)
Verified harmless, no code change: all `delay(20)`/`delay(10)` calls are inside `runTest` with the test scheduler (virtual time, zero real wait; the test asserts `currentTime == 20L`). Documented here rather than changed.

### T-33 (AudioDeviceTest:75)
Fixed in androidTest (cannot run here): the 200 ms sleep was replaced by `awaitPausedPosition`, which polls the native cursor until it is stable for 150 ms within a 5 s deadline and fails if the cursor keeps advancing.

### T-34 (DeviceValidationTest)
Fixed in androidTest (cannot run here): offline and background position sleeps replaced by `waitUntil` conditions on `positionMs` thresholds (15 s); the shell `rmdir` retry loop is deadline bounded (10 s); tap waiting fixed under W-05.

### T-35 (polling helpers)
Fixed. Added shared helpers in `src/test/.../parity/support/TestSupport.kt`: `idleMainLooper`, `awaitCondition`, `awaitConditionWithoutLooper`, `awaitJob`, `joinBounded`, `awaitConditionSuspend`, `awaitTestScheduler`, `awaitSchedulerConditionSuspend` (5-10 ms polling, consistent messages, bounded deadlines). All 37 unit-test wait helpers either delegate to these or were removed (the old `settle` helpers). Added `androidTest/.../parity/support/DeviceTestSupport.kt` for the instrumentation helpers (`awaitDeviceCondition`, `awaitDeviceConditionReporting`, `awaitDeviceConditionOrNull`); `AudioDeviceTest`, `PlaybackDeviceTest`, `ShellDeviceFixture` and `DeviceValidationTest` delegate to it. Remaining direct loops are bounded condition/deadline loops.

### T-36 (ShellWidgetNoPlacementParityTest:47)
Fixed. `await(job)` now uses `joinBounded(job, timeoutMs = 10_000)` (a `withTimeout` around `join`), then idles the main looper.

### S-01 (MetadataEditParityTest registry tests)
Fixed. Re-verified `MetadataEditRegistry` is an instance-scoped class (not a process-wide object); tests still used hardcoded `/tmp` paths and could leave an edit/read recorded on assertion failure. All registry test paths are now unique under the per-test temp root, `startEdit`/`finishEdit` (and `beginRead`/`endRead`) are balanced with `try/finally`, and the critical-section edit is explicitly parked on the mutex.

### S-02 (process-wide playback state)
Fixed. Added `PlaybackStateResetRule` (shared `ExternalResource`) used via `@get:Rule` in all playback, shell, widget, artwork/startup classes that touch process state. Before and after every test (including failures) it resets `state`, `queueState`, `maxQueueSize`, `mutedState`, `lyricsState`, `lyricsPlay`, `lyricsGeneration`, `crossfadeSeconds`, `blendArtworkDuringCrossfade`, `artworkCrossfade`, `moodRadioActive`, app `playbackDependencies` test seams and the session store. Existing per-class resets remain; a newly added global reset is centralized.

### E-01 (NativeTagLibPinTest network/cmake)
Fixed. The unit test still runs its source-text assertions unconditionally, then explicitly gates the fetch/cmake-configure checks with `assumeTrue` on: a cached `mobile/build/taglib-cache/taglib-2.3.2.tar.gz` with the pinned SHA-256, `bash` and `cmake` on PATH. Missing prerequisites now produce an explicit skip message instead of a network download/failure; with the cache and tools present here it ran fully. `mobile/README.md` documents the prerequisite.

### E-02 (git show e03ae81 in 6 files)
Fixed. Cached 43 pinned reference files from `e03ae81` under `mobile/androidApp/src/test/resources/parity/reference/` (scripts, Swift test files, `Localizable.xcstrings`, fixture bundle, TagLib/Analysis sources and licences) and added `TestReference` helpers. `NativeAnalysisParityTest`, `MetadataEditParityTest`, `ReferenceHarnessTest`, `SettingsTranslationParityTest`, `SmartPlaylistParityTest` and `NativeTagLibPinTest` read the cached fixtures; no `git show e03ae81` remains in test code. `repoRoot()` no longer requires `.git` (checked-in directory marker), so shallow clones and tarballs work. Known line corrections (NativeTagLibPinTest:47/:86) were applied.

### E-03 (9 assumeNotNull skip tests)
Fixed. All 9 `assumeNotNull(System.getProperty("sistrum.lyrics.hostLibrary"))` calls in `AndroidLyricsPluginsTest`, `ArtistArtworkParityTest` and `LyricsPluginsParityTest` now call `requireHostLyricsLibrary()`, which uses `assumeTrue` with an explicit skip message naming the Gradle properties. With the host library supplied (our runs) all 9 run and the suites report 0 skipped; without it the skips are explicit and documented in `mobile/README.md`.

### E-04 (tool prerequisites)
Fixed by documentation. Added the host test prerequisites/skip section to `mobile/README.md`: python3, readelf, bash, cmake, TagLib cache, host JNI properties, and the explicit skip conditions. Test tasks still fail loudly for missing `check(process.waitFor() == 0)` cases.

### G-04 (37 wait helpers)
Fixed. See T-35. One shared wait implementation set in `parity/support/TestSupport.kt` (and one instrumentation support file because androidTest is a separate source set); the local helpers are thin delegates or removed.

### G-05 (11 repoRoot duplicates)
Fixed. Removed all 11 local `repoRoot()` definitions; `parity/support/TestSupport.kt` owns `repoRoot()` (finds the root via checked-in `mobile/androidApp` and `mobile/parity` directories, not `.git`). Updated the two references that used `NativeAnalysisParityTest.repoRoot()`.

### G-06 (sha256 / gitText / gitBytes duplicates)
Fixed. Replaced the four local `sha256` functions with the shared `parity.support.sha256`; removed the duplicated `gitText`/`gitBytes` helpers from the six parity files after switching them to cached reference fixtures. The review round 1 also removed the leftover unused `gitBytes`/`gitText` definitions from `TestSupport.kt` (no callers remained).

### W-01 (MetadataEditParityTest meta test)
Fixed. Renamed to `D_TST_03_metadata_edit_reference_inventory_and_port_suites_cover_the_desktop_cases` and strengthened it: asserts the cached desktop reference contains exactly the eleven expected `func test...` cases (exact set), and checks concrete named ported tests exist in each of the three Kotlin port files.

### W-02 (ListeningParityTest name)
Fixed. Renamed to `D_TST_13_listening_tracker_sessions_are_deterministic_for_a_fixed_clock`, matching what the body asserts.

### W-04 (AnalysisServiceParityTest source-text guard)
Accepted as-is. The test is an architecture guard over the analysis source files (no local networking/sync references); the audit marked it acceptable/low, and it does not depend on whitespace or formatting, so no code change was needed.

### Additional timing races found during the repeated load runs
Two pre-existing test-only order races surfaced while running the touched classes repeatedly under parallel CPU load; both were made deterministic without touching production code:
- `SearchParityTest.G_09_cancel_before_optimize_body_releases_busy_and_keeps_marker_off`: `scan.waitForSync()` joins the cancelled optimize job, but the `busy=false` snapshot is published by the job's completion handler just after completion. The test now waits (10 s deadline) for `busy` to become false before asserting the snapshot, instead of asserting in the race window.
- `ShellPlayerServiceParityTest.D_05_D_03_two_pending_play_pause_presses_during_restore_cancel_out`: used to rely on the later `SessionStore` volume save as proof that the two toggle commands ran, which does not order independent command coroutines under load. It now captures the three command jobs while they are pending behind the restore gate, joins each bounded after releasing restore, then asserts the paused state and saved volume.
Also updated the two renamed test references in `mobile/parity/status.tsv` (W-01/W-02 names) so the parity matrix still points at the real tests.

### W-05 (DeviceValidationTest clickUiLabel)
Fixed in androidTest (cannot run here). Removed the 300 ms sleep and the "always true after tap" loop. `waitAndClick` now waits for the control to appear, performs one tap, and the caller's following `waitUntil` owns the effect check; `clickUiLabel` returns false only when the control/bounds are absent.

## Round 1 review fixes (Anubis NEEDS_FIXES)
All nine findings fixed in test code only; no `src/main` changes, no test deleted/disabled/weakened.

- **T-01 (PlaybackCrossfadeTest:1276)** - `D_PLAY_18_seek_for_replaced_track_is_dropped_and_current_seek_finishes_fade`: both seeks now return their launched `Job` (captured while holding `commandMutex` so a fast dropped seek cannot finish before capture). The old-track seek is joined with the bounded shared join before checking the active fade and position; the current-track seek is also joined before the final position/preload wait and render assertion.
- **T-02 (PlaybackCrossfadeTest:1329)** - `D_PLAY_18_new_selection_during_preload_does_not_wait_or_adopt_stale_deck`: captures the non-null blocked preload job after `entered` and before switching to track c (waiting for the job field to be published), then joins that exact job after `release`/`exited`. A nullable lookup after switching is gone.
- **T-05 (PlaybackQueueSettingParityTest:199,281)** - adds test-owned `ControlledPreferencesStore` (a `DataStore<Preferences>` with observable collector deliveries) injected via `dependencies.preferencesStore`. Both restore tests now hold restore at the `beforeRestoredQueueAdopt` gate after `settingsRestored`, where preference handling is active:
  - `a_size_preference_cannot_publish_or_persist_before_restore_finishes`: waits for the active preference collectors, changes the stored limit 500 -> 100 while restore is held, awaits `maxQueueSize == 100` (proving the preference was read and handled), then asserts the published `queueState` object is still the pre-handling instance and the saved session still has 150 tracks; after release the queue and saved session become 100.
  - `a_stale_size_preference_cannot_trim_the_restored_queue`: holds `commandMutex`, writes 100, waits for all three active preference collectors to start delivering that 100 snapshot (`observeDeliveries`), overwrites with 1000 before the handlers can acquire the lock, then releases the lock and awaits `maxQueueSize == 1000` (the handler re-read the fresh value). Asserts no empty queue publication and saved session 150; after release the restored queue stays 150 tracks with limit 1000 and saved session 150.
  - restore-entry `await()` in `createServiceWithHeldRestore` is bounded by `withTimeout(10_000)`; adoption entry remains bounded by the 10 s `await` helper.
- **T-11/T-13 (TestSupport.kt:153, InsightRefreshPathTest:188/212, MetadataEditViewModelTest:302)** - removed `CountingTestDispatcher` and every dispatch-count wait. Each test now waits on a completion signal tied to the specific older request and observed after its stale processing:
  - `InsightRefreshPathTest` overtaken source read: captures the parent `Job` of the `withContext(IO)` child inside the blocked `sourceDeviceId`, registers completion on that request's launched coroutine, and awaits it (while advancing the main scheduler) after release; asserts the stale request had not completed before release.
  - `InsightRefreshPathTest` stale library read: `FakeAnalytics.libraryInsights` captures the parent job of the first blocked read and signals its completion; the test awaits that specific request's completion before releasing the newer listening read, then asserts the newer periods win.
  - `MetadataEditViewModelTest.G_26`: captures the first `completeArtworkPick` coroutine's `Job` from `viewModelScope.children`, waits for the older read to start, releases it, and awaits only that job's completion (the stale-choice check has run) before asserting the newer artwork remains. No array/counter observation remains.
- **T-10 (LibraryTimerOwnerTest:120)** - after `clock.advance()`, observes the timer reaching `completedAdmission.first { it >= active }` via the reflected `MutableStateFlow.subscriptionCount == 1` (bounded `eventually`). With the timer parked on the held manual reservation, restored the pre-delivery assertions: owner requests still 3, `busy` true, no clock interval armed, scans still 2. After delivering the manual request: pending interval `[15.minutes]`, requests 3, scans 3.
- **T-19 (LyricsPluginsParityTest:478,638-644)** - name-resolution fake resolver now waits on a test-held `CountDownLatch` released only in `finally` (no 8 s self-release); asserts the first resolve started and that the 300 ms control deadline throws with the latch still closed (`release.count == 1`), and the cancel path also exits while the latch remains closed. Removed the 10 s elapsed assertion. Host-independence case removes the 2 s elapsed assertion: the first host gets a 600 s interval/1200 s control so its waiter stays parked until interrupted; a separate competing-host thread is joined bounded while `waiterDone.count == 1` (still inside its rate-limit wait), the waiter is confirmed alive/parked, then interrupted and joined bounded, surfacing `LyricsPluginException`.
- **T-30 (SearchParityTest:684-702)** - wraps the updates `StateFlow` so the test observes the busy snapshot being accepted by the merge's updates input, and only then emits the favorite event on the separate input, ordering the busy update before the favorite refresh in the merge. `directValues` is a `CopyOnWriteArrayList` (thread-safe for the Default-thread writer and test reader). Asserts that every state published from the busy hand-off through the favorite refresh is non-null and keeps the same non-empty track ids as before the busy update, in addition to the final equality.
- **S-02 (TestSupport.kt:173-197)** - `resetPlaybackState()` now also clears `dependencies.preferencesStore = null`; after `PlaybackSessionStore.clear()` it calls `forgetPreservationForTest()` so the pre-local-only snapshot and its checked flag are removed too. The store reset runs inside `runBlocking { withTimeout(5_000) { ... } }`; `runCatching` around the reset and `idleMainLooper()` was removed, and any reset failure/timeout is rethrown as a visible `AssertionError` naming the 5 s deadline.
- **W-05 (DeviceValidationTest:902-906)** - added `actionableUiNode(label)` requiring an existing node with positive screen bounds; `clickUiLabel` uses it and returns true only after an injected tap or fallback shell tap is attempted. `waitAndClick` waits until an actionable node exists and `clickUiLabel` returned true (retrying through the bounded `waitUntil` loop if the node disappears before click), so a skipped tap cannot pass silently. Compiled only; device tests not run.
- **Cleanup** - removed the unused `gitBytes`/`gitText` helpers from `TestSupport.kt`, and the local bounded join helper bodies in `ShellPlayerServiceParityTest`, `PlaybackServiceCommandTest` and `PlaybackCrossfadeTest` now delegate to the shared `joinBounded`.
- **Additional test-only races exposed by the round 1 repeats (no production changes)**:
  - `InsightRefreshPathTest.FakeAnalytics` now claims its first-call library/listening gates atomically (synchronized) before incrementing the call counters, so a later revision-triggered request can never steal a gate intended for the older request; the wait conditions use `>= 1` because the initial daily-stats observers can launch more than one refresh before the poll samples, and `listeningCalls == 1` otherwise missed the signal when it reached 2.
  - `InsightRefreshPathTest.tearDown` tracks created view models and cancels/joins their `viewModelScope` jobs (bounded 5 s) and drains the main scheduler before `Dispatchers.resetMain()`, eliminating `Dispatchers.Main is used concurrently with setting it` when a background refresh was still returning to Main during teardown under CPU load.

### Round 1 verification
- `:androidApp:compileDevDebugUnitTestKotlin` and `:androidApp:compileDevDebugAndroidTestKotlin`: green after the round 1 edits.
- Focused run of each touched unit class (PlaybackCrossfadeTest, PlaybackQueueSettingParityTest, InsightRefreshPathTest, MetadataEditViewModelTest, LibraryTimerOwnerTest, LyricsPluginsParityTest, SearchParityTest, ShellPlayerServiceParityTest, PlaybackServiceCommandTest): all green individually.
- Full dev suite on this tree: 166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors (see final verification for repeat and prod).
- 19 touched unit classes (the nine directly edited classes plus all fourteen `PlaybackStateResetRule` users) repeated 20 times, passes 1-20 with `maxParallelForks=4` and two `nice -n 5 yes` CPU-load jobs active throughout. Results appended below.

## Verification
- `:androidApp:compileDevDebugUnitTestKotlin` and `:androidApp:compileDevDebugAndroidTestKotlin`: green.
- Dev full suite (`-PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`): 166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors.
- Prod full suite (same properties): 166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors.
- Repeated runs of all 50 touched unit-test classes: see the final section below (results appended after the run completes).
- Device (`androidTest`) classes were compiled but not run (no phone/emulator available here).

## Not run
- Device tests (`connectedDevDebugAndroidTest`), as they need a USB phone.
- Full lint (TOR007/global check; not part of TOR006).
- Real device `adb backup`/transfer behavior for SEC items (not touched by TOR006).
- A separate `provision.sh` clean-venv run (no provisioning changes were made in TOR006).

## Repeat-run results
- Touched unit-test classes: 50 classes / 639 tests per pass.
- 20 repeated passes over the 50 touched classes used `maxParallelForks = 4` (`-I /tmp/opencode/parallel-tests.gradle`, 4 parallel test JVMs). Passes 5-12 and 13-20 additionally ran with two `nice -n 5 yes` CPU-load jobs active (load average around 12-13 on the 8-core host); the six high-risk classes (T-01 PlaybackCrossfadeTest, T-11 InsightRefreshPathTest, T-12 ArtistArtworkDatabaseParityTest, T-13 MetadataEditViewModelTest, T-19 LyricsPluginsParityTest, T-20 StorageMigrationTest) were in every pass.
- 19 of the 20 clean-loop passes were fully green for all 50 classes. The 20th pass had 638/639 passing: only `ShellPlayerServiceParityTest.D_05_D_03_two_pending_play_pause_presses_during_restore_cancel_out` failed because the async session-writer assertion was ordered before the state assertion; that was fixed by awaiting the saved-volume signal first and then the test class was re-run standalone 20 consecutive times, all green (`shell-extra=1..20 rc=0`).
- `PlaybackLyricsParityTest` was changed after pass 12 to use an unconfined state-flow watcher (the standard Default-dispatcher collector could conflate the brief loading state under load); after that final change it passed passes 13-20 and 20 standalone consecutive runs (`lyrics-extra=1..20 rc=0`). So every touched class has at least 20 green runs on the final code (48 classes 20 passes, ShellPlayer 20 standalone after the last fix, PlaybackLyrics 8 loop passes + 20 standalone after the last fix).
- Earlier load-run findings fixed in test code (no production change): `SearchParityTest.G_09_cancel_before_optimize_body_releases_busy_and_keeps_marker_off` now waits for the completion handler to publish `busy=false`; `ShellPlayerServiceParityTest` pending-toggle test captures/joins the command jobs and awaits the session writer; both are included in all final passes above.
- Final full suites on the final tree (after all fixes, host JNI properties supplied):
  - `:androidApp:testDevDebugUnitTest`: 166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors.
  - `:androidApp:testProdDebugUnitTest`: 166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors.
- Compilation of both unit (`compileDevDebugUnitTestKotlin`) and instrumentation (`compileDevDebugAndroidTestKotlin`) sources is green.

## Final round 1 results (current tree)
- T-01/T-02/T-05/T-10/T-11/T-13/T-19/T-30/S-02/W-05 and cleanup edits are covered by the per-finding notes above; `git diff --check` is clean, **0 files staged**, no files under `src/main` changed, and no test was deleted, disabled or weakened (touched unit-test files: 650 `@Test` before / 651 after; full suites still report 1203 unit tests).
- `:androidApp:compileDevDebugUnitTestKotlin` and `:androidApp:compileDevDebugAndroidTestKotlin`: green on the final tree.
- 19 touched unit classes (the nine directly edited unit classes - PlaybackCrossfadeTest, PlaybackQueueSettingParityTest, InsightRefreshPathTest, MetadataEditViewModelTest, LibraryTimerOwnerTest, LyricsPluginsParityTest, SearchParityTest, ShellPlayerServiceParityTest, PlaybackServiceCommandTest - plus all 14 `PlaybackStateResetRule` users) are 278 tests per pass. **20 of 20 repeated passes were green**, 278 tests / 0 failures / 0 errors / 0 skipped each pass, using `maxParallelForks=4` and two `nice -n 5 yes` CPU-load jobs active for all 20 passes.
- `InsightRefreshPathTest` also passed **20 standalone consecutive runs** under the same CPU-load jobs on the final code.
- `:androidApp:testDevDebugUnitTest`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `:androidApp:testProdDebugUnitTest`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- Device (`androidTest`) sources compile after the W-05 edit; they were **not run** (no phone/emulator).
- Not run: full lint (TOR007) and device tests.

## Round 2 review fixes (Anubis NEEDS_FIXES)
All four findings fixed in test code only; no `src/main` changes, no test deleted/disabled/weakened.

- **T-05 (`PlaybackQueueSettingParityTest:283-320` + pre-settingsRestored guard)**:
  - `U_SET_02_T019_a_size_preference_cannot_publish_or_persist_before_restore_finishes` once again holds restore at `beforeSessionLoad`, before `settingsRestored`, using a new `createServiceWithHeldSessionLoad` helper with `ControlledPreferencesStore` seeded with max queue 100. While held, a settings change (crossfade 7) is actually read and handled (`crossfadeSeconds == 7`), yet the early guard is checked after that preference handling: `maxQueueSize` must still be `MaxPlaybackQueueSize`, the published queue snapshot must be the same pre-handling instance, and the saved session still has 150 tracks. After release the preference limit 100 applies to the adopted queue/session.
  - `U_SET_02_T019_a_stale_size_preference_cannot_trim_the_restored_queue` now lets restore finish and adopt the full 150-track queue under saved limit 500 *before* the stale delivery. It then holds `commandMutex`, writes 100, waits for all active collectors to receive that stale 100 snapshot, writes 1000, and releases the lock. The 100 handler runs against the live non-empty 150-track queue and must re-read 1000: assertions require the queue stays 150 tracks with max 1000 and the saved session stays 150 tracks/max 1000. If the stale 100 were applied, `applyMaxQueueSize(100)` would visibly trim/publish 100 tracks and the test fails on the first 150 assertion.
- **T-11 (`InsightRefreshPathTest:222-243, 306-321`)**:
  - `FakeAnalytics` now holds listening reads keyed by the expected `ListeningRange.THIRTY_DAYS` (`holdListeningRange`, `listeningGate`, `heldListeningCalls`), so startup/stats SevenDays refreshes cannot be mistaken or consume the gate. The test waits for `heldListeningCalls >= 1`, captures `uiState` before releasing the blocked stale library request, awaits that specific stale job's completion, and asserts `assertSame` on `uiState` *before* releasing the held ThirtyDays reading gate; only then releases it and checks the new periods/source. A transient stale publication cannot be overwritten before the assertion.
  - `tearDown` no longer uses `withTimeoutOrNull`. It cancels each created view model's scope, pumps `mainDispatcher.scheduler.advanceUntilIdle()` + main looper in a loop against a visible 5 s real deadline, throws `AssertionError` on non-completion (cleanup failure visible), and always pumps/reset Main, closes storage and clears the root in `finally`, rethrowing any cleanup failure.
- **T-19 (`LyricsPluginsParityTest:460-495`)**:
  - The deadline send now runs on a separate daemon caller thread with failure captured via `AtomicReference`. The test waits bounded for `firstResolving` (5 s), joins the caller with a generous 10 s bound, asserts the caller finished (`!isAlive`), failure is `LyricsPluginException`, and `release.count == 1` (test-held resolver gate still closed). The cancellation path keeps its own bounded caller thread/join; `finally` always counts down the resolver latch, so a broken production deadline fails visibly instead of hanging the worker.
- **T-30 (`SearchParityTest:698-723`)**:
  - `directValues` is collected on `Dispatchers.Unconfined` (inline on the `stateIn` emitter thread before the next StateFlow update), so a blank publication followed by a correct state cannot be conflated away. After waiting for the busy snapshot to enter the updates input, the test performs a deterministic checkpoint on the same ordered input: a non-busy snapshot plus a real favorite update on the first track makes the checkpoint publication observably distinct. It waits for that checkpoint publication (busy must have been processed first in the merge), asserts every publication since the baseline is non-null and keeps the expected non-empty track ids, then performs the actual third-track favorite refresh and awaits its actual changed `isFavorite()` row (not merely any post-baseline emission), re-checking all its publications and the final rows.

### Round 2 mutation proofs (temporary `src/main` mutations, all reverted byte-for-byte)
- **T-05 stale handler:** temporarily made the max-queue collector apply the emission's own limit directly instead of re-reading under the lock. `U_SET_02_T019_a_stale_size_preference_cannot_trim_the_restored_queue` failed: `expected:<150> but was:<100>`. Restored.
- **T-05 early guard:** temporarily removed `settingsRestored.await()` before the max-queue collector. `U_SET_02_T019_a_size_preference_cannot_publish_or_persist_before_restore_finishes` failed: `the early queue limit must stay unchanged before settingsRestored expected:<1000> but was:<100>`. Restored.
- **T-11 stale publication:** temporarily removed the stale-publish guard in `InsightViewModel.refresh`. `D_LST_09_a_stale_source_read_does_not_override_the_newer_choice` failed: `the stale read must not publish while the newer ThirtyDays read is held` (state was `InsightUiState(...)` not same reference). Restored.
- **T-19 deadline:** temporarily removed the deadline/control check from `PlainHttpPluginClient.await` while the resolver latch stayed blocked. `D_LPL_19_plain_transport_bounds_and_cancels_name_resolution` failed at the bounded join with `the control deadline must finish while the resolver gate is closed`, without hanging the test worker (19 s total). Restored.
- **T-30 busy blank state:** temporarily made `LocalDetailSnapshots` publish `LocalDetailSnapshot()` for a busy snapshot instead of filtering it, followed by the normal checkpoint publication. `G_09_local_search_ids_use_one_local_source_keep_disc_order_and_live_favorites` failed: `a busy rebuild never blanks the local detail page expected:<[3 ids]> but was:<[]>` even though the correct state followed. Restored.
- After every mutation, the original file was compared byte-for-byte (`cmp`) and `git diff --name-only -- mobile/androidApp/src/main` was empty.

### Round 2 verification
- `:androidApp:compileDevDebugUnitTestKotlin` and `:androidApp:compileDevDebugAndroidTestKotlin`: green on the final tree.
- Touched unit classes (PlaybackQueueSettingParityTest, InsightRefreshPathTest, LyricsPluginsParityTest, SearchParityTest): **71 tests per pass**, **20 of 20 repeated passes green** (71 tests / 0 failures / 0 errors / 0 skipped each), with `maxParallelForks=4` and two `nice -n 5 yes` CPU-load jobs active for all 20 passes.
- `:androidApp:testDevDebugUnitTest`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `:androidApp:testProdDebugUnitTest`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `git diff --check`: clean; **0 staged**; **no `src/main` changes** (`git diff --name-only -- mobile/androidApp/src/main` empty after all mutation proofs and restores); touched unit-test files 650 `@Test` before / 651 after (unchanged from round 1; full suites still 1203 tests).
- Device (`androidTest`) sources remain compiling; device tests were not run. Full lint remains TOR007/not run.
