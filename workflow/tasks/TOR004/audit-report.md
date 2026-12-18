# TOR004 app-code audit report

- **Date:** 2026-12-18
- **Scope:** production (non-test) sources under `mobile/`: Kotlin app and shared logic, native C++/C/Lua bridges, build scripts. Excluded: `mobile/iosApp`, build outputs (`.cxx`, `build/`), vendored code (Lua 5.5 sources under `mobile/NativeLua/Sources/NativeLua/lua/`, TagLib sources, third-party libraries), fixtures and all test sources (already covered by TOR003).
- **Snapshot:** `main` at `895ef12` (TOR003 committed); working tree contained only the untracked `workflow/tasks/TOR004/` folder.
- **Mode:** report only. No app, test, build, workflow or native file was edited; nothing was staged, committed or pushed; no `cli.py` state-changing command was run.
- **Desloppify runs:** read-only on a temporary copy `/tmp/opencode/tor004/copy` with temporary state files `/tmp/opencode/tor004/state.json` (Kotlin) and `/tmp/opencode/tor004/state-cxx.json` (C++). No Desloppify state was written into the repository.
- **Path convention:** all paths below are repository-relative. `file:line` references were verified against the working tree at `895ef12`, not against the temporary copy.

## 1. Headline counts

| Item | Count |
|---|---|
| Desloppify Kotlin items, all scopes | 12,421 |
| — test files (TOR003 scope, excluded here) | 5,021 |
| — **non-test production findings** | **7,400** in 337 files/dirs: `ktlint_violation` 7,371, `structural` 22, `flat_dirs` 6, `security` 1 (false positive) |
| Desloppify C++ items, all scopes | 120 |
| — vendored Lua 5.5 tree (89 items + 1 directory-overload item, excluded) | 90 |
| — **non-vendored findings** | **30**: `test_coverage` 14, `orphaned` 12, `structural` 3, `signature` 1; `cppcheck_issue` 0 (detector failed, see 2.2) |
| Manual audit findings (this report) | **16**: high 1, medium 3, low 12 |
| `cppcheck` manual run on non-vendored C/C++ | 0 confirmed defects (false positives only, see 2.2) |
| Shellcheck on native/build shell scripts | clean except intentional SC2054 at two FFmpeg configure arrays |
| Dead-code / reference pass (section 4) | **55 dead declarations** (54 symbols + 1 dead local), **69 test-only symbols** (not dead), **44 unused string keys** (565 locale copies), **0 unused non-string resource files** (8 plurals all used), **2 likely unused Gradle dependencies**, 0 commented-out code blocks; 1 comment-only no-op branch |

Headline judgement: the Desloppify Kotlin bulk is formatting noise (**7,371 ktlint findings in 331 files**), and the C++ report is dominated by false positives because JNI/CMake entry points are not in the import graph. The one reliability finding that can directly hurt users is **P-01** (main-thread `runBlocking` in `PlaybackService.onDestroy`, ANR risk). The medium findings are an out-of-order session-write race, process-wide playback state shared across service instances, and an app-wide cleartext-traffic policy. Everything else is low-severity hardening, lifecycle hygiene or maintainability. The dead-code reference pass found leftovers and unwired helpers (55 dead declarations, 44 unused strings, 2 likely unused dependencies) but no dead code on a live playback/library path; dead-code cleanup is low-risk maintainability and should run after the functional batches.

Severity key for the manual audit:

- **high** — can cause a user-visible crash/ANR or data loss/security exposure in normal use; fix first.
- **medium** — real race, stale-state or privacy/security weakness with limited trigger window or limited impact; fix in the same follow-up TOR before cleanup.
- **low** — latent leak, defensive gap, silent degradation, maintainability/duplication or non-reproducible build tooling; schedule after the higher batches.

Confidence key for the dead-code pass (section 4):

- **certain** — zero references in production, tests, XML/manifest, native/Lua/plugins and no reflection, DI, serialization or Room use found.
- **likely** — zero direct references found, but build-time/tooling or legacy-feature context makes removal a small human judgment (for example Material Symbols constants parsed by the font-subset task).
- **needs human check** — annotation-processed, legal/asset or product-intent edge case; not counted as dead until a human confirms.

## 2. Part 1: Desloppify

### 2.1 Kotlin scan (`--lang kotlin`)

Run in the temporary copy with `--state /tmp/opencode/tor004/state.json`; completed. Filtering out `src/test` and `src/androidTest` paths (and the mirror copy under `workflow/`) leaves **7,400 findings** in **337 files/directories**:

| Detector | Non-test findings | Files/dirs | Tier | Assessment |
|---|---:|---:|---:|---|
| `ktlint_violation` | 7,371 | 331 (329 `.kt`, 2 `.kts`) | 2 | One bulk formatting/hygiene item; mostly auto-correctable |
| `structural` | 22 | 22 | 3 | Large files; split candidates |
| `flat_dirs` | 6 | 6 | 3 | Crowded directories; grouping suggestion |
| `security` | 1 | 1 | 2 | **False positive** (regex constant named `Token`) |
| **Total** | **7,400** | **337** | | **7,399 real hygiene/maintainability findings + 1 false positive** |

**ktlint top rules (92 distinct rules, 7,371 findings):**

| Rule | Count |
|---|---:|
| A multiline expression should start on a new line | 1,492 |
| Newline expected before closing parenthesis | 855 |
| Expected newline before `.` | 366 |
| Property name should use screaming snake case when the value cannot be changed | 356 |
| Unexpected indentation (32) (should be 36) | 284 |
| Exceeded max line length (140) | 241 |
| Body of `when` entry should be surrounded by braces if any entry body is | 208 |
| Unexpected indentation (16) (should be 24) | 205 |
| Function name should start with a lowercase letter and use camel case | 197 |
| Imports must be ordered lexicographically (`java`/`javax`/`kotlin`/aliases last) | 190 |
| Other 82 rules | 2,977 |

Largest ktlint contributors correlate with the largest files (`PlaybackService.kt`, `MainActivity.kt`, `LocalLibraryRepository.kt`, `LibraryService.kt`). Assessment: one low-severity hygiene item (formatting, mostly `ktlintFormat`-able). It should not be fixed before the functional batches because a repo-wide format pass would conflict with their diffs.

**structural (22 large files, tier 3):**

| File (repo-relative) | LOC | | File | LOC |
|---|---:|---|---|---:|
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt` | 2,965 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerLyricsPanel.kt` | 744 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt` | 1,367 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/LivingArtworkBackground.kt` | 716 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt` | 1,267 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/SmartPlaylistEditorSheet.kt` | 657 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/scan/LibraryService.kt` | 1,206 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryPlaylistsViewModel.kt` | 651 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryDao.kt` | 1,157 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibrarySettingsContent.kt` | 645 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LegacySyncConversion.kt` | 945 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayer.kt` | 622 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt` | 873 | | `mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/TtmlLyricsParser.kt` | 613 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/AppDestinationContent.kt` | 827 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerQueuePanel.kt` | 584 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalSchema.kt` | 749 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/analysis/AnalysisService.kt` | 567 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/metadata/MetadataEditTransaction.kt` | 556 | | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/MiniPlayer.kt` | 556 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaybackSettingsContent.kt` | 526 | | `mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsXml.kt` | 509 |

**flat_dirs (6 crowded directories, tier 3):**

| Directory | Files | Child dirs | Combined |
|---|---:|---:|---:|
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens` | 59 | 0 | 59 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components` | 57 | 0 | 57 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum` | 7 | 10 | 37 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library` | 1 | 10 | 31 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation` | 27 | 0 | 27 |
| `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/player` | 22 | 0 | 22 |

**security (1, false positive):**

- `mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsXml.kt:419` — "Hardcoded secret in variable 'Token'". The declaration is `private const val Token = "[\\p{L}\\p{N}_:.·-]+"`, a regular-expression character class, not a credential. No real secret was found in Kotlin production sources; Gradle release signing reads `MOBILE_KEYSTORE_FILE`, `MOBILE_KEYSTORE_PASSWORD`, `MOBILE_KEY_ALIAS`, `MOBILE_KEY_PASSWORD` from the environment (`mobile/androidApp/build.gradle.kts:48-51`) and `local.properties` was not printed or committed.

### 2.2 C++ scan (`--lang cxx`)

Run with `--state /tmp/opencode/tor004/state-cxx.json`. The raw state has 120 items; 90 belong to the vendored Lua 5.5 tree (`mobile/NativeLua/Sources/NativeLua/lua/`: 89 file findings plus one `flat_dirs` on that directory), leaving **30 non-vendored findings**. The `cppcheck_issue` detector reported 0 items **because the tool run failed** (`cppcheck tooling unavailable (tool_failed_unparsed_output)`); this is a coverage gap, not a clean bill of health. I ran `~/.local/bin/cppcheck` manually over the non-vendored production C/C++ sources: the only outputs were false positives (`missingReturn` on JNI `void` functions caused by macro parsing, `uninitMemberVarNoCtor` on `Segment::token/start/offset/rate` in `mobile/androidApp/src/main/cpp/audio_dsp.h:60-61` which is aggregate-initialized by `push_back({...})`, `Host::env` in `mobile/androidApp/src/main/cpp/lyrics_plugin_jni.cpp:15` aggregate-initialized in `Host host{...}`, and a macro syntax error on `AV_VERSION_INT` in `mobile/NativeAnalysis/Sources/NativeAnalysis/ffmpeg_analyzer.h`). No real cppcheck defect was identified.

| Detector | Non-vendored findings | Assessment |
|---|---:|---|
| `test_coverage` | 14 | Mostly false positives: JNI/CMake entry points have zero Kotlin/C++ importers (see below) |
| `orphaned` | 12 | False positives: the same JNI/CMake entry points and parity tools are built by CMake/Gradle, not imported |
| `structural` | 3 | Large-file maintainability findings |
| `signature` | 1 | Noise: `'if' has 12 different signatures across 13 files` in vendored/generated header context |
| `cppcheck_issue` | 0 | Detector failed; manual cppcheck found only false positives (above) |

**structural (3):**

| File | LOC |
|---|---:|
| `mobile/NativeAnalysis/Sources/NativeAnalysis/ffmpeg_analyzer.h` | 514 |
| `mobile/NativeLua/Sources/NativeLua/NativeLua.c` | 717 |
| `mobile/androidApp/src/main/cpp/ffmpeg_player.cpp` | 671 |

**orphaned (12, all reviewed and judged false positives for a CMake/JNI build):**
`mobile/NativeAnalysis/Sources/NativeAnalysis/bridge.c` (15 LOC), `mobile/NativeAnalysis/Sources/NativeAnalysis/include/NativeAnalysis.h` (16), `mobile/NativeLua/Sources/NativeLua/NativeLua.c` (717), `mobile/NativeLua/Sources/NativeLua/include/NativeLua.h` (120), `mobile/NativeTagLib/Sources/NativeTagLib/Properties.cpp` (52), `mobile/NativeTagLib/Sources/NativeTagLib/include/NativeTagLib.h` (11), `mobile/androidApp/src/main/cpp/analysis_jni.c` (60), `mobile/androidApp/src/main/cpp/ffmpeg_player.cpp` (671), `mobile/androidApp/src/main/cpp/lyrics_plugin_jni.cpp` (349), `mobile/androidApp/src/main/cpp/taglib_jni.cpp` (435), `mobile/tools/parity/analyzer_main.c` (80), `mobile/tools/parity/tag_main.cpp` (137). Each is compiled as a JNI library, a static library, or a parity tool by `CMakeLists.txt`/`build.gradle.kts`; none is dead code.

**test_coverage (14):** the 12 files above plus `mobile/androidApp/src/main/cpp/descriptor_input.h` (118 LOC) and `mobile/androidApp/src/main/cpp/descriptor_path.h` (26 LOC), both covered indirectly through `taglib_jni.cpp`/`lyrics_plugin_jni.cpp`/`descriptor_input.h`. The detector counts importers, not CMake targets, so these are import-graph false positives. Native code does have host parity tests in the test tree (TOR003 scope).

**signature (1):** `mobile/NativeAnalysis/Sources/NativeAnalysis/ffmpeg_analyzer.h` — `'if' has 12 different signatures across 13 files`; this is a generic token collision across generated/vendored headers, not a defect.

## 3. Part 2: Manual audit

Method: area-by-area reading of production code after the scans — playback service/controller/queue/session, library scan/storage/search/metadata, lyrics plugin/HTTP/SAF services, analysis service/foreground, widget, settings/logging/update, manifest/security, native JNI/Lua/FFmpeg engine, and build scripts. I also ran `shellcheck` on the native/build shell scripts and `cppcheck` manually on the non-vendored C/C++ sources (results in 2.2). No behavior was executed; severities are code-reading judgements (see section 7).

### 3.1 Playback

| ID | File:line | Class | Severity | Justification | Suggested fix |
|---|---|---|---|---|---|
| P-01 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt:780-796` (`runBlocking` at `:784`, `:788-796`) | Main-thread blocking in `Service.onDestroy` | **high** | `onDestroy()` runs on the main thread and performs two `runBlocking` blocks; the second takes `commandMutex`, which `Dispatchers.IO` command coroutines hold across slow file opens, database/DataStore I/O and native decoder close (`:620` notes the slow open), then writes `sessionStore.save(saved)` while holding it. A long command can block the main thread past the ANR window during service teardown. | Do not block `onDestroy`; hand cleanup/session persistence to an application-owned `SupervisorJob + Dispatchers.IO` scope (with `NonCancellable` where required), snapshot the session before cancelling the service scope, move `sessionStore.save` outside `commandMutex`, and add a regression test that destroys the service while a command holds the mutex. |
| P-02 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt:2045-2058` (`scope.launch { sessionStore.save(session) }` at `:2057`) | Persistence ordering race | **medium** | Every queue publish launches an independent `scope.launch` on multi-threaded `Dispatchers.IO`; DataStore serializes `edit` calls by arrival order, not launch order, so a slower older snapshot can overwrite a newer one after rapid queue changes/refills; after process death the restored queue can be stale. | Replace fire-and-forget saves with one serialized, conflated writer (e.g. `MutableStateFlow<PlaybackSession?>` plus a single collector, or a conflated actor/channel) that always persists the latest snapshot; test overlapping publishes and verify the newest snapshot wins. |
| P-03 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt:2811-2813`, `:2896-2916`, `:2922-2964` | Process-wide mutable static state / test seams in production | **medium** | The companion holds mutable `state`, `queueState`, `maxQueueSize`, `mutedState`, `lyricsState`, `lyricsPlay`, `lyricsGeneration`, `crossfadeSeconds`, `blendArtworkDuringCrossfade`, `artworkCrossfade`, `moodRadioActive`, `nextArtworkCrossfadeId`, `nowPlayingArtworkCache`, plus `metadataPlayback` and `moodRadioBackendOverride` test seams. `onDestroy` clears only `metadataPlayback` (`:781`), so a recreated service in the same process inherits stale lyrics/artwork-crossfade/radio/queue state; the test seams ship in the production class and can alter playback behavior if set. | Keep per-service state on the service instance (or an application-scoped state holder) and expose read-only flows; inject test overrides via constructor/DI rather than public static fields; ensure any remaining companion state is reset in `onCreate`/`onDestroy`; add a service-recreation test. |
| P-04 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackController.kt:135-152` (`:137`, `:143`, `:150`) | Unmanaged coroutine scope per preference write | **low** | `setCrossfadeSeconds`, `setBlendArtworkDuringCrossfade` and `setMaxQueueSize` each create a standalone `CoroutineScope(Dispatchers.IO)` with no parent or cancellation; rapid crossfade changes can launch overlapping DataStore writes whose completion order is not guaranteed (older value may win), and jobs outlive the controller/caller. | Use an injected application-level scope and serialize/conflate writes per preference (single writer or `Mutex`; keep latest requested value), or make the persistence operation suspend and tie it to the caller's lifecycle. |

### 3.2 Library

| ID | File:line | Class | Severity | Justification | Suggested fix |
|---|---|---|---|---|---|
| L-01 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/metadata/MetadataEditService.kt:41-55` | Process-global registry with unbounded map | **low** | `MetadataEditRegistry` is a process singleton; `finishEdit` increments `epochs[path]` and never evicts, so every edited path leaks an entry for process lifetime, and the singleton state is shared across repository instances/tests (`finishEdit` is correctly in a `NonCancellable` finally at `:213`, so no stuck lock was found). | Make the registry an instance owned by the library graph (or bound/evict entries when paths are removed); keep a test reset hook if tests still need it. |
| L-02 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt:71-80`; 13 ad-hoc construction sites: `MainActivity.kt:569,1101`, `SistrumApplication.kt:40`, `PlaybackService.kt:93`, `player/AndroidPlaybackRuntime.kt:28`, `library/playlists/AndroidPlaylistRuntime.kt:24`, `library/listening/AndroidListeningRuntime.kt:41`, `library/storage/LibraryBootstrap.kt:73`, `artistartwork/ArtistArtworkPluginService.kt:342`, `lyrics/AndroidLyricsPlugins.kt:31`, `ui/screens/ArtistArtworkViewModels.kt:73,172`, `ui/screens/LyricsLibraryViewModel.kt:35` | Duplicated object graph / wiring | **low** | Every construction creates its own DAO, `LocalSearchIndex` and `AlbumArtworkRevisions` objects around the same database. No immediate correctness bug was observed (`artworkRevisions` is currently only used inside the repository), but multiple owners make future shared state inconsistent and duplicate wiring; `LocalPlaylistRepository` also builds a separate `LocalSearchIndex`. | Construct one repository in the application/library runtime graph and pass it to features (or expose via `LibraryRuntimeHost`); keep test construction limited to test helpers. |

### 3.3 Lyrics

| ID | File:line | Class | Severity | Justification | Suggested fix |
|---|---|---|---|---|---|
| Y-01 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PlainHttpPluginClient.kt:140-143`, `:94`, `:102` | Shared unbounded thread pool for blocking DNS/socket work | **low** | A process-wide `Executors.newCachedThreadPool` runs blocking `InetAddress.getByName` and socket write tasks. On timeout `task.cancel(true)` is called, but blocking DNS resolution and some socket writes do not reliably interrupt, so timed-out plain-HTTP plugin calls (bounded by policy/plugin host, not attacker-chosen host) can leave daemon worker threads until DNS/OS timeout; the pool has no upper bound. | Use a bounded executor (fixed size with rejection treated as timeout) or asynchronous DNS/OkHttp path; close sockets before cancelling writes (already done), verify timeout cleanup, and keep thread count bounded under repeated timeouts. |
| Y-02 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PlainHttpPluginClient.kt:62`, `:82` | Quadratic response parsing/copying | **low** | In `send`, each read iteration copies the entire accumulated response with `raw.toByteArray()` and `parse(...)` re-scans headers/chunk framing/body from byte 0 (twice per read). For responses approaching `MaxLyricBytes` (1 MiB), this is O(n²) copying/CPU per plugin fetch. | Parse incrementally: parse headers once into state, accumulate fixed-length/chunked body directly in a bounded buffer, and only copy the final body; enforce `limit` during accumulation. |
| Y-03 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginHttp.kt:45-71` (`Thread.sleep` at `:66`) | Blocking sleep on shared `Dispatchers.Default` workers | **low** | `PluginRateLimiter.wait` sleeps the current thread in 20 ms slices while polling cancellation. Plugin execution runs on `Dispatchers.Default` (`LuaPluginRuntime.kt:48`), so rate-limit waits occupy limited CPU-pool workers up to the HTTP deadline and reduce parallelism for other Default work. | Make the wait suspend (`delay`/virtual-time wait) at a coroutine boundary, or run plugin host calls on a dedicated bounded IO dispatcher; preserve deadline/cancellation checks (20 ms granularity is fine). |

### 3.4 Analysis

| ID | File:line | Class | Severity | Justification | Suggested fix |
|---|---|---|---|---|---|
| A-01 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/analysis/AnalysisForeground.kt:231-234` | Unmanaged fire-and-forget coroutine | **low** | `cancelRun()` creates a fresh `CoroutineScope(Dispatchers.Default)` and launches `analysis.cancelRun()` for each `onTimeout`/`onDestroy`, with no parent, tracking, or exception handling. Failures become uncaught exception-handler events, and the job races service/process teardown. | Launch cancellation on an application-owned scope (or the analysis service's own scope), retain/join the job if needed, and catch/log non-cancellation failures. |

### 3.5 Widget

No manual findings. Checked `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/widget/PlayerWidget.kt:36-92` (synchronized `WeakHashMap<Context, CoroutineScope>` plus `Dispatchers.IO.limitedParallelism(1)` serial queue, exceptions logged) and `PlayerWidgetStore.kt:23` (per-application DataStore map). The TOR001 shared-scope issue is not present.

### 3.6 Settings, logging and update

| ID | File:line | Class | Severity | Justification | Suggested fix |
|---|---|---|---|---|---|
| S-01 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/logging/RotatingLogFile.kt:56`, `:71`, `:95`, `:173`, `:184`, `:197` | Silently swallowed log I/O failures | **low** | `runCatching`/`catch (_: Throwable)` around startup/daily rotation, `writeSafely`, compression and archive maintenance (and `append` returning false) hide persistent disk-full, permission, rename and gzip failures; `writeSafely`'s false result is ignored by the channel loop, so file logging can silently stop with no diagnostic. | Catch `IOException`/`Exception` (rethrow `CancellationException`; do not swallow VM errors); keep the never-crash logging policy but record a bounded failure counter and emit one logcat warning per failure class, and handle/retry failed rotations. |
| S-02 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/logging/LogRedaction.kt:11-21`, `:34-39` | Redaction backstop gaps | **low** | Current `SistrumLog.emit` passes only operation tokens, so exposure is latent, but the redactor misses `Authorization: Bearer <token>` (the pattern replaces only `Bearer`, leaving the token after the space), misses `Cookie`/`Set-Cookie` headers, and does not match multiline payloads. Regex replacements also run before the 8 KiB truncation (`:39`), so very long inputs pay full regex/backtracking cost. | Add header/scheme-aware patterns (`Authorization`, `Bearer <value>`, `Cookie`/`Set-Cookie`), cover multiline JSON, pre-truncate input before regex (or stream-bound it), and extend the existing log privacy tests with these cases. |

### 3.7 Security and privacy

| ID | File:line | Class | Severity | Justification | Suggested fix |
|---|---|---|---|---|---|
| SEC-01 | `mobile/androidApp/src/main/AndroidManifest.xml:27` | App-wide cleartext traffic policy | **medium** | `android:usesCleartextTraffic="true"` enables HTTP for every HTTP client in the app; the manifest comment says it exists only for release-note images fetched from both `http` and `https` URLs. Any misconfigured/redirected plugin, artwork, update or future URL can be sent in cleartext and read/modified in transit instead of failing closed. | Set `usesCleartextTraffic="false"` (or add a `network_security_config.xml` permitting cleartext only for explicit domains if truly required) and restrict release-note image loading to HTTPS (see SEC-03); add a test/check that capture/update/plugin clients use HTTPS. |
| SEC-02 | `mobile/androidApp/src/main/AndroidManifest.xml:26` | Undeclared backup/data-extraction scope | **low** | `android:allowBackup="true"` with no `dataExtractionRules`/`fullBackupContent` resource (only `locales_config.xml` and `player_widget_info.xml` exist under `res/xml/`) makes the SQLite library DB (paths, listening history, favorites), DataStore preferences (plugin/library settings), and files eligible for Auto Backup/device transfer. Auto Backup is encrypted by the platform, so this is a privacy policy gap rather than a direct exploit; logs/recovery files also travel unless excluded. | Decide and document the backup policy; add `dataExtractionRules`/`fullBackupContent` to exclude logs/temp/transient recovery files and anything sensitive, or explicitly disable backup if the app should not export user library data; verify with `adb backup`/device-transfer manifest checks. |
| SEC-03 | `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/ReleaseNotesUrl.kt:7-11` and `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/ReleaseNotesMarkdown.kt:114-137` | Release-note URL broadening / external fetch | **low** | `releaseNotesUrl` resolves markdown destinations against the project's GitHub base URL but then accepts **any** `http`/`https` host with non-empty host and no userinfo. A release body (trusted GitHub content, but also the only remote input here) can make the app fetch arbitrary hosts, including cleartext URLs, when the update dialog renders images. Timeouts are already set at `ReleaseNotesMarkdown.kt:123-124`. | Restrict image destinations to `https` on `raw.githubusercontent.com/AMWolfstein/Sistrum/...` (and links to `github.com/AMWolfstein/Sistrum/...` or explicitly documented external hosts), reject non-HTTPS, and test absolute/relative URL cases. |

### 3.8 Native bridge, C++, Lua and FFmpeg

No confirmed manual defects; checked and clean notes:

- **FFmpeg engine synchronization:** `mobile/androidApp/src/main/cpp/ffmpeg_player.cpp` guards render-thread-visible slot/state changes with the `busy`/`Edit` pattern; `pause()` sets `playing = false` and takes `Edit` (waiting for an in-flight render to clear `busy`) before `Prepare`/`stop` reset slots, and `SeekTo` (`:620-644`) likewise exchanges `playing` false and takes `Edit` before `start_worker`/`s.ring.discard()`. Control/JNI calls are serialized through `PlaybackService.commandMutex` in the Kotlin layer. No use-after-free race was confirmed.
- **JNI bridges:** `mobile/androidApp/src/main/cpp/lyrics_plugin_jni.cpp` deletes local refs per row/field and pushes local frames (`transform`/`request`/`score`); `taglib_jni.cpp` opens files through `/proc/self/fd/<n>` after `fcntl(F_DUPFD_CLOEXEC)` (`descriptor_path.h`/`descriptor_input.h`) so it never reopens a user path, and validates/throws JNI errors; `analysis_jni.c` checks arguments/length and frees path buffer on all returns. No leaks or unchecked path handling found.
- **Lua sandbox:** `mobile/NativeLua/Sources/NativeLua/NativeLua.c` enforces a 64 MiB allocator limit (`am_lua_open(..., 64u << 20)` in JNI), instruction-count hook, removes `io`/`os`/`require`-style loaders, rejects non-string/array malformed results, caps collection sizes in JNI (`50`/`9` lyrics, `50` artist images; length limits in `lyrics_plugin_jni.cpp`), and validates finite/non-negative lyric duration (`NativeLua.c` results loop). The `uninitMemberVarNoCtor` cppcheck warnings are aggregate-initialization false positives.
- **Capture/download paths:** `lyrics_plugin_jni.cpp` limits HTTP method/URL/body/header byte lengths; `LuaPluginRuntime` allowlists headers and checks redirects/HTTP policy per hop; `taglib_jni.cpp`/`descriptor_path.h` use descriptor-based I/O for SAF URIs. `mobile/NativeTagLib/fetch.sh` pins TagLib 2.3.2 with SHA-256 verification and refuses to replace non-owned destinations; `tools/parity/build.sh` and `NativeAnalysis/build-android.sh` passed `shellcheck` except intentional SC2054 on comma-separated FFmpeg configure arrays (`build.sh:204`, `build-android.sh:203`). `mobile/androidApp/build.gradle.kts` enables `minify`/`shrinkResources` for release (`:246-247`) and reads signing secrets from environment variables (`:48-51`), not checked-in files.

### 3.9 Build scripts

| ID | File:line | Class | Severity | Justification | Suggested fix |
|---|---|---|---|---|---|
| B-01 | `mobile/tools/provision.sh:35-36` | Unpinned build-time Python dependencies | **low** | `pip install --upgrade pip` and `pip install --quiet fonttools brotli` resolve latest PyPI versions with no pinned versions or hashes, unlike the pinned SHA-256 downloads for Lua/FFmpeg/TagLib. The font-subset tool output and build environment are not reproducible, and PyPI/wheel compromise would run in the checkout. | Pin versions in a requirements lock with `--require-hashes` (or verify wheel hashes in the provision script), and verify the generated font/asset hash if reproducibility matters. |

## 4. Part 3: Dead-code and reference audit

### 4.1 Method, exclusions and results

Desloppify's dead-code detection is limited mostly to simple cases (unused imports/locals), so this part is a separate static reference pass:

- **Enumerated declarations:** regex scan of the 335 production `.kt` files under `mobile/androidApp/src/main/kotlin` and `mobile/sharedLogic/src/main/kotlin` matched **11,791 declarations** (top-level and member `class`/`interface`/`object`/`fun`/`val`/`var`).
- **Reference corpora:** comments were stripped and identifier-token occurrences counted per declaration in (a) production Kotlin, (b) all test source sets (`androidApp/src/test`, `androidApp/src/androidTest`, `sharedLogic/src/test`; Kotlin/Java). String literal bodies were kept during counting because Kotlin string templates (`$name`) are real references. Every candidate was then verified with `git grep -w` across the whole repository, including `AndroidManifest.xml`, `res/` XML, C/C++/JNI sources, Lua/plugin bundles, Gradle scripts and docs; hits that were only prose comments or UI string values (`Reorder`, `Cast`) were rejected after inspection.
- **Indirect references checked:** reflection (`Class.forName`/`KClass`/`javaClass` usages in production are Android framework/system calls and error-class logging; no candidate is looked up reflectively); DI (no Hilt/Dagger/Koin annotations in production; manual constructors); manifest/XML references (no candidate name appears in manifest or resource XML except the `player_cast` string value and `Reorder` UI strings); JNI/native (declarations marked `external` or `override` skipped, and candidate names appear in no native/Lua/plugin source); serialization/Room (see exclusions below). Only `mobile/androidApp/src/main/res/values/strings.xml` exists under `res/values/` (no colors/styles/dimens XML).

**Result:** **55 dead declarations = 54 symbols + 1 dead local value**:

- 49 raw zero-reference declarations were found; after excluding 2 Compose `@Preview` tooling entry points (`App.kt:870-871`, `MainActivity.kt:1360-1361`) and 2 Room `@Query` DAO methods (below), that is 45 entries = 44 symbols + the dead local `localNames` (`LegacySyncConversion.kt:139`).
- Add `MaterialSymbols.Reorder` (`MaterialSymbols.kt:88`): the token scan initially classed it test-only only because the English word "Reorder" appears in test UI strings; it has zero Kotlin references in production or tests.
- Add 9 transitively dead symbols that are referenced only from dead declarations (rows 47–55 below: the `Greeting`/`Platform`/`GreetingUtil` template chain, `AlbumGroupActions`, and the private/helper half of `TrackTable.kt`).

**Not marked dead (exclusions per rule):**

- **Compose previews:** `K/App.kt:871` `AppPreview` (`@Preview` at `:869-870`) and `K/MainActivity.kt:1361` `AppAndroidPreview` (`@Preview` at `:1359-1360`) have no Kotlin callers but are IDE/tooling entry points, not dead code.
- **Room DAO methods (needs human check):** `K/library/storage/LocalLibraryDao.kt:335` `updateSyncState(signature, metadataVersion, updatedAt)` and `:377` `folderCount()` are `@Query` DAO methods with zero Kotlin callers. Room KSP generates implementations for them; per the rule they are excluded from the dead count and listed here for a human decision on whether to drop the queries.
- **Serialization payload field (needs human check):** `K/musicbrainz/MusicBrainzModels.kt:42` `MusicBrainzArtist.area` has zero production reads and no real test use (the test token hit was the local `area` loop variable at `ReferenceHarnessTest.kt:92`). It is a field of an `@Serializable` API response model, so it is not marked dead.
- **Material Symbols build-time input:** the six unreferenced `MaterialSymbols` constants are still parsed as text by `subsetMaterialSymbolsFont` (`mobile/androidApp/build.gradle.kts:66-71` → `mobile/tools/font-subset/subset_font.py:38-51`, regex `const val \w+ = "..."`), so they still add glyphs to the generated `res/font/material_symbols_rounded.ttf`. They have zero app references and are dead as app constants, but removing them should regenerate/shrink the font; their confidence is **likely** for that reason.
- **Intentional unused parameters:** four `@Suppress("UNUSED_PARAMETER")` sites (`SistrumLog.kt:54`, `MetadataEditViewModel.kt:98`, `PlaybackModels.kt:41`, `PlayerWidgetRenderer.kt:25`) are explicit API-compat/log-facade choices and are not listed as dead code.

**Scanner limits:** declaration matching is regex-based and token matching is name-based: it skips `override`/`external`, does not scan enum entries, typealiases, primary-constructor parameters or every local variable (except `localNames`, which was found), can hide a dead declaration when its name collides with a live symbol (false negatives), and cannot prove absence of dynamic/reflective use. The list is therefore a verified floor, not an exhaustive compiler-proven inventory; no Kotlin build/compiler or Android lint run was performed (see section 7).

Path aliases in the tables below (all repository-relative): `K/` = `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/`; `S/` = `mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/`.

### 4.2 Dead declarations (zero production or test references, or reachable only from dead code)

| Symbol | File:line | Kind | Confidence | Note |
|---|---|---|---|---|
| `ArtistArtworkState` | `K/artistartwork/ArtistArtworkPlugins.kt:54` | internal data class | certain | Zero references; plain data class, no serialization/Room annotation |
| `LibraryPlaylistRow` | `K/library/model/LibraryModels.kt:53` | internal data class | certain | Zero references; stale row model, not a Room entity |
| `LibraryAnalysisProgress` | `K/library/model/LibraryModels.kt:130` | public data class | certain | Zero references; not `@Serializable` |
| `ArtworkAssetRow` | `K/library/model/LibraryModels.kt:149` | internal data class | certain | Zero references; stale asset row model |
| `AlbumArtworkRevisions.revisions` | `K/library/artwork/AlbumArtwork.kt:15` | public val (internal class) | certain | Never read; `_revisions` used internally; `changedSince` is test-only (4.3) |
| `PlaybackEndReason.Companion.fromWire` | `K/library/listening/ListeningModels.kt:13` | public fun (companion) | certain | Zero callers; enum/wireValue still used |
| `PlaylistService.previewTrackIDs` | `K/library/playlists/PlaylistService.kt:148` | public suspend fun | certain | Zero callers |
| `LibraryScanNotifications.foregroundInfo` | `K/library/scan/LibraryScanNotifications.kt:66` | public fun | certain | Zero callers; worker builds its own `ForegroundInfo` |
| `LibraryService.addFavorites` | `K/library/scan/LibraryService.kt:620` | public suspend fun | certain | Zero callers |
| `LibraryService.favoritesChangedExternally` | `K/library/scan/LibraryService.kt:744` | public suspend fun | certain | Zero callers; no JNI/reflection reference |
| `SearchQuery.expression` | `K/library/search/SearchModels.kt:96` | public val | certain | Computed property never read (search SQL built in `LocalSearchIndex`) |
| `SearchQuery.phraseExpression` | `K/library/search/SearchModels.kt:100` | public val | certain | Computed property never read |
| `localNames` (local val) | `K/library/storage/LegacySyncConversion.kt:139` | local variable | certain | Never read; adjacent comment-only `if` block at `:140-143` (4.4) |
| `LocalLibraryRepository.reloadRelationships` | `K/library/storage/LocalLibraryRepository.kt:145` | public suspend fun | certain | Zero callers |
| `LocalLibraryRepository.completeLyricsPluginsMigration` | `K/library/storage/LocalLibraryRepository.kt:569` | public suspend fun | certain | Zero callers |
| `SistrumDatabaseIdentity.LegacyRoomSchemaVersion` | `K/library/storage/SistrumDatabaseIdentity.kt:27` | public const val | certain | Zero references; schema-version documentation constant only |
| `SistrumStorage.isReady` | `K/library/storage/SistrumStorage.kt:98` | internal val | certain | Zero references |
| `SistrumLog.wtf` | `K/logging/SistrumLog.kt:51` | public fun | certain | Zero callers (debug-level assert facade not used) |
| `LicenseAssets.Directory` | `K/settings/LicenseAssets.kt:22` | public const val | certain | Unused; actual paths are in `LicenseDocument.assetPath` (:15-18) |
| `AppUpdatePreferences.AutomaticChecksPreferenceKey` | `K/update/AppUpdatePreferences.kt:41` | public const val | certain | Unused duplicate of private `AutomaticChecksKey` (:17) |
| `LyricsLibraryService.selectFolder` | `K/lyrics/LyricsLibraryService.kt:119` | public suspend fun | certain | Zero callers |
| `LyricsLibraryService.playbackContent` | `K/lyrics/LyricsLibraryService.kt:135` | public suspend fun | certain | Zero callers; playback lyric prep is in sharedLogic `PrepareLyrics.kt` |
| `LyricsPreferences.setPreferredSource` | `K/lyrics/LyricsPreferences.kt:42` | public suspend fun | certain | Zero callers; `PreferredSourceKey` is only read (:38), never written — preference is unwired |
| `SettingsDestinationModel.onLyricsSourceChanged` | `K/AppDestinationModels.kt:227` | public val (data class) | certain | Callback never supplied or read; likely unfinished lyrics-source wiring with prior row |
| `LocalPlaybackLibrary.contentUri` | `K/player/LocalPlaybackLibrary.kt:74` | public suspend fun | certain | Zero callers; `contentUriForPath` (:82) is used |
| `PlaybackController.playArtist` | `K/player/PlaybackController.kt:101` | public fun | certain | Unused wrapper; `playCollection` used internally |
| `PlaybackController.playGenre` | `K/player/PlaybackController.kt:103` | public fun | certain | Unused wrapper |
| `PlaybackController.playComposer` | `K/player/PlaybackController.kt:105` | public fun | certain | Unused wrapper |
| `PlaybackController.shuffleLibrary` | `K/player/PlaybackController.kt:107` | public fun | certain | Unused wrapper; `ActionShuffleLibrary` used elsewhere |
| `PlaybackService.DuckedFocusGain` | `K/player/PlaybackService.kt:2859` | private const val | certain | Never referenced |
| `MaterialSymbols.MaskedTransitions` | `K/ui/components/MaterialSymbols.kt:64` | public const val | likely | Zero Kotlin/test refs; parsed into subset font (4.1) |
| `MaterialSymbols.Gradient` | `K/ui/components/MaterialSymbols.kt:66` | public const val | likely | Zero Kotlin/test refs; README word only; parsed into subset font |
| `MaterialSymbols.Reorder` | `K/ui/components/MaterialSymbols.kt:88` | public const val | likely | Zero Kotlin refs; test hits are UI strings; parsed into subset font |
| `MaterialSymbols.Mic` | `K/ui/components/MaterialSymbols.kt:89` | public const val | likely | Zero refs; parsed into subset font |
| `MaterialSymbols.Cast` | `K/ui/components/MaterialSymbols.kt:93` | public const val | likely | Zero refs; only `player_cast` string label in `strings.xml:123`; parsed into subset font |
| `MaterialSymbols.DesktopWindows` | `K/ui/components/MaterialSymbols.kt:108` | public const val | likely | Zero refs; parsed into subset font |
| `trackColumnWidths` | `K/ui/components/TrackTable.kt:61` | internal fun | certain | Zero callers; `TrackTable.kt` is an unreferenced table implementation |
| `TrackTableHeader` | `K/ui/components/TrackTable.kt:69` | internal fun | certain | Zero callers |
| `TrackTableRow` | `K/ui/components/TrackTable.kt:122` | internal fun | certain | Zero callers |
| `PlayerFoldingFeature.fullyOccluding` | `K/ui/navigation/AdaptivePlayerContent.kt:14` | public val (data class) | certain | Constructed positionally at `MainActivity.kt:485` but never read; removal requires updating that constructor call |
| `QueuePanelRowHeight` | `K/ui/navigation/FullScreenPlayerQueuePanel.kt:541` | private val | certain | Never referenced |
| `AlbumGroupHeader` | `K/ui/screens/AlbumlessTracks.kt:122` | internal fun | certain | Zero callers (dead cluster with `AlbumGroupActions` :109) |
| `LibraryTrack.isLegacyFavorite` | `K/ui/screens/LibraryPlaylistsViewModel.kt:649` | private fun | certain | Zero callers; leftover legacy metadata favorite check |
| `PlaceholderContent` | `K/ui/screens/PlaceholderContent.kt:13` | internal fun | certain | Zero callers; sole declaration in file — whole file is dead |
| `Greeting` | `S/Greeting.kt:3` | public class | certain | Zero references; Android template leftover |
| `Greeting.greet` | `S/Greeting.kt:6` | public fun | certain | Zero callers |
| `Platform` | `S/Platform.kt:5` | public interface | certain | Only used by the dead `Greeting`/`Platform` chain |
| `AndroidPlatform` | `S/Platform.kt:9` | public class | certain | Only constructed by dead `getPlatform` |
| `getPlatform` | `S/Platform.kt:13` | public fun | certain | Only called from dead `Greeting.kt:4` |
| `sayHello` | `S/GreetingUtil.kt:3` | public fun | certain | Only called from dead `Greeting.kt:7` |
| `AlbumGroupActions` | `K/ui/screens/AlbumlessTracks.kt:109` | internal data class | certain | Transitive dead: only referenced at `AlbumGroupHeader` :128 |
| `ScrollingColumnsReserve` | `K/ui/components/TrackTable.kt:50` | private const val | certain | Transitive dead: only used by dead track-table functions |
| `maxNumberWidth` | `K/ui/components/TrackTable.kt:53` | private fun | certain | Transitive dead: only used by `trackColumnWidths`/`TrackTableHeader` |
| `TrackTableArtwork` | `K/ui/components/TrackTable.kt:215` | private fun | certain | Transitive dead: only called at `TrackTableRow` :153 |
| `trackCellText` | `K/ui/components/TrackTable.kt:231` | internal fun | certain | Transitive dead: only called at `TrackTableRow` :179; no test references |

**Dead clusters:** (1) `TrackTable.kt` — every declaration in the file is dead (7 of the 55 rows in the table, including `trackCellText`); `TrackTableOptions` in `ui/screens/TrackTableOptions.kt` is separate and still used. (2) `PlaceholderContent.kt` — whole file (1 function). (3) `Greeting.kt` + `GreetingUtil.kt` + `Platform.kt` — all 3 files are template leftovers. (4) `AlbumlessTracks.kt:108-168` — `AlbumGroupActions`/`AlbumGroupHeader` only; the rest of the file (`albumGroupRequest`, `albumlessTrackRows`) is live (used by details screens).

### 4.3 Test-only references (not dead; production callers absent)

After removing token collisions (`MaterialSymbols.Reorder` belongs in 4.2; `MusicBrainzArtist.area` is a serialized field/local-variable collision), **69 symbols** are referenced only from `src/test` / `src/androidTest` / `sharedLogic/src/test` and not from production code. They are **not dead code** and should not be deleted without updating tests; several are deliberate test seams, while others suggest desktop-parity helpers or features that are not wired into shipping Android flows (`FilesystemLocalLyricsFiles`, `ListeningValidation`, `ListeningTracker`, `LocalLibraryRepository.albumDetails/recentlyAdded`, `LibraryModels` display builders). Parentheses show identifier occurrences in tests.

| File | Test-only symbols (line, test hits) |
|---|---|
| `K/MainActivity.kt` | `pendingLibraryRelinkTarget` (1207, 2), `takeLibraryRelinkTarget` (1210, 1), `librarySettingsViewModelForTest` (1236, 4) |
| `K/library/analysis/AnalysisService.kt` | `currentProgress` (103, 19) |
| `K/library/artwork/AlbumArtwork.kt` | `changedSince` (26, 5) |
| `K/library/artwork/ArtworkPaletteReader.kt` | `themeOrDefault` (98, 5), `awaitIdle` (193, 2) |
| `K/library/listening/AndroidListeningRuntime.kt` | `awaitSourceDeviceId` (64, 1) |
| `K/library/listening/ListeningPersistence.kt` | `splitListeningByDate` (7, 2) |
| `K/library/listening/ListeningValidation.kt` | `reconciliationId` (10, 3), `ListeningValidation` (22, 11) — whole object is test-only |
| `K/library/metadata/DiskArtworkCache.kt` | `registerArtistArtwork` (169, 10), `validateArtistArtwork` (177, 4) |
| `K/library/model/LibraryModels.kt` | `trackDisplayTitle` (154, 2), `trackDisplayArtists` (156, 2), `libraryArtistsFrom` (158, 3), `libraryAlbumsFrom` (194, 4), `libraryGenresFrom` (236, 4), `libraryComposersFrom` (277, 5) |
| `K/library/scan/AndroidLibraryRuntime.kt` | `publishAnalysisEnabledForTest` (106, 6) |
| `K/library/scan/LibraryService.kt` | `favoriteSubscriberCount` (142, 1) |
| `K/library/scan/SafFolderFiles.kt` | `temporaryDirectory` (29, 1) |
| `K/library/search/SearchText.kt` | `searchFtsMatch` (9, 3) |
| `K/library/storage/LocalLibraryRepository.kt` | `lyricsPluginPreferences` (559, 2), `saveLyricsPluginPreferences` (562, 1), `saveOnlineArtistArtwork` (591, 1), `recentlyAdded` (665, 6), `searchDocumentCount` (682, 8), `albumDetails` (771, 8) |
| `K/library/storage/SistrumDatabase.kt` | `Migration13To14` (107, 1), `Migration14To15` (108, 1) |
| `K/lyrics/FilesystemLocalLyricsFiles.kt` | `FilesystemLocalLyricsFiles` (15, 7) — whole class test-only |
| `K/lyrics/LyricsPreferences.kt` | `preferredLyrics` (30, 4) |
| `K/musicbrainz/MusicBrainzService.kt` | `matchRecording` (32, 1), `matchArtist` (85, 16), `purgeExpiredCache` (141, 3) |
| `K/player/EqualizerPreferences.kt` | `presetFor` (199, 3) |
| `K/player/PlaybackDeckGains.kt` | `refreshCount` (50, 2) |
| `K/player/PlaybackModels.kt` | `crossfadeDurationMs` (94, 3) |
| `K/player/PlaybackService.kt` | `libraryRevisionForTest` (225, 2), `hasOpenDecoderForTest` (2798, 23), `decoderForTest` (2800, 5), `decoderPositionForTest` (2802, 1), `preloadedTrackIdForTest` (2804, 6), `isCrossfadingForTest` (2806, 2), `drainPlaybackListeningWrites` (2951, 2) |
| `K/player/PlaybackSessionStore.kt` | `preservedSession` (121, 1), `forgetPreservationForTest` (142, 1) |
| `K/settings/AppLocale.kt` | `resetForTest` (78, 11) |
| `K/ui/components/MaterialSymbols.kt` | `PlayCircle` (55, 1), `Power` (107, 1) — referenced only by Android UI tests |
| `K/ui/navigation/AdaptivePlayerContent.kt` | `resolvePlayerPosture` (50, 4) |
| `K/ui/navigation/LivingArtworkMesh.kt` | `vertexCount` (24, 3) |
| `K/ui/navigation/NavigationChromeScrollState.kt` | `reduceNavigationChromeScroll` (42, 5) |
| `K/ui/screens/LibraryInMemorySearch.kt` | `searchTracks` (16, 6) |
| `K/ui/screens/LibraryPlaylistsViewModel.kt` | `playlistSections` (91, 2), `pinnedReorderPair` (103, 6), `playlistsWithFavorites` (609, 4) |
| `K/ui/screens/LibraryTracksViewModel.kt` | `moveColumn` (139, 1) |
| `K/ui/screens/MetadataEditViewModel.kt` | `chooseArtwork` (194, 2) |
| `S/artwork/ArtworkPalette.kt` | `parseHex` (182, 5) |
| `S/domain/LexoRank.kt` | `inNextBucket` (36, 1) |
| `S/lyrics/Lyric.kt` | `translationLanguages` (17, 3), `romanizationLanguages` (20, 2) |
| `S/lyrics/LyricsMatching.kt` | `bestLyricsCandidate` (22, 1) |
| `S/mood/MoodRadio.kt` | `selectMoodRadio` (24, 2) |
| `S/player/ListeningTracker.kt` | `ListeningTracker` (63, 3), `splitCrossfadeOverlap` (167, 1) |
| `S/update/CheckForAppUpdate.kt` | `tagOf` (27, 1) |

Confidence: **certain** that these have no production callers; whether any should be wired into production or removed with their tests is a product/parity decision (needs human check), not a dead-code deletion.

### 4.4 Unreachable branches and commented-out code

- `K/library/storage/LegacySyncConversion.kt:139-143` — `val localNames = mutableMapOf<String, String>()` is never read, and the following `if (tableExists(db, "sync_playlists") || tableExists(db, "playlist_mutations")) { /* comment only */ }` has a condition and a comment body but no executable statements. This is a no-op branch with an unfinished-looking comment, not technically unreachable code. Confidence: **certain** it is dead/no-op; **likely** safe to delete, but a human should confirm no migration logic was intended to be filled in.
- No genuinely unreachable static branches or commented-out code blocks were found: scans for `if (true/false)`, `while (false)`, `&& false`, `@Suppress("UNREACHABLE_CODE")`, code-like line comments (`// val|fun|class|if (...)` etc.) and block comments containing code returned no real hits; `TODO`/`FIXME`/`XXX`/`HACK`/`DISABLED` markers: none. The only `return`-followed-by-code heuristic hit is the false positive `K/player/PlaybackService.kt:834` `return try { ... }`.
- Confidence: static heuristics only; no compiler unreachable-code warnings, coverage or control-flow analysis were run (see section 7).

### 4.5 Unused resources, strings and assets

**Strings:** 44 of 676 `<string>` keys in `mobile/androidApp/src/main/res/values/strings.xml` have zero production references (Kotlin, resource XML, `AndroidManifest.xml`, native/assets); none are looked up dynamically (`getIdentifier` is unused). Of the 44, **32 have no references at all** and **12 are referenced only from tests** (noted below). All 44 keys are also copied into locale files: 13 `strings.xml` files (`values` + 12 locales) contain **565 total copies** (44 × 13 minus 7 keys absent from `values-en`). Confidence: **certain** unreferenced; product may have staged them for future home/settings screens, so removing keys and 565 translated entries needs a human/product decision.

| `strings.xml` line | Key | Reference |
|---:|---|---|
| 20 | `insight_other_devices` | none |
| 68 | `appearance_language_desc` | tests only |
| 70 | `appearance_theme_desc` | tests only |
| 109 | `player_repeat` | none |
| 153 | `playlists_no_match_title` | none |
| 196 | `playlist_pinned_section` | tests only |
| 234 | `equalizer_band_value` | none |
| 243 | `equalizer_profile_delete_description` | none |
| 245 | `playback_normalization_track` | none |
| 246 | `playback_normalization_album` | none |
| 247 | `playback_normalization_prevent_clip` | none |
| 248 | `playback_normalization_target` | none |
| 249 | `playback_normalization_target_value` | none |
| 250 | `playback_normalization_mode` | none |
| 251 | `playback_normalization_mode_track` | none |
| 252 | `playback_normalization_mode_album` | none |
| 253 | `playback_normalization_target_minimum` | none |
| 254 | `playback_normalization_target_maximum` | none |
| 258 | `lyrics_data_sources` | none |
| 259 | `lyrics_preferred_source` | none |
| 279 | `lyrics_source_auto_fetch` | none |
| 301 | `artist_artwork_description` | none |
| 335 | `about_sponsor` | tests only |
| 341 | `about_open_data_folder` | tests only |
| 344 | `about_data_folder_unavailable` | tests only |
| 368 | `track_context_menu_title` | none |
| 472 | `tracks_count` | none |
| 547 | `player_layout_square` | none |
| 548 | `player_layout_wide` | none |
| 549 | `player_posture_normal` | none |
| 550 | `player_posture_tabletop` | none |
| 551 | `player_posture_book` | none |
| 637 | `normalization_title` | none |
| 664 | `track_table_columns` | tests only |
| 665 | `track_table_compact` | tests only |
| 666 | `home_welcome` | none |
| 667 | `home_ready` | none |
| 668 | `home_discover` | none |
| 669 | `home_empty_title` | none |
| 670 | `home_empty_description` | none |
| 671 | `home_empty_action` | tests only |
| 672 | `home_tab_overview` | tests only |
| 674 | `home_tab_analytics` | tests only |
| 679 | `library_no_tracks` | tests only |

**Other resources:** 33 non-values resource files (drawable/layout/mipmap/font/xml) are all referenced from Kotlin, resource XML, the manifest or the Gradle font task — **0 unused resource files**. All 8 `<plurals>` (`playlist_details_track_count` at `strings.xml:206`, `album_details_track_count` :496, `artist_details_album_count` :504, `artist_details_track_count` :508, `genre_details_album_count` :519, `genre_details_track_count` :523, `composer_details_album_count` :536, `composer_details_track_count` :540) are referenced. `widget_label` (`strings.xml:680`) is used from `AndroidManifest.xml:84` for the app widget provider label (not unused).

**Assets (`mobile/androidApp/src/main/assets/licenses/`):** 10 license files ship in the APK; 4 are referenced by `LicenseDocument` (`K/settings/LicenseAssets.kt:15-18`: `LICENSE`, `NOTICES`, `TagLib-COPYING.LGPL`, `Lua-LICENSE.txt`). `LICENSE-Lua.txt` is a byte-identical duplicate of `Lua-LICENSE.txt` and is not referenced by code — **likely** dead duplicate, needs human/legal check before removal. The other unreferenced-by-code files (`COPYING.LGPL`, `COPYING.MPL`, `COPYING.UTFCPP`, `TagLib-COPYING.MPL`, `TagLib-COPYING.UTFCPP`) are third-party compliance texts (`COPYING.MPL/LGPL/UTFCPP` are named in `NOTICES` and TagLib licensing docs; `COPYING.LGPL` is identical to `TagLib-COPYING.LGPL`); **needs human check**, not marked dead. `NativeAnalysis/licenses/*` is intentionally added as an asset directory by `mobile/androidApp/build.gradle.kts:178`.

### 4.6 Unused Gradle dependencies

Checked every declared direct dependency in `mobile/androidApp/build.gradle.kts:124-155` and `mobile/sharedLogic/build.gradle.kts:34-40` against imports/usages in all source sets. Two declared dependencies have zero source imports/usages and are likely unused:

| Dependency | Declared at | Version-catalog entry | Evidence | Confidence |
|---|---|---|---|---|
| `androidx.graphics:graphics-shapes` (`libs.androidx.graphics.shapes`) | `mobile/androidApp/build.gradle.kts:130` | `mobile/gradle/libs.versions.toml:44` | No `androidx.graphics.shapes` import or `RoundedPolygon`/shape usage in main/test/androidTest/sharedLogic. Removing it is harmless, but likely saves nothing because Material3 probably pulls it in transitively. | likely unused (verify build/lint before removal) |
| `com.composables:icons-lucide-android` (`libs.compose.lucideIcons`) | `mobile/androidApp/build.gradle.kts:137` | `mobile/gradle/libs.versions.toml:54` | No `com.composables`/`icons.lucide` import or usage anywhere; icons use custom `MaterialSymbols` font | likely unused (verify build/lint before removal) |

**Do not remove `com.caverock:androidsvg-aar` (`libs.androidsvg`, `mobile/androidApp/build.gradle.kts:153`, catalog `mobile/gradle/libs.versions.toml:75`):** although no app source imports `com.caverock`, `ReleaseNotesMarkdown.kt:59` uses Markwon's `ImagesPlugin.create`. Markwon's image plugin checks for `com.caverock.androidsvg.SVG` on the runtime classpath and enables its SVG decoder only when that class is present (verified in Markwon 4.6.2). Removing the dependency still compiles and passes lint, but SVG images in release notes silently stop rendering, so `androidsvg-aar` must stay.

Apart from `androidsvg-aar` above (a runtime dependency of Markwon's image plugin), all other direct dependencies have source usages, including all six Markwon modules (`mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/ReleaseNotesMarkdown.kt:18-32`), `okhttp3` (`ArtistArtworkPluginService.kt`), `androidx.window`, `haze`, `vico`, `reorderable`, Room, WorkManager and sharedLogic's serialization/coroutines. `libs.compose.uiToolingPreview` is used only by `@Preview` annotations in `App.kt:40` and `MainActivity.kt:54` (still a compile dependency of main source; not dead). Version-catalog-only note: 6 aliases are never referenced by any Gradle file (`androidx-core-ktx`, `androidx-appcompat`, `androidx-lifecycle-viewmodelCompose`, `compose-runtime`, `compose-foundation`, `compose-ui`); they are not declared dependencies, only tidy-up candidates (certain from Gradle files).

### 4.7 Dead-code summary

| Dead-code category | Count | Notes |
|---|---:|---|
| Dead declarations | **55** | 54 symbols + 1 dead local; 2 `@Preview` and 2 Room DAO methods excluded |
| — whole/partial dead files | 5 files | `TrackTable.kt` (all), `PlaceholderContent.kt` (all), `Greeting.kt` + `GreetingUtil.kt` + `Platform.kt` (all) |
| Test-only symbols (not dead) | 69 | production callers absent; tests only |
| Unused string keys | 44 | 32 no refs; 12 tests only; 565 locale copies |
| Unused non-string resource files | 0 | 33 files checked; 8/8 plurals used |
| Likely unused Gradle dependencies | 2 | `graphics-shapes` (removal harmless, likely saves nothing), `icons-lucide-android`; `androidsvg-aar` stays (Markwon runtime SVG decoder) |
| Comment-only no-op branch / dead local | 1 site | `LegacySyncConversion.kt:139-143` |
| Commented-out code blocks / static unreachable branches | 0 found | static heuristics only |

## 5. Findings summary (manual audit + dead-code pass)

| Area | High | Medium | Low | Total rows |
|---|---:|---:|---:|---:|
| Playback (P-xx) | 1 | 2 | 1 | 4 |
| Library (L-xx) | 0 | 0 | 2 | 2 |
| Lyrics (Y-xx) | 0 | 0 | 3 | 3 |
| Analysis (A-xx) | 0 | 0 | 1 | 1 |
| Widget | 0 | 0 | 0 | 0 |
| Settings / logging / update (S-xx) | 0 | 0 | 2 | 2 |
| Security / privacy (SEC-xx) | 0 | 1 | 2 | 3 |
| Native bridge / C++ / Lua | 0 | 0 | 0 | 0 |
| Build scripts (B-xx) | 0 | 0 | 1 | 1 |
| **Total** | **1** | **3** | **12** | **16** |

High: P-01 (`PlaybackService.onDestroy` main-thread `runBlocking`). Medium: P-02 (session save ordering), P-03 (process-wide `PlaybackService` companion state/test seams), SEC-01 (app-wide cleartext). Desloppify adds 7,399 real hygiene/maintainability findings (ktlint 7,371, structural 22, flat_dirs 6) and one Kotlin security false positive; C++ has 30 non-vendored findings (all false-positive `test_coverage`/`orphaned`/`signature` or 3 large-file `structural`) plus 90 vendored Lua items excluded.

Dead-code / reference pass: **55 dead declarations** (54 symbols + 1 dead local; whole-file clusters `TrackTable.kt`, `PlaceholderContent.kt`, and the `Greeting`/`GreetingUtil`/`Platform` template files), **44 unused string keys** (565 locale copies; 12 test-only), **0 unused non-string resource files** (33 checked, 8/8 plurals used), **2 likely unused Gradle dependencies** (`graphics-shapes`, `icons-lucide-android`; `androidsvg-aar` must stay for Markwon's runtime SVG decoder in release notes), and one comment-only no-op branch + dead local (`LegacySyncConversion.kt:139-143`). There are **69 test-only symbols** (not dead; no production callers) and no commented-out code blocks or static unreachable branches found. Dead code is a low-severity cleanup batch; the only dead-code-adjacent product question is the unwired lyrics-source preference pair (`setPreferredSource` + `onLyricsSourceChanged`), which may be an intended feature rather than deletion.

## 6. Recommended fix order and batches (single follow-up fix TOR)

Fix in this order so later cleanup does not conflict with functional diffs:

| Order | Batch | Findings / scope | Why this order | Suggested acceptance |
|---:|---|---|---|---|
| 1 | **Playback teardown ANR (high)** | P-01 | Only high-severity user-visible reliability issue; touches `PlaybackService.onDestroy` lifecycle and `commandMutex` ownership. | `onDestroy` returns without `runBlocking` on main; session save/cleanup runs in an application-owned IO scope without holding `commandMutex` during DataStore I/O; regression test with a blocked command and immediate destroy passes; no main-thread strict-mode disk/blocking violations. |
| 2 | **Playback state & persistence correctness (medium/low)** | P-02, P-03, P-04 | Directly related to P-01's session/state handling; prevents stale sessions and cross-instance state leaks before any UI/test work. | New single-writer/conflated session persistence test proves newest snapshot wins; `PlaybackService` instance recreation starts with clean state and test seams are DI/constructor-based; controller uses one app scope with serialized/conflated preference writes; existing playback tests still green. |
| 3 | **Security/privacy configuration (medium/low)** | SEC-01, SEC-02, SEC-03 | Small manifest/URL changes with high review value; should land early but is independent of Kotlin refactors. | Manifest no longer enables app-wide cleartext (`usesCleartextTraffic=false` or narrowly scoped network security config); release-note images/links restricted to HTTPS allowlist with tests for absolute/relative and non-HTTPS URLs; backup rules explicitly include/exclude DB/prefs/logs and are documented; update/plugin HTTPS tests pass. |
| 4 | **Library & analysis lifecycle cleanup (low)** | L-01, L-02, A-01 | Removes process-global growth/unmanaged coroutines and duplicated wiring while preserving behavior; touches library graph used by features. | `MetadataEditRegistry` is scoped/evicting with `finishEdit` invariant tests; one repository owner exposed through application/library runtime (feature call sites updated); `AnalysisForeground` uses managed scope with logged failures; analysis/scan tests pass. |
| 5 | **Lyrics HTTP client, logging & build tooling (low)** | Y-01, Y-02, Y-03, S-01, S-02, B-01 | Self-contained hardening/perf improvements in plugin HTTP, logging and provisioning; no ordering dependency on batches 1–4. | Plain HTTP uses bounded executor and incremental response parser with 1 MiB limit tests; rate limiter is suspendable/non-blocking on `Dispatchers.Default`; `RotatingLogFile` surfaces bounded failure diagnostics without crashing; redaction tests cover Bearer/Cookie/multiline; `provision.sh` installs hashed/pinned Python packages. |
| 6 | **Dead-code, string & dependency cleanup (low)** | 55 dead declarations (section 4.2; whole-file clusters `TrackTable.kt`, `PlaceholderContent.kt`, `Greeting.kt`/`GreetingUtil.kt`/`Platform.kt`), 44 unused string keys (4.5; 565 locale entries), 2 likely unused Gradle deps (`graphics-shapes` (removal harmless, likely saves nothing), `icons-lucide-android`; 4.6), comment-only `if` + dead local at `LegacySyncConversion.kt:139-143` | Pure cleanup after functional batches; do not delete the 69 test-only symbols (`4.3`) unless tests are updated first. Decide whether unwired lyrics-source preference (`setPreferredSource`/`onLyricsSourceChanged`) is intended to be wired rather than deleted. Removing Material Symbols constants requires regenerating/shrinking the subset font via `subsetMaterialSymbolsFont`. Keep `androidsvg-aar`: it is a runtime SVG dependency of Markwon's image plugin in release notes (4.6). | Delete dead declarations/files (or wire the lyrics-source preference if intended); remove the 2 likely unused deps (keep `androidsvg-aar`, 4.6) and run `assembleDebug`/`assembleRelease` plus unit/android tests; remove unused strings from `values/strings.xml` + 12 locale files only after product agreement; regenerate font; test-only symbols untouched and existing tests green. |
| 7 | **Desloppify large-file / directory hygiene (low)** | 22 Kotlin `structural` large files (e.g. `PlaybackService.kt` 2,965, `MainActivity.kt` 1,367, `LocalLibraryRepository.kt` 1,267, `LibraryService.kt` 1,206), 6 `flat_dirs`; C++ 3 large files (`ffmpeg_analyzer.h`, `NativeLua.c`, `ffmpeg_player.cpp`) | Maintainability only; splitting after functional and dead-code batches avoids rebasing large refactors over behavior fixes. Keep public/behavioral APIs unchanged. | Target files split by feature/responsibility (e.g. PlaybackService session/queue/lyrics/notification helpers; LocalLibraryRepository queries; UI panels) without behavior changes; C++ large files split by concern if practical; tests unchanged/green. |
| 8 | **Kotlin ktlint hygiene (low)** | 7,371 ktlint findings across 331 files (92 rules; top table in 2.1) | Cosmetic; run last so a repo-wide format pass does not conflict with batches 1–7. Consider a formatter baseline/CI check for new code; `ktlintFormat` or targeted auto-correct for mechanical rules, manual review for the 356 screaming-snake-case and 197 function-name (intentional test-style naming) findings. | `ktlint` violations reduced to an agreed baseline (or zero with documented suppressions for intentional names); no functional diffs in the formatting commit. |

**No action required for false positives:** do not "fix" `LyricsXml.kt:419` (regex constant), C++ `orphaned`/`test_coverage` import-graph noise, cppcheck `missingReturn`/`uninitMemberVarNoCtor`/`AV_VERSION_INT` false positives, or the vendored Lua tree; optionally document/suppress these in the Desloppify/tool configuration so future scans do not re-report them. If fixing cleanup/hygiene batches 6–8 is out of scope for the immediate fix TOR, batches 1–5 are the complete functional/privacy follow-up set; batch 6 (dead-code cleanup) and batches 7–8 (hygiene) can be separate cleanup TORs. Keep test-only symbols and license assets (4.1, 4.5) until tests/legal review are updated.

## 7. What could not be checked

- **Report only:** no Gradle build, unit/instrumented/device tests, lint task, or runtime device checks were run by design. Severity and reproduction reasoning are from static reading, not observed failures; in particular the ANR path (P-01), session-write ordering (P-02), and cleartext/backup behavior (SEC-01/02) were not executed on a device.
- **Desloppify C++ coverage gap:** the `cppcheck_issue` detector in the Desloppify C++ run failed with `cppcheck tooling unavailable (tool_failed_unparsed_output)` and reported 0 issues. A manual `cppcheck` invocation on non-vendored C/C++ sources found only false positives, but it is not a substitute for a working Desloppify cppcheck-enabled scan; no full third-party/vendored-tree audit was attempted (out of scope).
- **No `cli.py`/evidence command was run** (report-only; no state-changing workflow commands). The design mentions `evidence/T001-quality.json` produced by workflow `check`; I did not write or modify evidence files. Temporary Desloppify state lives only under `/tmp/opencode/tor004/`.
- **Static-analysis limitations:** Desloppify Kotlin counts are heuristic (ktlint/structural/flat-dir detectors); the ktlint numbers are formatting churn and were not auto-fixed. The manual audit did not exhaustively trace every ViewModel/UI screen function or every line of the 2,965-line `PlaybackService.kt`; findings were chosen by area risk review and verified at the cited lines. Shellcheck/cppcheck/manual checks are static and cannot prove absence of races, memory bugs or runtime crashes.
- **Dead-code scan limits (section 4):** the declaration enumerator is a regex over 335 production `.kt` files (11,791 matched declarations), not a compiler/Kotlin analysis; it skips `override`/`external`, does not scan enum entries, typealiases, primary-constructor parameters or every local variable, and token-based matching can miss a dead declaration whose name collides with a live symbol or hide a reference behind reflection/dynamic lookup. The dead list is a verified floor, not an exhaustive proof; no Kotlin compiler unused-symbol warnings or IDE inspections were run.
- **Resources/dependencies/product intent:** string/resource checks are static text/identifier matching (no `getIdentifier` found), and no Android lint (`UnusedResources`), Gradle dependency-resolution or build was run to prove that the 2 likely-unused dependencies are unneeded transitively at runtime (and `androidsvg-aar` is needed at runtime by Markwon's image plugin despite having no app-source imports, so it is not counted as unused). Whether the 44 unused strings, the 69 test-only symbols, the unwired lyrics-source preference and the license asset copies should be deleted or wired is partly a product/legal decision; `LICENSE-Lua.txt`, `COPYING.*` and `TagLib-COPYING.*` were not marked dead.
- **Unreachable branches/commented-out code:** checked with grep/comment scanners only (`if (true/false)`, `while (false)`, `@Suppress("UNREACHABLE_CODE")`, code-like comments, block comments containing code); no compiler unreachable-code warnings, coverage or control-flow analysis was run. The `LegacySyncConversion.kt:140-143` comment-only branch is a no-op, but whether missing migration logic was intended needs human review.
- **Out of scope by task definition:** tests (covered by TOR003), `mobile/iosApp`, build outputs, vendored sources, fixtures, Desloppify internals, and full lint remediation.

---

Report-only confirmation: only `workflow/tasks/TOR004/audit-report.md` was edited; no app, test, build, workflow or native file was edited; nothing was staged, committed or pushed; no state-changing `cli.py` command was run. Acceptance check: `test -s workflow/tasks/TOR004/audit-report.md && [ -z "$(git status --porcelain | grep -v 'workflow/tasks/TOR004/')" ]`.
