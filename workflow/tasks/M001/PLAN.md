# Full Airmedy Android Port

## Objective and requirements

Convert Airmedy into a standalone, offline-first, Android-only music player with complete feature and
behavior parity with the desktop original.

- The original Airmedy source is the reference. Keep algorithms, formulas, settings and results.
- Keep Kotlin Compose and FFmpeg.
- Port all music functionality; replace desktop sync and remote control with local implementations.
- Nothing is simplified, omitted or replaced without the user's approval. Android differences are documented.
- Remove desktop and other platforms only after verified parity. Keep licenses and notices.
- All workflow gates stay enabled. No test is disabled. Planning is committed before implementation.

## Design references

- [REFERENCE.md](REFERENCE.md): pinned original, audit map, corrections, libraries, fixtures, tolerances, Android differences, baseline issues.
- [PARITY.md](PARITY.md): 616 rows, one owner task and required suite each.
- [Architecture](design/01-architecture.md) and [verification](design/02-verification.md).

## Execution tasks

Every task: read the cited upstream files and tests in full, write the failing parity tests, implement,
update its rows in `mobile/parity/status.tsv`, pass `check`, get independent review, `task-done`, commit.

- [x] T001 — Parity harness and reference fixtures
  - Depends on: none
  - Files: `mobile/tools/parity/`, `mobile/androidApp/src/test/resources/parity/`, `.../parity/harness/` tests
  - Reference: `Packages/NativeAnalysis`, `Packages/NativeTagLib`, `AirmedyTests/*`, `scripts/build-analysis-deps.sh`, `scripts/fetch-taglib.sh`
  - Step: Script a Linux build of the unmodified original analyzer and tag shim with the pinned FFmpeg, aubio, FFTW and TagLib (SHA-256 verified), output in ignored build folders.
  - Step: Run both over `LibraryFixtures.bundle` plus generated signals with a recorded recipe; commit outputs with provenance.
  - Step: Resolve original sources and XCTest methods with `git show e03ae81:<path>`, so the harness still works after cleanup.
  - Step: Create `mobile/parity/status.tsv` (`gate.py init-status`), the golden manifest `mobile/parity/golden.sha256` and `mobile/tools/provision.sh`, which fetches every native dependency for a clean checkout.
  - Step: `mobile/tools/parity/generate.sh <dir>` runs the originals over each audio fixture and each signal from `tools/signals.py`, writing `tags/<file>.json`, `analysis/<file>.json` and `analysis/signal-<name>.json` with identical bytes on every run.
  - Step: Write the vector files with `gate.py init-vectors` (literals of the pinned XCTests, never typed by hand); parity tests read their expected values from them.
  - Step: If an original source cannot be built on Linux, record it as blocked in the evidence; do not hand-write its outputs.
  - Tests: Harness tests check fixture hashes and that every vector file names an existing upstream test.
  - Acceptance: Golden outputs exist for analyzer and tags, reproducible by one script, produced only by original sources. Rows owned by T001 are done in the status file.

- [x] T002 — Domain policies in shared Kotlin
  - Depends on: T001
  - Files: `mobile/sharedLogic/src/commonMain/` (new `domain` package)
  - Reference: `Airmedy/Domain/{Library,Playback,Playlists}`
  - Step: Port normalization and sort keys, delimiter splitting and validation, library settings and signature, audio quality tiers, queue and repeat enums, LexoRank, metadata date and number validation, theme colors.
  - Step: Reuse or correct existing Android equivalents instead of adding second implementations.
  - Tests: Common tests under `parity/domain` using the T001 vectors.
  - Acceptance: All vectors pass exactly. Rows owned by T002 are done in the status file.

- [x] T003 — Local library database, settings and startup
  - Depends on: T002
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/library/` (new), Room schema and migrations, startup path
  - Reference: `Infrastructure/SQLite/*`, `App/AppBootstrap.swift`
  - Step: Add the authoritative local tables and typed DAOs with forward migrations from version 13 that keep existing data.
  - Step: Single settings row with desktop defaults and validation; transactional save and relationship rebuild.
  - Step: Startup failure state: report, never reset a database.
  - Tests: `parity/storage`: migration from a version-13 database, rollback, constraints, defaults, corrupt file.
  - Acceptance: Old installs upgrade without loss; failed writes leave previous state. Rows owned by T003 are done in the status file.

- [x] T004 — TagLib metadata and embedded artwork extraction
  - Depends on: T003
  - Files: `mobile/NativeTagLib/` (new), `cpp/` JNI and CMake, `library/metadata`
  - Reference: `Infrastructure/Library/{TagLibMetadataExtractor,NativeMetadataArtworkFiles,DiskArtworkCache,LibraryIdentity}.swift`, `Packages/NativeTagLib`
  - Step: Build TagLib 2.3.2 for arm64 and the host with the original shim; copy its three `COPYING` texts to `mobile/NativeTagLib/`.
  - Step: Map the same field set and fallbacks; enforce artwork type and size limits; content-addressed 64 and 640 px cache with atomic writes.
  - Tests: `parity/tags`: host JNI output equals the T001 tag outputs for every fixture.
  - Acceptance: Field-exact equality for all formats. Rows owned by T004 are done in the status file.

- [x] T005 — Folder access, scanning and library management
  - Depends on: T004
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/library/scan`, manifest, WorkManager, foreground service
  - Reference: `Application/Library/LibraryService.swift`, `Infrastructure/Library/NativeLibraryFiles.swift`
  - Step: SAF roots with duplicate and containment checks, canonical paths, extension set, symlink rules.
  - Step: Incremental reconcile, single run, cancellation, per-file failures, unavailable folders, folder removal side effects, re-split without re-reading, interval schedule, favorites notification.
  - Tests: `parity/scan`: port of `LibraryServiceTests` cases over a fake folder provider.
  - Acceptance: Rescan keeps IDs, play counts and favorites; unavailable folders delete nothing. Rows owned by T005 are done in the status file.

- [x] T006 — Artwork pipeline, palette and artist artwork
  - Depends on: T005
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/library/artwork`, `mobile/sharedLogic/src/commonMain` palette
  - Reference: `Infrastructure/Library/DiskArtworkCache.swift`, artwork and palette sources named in `D-ART`
  - Step: Resolution order, album and playlist covers, k-means palette with the original seeding and math, defaults, artist artwork storage.
  - Tests: `parity/artwork`: palette and color vectors, cache atomicity, stale-blend rejection.
  - Acceptance: Palette vectors exact. Rows owned by T006 are done in the status file.

- [x] T007 — Library queries and library settings
  - Depends on: T006
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/library`, view models, DAOs, library settings screen
  - Reference: `Presentation/Settings` library sections, `SQLiteEntityDetails.swift`, `SQLiteHomeOverview.swift`
  - Step: Local queries for albums, artists, genres, composers, tracks, details, home and recently added, with the original ordering and grouping.
  - Step: Library settings: folders, scan now, the five interval choices, delimiters, optimize search, progress, cancel and failure list.
  - Tests: `parity/browse`: query ordering, grouping, details and settings state.
  - Acceptance: `D-LIB-30..34` and library settings work on local data. Rows owned by T007 are done in the status file.

- [x] T008 — Local queue, transport and saved playback state
  - Depends on: T005
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/player`
  - Reference: `Domain/Playback/PlaybackQueue.swift`, `Application/Playback/PlaybackService.swift`
  - Step: Replace the Android queue logic with desktop semantics (capacity default 1000, shuffle, play next, append, restore).
  - Step: Transport state machine, preload, stale-seek drop, play-album and play-artist windows, failure skip, persistence, sleep inhibition, MediaSession.
  - Tests: `parity/playback`: ports of `PlaybackQueueTests`, `PlaybackPersistenceTests`, `PlaybackPolicyTests`.
  - Acceptance: Queue vectors exact; restart restores the exact state. Rows owned by T008 are done in the status file.

- [x] T009 — Audio engine: gapless, crossfade, EQ and stereo width
  - Depends on: T008
  - Files: `cpp/ffmpeg_player.cpp` and new DSP units, `player/`
  - Reference: `Infrastructure/Audio/*`, `Domain/Playback/EQPreset.swift`
  - Step: Two decks into one EQ and width chain; equal-power fade with the clamp rules; timeline-based position; exactly-once end events.
  - Step: All built-in EQ profiles with exact gains, custom profile validation, width endpoints, playback rate support check.
  - Step: Keep DSP in host-buildable units so it is tested without a device.
  - Tests: `parity/audio`: host JNI tests of timeline, ring buffer, ramp, EQ and width; `PlaybackCrossfadeTests` port. Device tests for real output.
  - Acceptance: Timeline and ring vectors exact; crossfade never exceeds half the outgoing track. Rows owned by T009 are done in the status file.

- [x] T010 — On-device analysis, mood values and normalization
  - Depends on: T009
  - Files: `mobile/NativeAnalysis/`, `cpp/`, `library/analysis`
  - Reference: `Packages/NativeAnalysis`, `Application/Analysis`, `Domain/Analysis`, `Domain/Playback/Normalization.swift`, `Infrastructure/SQLite/SQLitePlayback.swift`
  - Step: Build aubio and FFTW for NDK and host; compile the original C sources unchanged.
  - Step: Queue, workers, retry, timeout, versioning, percentiles, mood formulas, progress and settings screens.
  - Step: Normalization from analyzed loudness and true peak as corrected in REFERENCE.md.
  - Tests: `parity/analysis`: host outputs against T001 within tolerances; `AnalysisTests` and gain cases.
  - Acceptance: All features within tolerance; mood and gain within 1e-9. Rows owned by T010 are done in the status file.

- [x] T011 — Favorites, playlists and M3U8
  - Depends on: T005
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/library/playlists`, playlist screens
  - Reference: `Application/Playlists`, `Domain/Playlists/{Playlist,M3U8Playlist,LexoRank}.swift`, `Presentation/Playlists`
  - Step: Local authority for create, edit, delete, ranked membership, pinned order, favorites; M3U8 import and export byte format, limits, atomicity, cancellation.
  - Tests: `parity/playlists`: port of the manual-playlist and M3U8 cases in `PlaylistTests`.
  - Acceptance: Exported bytes match the desktop format. Rows owned by T011 are done in the status file.

- [x] T012 — Smart playlists and Mood Radio
  - Depends on: T010, T011
  - Files: `mobile/sharedLogic/src/commonMain` rules, playlist and radio screens
  - Reference: `Domain/Playlists/SmartPlaylist*.swift`, `Domain/Playback/MoodRadio.swift`
  - Step: Rule model that decodes desktop JSON, the same filtering, sorting and limit, live evaluation, editor, mood editor, radio seed and refill.
  - Tests: `parity/smart`: where-clause, limit and `MoodRadioTests` ports.
  - Acceptance: Same selections for the same data and random source. Rows owned by T012 are done in the status file.

- [x] T013 — Local search
  - Depends on: T005, T011
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/library/search`, search screen
  - Reference: `Application/Search`, `Domain/Search`, search SQL in `Infrastructure/SQLite`
  - Step: Folded prefix index updated in the same transaction as data; phrase first; escaping; empty query rules.
  - Tests: `parity/search`: port of `SearchTests`.
  - Acceptance: Same result order for the original cases. Rows owned by T013 are done in the status file.

- [x] T014 — Listening history and insights
  - Depends on: T008
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/library/listening`, Home insight screens
  - Reference: `Application/Listening`, `Application/Analytics`, `Domain/Listening`
  - Step: Source filter keeps All, This device and any source present in migrated history.
  - Step: Sessions, attempts, midnight split, crash recovery, play counts, ranges, streaks, top lists with an injected clock.
  - Tests: `parity/listening`: ports of `ListeningTests`, `HomeAnalyticsTests`.
  - Acceptance: Aggregates exact for the original scenarios. Rows owned by T014 are done in the status file.

- [x] T015 — Last.fm and MusicBrainz
  - Depends on: T014
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/lastfm`, `musicbrainz` (new)
  - Reference: `Application/{LastFm,MusicBrainz}`, `Domain/LastFm`, `LastFmTests`, `MusicBrainzTests`
  - Step: Optional, off until configured: auth callback, signing, now playing, scrobble rules, love and unlove on favorite changes, the in-memory queue of 64 without durable retry, Keystore secrets, cache and rate limits.
  - Tests: `parity/integrations` against a local fake server. No live account calls in tests.
  - Acceptance: Failures never affect playback or history. Rows owned by T015 are done in the status file.

- [x] T016 — Lyrics parsing, local lyrics and lyrics display
  - Depends on: T008
  - Files: `mobile/sharedLogic/src/commonMain` parsers, `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/lyrics`, player lyrics views
  - Reference: `Domain/Lyrics`, `Application/Lyrics`, lyrics parser sources and tests
  - Step: All nine formats, sidecar and folder rules, preference, caching, timeline and word highlighting, auxiliary lines.
  - Tests: `parity/lyrics`: ports of parser and timeline tests including the LYS vectors.
  - Acceptance: Parsed lines and times exact. Rows owned by T016 are done in the status file.

- [x] T017 — Lua lyrics and artist-artwork plugins
  - Depends on: T006, T016
  - Files: `mobile/NativeLua`, `lyrics/plugins`, artist artwork editor and plugin screens
  - Reference: `Packages/NativeLua`, `Application/Plugins`, `Domain/{Plugins,Artwork}`, `plugins/*.bundle`
  - Step: Archive and manifest validation, sandbox and limits, host API, HTTP client rules, provider order, bundled providers, find-lyrics and artist artwork flows.
  - Tests: `parity/plugins`: hostile archives, limits, redirects, 429, installation ID.
  - Acceptance: Same accept and reject decisions as the original tests. Rows owned by T017 are done in the status file.

- [x] T018 — Tag editing and track info
  - Depends on: T012, T013, T016
  - Files: `library/metadata`, editor and info screens
  - Reference: `TagLibMetadataWriter.swift`, `Domain/Library/MetadataUpdate.swift`, `MetadataEditTests`
  - Step: Validate, write through a verified temporary copy, keep unedited tags, clear date aliases, artwork replace or remove, reconcile database and playback, file details with open and share.
  - Tests: `parity/edit`: port of `MetadataEditTests`, including failure injection.
  - Acceptance: A failed write leaves original bytes intact. Rows owned by T018 are done in the status file.

- [x] T019 — Settings, appearance, languages, logging and updates
  - Depends on: T018
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/settings`, theme, resources
  - Reference: `Presentation/Settings`, `Localizable.xcstrings`, logging sources named in `D-DB-33..35`
  - Step: Language picker (12 languages, desktop default), theme and accent, behavior settings including the queue-size choices, rotating log without secrets, About with licenses, update notice with manual download; the app ships `LICENSE`, `NOTICES` and the TagLib and Lua license texts under `assets/licenses/`.
  - Tests: `parity/settings`: defaults, persistence keys, log rotation, notices present.
  - Acceptance: Every setting present with the desktop default. Rows owned by T019 are done in the status file.

- [x] T020 — Library, home and track screens
  - Depends on: T019
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/ui/screens`, view models
  - Reference: `Presentation/Library`, `Presentation/Home`, `TrackTable.swift`
  - Step: Switch Albums, Artists, Genres, Composers, Tracks, details, Home and Recently Added screens to local data.
  - Step: Track columns with visibility, width, persisted reordering, and sorting including third-tap clear.
  - Tests: `parity/browse` view-model tests and instrumented screen tests.
  - Acceptance: Every listed screen action is reachable on local data. Rows owned by T020 are done in the status file.

- [x] T021 — Player surfaces, shell, shortcuts, multi-select, widget and notifications
  - Depends on: T020
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/ui`, widget provider, notification
  - Reference: `Presentation/{Layout,Playback,MiniPlayer,Tray,Shared}`
  - Step: Mini and fullscreen player, queue and drawers, context actions, selection mode, every window-local desktop shortcut with the text-editor and sheet rules, track-change notifications, media notification, home-screen player widget with its on/off and theme settings.
  - Tests: `parity/shell`: state holders and command routing; instrumented UI tests.
  - Acceptance: Every desktop player action reachable; widget and notification drive the same player. Rows owned by T021 are done in the status file.

- [x] T022 — Device baseline run before sync removal
  - Depends on: T021; a phone with USB debugging
  - Files: `mobile/androidApp/src/androidTest`, any owning code that fails
  - Reference: All 285 baseline instrumented cases and every `device` row so far
  - Step: Run the whole connected dev suite on the full tree, including sync and pairing cases, and fix failures in the owning code.
  - Step: Turn every Device-pending row into Verified from the phone results.
  - Tests: Connected dev-flavor suite.
  - Acceptance: All connected tests pass and no row up to T022 is Device-pending. Rows owned by T022 are done in the status file.

- [x] T023 — Replace sync and pairing with local authority
  - Depends on: T022
  - Files: `mobile/androidApp/src/main/kotlin/me/misa198/airmedy/{sync,pairing}`, manifest, dependencies, migrations
  - Reference: `D-SYN`, existing Android sync code
  - Step: Convert previously synced data to local library data, then remove sync, pairing, MQTT, QR camera and their permissions and dependencies.
  - Step: List every removed baseline test method with its reason and its replacement test or approved disposition in `mobile/parity/removed-tests.tsv`.
  - Tests: `parity/standalone`: upgrade keeps data; no sync classes or permissions; network host audit.
  - Acceptance: Clean install works fully offline. Rows owned by T023 are done in the status file.

- [ ] T024 — Device validation on the phone
  - Depends on: T023; a phone with USB debugging
  - Files: `androidApp/src/androidTest`
  - Reference: `REFERENCE.md` tolerances, all `Device-pending` rows
  - Step: Write `parity/device` tests, run the whole connected dev suite including every baseline case still required, fix failures in the owning code.
  - Step: Before the run, uninstall the dev app so the install is clean; separately install the `e03ae81` dev APK, create data, install the new APK over it and record that the data survived.
  - Step: Add passing `parity/device` methods `M001_cleanInstall`, `M001_upgradeKeepsData`, `M001_airplaneMode`, `M001_realFolders` and `M001_backgroundPlayback`.
  - Tests: Connected dev-flavor suite.
  - Acceptance: No row is Device-pending; all connected tests pass. Rows owned by T024 are done in the status file.

- [ ] T025 — Remove desktop and iOS sources
  - Depends on: T024 and every row done
  - Files: `Airmedy/`, `AirmedyTests/` (fixtures kept), `AirmedyUITests/`, `Airmedy.xcodeproj`, `Packages/`, `mobile/iosApp/`, `AppIcon.icon`, Apple scripts, shared iOS source sets and targets, docs
  - Reference: The user's requirement: remove desktop and other platforms only after verified parity.
  - Step: Confirm the Android build uses nothing from removed folders, then delete them. Keep `LICENSE`, `NOTICES`, third-party license texts and the immutable fixtures.
  - Step: Update README and notices for an Android-only project.
  - Tests: Full gate including device tests.
  - Acceptance: Android builds from a clean checkout with no desktop or iOS sources. Rows owned by T025 are done in the status file.

## Final acceptance

- Every parity row is Verified, Removed, Dropped or Reference. None is Device-pending.
- Dev and prod unit tests, sharedLogic tests and the connected dev suite pass on the user's phone.
- Clean install works offline with local folders; upgrade keeps existing data.
- No desktop runtime, build, data or network dependency remains; licenses and notices are kept.

## Decisions and evidence

- 2026-12-10, user: home-screen player widget plus notification and lock-screen controls replace the menu-bar player.
- 2026-12-10, user: approved dropping start at login, floating mini window, system-wide shortcuts, Show in Finder and self-update, with the replacements in REFERENCE.md.
- 2026-12-10, user: background rescans may run late; the menu-bar icon style and pill theme settings are dropped.
- 2026-12-10, user: device tests run on the user's own phone with USB debugging (dev flavor only).
- Baseline `e03ae81`: CGC 59/60 (one legacy cache-path assertion); 285 instrumented tests never executed. Recorded, no workflow changes.
- Task evidence is written by the workflow into `evidence/`; behavior evidence lives in `mobile/parity/status.tsv`.
