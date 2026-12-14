# M001 T008 playback follow-ups

T002 keeps `PlaybackQueue` in `QueueRulesMode.Android573ae10` by default so the
existing Android service, persistence and UI behave exactly as at `573ae10`. The
T002 parity tests use `QueueRulesMode.Desktop`, which follows
`Airmedy/Domain/Playback/PlaybackQueue.swift`.

T008 must switch the service to the desktop mode and close these cases together.
Do not delete the mode or change only the service half.

## Desktop queue rules turned on with the mode

- Past-end cursor on repeat-off end, remove current last, and prune last.
- Swift restore: filter the whole active order, validate shuffle, leave a
  missing or ordinary unselected ID at `-1`, and preserve the explicit
  past-end marker separately.
- Reorder updates `original` when shuffle is off.
- Shuffle with no selection leaves `-1` instead of selecting the first item.
- Append ignores already queued IDs instead of moving them to the tail.
- Play Next uses the Swift insertion point, source-order insert, incoming
  capacity, and trim rules. An unselected cursor (`-1`) inserts at the front; an
  exhausted cursor at `count` inserts at the tail.
- Play uses source start fallback `0` instead of clamping to the capped tail.
- Shuffle samples after the max-size cut (first 1,000) instead of shuffling the
  whole input first.
- `setMaxSize` becomes active; the default mode ignores it to stay at 1,000.
- Zero-capacity play/playShuffled produce an empty queue.

## Required cases

- **Switch the service to desktop mode.** Construct the live queue with
  `QueueRulesMode.Desktop` and delete the transitional mode/flag only after
  transport and persistence use the same cursor rules. Pass the same mode to
  `encodePlaybackSession` so new saved sessions write lowercase repeat values;
  the reader accepts both spellings throughout. Default-mode tests must then
  either move to desktop expectations or be retired with their behavior. When
  T008 changes the save format, pass the rules mode through
  `PlaybackSessionStore.save`.
- **Natural completion followed by Play replays the last track.**
  `PlaybackService.swift:1042-1046` reselects the finished track before stopping;
  `play()` then loads that selected track. The current Android restart-from-first
  behavior is pre-existing T002 scope-excluded behavior.
- **Manual Next then Play, including Next on an already exhausted queue.**
  `PlaybackService.swift:603-610` reselects the prior track when `advance()`
  returns nil. Cover both a selected final track and a cursor already past the
  end with the final track retained for display.
- **Restore then Append or Play Next then Play loads the selected track, not the
  old decoder.** A restored decoder may still hold the previously stopped item
  while append/playNext changes the queue selection. Play must compare the
  decoder's track ID with the selected ID, including the no-selection case, and
  open the selected track instead of resuming the stale decoder.
- **Saved position belongs to the saved track.** Persist a track ID with the
  position, or reset the position when the selected track changes. Finishing
  `b`, appending `c`, and relaunching must not prepare `c` at `b`'s end
  position. Restore the offset only for the track it belongs to.
- **Pruning keeps the cursor, including deleting the displayed final track.**
  Shift by removed predecessors, preserve a past-end cursor, and stop or
  reselect the final track when the item currently displayed is pruned. Do not
  leave the removed track in the service state.
- **Delete the transitional mode and its oracle.** Remove `QueueRulesMode` and
  the default-mode branches once T008 owns desktop queue, transport and
  persistence together. Delete `LegacyPlaybackQueue573ae10.kt` and the
  differential test with the mode; keep the queue vector and past-end tests,
  switched to the single desktop implementation.

## T003 schema and preference notes

- `G-05` verifies the core local relational schema created by T003. Playlist
  and playlist-track tables are V006 (`D-DB-17`) in T011; T003 does not create
  them.
- `D-DB-30` verifies the typed library-settings accessor and that no service
  reads raw `app_settings` SQL. Playback, listening, analysis, lyrics and plugin
  preferences keep their existing typed DataStore stores until their owning
  tasks move them into the database.

## T003 legacy move and schema versions

- The legacy Room move is resumable: `-wal`, `-shm` and `-journal` move first,
  the main file moves last, and a later start finishes any remaining sidecar
  or the main file. Unit tests interrupt every rename and simulate the old
  main-first crash state with a real uncheckpointed WAL.
- The source is the real installed path, `Context.getDatabasePath("library-sync.db")`
  under `databases/` (the relative name Room opened at `573ae10`), not
  `filesDir`. A populated version-13 file with a committed, uncheckpointed WAL
  is copied to that path and upgraded in the test. If both the legacy and the
  new product file exist, startup reports a conflict and leaves both intact.
- The one Room instance and its store exist before any I/O, so sync, playback
  and services obtain them immediately. The file opens on the first query,
  always on a background thread; the legacy move and identity checks run once
  inside that first open, before the framework helper touches the new path.
  `LibraryBootstrap.start()` triggers the open and publishes Ready or Failed.
  A retry reuses the same Room instance; no second or discarded database is
  built.
- Room's standard open helper and `withTransaction` stay in use, so its
  migrations, invalidation refresh and transaction handoff are unchanged.
  Room schema versions 2 through 13 have forward migrations and upgrade.
  Version 1 has no 1 to 2 migration and version 15 or newer is unknown; both
  fail to the startup error screen with the file left untouched. The imported
  repository history records only version 13 at `b04fc9a`; no shipped build
  using version 1 is recorded here.
- The database catalog is queried as `sqlite_master`, not `sqlite_schema`:
  Android 12 and 13 ship SQLite 3.32, before the `sqlite_schema` alias. Host
  tests open both a fresh database and a version-13 upgrade at API 31.
- After Room opens, the production path validates the native
  `schema_migrations` ledger and the pragmas before publishing Ready. A
  complete version-14 file with a removed, gapped or future ledger fails with
  the file untouched. An `android_metadata`-only version-0 file (an
  interrupted first open) is retried, not rejected as foreign.
- Settings re-split follows `LibraryPolicy.build`: both track and album artists
  are upserted before `album_artists`, and the album key/id is re-derived from
  the album title and the new first credited artist, so changing the split can
  regroup an album instead of rewriting the old album's credits.
- `D-DB-02`: Room is built with `journalMode = TRUNCATE`; the default
  `AUTOMATIC` resolves to `WRITE_AHEAD_LOGGING` and would give the framework a
  four-connection WAL reader pool. With `TRUNCATE` the framework keeps one
  connection. `AirmedyDatabaseIdentity.configure` then applies
  `journal_mode = WAL`, `busy_timeout = 5000`, `foreign_keys = ON` and
  `synchronous = NORMAL` to that connection by PRAGMA. The host test asserts
  the framework pool size is one, reads all four values on the same connection
  used by Room, and repeats the check after reopening the file.

## T003 startup command and link design

- `PlaybackService` keeps the `8a229f8` command handling: one coroutine per
  command, `restored.await()` then the shared `commandMutex`, no new queue or
  transport ordering. Every `PlaybackController` command arrives through
  `startForegroundService`; the service promotes a placeholder notification
  before any database wait. The real track notification replaces it on play,
  and a command that leaves no playing, paused or preparing item drops it.
  A failed storage open reports a failure state, drops the foreground and
  stops the service without crashing or clearing the saved session; `publishQueue`
  and `onDestroy` skip the session write while storage is not Ready, so an
  empty queue cannot overwrite a saved one. The Activity's actionless
  `startService` restore request has no foreground obligation.
- Pairing and Last.fm links are held by `MainActivity` in a pending list and
  written to `onSaveInstanceState`, so rotation and process recreation keep
  them. A fresh create adds the launch intent, every `onNewIntent` always adds
  one, and a recreated Activity adds nothing. One drain path runs only while
  the Activity is started and Ready, removes a link before handling it, and
  keeps no delivered-history set, so the same URI opened again is a new
  delivery.
- Startup runs on the application-owned `LibraryBootstrap` scope. A retry
  reuses the same owner and the same storage instance. Cancellation is read
  from the attempt job inside Room's migration and `onCreate` callbacks; the
  check is the last statement after `foreign_key_check` and identity adoption,
  so a cancellation there rolls the whole upgrade back. A cancelled attempt
  publishes `Failed` before returning, so the screen never stays on Loading.
- `AirmedyOpenHelperFactory` wraps Room's stock framework helper: the legacy
  move and identity probe run in `beforeOpen` immediately before the
  framework helper touches the file, and `onCorruption` rethrows instead of
  deleting the file. The identity probe reads `room_master_table` through a
  read-only connection so a damaged page that passes the header check fails
  before Room opens the file.
- Album regrowth follows `SQLiteStore.swift:232-303` with two separate keys.
  The album keeps the source album artwork. Only a track without artwork
  inherits an existing destination album's key, and that key is written back
  to the track; the destination key wins even when it is empty. A track with
  its own artwork keeps it while the album still takes the source album key.
  The table test covers track art or none, source album art and a missing,
  art-less or art-bearing destination album.

## T004 metadata and artwork notes

- TagLib 2.3.2 is fetched by `mobile/NativeTagLib/fetch.sh` after the pinned
  SHA-256 check and built as a static library by the app's CMake project for
  both `arm64-v8a` and the host gate. CMake runs the script on every configure
  with a build-owned extraction path; a caller-supplied `TAGLIB_SOURCE` is
  ignored and an external directory is never deleted. The verified archive is
  extracted on every configure; the existing tree is kept only when identical,
  otherwise it is replaced. The unmodified desktop
  `Properties.cpp`/`NativeTagLib.h` are copied byte for byte; the JNI bridge is
  the only new native file.
- Embedded artwork is checked for structural completeness, then header bounds
  and a bounded platform decode: JPEG or PNG only, at most 32 MiB, 16384 px per
  side and 40 megapixels. A header-only, partial or otherwise undecodable
  picture is ignored and the track keeps its other metadata, matching
  `NativeMetadataArtworkFiles.mime`. JPEG marker fill bytes are legal. The
  structural check is independent of the host decoder. Compressed data is not
  inspected (see D-ART-02 in `corrections.md`), so a damaged scan inside a
  complete file is accepted if the platform decoder returns an image; how a
  phone renders it is device-only.
- The artwork cache accepts JPEG, PNG and WebP up to 32768 px per side, exactly
  like `DiskArtworkCache.validatedSource`, and refuses a source whose small
  variant cannot be created. Imported cover files follow desktop `readCover`
  (JPEG/PNG, 32 MiB). Fetched artist images follow the desktop
  `registerArtistArtwork`/`validateArtistArtwork` rules; the correction is
  recorded in `corrections.md`. Resized variants use Android's
  `BitmapFactory` and JPEG quality 85; the cache applies EXIF orientation
  (including mirrored cases) for JPEG, PNG `eXIf` and WebP `EXIF` to both
  variants on first save and backfill, matching ImageIO's transform.
- `MetadataFallbacks.displayTitle` supplies the full file name (extension
  included) only for presentation, exactly where the desktop substitutes it.
  Import persists the extracted empty title and sort title unchanged.
- Duration, bit rate, sample rate, bit depth and codec come only from TagLib's
  audio properties. A file TagLib rejects is recorded as a per-file extraction
  failure, exactly as the desktop extractor throws for it; FFmpeg is not used
  as a second metadata source.
- `ArtworkResolution.key` returns no file key when both the track and album
  keys are empty; the Compose image draws the generated placeholder itself, so
  the cache never stores a placeholder file.
- A cache save failure is passed to the scanner's artwork reporter and the
  imported metadata is kept: the track falls back to album artwork or the
  generated placeholder. Cancellation is never converted into a successful
  import. T005 wires `MetadataImporter.reportArtworkError` to the scanner
  snapshot, so the failure is counted and listed.

## T005 scan follow-ups

SAF differences and their approved platform form are recorded in
`android-differences.md`. The following are intentionally left for their owning
tasks:

- **T007 library settings UI:** the folder picker (`ACTION_OPEN_DOCUMENT_TREE`),
  revoked-grant relink screen, scan-now/cancel controls, progress/failure list
  and the five interval choices. The service API and foreground notification
  already exist; nothing in T005 edits the settings screen.
- **T008 playback/queue:** `LibraryService.onTracksDeleted` and
  `onFavoriteChanged` default to no-ops. T008 must pass the playback
  reconciliation callbacks when it switches queue/persistence to local tracks;
  T005's tests prove the callbacks receive the exact deleted IDs.
- **T010 analysis (resolved in T010):** `LocalLibraryRepository.persist` now
  resets `analysis_pending_mask` and deletes the per-track analysis/feature rows
  when an existing size or mtime changed, as `SQLiteStore.persist` does.
  `AnalysisServiceParityTest` covers it through the real scanner.
- **T011 playlists:** `CleanupEntities` and the active artwork-key union omit
  playlist tables until T011 creates them. Add playlist artwork keys to
  `LocalLibraryDao.artworkKeys` when the table exists, otherwise cache cleanup
  could remove playlist covers.
- **T013 search:** the scanner imports tracks and relationships but does not
  update a search index; the scheduler's `rebuildSearchIndexIfEmpty` point is
  intentionally absent. T013 must add both to the same transaction boundary as
  the import.
- **T007 library settings UI:** folders use `ACTION_OPEN_DOCUMENT_TREE` and
  `LibraryService.addFolder`; Relink calls `restoreAccess` for a revoked grant,
  and the confirmed folder result is queued in `SavedStateHandle` until the
  service exists and is idle, so a scan that is opening or busy cannot lose it.
  Scan now, cancel, progress and failures use the service snapshot. The
  Optimize Search entry is shown disabled with "Available with search
  indexing" until T013 adds the local index: a test asserts
  `LibrarySearchIndexingAvailable` is false and the button never dispatches.
  T013 must flip that constant, rebuild the index, and move the action into
  `optimizeSearch`. T019 owns the settings shell and localization; T020 owns
  switching the library browsers to these local queries.
- **T022 device run:** real SAF grant persistence, revocation, `/proc/self/fd`
  TagLib reads, WorkManager background execution and the `dataSync` foreground
  service are device-only. Host tests use a fake folder provider plus the
  host-buildable walk and scheduling policies. The native bridge is covered on
  the host with an extensionless descriptor-style path for all 15 fixtures,
  including the explicit DSDIFF type that content detection misses.
- **Local artist images:** `artist.jpg`, `artist.jpeg` and `artist.png` are
  discovered by the same walk and read through the provider with the 32 MiB cap;
  the real provider's stream behavior needs the device run.
- **SAF symlinks:** the stock external-storage provider was not observed to
  expose symlink documents, but SAF has no `isSymbolicLink` document flag. The
  walker's symlink skip is proven on a real host filesystem only; a provider
  that publishes symlinks as ordinary documents, or returns an escape path,
  needs the device run and remains an open verification item.

# M001 T008 playback follow-up

- The live queue now uses `QueueRulesMode`-free desktop semantics. The transitional legacy oracle and its differential test are deleted; the queue vector and past-end suites run on the single implementation.
- Playback resolution, queue windows and reconciliation read the authoritative local library through `PlaybackLibrary`. The sync mirror also resolves playback IDs for the still-sync browse screens until T020 (see the transition note below); Last.fm, listening and mood radio keep their separate sync use until their owning tasks move them.
- Saved sessions include `trackId`, `maxQueueSize`, `volume`, `muted` and `preventSleep`; the position is restored only for the track it was saved with. New sessions write lowercase repeat values and still read legacy Kotlin names.
- `LibraryService.onTracksDeleted` and `onFavoriteChanged` now publish `PlaybackLibraryEvents`; the running service prunes the queue, keeps a past-end cursor, reloads a successor when the displayed item is deleted, and patches favorite state without reordering. A stopped service reads the database again at the next restore, so no event consumer is required for correctness.
- Album, artist, genre, composer and library-shuffle windows live in `PlaybackSelection` and the local repository; the controller exposes them for T020.
- `PlaybackController.seekTo` now sends the current track ID so a seek for a replaced track is dropped. Gapless hand-offs fall back to a normal load when the preloaded ID no longer matches the queue.
- `PlaybackService` holds a partial wake lock only while playing when `preventSleep` is on. Exhaustion with repeat off resets the saved position to zero and releases the lock; the setting has no UI until T019/T021, so the row stays device-pending for the real sleep run.
- The library-event collector already owns `commandMutex`; reconciliation now assumes that lock instead of taking it again, so a committed scan deletion cannot deadlock transport commands.
- Play on a nonempty queue with no current item selects its first remaining entry and loads it, matching `PlaybackService.swift` play. A restored queue that lost its saved current follows the same rule.
- A stale Play tap is rejected before changing the decoder, presentation, queue, Mood Radio, pending startup restore or saved session (resolved before `abandonRestore`; test `D_PLAY_32_stale_play_during_startup_restore_keeps_the_saved_session`). Play, Shuffle, album, collection and library-shuffle selections all resolve this way, and a later transport or selection command drops one that is still resolving (pinned `generation`). A selection accepted during startup waits for the saved controls and keeps them. It cancels the saved-queue restore only when it commits, so a superseded or rejected tap leaves the saved queue to be restored. Library deletions and favorite flips are subscribed before restore reads anything and applied after it, so none committed during startup is lost. Next, Previous and Remove pass the existing transport state: only a playing session keeps playing, paused or stopped navigation loads the successor silently. Removing the displayed paused queue item loads its successor paused; removing the last item stops. An empty or all-deleted saved queue keeps repeat, shuffle, volume, mute and prevent-sleep across service restarts.
- **T020 transition:** `AndroidPlaybackRuntime` wraps the local `PlaybackLibrary` in `PlaybackLibraryWithFallback`. IDs that are not in the local tables resolve through `SyncMirrorPlaybackLibrary` to the sync mirror's app-private audio asset, so the still-sync browse screens keep playing. Requested IDs are resolved before Play replaces the live queue; missing entries are dropped and a tap on an unavailable entry leaves the live queue untouched. Remove the fallback when T020 switches the browsers to the T007 queries.
- Play keeps a queue-sized window that contains the tapped track; Shuffle samples the whole request in source order before shuffling (pinned `playTracks` / `playSelection`).
- **T020:** browse screens still pass the whole visible list through the playback Intent. A very large library can exceed the Android Intent size limit; pass a query or selection key when the screens move to the T007 queries.
- A finite volume change unmutes and clamps the stored volume; mute toggles keep the previous volume, as pinned `PlaybackService.swift`.
- **Play Next save-mode threading was not changed**, because no such behavior is approved. The existing command boundary is untouched.

# M001 T006 palette publication follow-up
T006 publishes the palette from the real playback snapshot in `PlaybackService`
through `PlaybackArtworkPalette` and `ArtworkPalettePublisher`. The current
service is the sync-era player, so its snapshot carries a resolved artwork file
path and the publisher reads that local file. T008 replaces the transport with
the local library queue; it must keep selecting the current track when the
snapshot changes and pass `PlaybackItem.artworkPath` (or the local content key)
through the same publisher. T021 is the first task that collects
`AndroidLibraryRuntime.palettePublisher.snapshot` in main, mini and fullscreen
surfaces; no Compose consumer exists yet.

## T009 audio evidence and connected checks

The 31 rows of androidApp/src/test/resources/parity/audio/presets.tsv are
source-derived from the literal keys, display names and gains in
e03ae81:Airmedy/Domain/Playback/EQPreset.swift, in declaration order. The
timeline and bounded PCM ring vectors are also source-derived. No Mac output
recording or perceptual comparison was used.

The Linux tests drive the production player JNI, decode workers, mixer and
DSP with synthetic WAV files and the existing T001 host FFmpeg build. The
offline driver replaces AAudio callbacks, injects a start rejection and can
flag a disconnect. Robolectric tests cover service commands and delayed
library lookups. Album ordering and library sampling use the T008 library
tests alongside the service tests with supplied library results.

- T010 supplies analysis for local normalization (resolved in T010). Gain is
  per deck. `PlaybackNormalization` reads the local analysis tables and
  `NormalizationParityTest` drives the real store and next-track path.
- T019 covers translated controls. T021 covers system notification permission,
  artwork and tap behavior on the player surfaces.
- T022 needs the connected audio and settings tests, audible gapless/overlap
  checks on actual routes, real focus loss, unplug, sleep, route reopen,
  unsupported output/startup failure, and playback from granted SAF files.
  The graph is opened on first decoder use and reused for active track
  replacements. Stop, output loss and service teardown release the stream.

## T010 follow-ups

- **Notices:** the repository-wide `NOTICES` file already lists aubio
  (GPL-3.0-or-later), FFTW (GPL-2.0-or-later) and the analysis FFmpeg build at
  line 9. The APK needs its own bundled notices because those libraries are
  statically linked. `mobile/NativeAnalysis/licenses/NOTICE` plus the upstream
  license texts are now packaged in the APK as `assets/` by
  `androidApp/build.gradle.kts`; `mobile/NativeAnalysis/README.md` records the
  source and build provenance.
- **Two FFmpeg builds:** the analyzer links its own FFmpeg built by the
  NativeAnalysis Android script, separate from `scripts/build-ffmpeg-android.sh`
  used by playback. Merging them into one build is open for a later task.
- **T012 mood views:** the mood radio and density grid read the T010 mood
  values. Their screens belong to T012.
- **T022 device runs:** `AnalysisDeviceTest` and `AnalysisSettingsDeviceTest`
  are written and compile into the androidTest APK but were not run. They cover
  the device tolerances against the goldens, the supported formats, the worker
  cap and the two settings screens.
- **Pre-cancelled native run:** the native `-5` (cancelled before start) code is
  mapped, but no host test starts a run with the flag already set.
- **Foreground time limit:** `onTimeout` goes through `cancelRun`, so the pass
  stays paused while the process lives. Opening the app retries a refused start
  but does not clear the pause; Resume on the analysis settings screen does.
- **Missing wiring tests:** no test drives the `PlaybackService` subscriptions
  to analysis events and the analysis switch, or the `retryForeground` call in
  `MainActivity`. The classes behind them are tested directly.
- **Older T010 dev builds:** V003 gained `mood_formula_version` during T010. A
  dev build installed from an earlier T010 state needs its app data cleared.
- **Analysis start race:** `AnalysisService.kt:257-263`, a start request arriving
  while `starting` is true is ignored, so analysis can idle until the next
  trigger.

## T011 follow-ups

- **Transition bridge (remove with T020/T023):** `LibraryPlaylistsViewModel` and
  `PlaylistDetailsViewModel` merge playlists and Favorites that still live only
  in the pre-T011 sync mirror through `PlaylistLegacyBridge`. Membership,
  rename, delete and create with sync-only track IDs use the old desktop
  mutation path there. Local playlists reject sync-only IDs until the browse
  screens switch to local library data at T020 and the mirror data is converted
  at T023; delete the bridge and the legacy merge at that point.
- **Smart export is frozen in T011:** `D-PLN-20` exports the stored membership a
  smart playlist has now. T012 owns live rule evaluation and must refresh the
  export path when it adds `live_updating` rules.
- **Provider document export:** file destinations use the desktop atomic
  replace. A `content://` destination is never truncated: the complete byte
  buffer is built first, and a document that already contains bytes **or cannot
  be read for verification** is refused because a generic provider cannot
  replace atomically. New or empty documents that the provider can read are
  written normally. Recording a partially failed write to a new document would
  need a provider-specific transaction API.
- **Transition target compatibility:** the global picker asks
  `compatiblePlaylists` for only the targets whose store contains every selected
  track. Create rejects a mixed local/sync batch before writing and reports it
  through the shared action-error dialog. Once T020 reads local tracks and T023
  converts the mirror, delete this projection check with the bridge.
- **Legacy Favorites cover:** the sync mirror's Favorites artwork is shown
  until a local cover overrides it. Clearing the local cover also queues a
  mirror `REMOVE_ARTWORK` so the old cover cannot reappear as a fallback.
- **Cover publication:** `publishCover` restores the pinned JPEG/PNG-only
  playlist validation while `publish` keeps the broader artist-image rules. The
  cache lease is released non-cancellably before change observers run, so a
  cancelled update cannot leave cleanup permanently disabled.
- **Playlist device checks:** `PlaylistEditorDeviceTest` compiles but
  `U-DLG-04` and `D-23` were not run; the pinned drag, editor sheet and import
  picker are part of the T022 connected run. The host tests cover the reorder
  index mapping and the first-four artwork inputs, not real touch behavior or
  provider streams.

## T020 follow-ups

- The T008 playback fallback and the T011 playlist bridge are removed. Browse,
  playlists, Favorites and playback read the local library only. Data that exists
  only in the sync mirror is not shown until T023 converts it. This replaces the
  T008 and T011 transition notes above.
- A play request is cut to `MaxCommandTracks` around the tapped track before it
  enters the playback Intent.
- Analytics is shown inside Home; the separate Insight destination still exists.
- `LibraryScreensDeviceTest` compiles but has not run; the connected run is T022.
