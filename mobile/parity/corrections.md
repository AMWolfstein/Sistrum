# M001 corrections

Corrections where the pinned original source wins over an audit row, recorded
before the affected row is called verified. No file under `workflow/` is edited.

## D-ART-02 fetched artist artwork (T004)

The audit row says embedded/fetched images are JPEG/PNG only, at most 32 MiB,
16384 px per side and 40 megapixels, citing
`NativeMetadataArtworkFiles.swift`. That is the embedded tag-picture and
metadata-editor boundary.

The original source sends fetched artist images through a different path:

- `ArtistArtworkLookup.swift` manual save calls
  `DiskArtworkCache.registerArtistArtwork`; the automatic path calls the same
  method.
- `DiskArtworkCache.registerArtistArtwork` calls `save`, and `save` uses
  `validatedSource`: JPEG, PNG or WebP, at most 32 MiB and at most 32768 px per
  side.
- `validateArtistArtwork` uses `validatedSource` as well.

`REFERENCE.md` says the original source is the contract and wins over audit
rows. Horus decided that fetched artist images therefore keep the desktop
generic cache rules. The Android port mirrors that:

| Path | Accepted types | Byte cap | Side cap | Pixel cap |
| --- | --- | --- | --- | --- |
| Embedded tag artwork (`MetadataArtworkValidator`) | JPEG, PNG | 32 MiB | 16384 px | 40 MP |
| Imported cover files (`importCover`, desktop `readCover` + `save`) | JPEG, PNG | 32 MiB | 32768 px | none |
| Fetched artist images (`registerArtistArtwork`, desktop `save`) | JPEG, PNG, WebP | 32 MiB | 32768 px | none |

All three paths require a structurally complete container and a platform decode
that returns an image. Compressed data is not inspected: the original does not
inspect it either (`mime` ends at `CGImageSourceCreateImageAtIndex`, a deferred
decode), so a damaged JPEG scan inside a complete container is accepted when the
platform decoder returns an image. How macOS ImageIO renders such a file was not
run here.
`status.tsv` and `followups.md` follow this correction.

## T003 applied delimiter signature (T005)

The pinned `LibraryService.saveSettings` only writes the settings row and
`SQLiteStore.saveSettings` does not change `library_sync_state`. A later full
sync therefore reports `pendingResync` and re-splits from stored raw tags.

T003 implemented the relationship rebuild inside the settings transaction
(which satisfies D-LIB-12) but also advanced the applied signature immediately.
That hid the desktop pending state. T005 keeps the transactional rebuild and
leaves the applied signature unchanged until a successful full sync. The T003
test now asserts that corrected value; no file is re-read in either path.

## D-ART-05 album artwork (T006)

The pinned desktop returns the stored `albums.artwork_key` directly: the album
list and detail queries select it (`SQLiteStore.swift:109-121` at `e03ae81`)
and the album detail view loads that key (`AlbumDetailView.swift:29-31,68-70`).
The original never resolves an empty album key through the album's tracks.

`PARITY.md` row D-ART-05 asks for the first track's artwork as a fallback. Under
the source-first rule the pinned source wins, so T006 implements the stored key
only. Android and desktop have no behavior difference here: a blank album key
shows the placeholder even when a track on that album has artwork. Scan keeps
the original assignment rule (`SQLiteStore.swift:288-303`): embedded artwork
writes the track and album key together, and a track without artwork inherits
an existing stored album key. Track playback may still fall back from an empty
track key to the stored album key (`SQLitePlayback.swift:23`); that is a
different read path and does not affect the album cover.

## D-LIB-32 undated album grouping (T007)

`PARITY.md` row D-LIB-32 says album grouping falls back to creation date for
undated albums. The pinned `GroupedAlbumTracks.swift` orders groups by release
year descending, then title, and keeps the albumless group last. Creation date
is a separate album browser sort column (`AlbumsView.swift`), not the grouping
fallback. T007 matches the source: undated albums sort by title, not date
added. No Android behavior difference remains; the test names the source order.

## D-PLAY-32 saved playback fields (T008)

`PARITY.md` row D-PLAY-32 also names playback speed. Pinned
`Airmedy/Application/Playback/PlaybackPorts.swift` `SavedPlayback` has no speed
field: it stores queue, current ID, position, volume, mute, shuffle, repeat,
crossfade, queue size, EQ, normalization, prevent-sleep and auto-advance
notifications. T008 persists the fields that exist. Android keeps EQ,
normalization and crossfade in their typed preference stores, matching their
owning tasks; the queue session carries queue, current track, position, volume,
mute, queue size and prevent-sleep. The status row records the source-first
correction rather than inventing a speed value.

## D-PLAY local audio access (T008)

Android cannot open the SAF canonical `/storage/...` path directly (the same
approved constraint as scanning). Playback resolves each local track to its
persisted tree grant and opens the document descriptor through
`ContentResolver`; the decoder receives the descriptor exactly like the tag
reader. Host tests use filesystem paths. The real provider, grant revocation
and background audio output remain device cases for T022/T024, not a behavior
difference from desktop.

## T009 audio contract at e03ae81

- D-PLAY-17/18, D-AUD-12. In Application/Playback/PlaybackService.swift,
  maybeCrossfade requires a playing track of at least two seconds, an idle
  transition and the matching next item ready. Remaining time must exceed
  400 ms and be within min(saved seconds capped at 12, outgoing duration / 2).
  Late polling still starts the full clamped ramp. Audio can drain earlier.
  The service detaches its timer at duration + 300 ms before loading again.
- D-AUD-07/08. The timeline returns segment tokens once, including when a
  read passes the exact end. Failed segments drain without a completion.
  Android owns one timeline per deck and promotes the next deck separately.
- D-AUD-13. The pinned audio graph has no pitch-preserving rate stage.
  Only normal speed is supported. Reject other speeds without changing pitch.
- D-PLAY-28/31, D-AUD-17. Saved profiles and built-in overrides are validated
  together. Gains retain their precision on load. Interactive band edits
  use half-decibel steps. Stereo width ranges from 0 to 200 percent with
  100 neutral. Disabling EQ also bypasses width and preamp.
- D-TST-21 covers the PCM ring and timeline. Spectrum remains classified
  separately under the existing D-AUD-18 through D-AUD-20 decisions.

## T010 analysis and normalization at e03ae81

- D-PLAY-30. REFERENCE correction applies: gain comes from analyzed integrated
  loudness and true peak in `track_features`, not ReplayGain tags. Album mode
  needs a continuous album run, as in Normalization.swift.
- D-ANL-07. The pinned native cancel flag is set by the timeout and task
  cancellation handler in `FFmpegAudioAnalyzer.swift:24-44`; desktop has no
  `cancelRun` method. Android keeps the same native flag and adds a foreground
  notification Cancel action that stops the workers and pauses the pass; Resume
  continues it. That foreground control is Android-specific.
- D-PLAY-29/30, G-16. Pinned `PlaybackService` resolves the gain again at
  hand-off (`startPreloaded(nextGainDB:)`, `beginCrossfade(nextGainDB:)`) and
  reapplies it after promotion. Android gives every deck a stable native serial
  and binds each gain write to it; the native side resolves the serial against
  the live slots under the audio-thread edit, so a write for a deck freed at a
  gapless boundary is dropped instead of landing on its old address. Manual
  hand-off and crossfade pass the incoming gain in the same edit as the slot
  swap. Automatic gapless promotion has no service command, so a committed
  analysis result or settings change refreshes the queued deck as soon as it
  lands, and promotion renders the current value. A queued deck that finishes
  opening gets its gain resolved again and applied by the native install itself,
  under the same edit as the slot swap, so no earlier write can be lost.
- D-ANL-04. Granted SAF files are analyzed through a `/proc/self/fd` path of the
  opened descriptor, so the same native reader is used as for plain files.
- G-16. Normalization is stored in DataStore. Turning analysis off commits the
  SQLite setting first and then turns normalization off, matching desktop's
  order. The post-commit work runs non-cancellably and the analysis service stops
  its workers even if the settings caller goes away. The committed analysis
  switch also drives live decks: an off signal applies zero gain to the active
  and preloaded decks even when the DataStore write fails, and gain calculation
  treats that write failure as logging only, retrying it at the next hand-off.
  Saved targets and modes are validated on load and on edit. Each control
  applies a single-field edit to the latest stored settings (desktop uses
  independent setters), so a stale slider gesture cannot replay an older Album
  mode or Prevent clipping value.
- D-DB-30 storage rule: `LocalAnalysisRepository` lives in `library/storage`
  because it runs raw `app_settings` SQL.
- D-ANL-05. Each worker claims a track before it reads it from the store, so two
  workers in one run never analyze the same track. Claims are owned by the run,
  not shared globally: a stop that is still joining cancelled native work cannot
  erase a newer run's claims. Desktop does this under its actor; Android has
  independent throttle and resume entry points, which is why the run-scoped form
  is required.
- D-ANL-17. Pinned `savePercentiles` marks the percentile generation current
  before the per-track mood batches commit. Android writes the schema's
  never-computed `-1` sentinel until `finishMood` succeeds after the last batch.
  `mood_formula_version` is a separate durable formula identifier (a V003
  column), while `mood_derivation_version` remains the calculation counter
  stored in each track's `mood_version`. A library recalculated many times is
  therefore still recomputed when the formula changes. This closes the restart
  and formula-upgrade gaps without a new migration.
- D-16 (Auto platform form). Worker count stays a setting capped at
  max(1, cores / 2) with default 2. A pass starts only when pending work exists,
  and workers start only after the foreground service has actually called
  `startForeground`; a refused or failed start leaves every track pending and
  schedules a bounded retry. The app's resume path retries immediately, and a
  retry owns its admission instead of cancelling itself. When the pass finishes,
  the service is released. Every foreground start has its own request id, so a
  previous service instance that is still being destroyed cannot refuse or end
  a newer admission, and a start that is abandoned while queued still reaches
  `startForeground` before it stops itself. The pass re-reads its stop, pause,
  throttle and enabled state after admission. The notification carries progress
  and Cancel. The pass stops while battery saver is on or the thermal status is
  severe or worse, then continues. The foreground time-limit callback stops it
  the same way Cancel does.

- D-PLN-07. The Android playlist browser uses the Compose reorderable list,
  not the desktop `VerticalReorderDrag` helper. T011 verifies the index mapping
  from that list to `PinnedPlaylistOrder` (Favorites and the section header are
  outside the movable range, a target outside the section clamps) and the saved
  order permutation. Real touch behavior remains the D-23 connected test.
- D-PLN-09. The track context menu plan now lives in
  `trackContextMenuEntries`; the host test asserts the actual destructive
  "Remove from playlist" entry and its last position for a manual playlist and
  its absence for smart and Favorites playlists, instead of only checking the
  `isManual` flag.
- D-PLN-27. Favorites membership keeps the service order (`sort_title, id`) on
  both the browser and the details screen. A fallback cover takes the artwork
  keys of the first four membership rows before dropping duplicates, so a
  fifth track can no longer contribute artwork.

- G-13. The full-screen heart reads the local `PlaybackItem` flag when the
  track is local and the sync mirror's `is_favorite` metadata when it is a
  sync-only fallback. A legacy favorite write also publishes the playback
  library event, so the live state patches immediately instead of waiting for
  the next load. The bridge test checks the mirror flag and event; the local
  branch still uses the scanner event.
- G-12. Legacy playlist membership is retained against the combined local plus
  mirror track set, not the mirror-only remainder. Legacy Favorites artwork is
  used only while the local Favorites row has no cover; clearing the local cover
  clears the mirror reference too.
- G-12. The track picker receives only targets that can write every selected
  ID. Create rejects a mixed local/mirror batch before any write. These are
  transitional rules to delete with the bridge at T020/T023.
- D-PLN-08/D-PLN-07. Filtering now changes only the visible list. The picker
  list and saved pin order continue to use the full ordered playlist set, so a
  hidden pinned row keeps its position during a visible drag.
- D-ART-06/D-PLN-27. Favorite events update only the Favorites row and the
  changed track flag; unrelated covers are not recalculated. The regression
  test uses IDs in the opposite order from titles and flips a track into the
  first four so the fallback cover must change.
- D-PLN-25. A playlist import runs as its library admission's job. Cancel stops
  that job, the admission stays owned until the job exits, and a Cancel during
  the final refresh creates no playlist.
- G-12. A custom Favorites cover is what the browser row draws; an open track
  picker follows every committed membership write; synced desktop smart
  playlists are read-only; the pending export survives activity recreation
  and process death: the activity owns the destination picker, so the file is
  written once the library opens, on whichever screen the app restarts. An export failure
  is shown at app level and kept until dismissed.
- G-13. Player and queue menus overlay local favorite flags on mirror tracks,
  so the flag shown comes from the store a toggle writes.
