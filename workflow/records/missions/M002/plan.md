# Architecture
Existing: MusicPlayerHandler -> ClipPlaybackDeck -> SwitchingPlaybackDeck -> (audioplayers MediaPlayer | Media3 ExoPlayer | Cast), USB/DAP hosted inside the audioplayers deck, AutoMix as two or three decks faded by a Dart timer.

Target chain: shared FFmpeg -> FFaudio 4.3 -> application output API -> Oboe -> Android audio system. The same handler and deck seams stay, with
- `libffaudio.so`: vendored FFaudio C, hidden symbols, dynamic links to the AAR's libav*.
- `libmornye_engine.so`: small C++ bridge. Oboe data callback calls `au_render` and nothing else that can block; an own control thread handles open, disconnect, reopen, latency and device format. C++ runtime is static and private; only C functions are exported.
- `lib/ffaudio/` in the package: ffigen bindings and one typed `FFaudioEngine` that owns the singleton, events and disposal.
- `lib/services/ffaudio_playback_deck.dart` in the app: implements `PlaybackDeck` and `QueuedPlaybackDeck`. `FFaudioEngine` has one owner at a time (parking protocol below).
- The dedicated USB and DAP path gets no adapter and no successor. While the old engines exist (define off) it stays inside the old deck, unchanged. With the define on it is never entered: the playback handler treats the stored USB, DoP and DAP settings as off. T006 deletes it.
- The app module has no native code of its own after T006. AAR libraries, headers and Oboe are used in one place, the package.
- Engine choice while both exist: compile-time `--dart-define=FFAUDIO_ENGINE=true|false`. It sets the start value of one switch beside `playbackMedia3Engine` in lib/services/playback_deck.dart, which tests can set. The deck factory reads it. No settings schema or UI change. Removed in T006.
- Settings in force: one function next to the switch returns the settings as they apply to the chosen engine. With the old engine it returns them unchanged. With the new engine the USB, DoP and DAP settings count as off, and what needed the Media3 engine counts as available. It never saves anything. The playback runtime applies it to every snapshot in `configure`, as `overrideSettings` does today, so the handler, gapless and AutoMix code need no check of their own. Every widget that greys out or reports something by these settings reads the same function: playback_settings_page.dart:361-486, 695-701, 977-983 and 1336, automix_settings.dart:107, audio_info_sheet.dart:638, 693 and 707, equalizer_filters.dart:89. home_context_provider.dart:80 needs no change, because it also asks for an active USB status, which the new engine never gives. The rows of the USB and Media3 settings themselves keep showing the stored value until T006 and have no effect.
- Tests name their engine. A case about the old engine sets the switch to old by itself, so the default can change in T005 without touching it. The shared player harness does this for its audioplayers fake; the same harness can also run on a fake of FFaudioEngine (test/support/ffaudio_engine_fake.dart, new) that offers the same handles (live, playing, sources, positions, rates, complete, error).

## Parking protocol of the single engine
1. Each deck loads through a logical source (path, content URI, or relay URL with clip and options), never through a remembered descriptor number. For SAF the engine duplicates the descriptor at open and closes its duplicate itself; the caller's lease may close at once.
2. To take the engine, the new owner raises the generation number. The old owner's queue entry, planned mix, pending load and prepare-next reply are cancelled first, then its logical source, position, playing state and per-track options are stored and its descriptors closed.
3. Every event and every late result carries its generation; an old one is dropped.
4. When the other deck stops, fails, or is disposed, only the current parked generation is restored: a fresh lease is taken from the logical source, then seek, then the former playing or paused state. A skip or stop by the user meanwhile cancels the restore. The next song is queued again by the handler, not from the parked copy.

## Normal output
Oboe stream: float, shared, usage media, no low-latency mode (battery), no fixed device: Android picks speaker, wired, Bluetooth or a USB audio device. Rate and channels come from the route; a song is converted at most once, to that rate. A disconnect closes and reopens off the callback thread; the unplug report of Android pauses the music as today. No bit-perfect, native DSD or exclusive-output claim, in code, texts or documents.

# Local patches to FFaudio (kept as files in patches/, each with its reason)
1. swr instead of soxr, in the player and in the separate decoder (crash evidence above).
2. Process state: a build switch that stops FFaudio from touching the global FFmpeg level and callback and from calling network init or deinit; FFmpegKit stays the only owner. Until this patch is in (T002), the engine runs only in the module's test process and no app code refers to it.
3. Descriptor source: `pread` AVIO on an own duplicate with an own offset per open, for SAF, in player and decoder.
4. Transition point: settable end of the current track, so a mix can start at a planned sample. A per-track tempo hook only if T004 proves that per-track filters cannot do it.
5. Shortfall counter: where `track_pull` finds an empty ring without the end marker for a started track, add the missing frames to a lock-free counter; `render_outgoing` and `render_current` share this place. Frames missing before the first audio of a track or after a seek (its serial is not yet the played one) and frames of a network refill (`buffering`) go to two counters of their own. The end of a track, pause, a fade and mute add nothing. A read-only getter hands the three values and the Oboe underrun count to the tests.
Anything beyond these needs evidence in the task record. No algorithm change.

# Order and gates
| Ticket | Gate | Depends on |
|---|---|---|
| T001 Native PoC | PoC (B1-B5): the new stack alone; the whole-APK part of B5 closes in T006 | - |
| T002 Process state, concurrency, lifecycle | Concurrency (8) | T001 |
| T003 Dart engine, production deck, DSD as PCM | Production integration (9, 12) | T002 |
| T004 Transitions, AutoMix, DSP | part of parity (10, 11) | T003 |
| T005 Parity on device, default switch | Feature parity (13, 15) | T004 |
| T006 Removal of the legacy engines and of dedicated USB DAC support | Legacy removal (14, A4) | T005 |
The three closing tasks follow by the workflow and are not listed as tickets. T001 and T002 carry the highest risk and come first, before 2026-12-28; the rest continues after that date and no gate is lowered to meet it.

Granularity: T001 and T002 stay apart because the PoC can stop the mission before any patch to process state is worth reviewing. T003 and T004 stay apart because basic playback must be proven before mixing changes AutoMix. T005 stays apart from T006 because removal is irreversible in effect and needs a finished parity record. The USB removal is part of T006 (A4) and not a ticket of its own: it shares the old deck, the settings, the app's CMake build and the APK proof with the other removals, and its shared code can move only once. It does not come earlier, because the old engines stay a working fallback until the default has changed. Nothing else gains from a split.

# Gate rule
NOT RUN is never evidence. A replacement is proven only by a PASS row. The default engine changes (T005) and an old path is deleted (T006) only when each affected inventory row is PASS, or the owner has recorded a disposition for that exact row and gap, including missing hardware. Until then the old path stays selectable and in the tree. D8 applies at the first criterion that fails in T004, not later. For rows 33 and 40 the scope amendment is that disposition: they need no parity, no DAC and no further question. The physical USB run of row 42 is recorded as NOT TESTED when no device is available and blocks nothing (A5). Everything else in the inventory keeps the full gate.
A gate passes only with runtime evidence from the phone. If a constraint fails (link, ABI, SDL-free build, coexistence, one FFmpeg set), the ticket stops, records a reproducible case, alternatives and the owner decision needed. No silent fallback design.

# Verification strategy
- Setup, in this order, from a clean checkout (CONTRIBUTING.md:49-51, ci.yml): the `setup` profile, then the `--no-pub` checks. A ticket that changes a manifest (T003, T006) first updates pubspec.lock with a plain `flutter pub get`, reviews the lock diff, and then runs the enforcing profile. `android/local.properties` with `flutter.sdk=` is a local file that Flutter or the CI line writes. Gradle is the installed 9.9.4 as `gradle -p android`, the same as CI; the wrapper files are git-ignored and not used.
- `lib/widgets/settings_group.dart` fails `dart format` at the starting commit (3 lines). T001 records that failure and fixes only this file, so no baseline allowance is needed later.
- Device: the owner names the approved phone once; its serial is exported as ANDROID_SERIAL and is not written into the repository. The workflow runs every check of a ticket even after a failed one, so there is no separate preflight: each connected command (Flutter, driver, Gradle) carries the same inline guard and starts only after it passes. The guard fails without the variable, with more than one serial, when the phone is not ready or not authorized, and on another ABI; it prints model, Android version and page size into that log. Flutter gets the serial with `-d`; the Android Gradle plugin and the background driver read the same variable. Tried at planning with a harmless command: no serial, unknown serial, two serials, wrong ABI and unauthorized each stopped before the command; the connected phone passed. T001 confirms in the first Gradle log that only this phone ran.
- Before the first baseline, by hand and before any installing command: `adb devices -l`, the authorization, the ABI and `pm list packages com.zarz.mornye`. If a com.zarz.mornye package that this mission did not install is found, stop and ask the owner. At planning time there is none. The tests install only the package module's own test package and the app's `.debug` package. The release-type build that T005 measures has the plain package name; it is installed only while that name is free and is removed afterwards.
- Evidence: each device run stores command, exit code, device facts, commit and build type, and its log under `.work/evidence` through the workflow.
- Baseline first (T001): analyze, full Flutter tests, Android unit tests, the app's instrumented tests on the phone, release APK size and library list at the starting commit; old failures are listed apart.
- Native: instrumented tests inside the FFmpegKit package module, in its own test package, so no app data is touched. Fixtures are generated in the test by FFmpegKit (sine, sweep, click, silence). FFmpeg has no APE, DSD, AC-4 or MPC encoder: APE and MPC need a lawful file from the owner or are NOT RUN; DSF and DFF files are written by a small sigma-delta generator in the test (the method of the planning probe), and DSD in WavPack uses the existing dsd-pattern.wv; the unsupported AC-4 case uses a generated MP4 whose sample entry is `ac-4`, because no decoder is needed to refuse it.
- Sample-exact checks use `au_render_offline` through the same library on the phone. Upstream's own C tests are not vendored.
- Dart: focused regression files in a shared profile; the full suite runs in T001, T004 (once with each engine), T005, T006 and at the end, not in each ticket. The engine tests have a long variant (sustained run, 200 track changes, 100 cycles) behind a runner argument; it runs in T002 and at the end, and again in another ticket only if that ticket changes the native code of playback or shutdown. The other tickets run the short variant. The final run repeats the engine, app, background, AutoMix and app instrumentation tests on the phone.
- Performance: old and new engine measured on the same phone, same files, same build type in T005 (start, switch and seek latency, CPU, memory, underruns, one long run, APK size). A regression above 10 % is reported to the owner before the default changes. Battery is reported only if the reading is repeatable.
- ThreadSanitizer is not supported on Android; an AddressSanitizer or HWASan debug run is used in T002 if the phone supports it, else NOT RUN is recorded.
- The proof that nothing of the USB driver is left is an inline check of T006 and the final run: a source search and a search of the release APK (libraries, manifest, dex files, license list). Tried at planning on the present tree and APK, both fail as they should.
- The Rust workspace changes in T006, so its existing script `scripts/check_rust_backend.sh` runs before the edit as a baseline, after it, and at the end.
- No new permanent verification script or CI job is planned.

# Risks
| Risk | Answer |
|---|---|
| FFaudio 4.3 is unreleased, one maintainer | pinned commit and checksum, vendored source, update only by procedure |
| Header or struct mismatch with the AAR | headers from the exact FFmpeg tag; version check at load; refuse to start on mismatch |
| Global FFmpeg state shared with FFmpegKit | patch 2, single owner, T002 stress |
| FFmpegKit soxr conversion crashes beside playback | T002 runs the user's soxr conversion during playback; a crash that also occurs without FFaudio is a recorded existing defect |
| Loader order: two owners load libav* | test both orders and FFmpegKit's lazy start |
| Dart callbacks after dispose or hot restart | events copied, listener detached before shutdown, generation number per deck |
| Filter changes take up to 0.5 s | measured; reported if above the present behavior |
| AutoMix timing differs | same plan object, offline sample comparison against the envelope |
| Phone has 4 KB pages, no USB audio device, no Cast receiver known | static 16 KB alignment proof only; missing hardware is NOT RUN; the physical USB run is NOT TESTED and does not block |
| Wrong removal | removal gate, exact test list with a named new home for each kept case; for USB code the consumer audit of row 44 |
| Shared code disappears with the USB plugin (route info, spatial events, resume after a call, DSD in the library) | it moves first, in its own step with its tests, before anything is deleted (row 44) |
| A shared dependency is deleted with the driver | consumers are searched again before each deletion; libc of the workspace, Oboe, claxon and audio_session stay |
| DSD at high rates is too heavy, or its level surprises | decode load and shortfall measured in T003 for DSD64 to DSD512; FFmpeg's level is kept without extra gain |
| Paths or URLs in engine logs | names are replaced in the bridge; tested in T003 |
| The default change breaks tests that lean on the old default, or a stored USB setting still greys out controls | one switch and one function for the settings in force; full suite with both choices in T004 |
| Starvation hidden as silence | patch 5 counts frames the decoder failed to deliver, never sample values; separate from Oboe underruns |
| The Rust library breaks without the driver | Rust check before and after, release build, app tests on the phone |

# Rollback
One commit per ticket; revert in reverse order. T001-T004 leave the old engine as the default, so reverting is optional. T005 can be undone by the define. T006 is the only ticket whose undo needs a revert commit; that commit also restores the USB driver from git history.

# Update procedure (to be written into UPSTREAM.md in T001)
Fetch the pinned commit, check the sha256 and license, replace only `ffaudio/`, reapply `patches/` in order, refresh headers only together with the AAR version, regenerate bindings, build, run the module's device tests and the playback profile, update the manifest. Ordinary builds never fetch FFaudio. The AAR's checksum is recorded; a backup copy outside git is the owner's choice.
