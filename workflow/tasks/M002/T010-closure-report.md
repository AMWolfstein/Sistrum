# M002-T010 closure report

- Author: Ptah. Date: 2026-12-17.
- Base: `main` at `8f2acf5` (T009). Final task: T010 (final regression, documentation revalidation, closure).
- Status: T010 implemented and staged (uncommitted); full lint started once but stopped at user request after about 5 hours with no report. Review and commit are Horus/Anubis steps.

## What was done in M002

T001–T009 implemented the Sistrum 1.0.0 rebrand and Android-only standalone migration:

| Task | Commit | Result |
| --- | --- | --- |
| T001 | `fa6af8d` | Sistrum identity, `com.amwolfstein.sistrum` / `.dev`, version `1.0.0`/`10000`, `sistrum://`, repository links, user agents, storage IDs and hardened version bump script. |
| T002 | `9ad293f` | Renamed 615 files to `com.amwolfstein.sistrum`; JNI, CMake and native libraries renamed to `sistrum_*`; database schema and anchor intact. |
| T003 | `8f82f03` | CI and release workflows target `main`; tag workflow accepts `1.0.0`; Sistrum artifact/secret documentation; website, appcast and download automation removed. |
| T004 | `719501b` | Option C Sistrum icons (adaptive, monochrome, legacy, round, About and splash assets); old Airmedy icon assets removed. |
| T005 | `34c22ec` | `sharedLogic` converted from Kotlin Multiplatform to `com.android.library`; expect/actual inlined; `:sharedLogic:testAndroidHostTest` kept as an alias; JetBrains Compose wrappers removed. |
| T006 | `fd11864` | Relocated 7 `sync` tests, removed 53 dead sync strings across all 13 locales, added offline local-file coverage, documented permissions and cleartext use, recorded that no animated-artwork feature exists. |
| T007 | `7a8643f` | Android-only docs rewrite, catalog cleanup, historical parity notes, issue template, locale wording fixes, upstream attribution restored. |
| T008 | `fdabd7c` | Latest stable dependency and tooling upgrades; codec/API checks; FFmpeg 9.1, Lua 5.5.1, Kotlin 2.5.0, AGP 9.5.3, Gradle 9.9.4; host parity harness stays pinned to FFmpeg 9.0.2 for golden fixtures. |
| T009 | `8f2acf5` | Prod release APK reduced from 24,156,199 to 11,518,503 bytes (−52.32%) with WebP icons, size-optimized native builds, trimmed unreachable TagLib formats, hidden symbols, C-only unwind metadata, and compressed `jniLibs`/`dex`; Looper source evaluated and not adopted. |
| T010 | this change | Clean build regression, fresh host suites, connected device suite, docs revalidation, FFTW `-Oz` analysis timing, clean-state prod release rebuild, closure report. Full lint started once but stopped at user request after about 5 hours with no report. |

## Final acceptance

- **Sistrum 1.0.0 builds in dev and prod with the new IDs and icon:** clean-state `assembleDevDebug` and `assembleProdDebug` succeeded; badging shows `com.amwolfstein.sistrum.dev` and `com.amwolfstein.sistrum`, versionCode `10000`, versionName `1.0.0`, minSdk 31, targetSdk 37, arm64-v8a. Prod release build from clean state is recorded below.
- **Both unit suites pass; no test deleted, disabled or weakened:** shared 171 tests and app 1,205 tests passed with 0 failures/errors/skips. Counts are unchanged from T005–T009. One pre-existing flaky widget test failed once in a full run, passed alone and on full rerun (details below); no test was edited.
- **Database schema unchanged; attribution and licenses intact:** no schema version, table or migration was changed after T002 (T002 review confirmed schema and `airmedy_database_anchor` intact). `LICENSE` is unchanged; `NOTICES` and bundled license texts carry the same upstream attributions with updated dependency versions. No source code changed in T010; it changes documentation and adds this report.
- **Closure report lists dependency changes, size results and unexecuted checks:** below.

## Checks executed

### 1. Clean-state builds and fresh host suites

- **Provisioning from clean state:** `./mobile/gradlew -p mobile clean` removes `mobile/androidApp/build/ffmpeg/include`; reran `bash mobile/tools/provision.sh` (175 s) to restore the pinned FFmpeg 9.1 headers and libraries (FFmpeg arm64 build plus the font-subset Python environment). Documented this required order in `mobile/README.md`.
- **Clean debug builds:** `./mobile/gradlew -p mobile :androidApp:assembleDevDebug :androidApp:assembleProdDebug` succeeded after provisioning.
  - `androidApp-dev-debug.apk`: 35,904,765 bytes, package `com.amwolfstein.sistrum.dev`, version `1.0.0`/10000, arm64-v8a, 10 native libraries, compressed `classes.dex` (deflate) and compressed native libraries.
  - `androidApp-prod-debug.apk`: 35,904,201 bytes, package `com.amwolfstein.sistrum`, same version/SDK/native/dex properties.
- **Host JNI:** rebuilt from the changed CMake (`rm -f mobile/build/host-jni/*.so; cmake -S mobile/androidApp/src/main/cpp -B mobile/build/host-jni; cmake --build mobile/build/host-jni --parallel 4`).
- **Fresh shared suite:** `./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest --rerun-tasks --no-build-cache` -> **171 tests, 0 failures, 0 errors, 0 skipped** (JUnit XML 08:59).
- **Fresh app suite:** `./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest --rerun --no-build-cache -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`:
  - First full fresh run: 1,205 tests, **1 failure** — `ShellWidgetNoPlacementParityTest.D_03_U_TRAY_02` expected saved `before` snapshot but saw empty; `BUILD FAILED in 4m 27s`.
  - Same test alone (`--tests ...ShellWidgetNoPlacementParityTest --rerun --no-build-cache`): passed (`BUILD SUCCESSFUL in 10s`).
  - Full fresh retry (`--rerun --no-build-cache`): **1,205 tests, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESSFUL in 3m 24s`; JUnit XML 09:12).
  - This reproduces the suspected baseline flake recorded in `design/01-design.md` before T001; the test was not modified or weakened.

### 2. Connected device suite (phone present)

- **Device:** OPPO CPH2307, Android 15 (API 35), arm64-v8a, 1080x2400, kernel page size 4096. USB debugging authorized; screen unlocked. Only the `dev` flavor (`com.amwolfstein.sistrum.dev`) was installed; prod app and user media were not touched.
- **First run via Gradle:** `ANDROID_SERIAL=4ae58ea6 ./mobile/gradlew -p mobile :androidApp:connectedDevDebugAndroidTest` -> 385 tests, **372 passed, 13 failed**:
  - 12 failures: ColorOS/Android 15 refuses test-time runtime permission grants (`UiAutomation.grantRuntimePermission(POST_NOTIFICATIONS)` -> `SecurityException: Neither user 2000 nor current process has android.permission.GRANT_RUNTIME_PERMISSIONS`), affecting `DeviceValidationTest.M001_backgroundPlayback`, `.M001_airplaneMode`, `PlaybackDeviceTest` (2), and `ShellSurfacesDeviceTest` (8). These are device-policy failures before the scenarios ran, not app assertions.
  - 1 failure: `DeviceValidationTest.M001_realFolders` timed out waiting for the SAF folder picker result (`folders=[] error=null`).
- **Re-run on the same connected phone with permission pre-granted:** installed the built dev APK with `adb install -g` (notification permission `granted=true`), installed `androidApp-dev-debug-androidTest.apk`, and ran the same instrumentation directly: `adb -s 4ae58ea6 shell am instrument -w -r com.amwolfstein.sistrum.dev.test/androidx.test.runner.AndroidJUnitRunner` -> **385 tests, 0 failures** (`OK (385 tests)`, 413 s). The SAF picker scenario passed on this clean run, confirming the first failure was a timing flake. The installed dev APK used compressed dex and compressed native libraries, so the device suite also exercised app start with that packaging (debug build; signed release install is still to do).
- **Workaround documented:** `mobile/README.md` records the `adb install -g` + direct instrumentation workaround for vendor phones that refuse test-time permission grants.

### 3. Full lint (not completed; stopped at user request)

- Command (one invocation, detached): `./mobile/gradlew -p mobile :androidApp:lint :androidApp:lintProdRelease --console=plain`.
- Result: **not completed and no report generated.** The run started at 10:45 and after 5 h 10 min was still in `:androidApp:lintAnalyzeProdRelease` and `:androidApp:lintAnalyzeDevDebug` (the other lint analysis tasks reported `UP-TO-DATE` from the earlier partial run). No `lint-results` HTML, XML or text report exists. The user stopped it at 15:55; it was not rerun. No lint pass/fail claim is made.
- No lint errors were suppressed, no baseline file or lint configuration was added.

### 4. Clean-state prod release build

- **Clean-state build:** `./mobile/gradlew -p mobile clean --console=plain` succeeded in 17 s and removed the generated FFmpeg headers as expected. Reran `bash mobile/tools/provision.sh` to restore the pinned FFmpeg 9.1 headers and libraries, then built with `./mobile/gradlew -p mobile :androidApp:assembleProdRelease -x lintVitalAnalyzeProdRelease --console=plain` (the `-x` skip is the user-approved local release build setting): `BUILD SUCCESSFUL in 43s` (84 actionable tasks: 38 executed, 39 from cache, 7 up-to-date).
- **APK:** `mobile/androidApp/build/outputs/apk/prod/release/androidApp-prod-release-unsigned.apk`, **11,518,503 bytes (10.98 MiB)**, SHA-256 `b56a079cb4ef4da2e9f2713e2e6a9a9bf9b1a08843a9c8cd710ebe9b177828d5`. Package `com.amwolfstein.sistrum`, versionCode `10000`, versionName `1.0.0`, targetSdk 37, `arm64-v8a`. Size and SHA-256 match the T009 final APK exactly. The APK is unsigned as expected because no release keystore is available (`apksigner verify` reports `DOES NOT VERIFY` / missing `META-INF/MANIFEST.MF`).

### 5. Analysis timing with FFTW `-Oz` (host comparison)

- **Method:** built FFTW 3.3.11 on the host twice: the pre-T009 parity build (configure default `-O3 -fomit-frame-pointer -mtune=native ...`, used by `mobile/tools/parity/build.sh`) and a copy with the T009 FFTW flags (`-Oz -fPIC -ffunction-sections -fdata-sections -fno-asynchronous-unwind-tables -fno-unwind-tables`). Linked both against the identical unmodified NativeAnalysis bridge and pre-T009 host FFmpeg 9.0.2/aubio 0.4.9 static libraries; ran a small in-process harness on the same fixtures, pinned to one CPU while other physical cores generated steady load to keep the CPU P-state stable (the laptop's frequency changed between runs without this, producing bimodal timings). Outputs were checked bit-for-bit.
- **Result (60 s WAV built by looping `sample.wav`; 6 total runs per side across 3 component masks; mean ms):**

| Components | Pre-T009 FFTW (`-O3`) | FFTW at `-Oz` | Difference |
| --- | ---: | ---: | ---: |
| Full analysis (`All`: FFmpeg + aubio) | 1,098.0 ms | 1,121.0 ms | +2.1% |
| Aubio only (tempo/onset; FFTW user) | 217.2 ms | 215.8 ms | −0.64% |
| FFmpeg only (unchanged libs, sanity check) | 887.5 ms | 884.9 ms | −0.29% |

- All 12 result doubles were bit-identical between both builds on `sample.wav` and the 60 s WAV. The host full-analysis difference is about +2% (roughly +23 ms per 60 s of audio, ~0.1 s per 6-minute track); the aubio-only difference is within noise. **Conclusion:** `-Oz` on FFTW is safe for analysis performance; no code change needed. Caveats: host measurement uses the parity harness FFmpeg 9.0.2/aubio `-O2`, not the Android arm64 FFmpeg 9.1 build; on-device timing was not measured.

## Checks not executed

- **Full lint (`:androidApp:lint` and `:androidApp:lintProdRelease`):** not completed. Started once on 2026-12-17 and stopped at user request after 5 h 10 min with no report (see section 3); not rerun. No lint pass or findings are claimed.
- **Signed release build and APK signing:** no release keystore/password/Last.fm credentials on this machine; the release APK is unsigned.
- **Remote GitHub Actions runs:** CI, Build, Tag, Release and Changelog workflows were not triggered; no tag, prerelease, release asset or manifest publication was created. `android-v1.0.0` is absent and `https://github.com/AMWolfstein/Sistrum/releases/tag/android-v1.0.0` returns HTTP 404 (the releases page returns 200 but has no releases).
- **Live Last.fm verification:** no test account/credentials; login, scrobble, favorite sync and disconnect round-trip were not exercised live.
- **Live online provider lookups:** LRCLIB, lrc.red, Wikimedia and MusicBrainz calls were not exercised against the network; bundled/plugin behavior is covered by host and device tests with local fixtures/mocks.
- **16 KB page-size physical device boot:** all 10 native libraries have 0x4000 LOAD alignment, RELRO layout unchanged from baseline, and `zipalign -c -P 16 4` passes; the connected phone uses 4096-byte pages, so a 16 KB-kernel device install/boot was not run.
- **`testProdDebugUnitTest`:** only the documented dev debug app suite (1,205 tests) was run fresh; the prod debug variant was built but its duplicate unit-test task was not separately run. The shared suite is 171 tests.
- **pnpm/node-id3 execution:** Node/pnpm are not installed; the hand-updated lockfile integrity was checked against the npm registry in T008 but `pnpm install`/tests were not run.
- **Measured but not applied options (user decision):** audio-only FFmpeg allow-list (~4,019,287 B projected APK saving, drops video/other codecs), restoring stored `jniLibs`/dex for smaller installed footprint, restoring TagLib's unreachable formats.
- **Manual hardware/UI checks:** audible gapless/crossfade output, launcher icon on a physical home screen, manual corrupt-file tag error, TalkBack/large-text, folding/window resize, and system volume/route changes were not manually performed (automated device suite passed 385 tests; see phone checklist below).

## Documentation revalidation

- **Versions:** checked README/mobile README/catalog against `mobile/gradle/libs.versions.toml`, wrapper and native scripts: Gradle 9.9.4, AGP 9.5.3, Kotlin 2.5.0, Compose BOM 2026.12.00, Room 2.8.5, Platform 37.2, Build Tools 37.0.0, NDK 30.0.16248370, CMake 4.1.2, FFmpeg 9.1, Lua 5.5.1, TagLib 2.3.2, aubio 0.4.9, FFTW 3.3.11, JDK 21. No stale old-version strings remain in active docs.
- **README release/install link:** README now states that no signed APK/release exists yet and `android-v1.0.0` does not exist; it points to the releases page for future publication and to source build steps. `mobile/catalog/build-and-release/README.md` and `app-update/README.md` record the same truth.
- **APK size and packaging trade-off:** recorded the final 11,518,503-byte (10.98 MiB) unsigned prod release size and the installed-storage trade-off (~17 MB extracted libraries plus dex) in `mobile/catalog/build-and-release/README.md` and `mobile/README.md`. The clean-state T010 rebuild reproduced the same size and SHA-256.
- **Commands:** validated `provision.sh`, clean-build + provision note, host test commands, connected device command (plus ColorOS `adb install -g` workaround), and provision/FFmpeg commands in docs.
- **Verification statements:** updated README, `mobile/README.md`, `mobile/AIRMEDY-MOBILE-REFERENCE.md`, and all catalog pages that previously said device tests were not run for the M002 pass, while keeping manual hardware/Last.fm/live-provider checks marked as not performed. README, `mobile/README.md` and `mobile/catalog/build-and-release/README.md` state that full lint did not complete and was stopped after about 5 hours with no report.
- **Docs files changed in T010:** `README.md`, `mobile/README.md`, `mobile/AIRMEDY-MOBILE-REFERENCE.md`, and 15 `mobile/catalog/**/README.md` pages; this report is added under `workflow/tasks/M002/`.

## User actions needed

1. **Configure GitHub Actions secrets** under `AMWolfstein/Sistrum` → Settings → Secrets and variables → Actions, per [.github/SECRETS.md](../../../.github/SECRETS.md):
   - Android signing (4): `MOBILE_KEYSTORE_BASE64`, `MOBILE_KEYSTORE_PASSWORD`, `MOBILE_KEY_ALIAS`, `MOBILE_KEY_PASSWORD`.
   - Last.fm (2): `LASTFM_API_KEY`, `LASTFM_API_SECRET`.
   - Release changelog GitHub App (2): `RELEASE_APP_ID`, `RELEASE_APP_PRIVATE_KEY`.
   - Optional note from T008: `create-github-app-token@v3` warns that `app-id` is deprecated; switching to `client-id` needs the GitHub App's Client ID stored as a secret.
2. **Publish the release when ready:** run Android Build (signed) and/or the Android Tag workflow for `1.0.0` (creates/uses `android-v1.0.0` and dispatches Android Release, which publishes `Sistrum-mobile-android-v1.0.0.apk`, `SHA256SUMS`, and advances `releases/latest-release.json`). No tag/release was created in this task.
3. **Optional size/behavior decisions** (measured in T009, not applied): audio-only FFmpeg allow-list (~4.02 MB smaller APK, drops video/other codecs); keep compressed packaging (smaller download, ~17 MB extra installed storage) or restore uncompressed `jniLibs`/dex; restore TagLib's unreachable WMA/Matroska/MOD/Shorten/TrueAudio parsers (+278,528 B).
4. **JDK policy:** JDK 21 is the current LTS supported by AGP 9.5.3, Kotlin 2.5.0 and Robolectric 4.18.1; moving to JDK 25 is a separate toolchain change.

## Phone checks to do

Already covered on the connected OPPO CPH2307 (Android 15, arm64-v8a) using the dev debug APK with `adb install -g`: 385 instrumented tests passed, including clean install, storage/scan, metadata editing, playback service, media session, analysis, Compose screens and offline airplane-mode scenario; the dev debug build used compressed dex and native libraries and started normally.

Still to verify manually or on a signed/physical-device release:

- Install the signed `prod` release APK when published and confirm cold start with compressed dex and native libraries, including upgrade/rolling out from an older signed build.
- Play real music through speaker/headphones: audible gapless/crossfade, seek, queue changes during fades, output loss/recovery, interruptions, lock-screen/media controls and silent restore.
- Corrupt/truncated tag file: scan or open it, read and try editing tags; confirm a handled error (IOException/OutOfMemoryError) appears instead of a crash (the F1 fix restored `GNU_EH_FRAME` on `libsistrum_tags`, `libsistrum_player`, `libsistrum_lyrics`).
- Check the launcher icon visually on the home screen/app drawer (adaptive, monochrome themed icon; WebP assets replaced PNGs in T009).
- Check widget placement/persistence and lock-screen controls on the phone launcher.
- Test live Last.fm sign-in/scrobble/favorite sync with configured credentials, and live online lyrics/artist artwork provider lookups.
- If a 16 KB page-size Android device is available, install and boot the release build there (only static ELF/zipalign checks were possible here).
- Optional visual/accessibility checks: TalkBack/large text, foldable/resize layouts, system volume and audio route changes.

## Known issues and quirks

- **Legacy `LyricsSource.Desktop` code remains:** `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPreferences.kt` keeps `LyricsSource.Desktop` (storage value `"desktop"`) as the default and fallback to preserve persisted behavior; no rename/removal was done.
- **No animated-artwork feature:** Sistrum supports static single-bitmap artwork only; "Living artwork" is a background animation derived from a static cover (recorded in T006 and `mobile/README.md`).
- **Workflow/Git quirks:** `workflow/` infrastructure, `PLAN.md`, `checks.json` and evidence are locked; edits must be staged outside `workflow/` with `git add -A -- . ':(exclude)workflow'`, and this report is untracked under `workflow/` for Horus to include in the commit. `python workflow/cli.py check` snapshots the working tree; changing non-workflow files after it passes invalidates the recorded snapshot, so stage edits before the final check and run it last. Git pre-commit hooks require all changes staged (no unstaged/untracked files) and only approved task commits; `workflow/cli.py next`/`complete` attempt normal push and pre-push accepts only the current completed branch at its approved boundary. Release builds locally use `-x lintVitalAnalyzeProdRelease` per user approval; full lint was started once at T010 but stopped at user request after 5 h 10 min with no report and was not rerun. `gradlew clean` deletes generated FFmpeg headers, so rerun `bash mobile/tools/provision.sh` after clean.
- **Host flake:** `ShellWidgetNoPlacementParityTest.D_03_U_TRAY_02` failed once in a full fresh run (expected `before`, saw empty snapshot), passed alone, and passed on the full retry. It is the same suspected flaky test noted at the M002 baseline; not weakened.
- **Vendor test permissions:** ColorOS on the OPPO phone refuses `UiAutomation.grantRuntimePermission` for notifications; pre-grant with `adb install -g` and run instrumentation directly (documented in `mobile/README.md`). The Gradle connected task reinstalled without that grant on this phone.
- **Local build credentials:** without `LASTFM_API_KEY`/`LASTFM_API_SECRET`, local builds compile with blank credentials and Last.fm Connect is disabled. No signed release exists locally.
- **Update channel 404 until release:** `releases/latest-release.json` points at `android-v1.0.0`, which is not published yet; the app handles the failed lookup offline, so no update notice appears until the release workflow runs.
- **Host parity pins:** host parity harness intentionally stays on FFmpeg 9.0.2 (plus original TagLib/aubio/FFTW pins) so `ReferenceHarnessTest` keeps reproducing the M001 golden fixtures; app builds use FFmpeg 9.1.
- **Analysis `-Oz` measurement:** ~+2% host full-analysis time, within small absolute cost (~23 ms per 60 s audio); values bit-identical; host-only measurement caveat noted above.

## T008 dependency changes (table carried forward from Anubis review)

| Dependency | Old → New | Source checked | Result |
| --- | --- | --- | --- |
| Gradle wrapper | 9.7.0 → 9.9.4 | services.gradle.org `versions/current` = 9.9.4; published `.sha256` matches `distributionSha256Sum` | latest |
| AGP | 9.3.1 → 9.5.3 | Google Maven metadata | latest stable |
| Kotlin | 2.4.21 → 2.5.0 | Maven Central | latest stable |
| KSP | 2.3.14 → 2.3.16 | Maven Central | latest stable |
| androidx.core | 1.19.1 → 1.20.0 | Google Maven | latest |
| Compose BOM | 2026.11.01 → 2026.12.00 | Google Maven | latest |
| WorkManager | 2.10.5 → 2.12.0 | Google Maven | latest |
| Haze (+ haze-blur) | 2.1.0 → 2.3.0 | Maven Central | latest |
| Robolectric | 4.14.1 → 4.18.1 | Maven Central (only 4.19-beta-1 newer) | latest stable |
| Android SDK Platform | 37.1 → 37.2 | SDK repository2-3.xml, stable channel | latest stable |
| Android SDK Build Tools | 36.0.0 → 37.0.0 | SDK repo, stable channel | latest stable |
| CMake | 3.22.1 → 4.1.2 | SDK repo, stable channel | latest offered |
| Lua | 5.4.7 → 5.5.1 | lua.org/ftp; tarball SHA-256 `1c4b4068…3dce` matches | latest |
| FFmpeg (Android playback and analysis) | 9.0.2 → 9.1 | ffmpeg.org; tarball SHA-256 `a7a5c721…13c7` matches | latest |
| node-id3 | 0.2.6 → 0.2.9 | npm registry `latest` = 0.2.9 | latest stable |
| CI actions | checkout v7, setup-java v6, setup-android v4, cache v6, upload-artifact v7, action-gh-release v3, github-script v9, create-github-app-token v3 | GitHub latest release of each: v7.0.1, v6.3.0, v4.0.4, v6.1.0, v7.0.2, v3.0.6, v9.0.0, v3.4.0; none prerelease | every major latest |

**Kept versions and reasons:** window 1.5.1, activity 1.13.0, appcompat 1.8.0, espresso 3.7.0, graphics-shapes 1.1.0 (no regression below), lifecycle 2.11.1, testExt 1.3.0, datastore 1.3.0, room 2.8.5, coroutines 1.11.0, junit 4.13.2, serialization 1.13.0, lucide 2.2.1, reorderable 3.1.0, markwon 4.6.2, androidsvg 1.4, okhttp 5.5.1, TagLib 2.3.2, aubio 0.4.9, FFTW 3.3.11 are already latest stable. vico 3.4.0 is the latest stable (`3.4.0-next.2` is a prerelease channel). NDK 30.0.16248370 is stable; NDK 31 is beta. Host parity harness stays on FFmpeg 9.0.2 and original pins for golden fixture reproducibility (`ReferenceHarnessTest`). JDK 21 is the current LTS supported by AGP 9.5.3, Kotlin 2.5.0 and Robolectric 4.18.1; JDK 25 is a separate toolchain change.

## Size results (T009)

- Baseline prod release APK: 24,156,199 bytes (23.04 MiB), SHA-256 `b38e22c5d19bc19bc43b3d094055ea64a718e7118c75d2c8fafcb4d6451590fa`.
- Final prod release APK: 11,518,503 bytes (10.98 MiB), SHA-256 `b56a079cb4ef4da2e9f2713e2e6a9a9bf9b1a08843a9c8cd710ebe9b177828d5`, total reduction **−12,637,696 bytes (−52.32%)**.
- Per-change attribution and trade-offs are in [T009-size-report.md](T009-size-report.md): WebP icons (−2,029,776 B); analysis `-Oz`/GC (−278,528 B corrected step); TagLib `-Oz`/hidden visibility (−524,288 B); unreachable TagLib formats off (−278,528 B); hidden static symbols (−884,736 B); C-only `.eh_frame_hdr` removal (−198,464 B corrected step); playback FFmpeg LTO (−230,688 B); C-only unwind tables removed (−676,352 B); compressed `jniLibs` (−4,857,744 B corrected step); compressed `dex` (−2,678,592 B). Analysis LTO (+65,536 B) and linker `--icf=safe` (0 B) were reverted. F1 review fix removed `--no-eh-frame-hdr` from the C++ `tags`/`lyrics`/`player` libs (restored `GNU_EH_FRAME`) at +41,644 B in the final APK.
- Looper 3.3.0 (commit `71b19ec44d824549a74a4074641ca250deb48881`, GPL-3.0) arm64 offline APK measured 35,102,273 bytes (33.48 MiB); its Flutter/mpv/Rust/Isar stack is larger than Sistrum before or after T009, so it was not adopted and no code was copied. Its compressed `jniLibs` practice matched T009.

## Files changed in T010 (staged, uncommitted)

- `README.md` — truthful release/install status (no published `android-v1.0.0`), updated verification status (device suite passed; full lint did not complete).
- `mobile/README.md` — clean/provision note, device permission workaround, release size/installed trade-off, updated verification status (device suite passed; full lint did not complete).
- `mobile/AIRMEDY-MOBILE-REFERENCE.md` — device test verification status.
- `mobile/catalog/build-and-release/README.md` — release link truth, unsigned release size and installed-storage trade-off, device verification, full lint not completed.
- `mobile/catalog/app-update/README.md` — device verification and no published release truth.
- `mobile/catalog/{app-shell,architecture,insight,lastfm,library,listening,lyrics-plugins,lyrics,mood-radio,playback,player-ui,playlists,settings}/README.md` — updated device-suite verification statements, keeping manual/live checks marked as not performed.
- `workflow/tasks/M002/T010-closure-report.md` — this report (untracked under `workflow/`, excluded from non-workflow staging).

No edits to workflow infrastructure (`workflow/cli.py`, `config.json`, hooks, `PLAN.md`, `checks.json`), no tag, release, secrets or tests changed.

## Final workflow check

**PASS.** `python workflow/cli.py check` exited 0 on 2026-12-17 16:03 after staging the 18 non-workflow documentation files. `git diff --cached --check` is clean, with no unstaged changes outside `workflow/`. Gradle reported `BUILD SUCCESSFUL`; JUnit XML contains **171 shared tests and 1,205 app tests, 0 failures, 0 errors, 0 skipped** (the check reused Gradle's cached test outputs for the unchanged sources). The untracked `workflow/tasks/M002/T010-closure-report.md` is the only path outside the staged snapshot.
