# TOR001-T001 independent review

Task: TOR001-T001
Reviewer: Anubis
Snapshot: 581174df37ececf52759b39a3497629e3148c4dc04c700b6676c7c48adea1b03
Findings: []

## Scope
- Uncommitted working tree in /home/amwolfstein/Documents/GitHub/Sistrum on HEAD 8584af7.
- It has 5 modified files (+46/−16) and the untracked workflow/tasks/TOR001/.
- I read PLAN.md and design/01-design.md and 02-implementation.md first.
- I worked read-only in the user repo. Every build and test ran in my own clone with the same diff applied, at /tmp/anubis-tor001.LGeV/c.
- I recomputed the fingerprint with `python workflow/cli.py fingerprint` twice, before and after testing. Both gave 581174df…1b03, which matches the checked value.

## 1. PlayerWidget.kt and PlayerWidgetStore.kt
- **Root cause confirmed in the code.**
  - The old `preferencesDataStore` delegate caches a single instance for the process, created from the first Application that touches it.
  - The old `PlayerWidget` scope was also process-wide.
  - Robolectric creates a new Application per test, but static state persists. So a job left over from an earlier test could still write into the store shared with the next test.
- **Fix:** one serial `limitedParallelism(1)` scope per Application and one DataStore per Application, both held in a synchronized `WeakHashMap` keyed by `applicationContext`.
- **Production behaviour is unchanged.**
  - There is one Application, so there is one scope and one store, and write order is the same as before.
  - Same file: `preferencesDataStoreFile("player_widget")`.
  - Same DataStore scope as the delegate's default (`Dispatchers.IO + SupervisorJob()`).
  - The old delegate had no migrations or corruption handler, and neither does the new code.
  - Both the scope key and the store key use `applicationContext`.
  - The only other user, the `PlayerWidgetStore` constructor default, already passes `applicationContext`.
- **No leaks.**
  - The map values do not reference their keys: the store's `produceFile` captures only a `File`, and the scope holds no Context.
  - Entries drop once an Application is collected, which happens only in tests.

## 2. ShellWidgetNoPlacementParityTest.kt
- **Helper change:** `await` now runs `runBlocking { job.join() }` and then idles the main looper. Before, it polled for 10 s, slept 5 ms between polls, and finished with `assertTrue(job.isCompleted)`.
- **Removed assert is equivalent:** `join()` only returns once the job has completed. The job never uses the Main dispatcher, so no looper pump is needed while it waits.
- **Test body unchanged:** the diff touches only the helper and one unused import. Every assertion in the test body is byte-identical, including the line 81 assertion that failed on GitHub (now line 75).
- **Repeat runs:** in my clone the class passed 20 of 20 consecutive `--rerun` runs.

## 3. mobile/tools/parity/tag_main.cpp
- **Names restored:** lines 101-103 restore `airmedy_bit_depth` and `airmedy_codec` with a one-line comment.
- **Names confirmed:** `git show e03ae81:Packages/NativeTagLib/Sources/NativeTagLib/include/NativeTagLib.h` declares exactly these two names.
- **Pinned shim confirmed:** build.sh compiles the shim unchanged from `git archive e03ae81` (build.sh:309, :349-352).
- **Build check:**
  - In my clone, `bash mobile/tools/parity/build.sh` exited 0 and printed "parity native harness ready".
  - With the HEAD version of tag_main.cpp it exited 1 with "'sistrum_bit_depth' was not declared" at lines 101 and 102, which confirms both the defect and the fix.

## 4. .github/workflows/android-ci.yml
- **Change:** removes only `|| true` and its 2-line comment.
- **Kept:** `test -f build/parity/deps/ffmpeg/lib/libavformat.a` is unchanged.
- **YAML:** parses with PyYAML.
- **Effect:** a broken parity build now fails CI, because `run: |` uses `bash -e`.

## 5. No other changes
- `git status` shows only the 5 files above plus untracked workflow/tasks/TOR001/.
- No tracked file under workflow/ or AGENTS.md changed (`git diff --quiet HEAD -- workflow AGENTS.md` returns no differences).

## My test runs (own clone)
- **Full suite** (host JNI, same flags as checks.json): `:androidApp:testDevDebugUnitTest` ran 1184 tests in 163 suites, with 1183 passing and 0 skipped.
  - The one failure was StandaloneParityTest, which needs the dev debug APK; my fresh clone had none.
  - After `assembleDevDebug` (with the git-ignored Android FFmpeg artifacts copied in), StandaloneParityTest passed 23 of 23.
  - So the suite is effectively 1184 of 1184 in my environment.
- **Widget tests** (`*Widget*`, 17 tests): all pass with host JNI.
  - Without host JNI, 3 other widget tests time out. The exact same 3 fail on unchanged HEAD, so this is an environment requirement, not a regression.

## Notes (non-blocking)
- **N1:** the new `await` has no upper bound. A job that truly hangs would block the test until the Gradle or CI timeout instead of failing in 10 s. This is acceptable: it is deterministic, and the plan forbids time-based waits.
- **N2:** ShellWidgetFavoriteParityTest and ShellWidgetProcessDeathParityTest keep their own time-limited `await` helpers.
  - They now benefit from the per-Application store isolation.
  - Converting them was out of scope for this TOR.
- **N3:** in tests, the DataStores of earlier Applications are never closed explicitly; they are released when those Applications are collected. This affects tests only and is harmless.

## Not run
- Device tests and full lint (out of scope).
- The parity dependencies were rebuilt from a copy of the local cache, not from a clean download.
- GitHub CI itself, which will show after the push.

Verdict: PASS
