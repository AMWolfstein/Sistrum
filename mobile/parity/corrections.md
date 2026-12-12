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
