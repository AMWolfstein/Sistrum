# M001 parity matrix (desktop to Android)

Every row ID from the design audits appears exactly once, with one owner task. The full contract,
source path and symbols for a row are in `design/desktop/` (`D-*-NN`) and `design/android/` (`U-*`,
`D-NN`, `G-NN`). This matrix and `tools/ownership.tsv` are locked at planning.

Progress lives in the application tree, so review sees every change: `mobile/parity/status.tsv`
(`ID`, status, evidence), created by `tools/gate.py init-status` in T001.

| Class | Meaning | Allowed status |
| --- | --- | --- |
| port | Same behavior on Android | Unverified, Device-pending, Verified |
| difference | Android form of the behavior (see REFERENCE.md, Android differences) | Unverified, Device-pending, Verified |
| removed | Desktop sync or pairing, replaced by local Android authority | Unverified, Removed |
| dropped | Desktop-only, dropped with the user's approval or no Android meaning | Dropped |
| reference | Fact about the original or the build host, nothing to port | Reference |

**Suite** is where the proof must run: `host` (JVM tests; app tests must pass in dev and prod) or
`device` (instrumented, on the phone). Only `device` rows may be `Device-pending`, only before the
first phone run (T022), and only when the named instrumented method already exists.

Evidence: `unit:<class>#<method>`, `shared:<class>#<method>` or `device:<class>#<method>`, separated
by `;`, optionally followed by `note: ...`. Each method name contains its row ID with `_` for `-`
(row `D-DOM-01`: `D_DOM_01_pathIsImportKey`), so one test class cannot stand in for unrelated rows.

| ID | Task | Class | Suite | Behavior (short) |
| --- | --- | --- | --- | --- |
| D-DOM-01 | T002 | port | host | `Track` identity is a stable string `id` plus filesystem `path`; the path is the import key, not the title. |
| D-DOM-02 | T002 | port | host | Track metadata is stored raw *and* split: `rawArtistNames`, `rawAlbumArtistNames`, `rawGenreNames`, `rawComposerNames` are kept alongside... |
| D-DOM-03 | T002 | port | host | `LibrarySettings.defaultDelimiters = [";", "\\\\", ","]` (semicolon, two backslashes, comma). `interval` defaults to `"1h"`. |
| D-DOM-04 | T002 | port | host | Valid sync intervals are exactly `manual`, `launch`, `15s`, `15m`, `30m`, `1h`. `period` maps them to 15 s / 900 s / 1800 s / 3600 s, `ma... |
| D-DOM-05 | T002 | port | host | Every delimiter must be non-empty, at most 5 Unicode scalars, and unique within its list. Any violation throws `LibraryError.invalidSetti... |
| D-DOM-06 | T002 | port | host | The delimiter signature is the JSON encoding of the ordered four lists `[artists, albumArtists, genres, composers]`; the interval is excl... |
| D-DOM-07 | T002 | port | host | Splitting trims whitespace, drops empties, and de-duplicates by normalization key while preserving first-seen order. |
| D-DOM-08 | T002 | port | host | Normalization key = lowercase, collapse whitespace, Unicode NFD, strip nonspacing marks, recompose NFC, then map `đ`→`d` and `Đ`→`D`. |
| D-DOM-09 | T002 | port | host | Sort key = strip leading English article `the |
| D-DOM-10 | T002 | port | host | `LibraryError` cases are exactly `busy, duplicateFolder, coveredFolder, invalidSettings, invalidMetadata, unavailableFolder, storageClose... |
| D-DOM-11 | T002 | port | host | Quality tiers: `lossy`, `lossless`, `hiRes`, `dsd`. Format mapping: mp3/aac/ogg/opus → lossy; dsf/dff → dsd; m4a/mp4 → lossless only when... |
| D-DOM-12 | T002 | port | host | Lossless is promoted to hi-res when `bitDepth > 16` **or** `sampleRate > 48_000`. |
| D-DOM-13 | T002 | port | host | `PlaybackState` raw values are `playing`, `paused`, `stopped`. |
| D-DOM-14 | T002 | port | host | `RepeatMode` raw values are `off`, `one`, `all`. The control cycles **off → all → one → off**. |
| D-DOM-15 | T002 | port | host | `PlaybackQueue.maxSize` defaults to **1000**; all replace/restore/insert paths truncate to it. `trim` never removes the current item. |
| D-DOM-16 | T002 | port | host | `next` with repeat `.one` returns the current track; at the end, `.all` wraps to first, `.off` returns nil. `previous` at index 0 wraps o... |
| D-DOM-17 | T002 | port | host | `LexoRank` alphabet is base-62 (`0-9A-Za-z`), format `0\|<6 chars>:`. Fixed values: min `0\|000000:`, max `0\|zzzzzz:`, middle `0\|hzzzzz:`. |
| D-DOM-18 | T002 | port | host | Rank vectors asserted by tests: `min.between(min.next())` = `0\|0i0000:`; `max.between(max.previous())` = `0\|yzzzzz:`; steps `(0,1)`→`0\|0i... |
| D-DOM-19 | T002 | port | host | Invalid rank strings produce nil; parsing rejects wrong length/prefix/separator. |
| D-DOM-20 | T012 | port | host | Smart playlist match modes are `all` / `any`; rules support nested groups so arbitrary depth-2 boolean trees survive desktop JSON. |
| D-DOM-21 | T012 | port | host | Smart playlist where-clause translation is defined desktop-side and asserted by `PlaylistTests.testWhereClauseMatchesDesktopTranslation`;... |
| D-DOM-22 | T011 | port | host | Favorites is a virtual playlist (flag on track), not a row in `playlists`. Pinned ordering is separate from manual playlist ranking. |
| D-DOM-23 | T012 | port | host | `MoodRadio` selects tracks from analysis features toward energy/danceability targets with constrained randomness; it never selects tracks... |
| D-DOM-24 | T012 | port | host | Mood playlist generation emits only rules that the smart-playlist evaluator can express (no opaque score predicate). |
| D-DOM-25 | T013 | port | host | `SearchHit` carries `id` and `type` (`track`, `album`, `artist`, `playlist`, …); ranking is service-owned, not type-owned. |
| D-DOM-26 | T017 | port | host | Lyrics formats are exactly `TTML, LQE, LYS, YRC, QRC, SPL, LRC, LYL, PLAIN_TEXT` (raw values as in `LyricsFormat`). |
| D-DOM-27 | T017 | port | host | Bundled provider IDs are `lrclib` and `lrc-red`. Default provider order is defined by `LyricsPluginPreferences.defaultProviders`; default... |
| D-DOM-28 | T017 | port | host | Plugin timeouts surface as `LyricsPluginError("plugin timed out")`; lyric payload cap is `1 << 20` bytes (1 MiB). |
| D-DOM-29 | T015 | port | host | Last.fm scrobble eligibility: track longer than 30 s, played at least half its duration or 240 s, whichever comes first; now-playing is s... |
| D-DOM-30 | T014 | port | host | Listening session rules: minimum session 10 s, checkpoint every 60 s, play count increments on a completed playback attempt, not on load. |
| D-DOM-31 | T023 | removed | host | Sync scopes are `all` or an explicit selected-ID set (`MobileSyncScope.all` has empty `selectedIDs`). |
| D-DOM-32 | T002 | port | host | Track metadata update validates dates as `YYYY`, `YYYY-MM` or `YYYY-MM-DD` with optional `T`/space time, optional seconds/fraction and `Z... |
| D-DOM-33 | T002 | port | host | Theme colors are hex-parsed into a color plus a computed foreground; invalid hex fails parsing. Fallback palette colors are `#E11D48`, `#... |
| D-LIB-01 | T005 | port | device | A library is a set of *folders* (security-scoped bookmarks on macOS), not a parent/child tree of independent roots. Adding a folder that... |
| D-LIB-02 | T005 | port | host | Recognized audio extensions are exactly `mp3, flac, m4a, wav, ogg, opus, aiff, aif, ape, wv, dsf, dff` (lowercased path extension). |
| D-LIB-03 | T005 | port | device | Directory walks do not follow symlinks and reject symlinked entries; hidden/non-audio files are skipped. Unreadable subdirectories do not... |
| D-LIB-04 | T005 | port | host | A file's identity is derived from its path: `LibraryIdentity` hashes the path (MD5) into a deterministic UUIDv3-shaped ID. The same path... |
| D-LIB-05 | T005 | port | host | Import reconciliation is incremental per folder: unchanged files (same path, size, mtime) are not re-extracted; changed files are re-extr... |
| D-LIB-06 | T005 | port | host | Extraction runs with bounded concurrency (single library run at a time); a second concurrent run is rejected as `busy`, not queued. |
| D-LIB-07 | T005 | port | host | Cancelling an import never purges existing tracks. An *accepted* add (already committed request) survives cancellation of the originating... |
| D-LIB-08 | T005 | port | host | A per-file extraction failure is recorded and does not abort the folder; the remaining files import. |
| D-LIB-09 | T005 | port | device | If a folder is temporarily inaccessible, its tracks are **not** deleted and the schema/scan generation is not advanced. |
| D-LIB-10 | T005 | port | host | An interval scheduler triggers background syncs at the validated interval; it has a startup delay, a manual trigger, and reschedules when... |
| D-LIB-11 | T005 | port | host | Re-splitting raw tags after a delimiter change does not re-read files; it only recomputes entity rows from the stored raw strings. |
| D-LIB-12 | T005 | port | host | Changing the delimiter signature invalidates and rebuilds artist/album-artist/genre/composer relationships in the same transaction as the... |
| D-LIB-13 | T008 | port | host | Deleting a folder is a *committed library deletion*: it removes its tracks, fixes the preload/current track, and rewrites a saved queue. |
| D-LIB-14 | T005 | port | host | Favorites are toggled through `LibraryService` and notify only favorite listeners, not the whole library. |
| D-LIB-15 | T004 | port | host | Tags are read through TagLib, exposed via the `NativeTagLib` package. Fields map to title, sort title, artists, album artist, album, genr... |
| D-LIB-16 | T004 | port | host | Embedded artwork is accepted only for JPEG/PNG, at most 32 MiB, at most 16384 px per side, at most 40 megapixels. Other formats/sizes are... |
| D-LIB-17 | T004 | port | host | Artwork is cached content-addressed at 64 px and 640 px variants; the hash of the source bytes names the files. Missing variants are rege... |
| D-LIB-18 | T004 | port | host | Artist images fetched from plugins are capped at 32 MiB before decode. |
| D-LIB-19 | T004 | port | host | Missing or malformed tags fall back to file-name-derived values; extraction never throws away an otherwise valid audio file. |
| D-LIB-20 | T004 | port | host | Track duration comes from decoded audio metadata, not from file size estimates; analysis and playback trust the same duration. |
| D-LIB-21 | T018 | port | host | Edits are validated before any write: dates per `D-DOM-32`, numbers numeric, and required fields non-empty. Invalid input is rejected wit... |
| D-LIB-22 | T018 | port | host | The writer preserves unedited tags. Only fields present in the edit payload are rewritten; date aliases (e.g. `DATE`, `YEAR`, `ORIGINALDA... |
| D-LIB-23 | T018 | port | host | After writing, the file is re-read and the written values are verified by round-trip. A mismatch is an error, not a silent success. |
| D-LIB-24 | T018 | port | host | Artwork replacement is all-or-nothing; a failed write leaves the original bytes intact. Removing artwork is distinct from not touching it. |
| D-LIB-25 | T018 | port | host | Concurrent metadata saves are rejected (`busy`); a writer failure restores the previous playback state. |
| D-LIB-26 | T018 | port | host | If the file write commits but the DB update fails, the error identifies the committed file and a retry reconciles DB and file instead of... |
| D-LIB-27 | T018 | port | host | A successful edit updates relationships and the search index, clears stored lyrics for that track (the audio may now be different), and p... |
| D-LIB-28 | T018 | port | host | Playback is reconciled after an edit: unchanged current track keeps playing; position is clamped to a shortened duration; an edited prelo... |
| D-LIB-29 | T018 | port | host | The native decoder reopens the file after metadata replacement; it must not keep decoding the replaced inode. |
| D-LIB-30 | T007 | port | host | Home overview ranks tracks by stored play/listening signals and hydrates rows after a library sync; it is a DB query, not a view computat... |
| D-LIB-31 | T007 | port | host | Entity details (artist/album/genre/composer) de-duplicate credit paths and group in playback order; large albums are not truncated by the... |
| D-LIB-32 | T007 | port | host | Albums use ordered album credits when present, otherwise de-duplicated track credits; grouping falls back to creation date for undated al... |
| D-LIB-33 | T007 | port | host | Album release/original dates are stored as partial dates (`2023-08`, `1991`) and must not be normalized to full dates. |
| D-LIB-34 | T007 | port | host | Recently-added uses creation order, a limit, and album artwork as fallback when the track has none. |
| D-PLAY-01 | T008 | port | host | The queue capacity defaults to 1000 (user choices 100/500/1000/2000/3000); duplicates are removed on replace/restore, keeping the first o... |
| D-PLAY-02 | T008 | port | host | `replace(ids, start:)` keeps the source order and sets the current index; out-of-range start falls back to 0 (or -1 when empty). |
| D-PLAY-03 | T008 | port | host | Shuffle keeps the current track and the already-played history in place; it randomizes only the remaining tail. `setShuffle(false)` resto... |
| D-PLAY-04 | T008 | port | host | `playNext(existingID)` moves an already-queued track to immediately after the current item without duplicating it. |
| D-PLAY-05 | T008 | port | host | Batch `playNext` of existing tracks at capacity moves them in selection order and never drops the current item. |
| D-PLAY-06 | T008 | port | host | `playNext` of a new track when the queue is at `maxSize` evicts from the tail, keeps the incoming track, and keeps the current track. |
| D-PLAY-07 | T008 | port | host | Appending a batch at capacity keeps the first N incoming tracks in selection order and drops the tail. |
| D-PLAY-08 | T008 | port | host | Removing several tracks while shuffled preserves the shuffled order of what remains; only `.all` wraps. |
| D-PLAY-09 | T008 | port | host | `advance()` at the end with `.off` sets index to `count` (no current) and returns nil; with `.all` wraps to 0. `repeat .one` re-returns t... |
| D-PLAY-10 | T008 | port | host | Queue changes are persisted as original order + active order + current ID + shuffle flag, so a relaunch restores the exact shuffled state. |
| D-PLAY-11 | T008 | port | host | Restoring validates that the active order contains exactly the original set; otherwise it falls back to source order and disables shuffle. |
| D-PLAY-12 | T008 | port | device | One app-scoped playback service owns state; every surface (main, mini, tray, media keys) calls the same instance and reads the same snaps... |
| D-PLAY-13 | T008 | port | host | Playback state machine is `stopped → loading → playing ⇄ paused`; errors land in a stable failed state with the track retained. |
| D-PLAY-14 | T008 | port | host | Load uses a preload deck: the next track is prepared before it is needed. A rejected preloaded hand-off falls back to loading the next tr... |
| D-PLAY-15 | T008 | port | host | Gapless advance only notifies for a *different* track when gapless is enabled; same-track loop does not emit a false track change. |
| D-PLAY-16 | T008 | port | host | A seek issued for a track that has already been replaced is dropped, not applied to the new track. |
| D-PLAY-17 | T009 | port | host | Crossfade duration is clamped to `min(saved, 12)` seconds and further to half of the outgoing track's duration, so short tracks never ove... |
| D-PLAY-18 | T009 | port | host | Crossfade starts only while playing, when not already fading, when no start is in flight, and when duration > 0. |
| D-PLAY-19 | T014 | port | host | Crossfade completion preloads the following track and finishes without reporting an error; the outgoing track's listening session is fina... |
| D-PLAY-20 | T008 | port | host | Album playback uses disc order beyond the detail page; an empty album still yields a queue with the requested start track if present. |
| D-PLAY-21 | T008 | port | host | Shuffled album playback samples the whole album (up to 1000) rather than the visible page; unshuffle restores the selected tracks in sour... |
| D-PLAY-22 | T008 | port | host | "Play artist/genre/composer" loads at most 1000 tracks with the selected track centered so it is not at a page boundary. |
| D-PLAY-23 | T008 | port | host | Library-wide shuffle samples up to 1000 tracks from the whole library. |
| D-PLAY-24 | T014 | port | host | End-of-track advances the queue, records the attempt outcome and updates the play count only for a completed attempt. |
| D-PLAY-25 | T014 | port | host | A track that fails to load is skipped per policy with a recorded failure outcome; it does not stall the queue forever. |
| D-PLAY-26 | T008 | port | host | Volume is a normalized value applied by the engine; mute is separate state and does not overwrite the stored volume. |
| D-PLAY-27 | T009 | port | host | EQ is a 10-band profile at `[32,64,125,250,500,1000,2000,4000,8000,16000]` Hz, gains in −12…+12 dB. 31 built-in profiles (flat, classical... |
| D-PLAY-28 | T009 | port | host | A custom EQ profile is valid only with exactly 10 finite gains in −12…12; otherwise it is rejected. |
| D-PLAY-29 | T010 | port | host | Album gain applies only when playback is a continuous album run (same album, consecutive tracks); it is not applied on shuffle/loose sele... |
| D-PLAY-30 | T010 | port | host | Track gain/peak come from ReplayGain tags when present; missing tags mean unity gain and no peak clamp. |
| D-PLAY-31 | T009 | port | host | Stereo width is a 0…? control applied by the DSP graph; the engine reports whether it supports it before the UI exposes the control. |
| D-PLAY-32 | T008 | port | host | Saved playback state includes queue, current track, position, shuffle, repeat, volume, EQ profile, crossfade and playback speed; restore... |
| D-PLAY-33 | T008 | port | host | A saved queue whose tracks were deleted is pruned on restore; the current track falls back to the nearest valid item or stops. |
| D-PLAY-34 | T008 | port | device | Sleep is inhibited while playing and released on pause/stop/exit. |
| D-PLAY-35 | T008 | port | device | Media keys/Now Playing report title, artist, album, artwork and position; remote commands map to the same service calls. |
| D-AUD-01 | T009 | port | device | Two decks feed a bus mixer so two tracks can overlap for crossfades. Everything after the mixer is shared: EQ → stereo width → output. |
| D-AUD-02 | T009 | port | device | Deck load is asynchronous; a deck reports loaded/failed and is not reused until released. |
| D-AUD-03 | T009 | port | host | Audio is pulled in fixed chunks of **4096 frames**; the PCM ring holds **131072 frames** per deck. |
| D-AUD-04 | T009 | port | host | The ring buffer is lock-free single-producer/single-consumer; `write` returns frames written, `read` returns frames read, `freeFrames`/`r... |
| D-AUD-05 | T009 | port | host | Ring overrun drops the oldest unread frames? No — writes are bounded by free space; `written` is the accepted count and never exceeds cap... |
| D-AUD-06 | T009 | port | device | The output device format is negotiated at startup; unsupported formats fail startup with a reported error rather than silently resampling... |
| D-AUD-07 | T009 | port | host | Deck position is computed from a timeline (frames rendered + seek base), not from wall-clock timers. `DeckTimeline` vectors: `position(15... |
| D-AUD-08 | T009 | port | host | `takeEnded(at:)` returns the deck indices that finished at that timeline instant, once. Vectors: at 29 → `[]`, at 35 → `[1]`, at 40 → `[]... |
| D-AUD-09 | T009 | port | host | Crossfade uses an equal-power curve evaluated per frame on the render thread (`cos/sin` quarter-wave), not a linear fade. |
| D-AUD-10 | T009 | port | host | A fade shorter than the buffer chunk still completes within one render callback; no fade state survives the callback. |
| D-AUD-11 | T009 | port | host | When crossfade is off, the active deck continues gaplessly into the next track without an overlap. |
| D-AUD-12 | T009 | port | host | Crossfade duration 0 disables the feature; positive durations are applied as given (the service clamps them, see `D-PLAY-17`). |
| D-AUD-13 | T009 | port | host | Playback rate changes pitch-preserving time-stretch only if the engine supports it; otherwise rate is rejected. |
| D-AUD-14 | T009 | port | host | EQ is 10 peaking bands at 32/64/125/250/500/1k/2k/4k/8k/16k Hz, bandwidth 1 octave, gain −12…+12 dB. Band index maps directly to that array. |
| D-AUD-15 | T009 | port | host | EQ is applied after the deck mix and before stereo width/output, so both crossfading tracks share one EQ. |
| D-AUD-16 | T009 | port | host | Setting a band to 0 dB is a bypass for that band (no phase shift expected). |
| D-AUD-17 | T009 | port | host | Stereo width is applied post-EQ by a mid/side widener; width 1.0 is neutral, 0 is mono, >1 widens. The engine reports support via `suppor... |
| D-AUD-18 | T009 | dropped | none | Output spectrum is computed from the post-mix signal with a windowed FFT and published as magnitude bins for the visualizer; it is not de... |
| D-AUD-19 | T009 | dropped | none | The spectrum buffer is published atomically; a reader never blocks the render thread. |
| D-AUD-20 | T009 | dropped | none | When playback is paused/stopped the spectrum decays/zeroes rather than freezing on the last frame. |
| D-AUD-21 | T009 | port | device | Audio session interruption (device change, route change, sleep) pauses or resumes consistently with the transport state. |
| D-AUD-22 | T009 | port | device | The engine is created once at bootstrap and reused; a failed startup yields a reported error and no partially initialized graph. |
| D-AUD-23 | T009 | reference | none | Native startup test asserts the graph can be constructed in the host test environment; it does not assert audible output. |
| D-ANL-01 | T010 | port | host | Analysis feature names are exactly `rms, spectral_centroid, spectral_flux, tempo, crest, onset_variance, loudness_range`. `version = 2`. |
| D-ANL-02 | T010 | port | host | Extraction is split into components (FFmpeg-based and aubio-based); a track can be analyzed for only the requested component, and a missi... |
| D-ANL-03 | T010 | port | host | The native FFmpeg analyzer has a **180 s** timeout and cancellation maps to exit code **−5**. |
| D-ANL-04 | T010 | port | device | Supported input formats for analysis are the library audio extensions decoded by FFmpeg; unsupported/corrupt files produce a component fa... |
| D-ANL-05 | T010 | port | host | Feature rows record the file's analysis generation and the global percentile generation. A changed file is re-analyzed; unchanged rows ar... |
| D-ANL-06 | T010 | port | host | Disabling analysis cancels in-flight work and leaves the current track `pending` (not failed, not half-written). |
| D-ANL-07 | T010 | port | host | A failed component is retried on the next run; a partial row is never published as complete. |
| D-ANL-08 | T010 | port | host | Analysis runs with a bounded worker count configured in settings; changing workers reschedules without losing completed rows. |
| D-ANL-09 | T010 | port | host | Analysis progress is persisted (`pending`, per-component done/failed counters, `libraryDone`) so a crash resumes instead of restarting th... |
| D-ANL-10 | T010 | port | host | Percentiles are computed per feature over all finite feature values, using linear interpolation at `rank = p * (n - 1)`; stored as P1, P5... |
| D-ANL-11 | T010 | port | host | Normalization maps a value to `1 / (1 + exp(-2.5 * (clamp(v,P1,P99) - P50) / spread))` with `spread = (P95 - P5) / 2`. Missing percentile... |
| D-ANL-12 | T010 | port | host | Energy = `0.32*n(rms) + 0.23*n(spectral_centroid) + 0.17*n(spectral_flux) + 0.18*n(min(tempo,180)) + 0.10*(1 - n(crest))`. |
| D-ANL-13 | T010 | port | host | Tempo score: 0 for tempo ≤ 60 or ≥ 180; `(tempo-60)/55` up to 115; `(180-tempo)/65` above 115. |
| D-ANL-14 | T010 | port | host | Danceability = `0.45*tempoScore + 0.30*(1 - n(onset_variance)) + 0.15*(1 - n(crest)) + 0.10*(1 - n(loudness_range))`. |
| D-ANL-15 | T010 | port | host | Mood "brightness"/third value is `n(spectral_centroid)`; the derive function returns `(energy, danceability, brightness)` in that order. |
| D-ANL-16 | T010 | port | host | Mood computation is deterministic for the same stored percentiles; no random jitter in derive. |
| D-ANL-17 | T010 | port | host | Changing any feature/formula bumps the analysis version so stale mood values are recomputed; version 2 is the current contract. |
| D-ANL-18 | T012 | port | host | Mood radio targets an energy/danceability region and samples within tolerance; tracks lacking the required features are excluded. |
| D-ANL-19 | T012 | port | host | Mood playlist generation converts the target into constrained smart-playlist rules (feature ranges), not opaque scores. |
| D-ANL-20 | T012 | port | host | Mood density grid buckets both axes (energy × danceability) and handles tracks with missing features explicitly (excluded bucket). |
| D-ANL-21 | T010 | port | host | Analysis data is never blocked on network or sync; it is local-only. |
| D-ART-01 | T004 | port | host | Artwork resolution order is embedded track artwork, then folder/album artwork, then a generated placeholder. Album artwork is shared by t... |
| D-ART-02 | T004 | port | host | Embedded/fetched images are accepted only as JPEG or PNG, ≤ 32 MiB, ≤ 16384 px per side, ≤ 40 MP. Other data is ignored and falls back. |
| D-ART-03 | T004 | port | host | Cached variants are content-addressed by the hash of the source bytes at 64 px and 640 px; the same bytes never produce duplicate files. |
| D-ART-04 | T004 | port | host | Artwork cache writes are atomic (temp then rename); a partial write never becomes a readable cache entry. |
| D-ART-05 | T006 | port | host | Album artwork fallback is the first track's artwork in album order; changing it refreshes only affected views, not the whole library. |
| D-ART-06 | T011 | port | host | Playlist covers use the first four tracks' artwork in membership order. |
| D-ART-07 | T006 | port | host | Palette extraction samples the artwork at 64 px (and 24 px for a secondary pass), clusters into **3** colors with k-means for **10** iter... |
| D-ART-08 | T006 | port | host | "Vibrant" picks the cluster with the highest saturation-weighted score; `counts [3993, 90, 13] → index 0`. "Dominant" is the largest clus... |
| D-ART-09 | T006 | port | host | "Muted" prefers a cluster that is neither vibrant nor dominant and has enough pixels; if none qualifies it falls back to the backdrop. Ve... |
| D-ART-10 | T006 | port | host | Color math: average is per-channel integer mean (`(20,40,60)+(40,60,80) → (30,50,70)`); hex is uppercase `#RRGGBB`; hex parsing is case-i... |
| D-ART-11 | T006 | port | host | Default palette when extraction is impossible is `#E11D48` (primary), `#6B7280` (muted), `#1F2937` (backdrop). |
| D-ART-12 | T006 | port | host | Every theme color derives a readable foreground; `ThemeColor(hex).foreground` is not the same as the background color. |
| D-ART-13 | T006 | port | host | Palette generation is local and cached with the artwork; it never triggers network I/O. |
| D-ART-14 | T006 | port | host | A palette change is published as a snapshot so all surfaces update together (main/mini/fullscreen). |
| D-ART-15 | T021 | port | host | Artwork cross-fades when the track changes; the blend duration is the configured fade but bounded by the track/transition. Test vector: `... |
| D-ART-16 | T021 | port | host | The blend identifies the *current* and *incoming* artwork; a stale blend for a replaced track is discarded. |
| D-ART-17 | T006 | port | host | Living artwork animation is UI-only; it does not alter stored pixels or hashes. |
| D-ART-18 | T017 | port | host | Artist artwork providers are Lua plugins with the same archive/manifest limits as lyrics plugins (2 MiB archive, 256 entries, 1 MiB per f... |
| D-ART-19 | T017 | port | host | Each provider declares `allowed_hosts`; image downloads are restricted to the manifest's image hosts (`upload.wikimedia.org`, `thumb.wiki... |
| D-ART-20 | T017 | port | host | Provider search returns at most 50 artist candidates; an image fetch is at most 8 MiB. Search and fetch are separate host calls. |
| D-ART-21 | T017 | port | host | Provider order is persisted; installing a new provider appends it, removing one compacts order, and enable/disable does not reorder. |
| D-ART-22 | T017 | port | host | Automatic artist-artwork fetch is opt-in per settings and writes into the same content-addressed cache; a manual selection wins over auto... |
| D-ART-23 | T017 | port | host | The bundled Wikimedia provider prefers a MusicBrainz P18 image and falls back to a normal Wikipedia/Commons image; it requires MusicBrain... |
| D-ART-24 | T017 | port | host | Artist artwork candidates carry `artistName`, `externalID`, `imageURL`, `sourceURL`; the source page is required for attribution. |
| D-LYR-01 | T017 | port | host | Lyrics resolution order: local sidecar files, embedded tags, then enabled providers in preference order. Preferences are read from DB set... |
| D-LYR-02 | T016 | port | host | Sidecars are files with the **same basename** as the audio file (case-sensitive on macOS by default but must be extension-matched), with... |
| D-LYR-03 | T017 | port | host | `prefer_local_lyrics` decides whether a local hit short-circuits provider lookup; when false, providers may still be queried and optional... |
| D-LYR-04 | T016 | port | host | An explicit lyrics folder can be configured (`lyrics_folder_enabled`, `lyrics_folder_path`, `lyrics_folder_bookmark`). On Android the equ... |
| D-LYR-05 | T017 | port | host | A provider result saved for a track is persisted and reused; it is invalidated when the track's metadata is edited. |
| D-LYR-06 | T016 | port | host | The current lyric and its loading/failure state live in `PlaybackService`, so all surfaces show the same lyric for the same track. |
| D-LYR-07 | T016 | port | host | Timed focus (current line) is computed from the shared playback position on each surface; there is no per-view timer. |
| D-LYR-08 | T016 | port | host | Supported lyric formats: `TTML, LQE, LYS, YRC, QRC, SPL, LRC, LYL, PLAIN_TEXT`. PLAIN_TEXT yields lines with no timestamps and empty meta... |
| D-LYR-09 | T016 | port | host | Plain-text lines are separated on newlines, trimmed, and empty lines dropped; they are never assigned synthetic timings. |
| D-LYR-10 | T016 | port | host | LRC accepts `[mm:ss.xxx]` and `[mm:ss:xx]` timestamps, multiple timestamps per line, and metadata tags; the maximum accepted timestamp is... |
| D-LYR-11 | T016 | port | host | LRC metadata (`ti`, `ar`, `al`, `by`, `offset`, …) is parsed into key/value metadata; `offset` shifts line times and may be negative. |
| D-LYR-12 | T016 | port | host | SPL is parsed by the LRC parser (same timed-line model). |
| D-LYR-13 | T016 | port | host | YRC and QRC are duration formats: each line carries start and end (or duration) plus per-word timing; the parser produces word timings fo... |
| D-LYR-14 | T016 | port | host | Lyricify LYS syllable format: `[lineStart]word(start,duration) …`; `(text)` marks background vocals, `（…）` full-width parentheses also ma... |
| D-LYR-15 | T016 | port | host | Lyricify "Quick Export" tolerates sparse and repeated auxiliary timestamps; lines are emitted in file order with non-decreasing times. |
| D-LYR-16 | T016 | port | host | Lyricify LYL line format yields timed lines without word timings. |
| D-LYR-17 | T016 | port | host | TTML parsing handles `<p>` with `begin`/`end`, `<span>` word timings, `ttm:role` (background/duet), translations/transliterations, and `i... |
| D-LYR-18 | T016 | port | host | A TTML document with no timed `<p>` yields an empty timed result (not an error); a malformed XML document is an error surfaced as provide... |
| D-LYR-19 | T016 | port | host | The content parser strips comments, CDATA wrappers, processing instructions, DOCTYPE, and all tags not in the block-element set before te... |
| D-LYR-20 | T016 | port | host | Parse result carries ordered lines plus metadata; a line has `startTime`, `endTime`, `words[]`, `isBG`, `isDuet`; a word has text + start... |
| D-LYR-21 | T016 | port | host | End time is never before start time; parsers clamp or drop inverted/zero-length intervals consistently. |
| D-LYR-22 | T016 | port | host | The active line is the last line whose start ≤ position and whose end > position; a gap yields no active line (the previous line is not k... |
| D-LYR-23 | T016 | port | host | Word highlighting advances by word start/end within the active line; a word with no end uses the next word's start or the line end. |
| D-LYR-24 | T016 | port | host | Seeking backwards updates the active line and word immediately; no animation state leaks across a seek. |
| D-LYR-25 | T016 | port | host | Auxiliary tracks (translation/transliteration) are matched to main lines by index/time and displayed with the main line, not merged into it. |
| D-LYR-26 | T016 | port | host | Line transitions use a spring animation in the desktop UI; timing thresholds are UI-only and do not affect the active-line computation. |
| D-LYR-27 | T017 | port | host | Provider lookup reads provider order and format order from settings; disabled providers are skipped before any script call. |
| D-LYR-28 | T017 | port | host | Fetch tries the requested formats in preference order and stops at the first non-empty parseable result; search returns candidates ordere... |
| D-LYR-29 | T017 | port | host | A provider failure (timeout, HTTP error, invalid payload) does not abort the chain; the next provider is tried and the error is remembere... |
| D-LYR-30 | T017 | port | host | Provider calls are cancellable; leaving the track or starting a new lookup cancels in-flight work and its HTTP request. |
| D-LPL-01 | T017 | port | host | A plugin is a ZIP with `plugin.json` at the archive root plus a Lua entry file. |
| D-LPL-02 | T017 | port | host | Archive limits: ≤ 2 MiB compressed, ≤ 256 entries, ≤ 1 MiB per file, ≤ 8 MiB uncompressed total, manifest ≤ 16 KiB. Exceeding any limit r... |
| D-LPL-03 | T017 | port | host | Rejected archive content: symlinks, path traversal (`..`), absolute paths, case-insensitive duplicate names, encrypted entries, ZIP64. |
| D-LPL-04 | T017 | port | host | Manifest required fields: `api_version` (int, must be 1), `type` (`lyrics`), `id`, `name`, `entry`, `allowed_hosts`, `formats`; optional... |
| D-LPL-05 | T017 | port | host | The manifest `id` must equal the install directory name; mismatch is rejected. |
| D-LPL-06 | T017 | port | host | Installation stages files, validates the manifest and entry script, then publishes the directory atomically. A failed install leaves no p... |
| D-LPL-07 | T017 | port | host | Each installed plugin gets a persistent `.installation-id` file; reinstall over the same ID preserves it, and it is used to distinguish i... |
| D-LPL-08 | T017 | port | host | Reinstalling a newer version replaces files but keeps the provider's position in the provider order. |
| D-LPL-09 | T017 | port | host | Removing a plugin deletes its directory and compacts the provider/format order; disabled ≠ removed. |
| D-LPL-10 | T017 | port | host | Formats not present in `LyricsFormat` are dropped from `supportedFormats`; a plugin with zero supported formats is still installable but... |
| D-LPL-11 | T017 | port | host | Runtime is Lua **5.4.7**, statically compiled into `NativeLua`; script source ≤ 1 MiB. |
| D-LPL-12 | T017 | port | host | Per-call limits: 12 s wall clock, 64 MiB memory, 8 MiB Lua stack, 1 s manifest/script validation limit. |
| D-LPL-13 | T017 | port | host | A VM instruction hook aborts after 1000 instructions per slice so an infinite loop cannot hang the host; the hook also honors cancellatio... |
| D-LPL-14 | T017 | port | host | Sandbox removes `dofile`, `load`, `loadfile`, `require`, `collectgarbage`, `string.dump` (and package loading). Plugins cannot read files... |
| D-LPL-15 | T017 | port | host | Host API is exactly `host.request`, `host.json_decode`, `host.score`, `host.urlencode`, `host.base64_decode`, `host.html_unescape`, `host... |
| D-LPL-16 | T017 | port | host | JSON decode limits: depth 16, nesting/keys 512, at most 8 headers; decoding returns nil/error rather than crashing on oversized input. |
| D-LPL-17 | T017 | port | host | `host.request` allows only GET/POST, only hosts in `allowed_hosts` (exact host, case-insensitive), no arbitrary headers, and returns boun... |
| D-LPL-18 | T017 | port | host | Plugin HTTP: 10 s timeout, ≤ 1 MiB request and response body, at most 4 GET redirects, only `User-Agent`, `X-Client-Id`, `Content-Type` h... |
| D-LPL-19 | T017 | port | host | Plain HTTP/1.1 client: max 64 KiB headers, `Connection: close`, identity encoding; bodies framed by Content-Length, chunked encoding, or... |
| D-LPL-20 | T017 | port | host | Fetch may request up to 9 format variants; search returns at most 50 candidates. |
| D-LPL-21 | T017 | port | host | A plugin call that times out is killed and reported as `plugin timed out`; the runtime object is discarded, not reused in a dirty state. |
| D-LPL-22 | T017 | port | host | Plugin return values are validated against the expected result schema; malformed returns are a provider failure, never a crash. |
| D-LPL-23 | T017 | port | host | Plugin execution is off the main thread and serialized per plugin instance; concurrent lookups cannot share one Lua state. |
| D-LPL-24 | T017 | port | host | `lrclib`: allowed host `lrclib.net`, formats `PLAIN_TEXT`, `LRC`; uses the public LRCLIB API for get/search. |
| D-LPL-25 | T017 | port | host | `lrc-red`: allowed host `lrc.red`, formats `LRC`, `TTML`, `PLAIN_TEXT`; validates ISRC with regex `^%u%u%w%w%w%d%d%d%d%d%d%d$` before ISR... |
| D-LPL-26 | T017 | port | host | Bundled providers ship as installable resources; they are not auto-enabled on first launch unless the default provider list includes them... |
| D-LPL-27 | T017 | port | host | Provider search results carry title, artist, album, duration and a provider-specific identifier; saving a result persists the parsed lyri... |
| D-LPL-28 | T017 | port | host | The plugin store is app-scoped; every window and the mini player read the same installed set and preferences. |
| D-PLN-01 | T011 | port | host | Three playlist kinds: manual, smart, and the virtual Favorites view. A playlist has its own ID, so duplicate names are distinct playlists. |
| D-PLN-02 | T011 | port | host | Membership is `(playlistID, trackID, rank)` with a LexoRank string; the same track cannot appear twice in one playlist. |
| D-PLN-03 | T011 | port | host | New membership appends after the current last rank; moving an item computes a rank between its neighbours, not a full renumber. |
| D-PLN-04 | T011 | port | host | Deleting a track from the library cascades to playlist membership; deleting a playlist deletes its membership rows. |
| D-PLN-05 | T011 | port | host | Creating a playlist with tracks preserves the supplied order and rolls back completely on failure. |
| D-PLN-06 | T011 | port | host | Service validates names/rules before writing and publishes a change notification only after commit. |
| D-PLN-07 | T011 | port | host | Pinned sidebar order is independent of playlist membership ranking; dragging clamps at the ends and moves only crossed rows. |
| D-PLN-08 | T011 | port | host | Browser filters localize "Favorites" and order duplicate names by playlist ID (stable, deterministic). |
| D-PLN-09 | T011 | port | host | The track context menu ends with a destructive "Remove from playlist" entry only for manual playlists; smart playlists do not offer destr... |
| D-PLN-10 | T012 | port | host | Smart rules support match `all`/`any` with nested groups; the desktop JSON is decoded as-is and re-encoded without losing unknown-but-tol... |
| D-PLN-11 | T012 | port | host | A rule is `(field, operator, value)` over track/album/artist metadata (title, artist, album, genre, year, duration, rating/play counts, f... |
| D-PLN-12 | T012 | port | host | The SQL translation is the desktop one, asserted by `testWhereClauseMatchesDesktopTranslation`; values are bound, never interpolated. |
| D-PLN-13 | T012 | port | host | Evaluation order: filter → sort → limit. `effectiveLimit` caps the result and treats 0/absent as unlimited per source. |
| D-PLN-14 | T012 | port | host | Smart playlists are *live*: they are re-evaluated from current library data on read, not materialized at creation. Favorites is frozen/li... |
| D-PLN-15 | T012 | port | host | Mood-generated playlists emit constrained rules only (feature ranges), so they remain editable smart playlists. |
| D-PLN-16 | T012 | port | host | An invalid smart config is rejected at save time with a validation error; it is never stored and then ignored at read time. |
| D-PLN-17 | T011 | port | host | Export writes UTF-8 with header `#EXTM3U` then `#EXTENC:UTF-8`, one entry per track in membership order. |
| D-PLN-18 | T011 | port | host | Each entry carries `#EXTINF:<whole seconds>,<artist> - <title>` followed by the absolute file path; durations are truncated to integer se... |
| D-PLN-19 | T011 | port | host | Export is atomic: the destination file is replaced only after a complete successful write; failure or cancellation preserves the previous... |
| D-PLN-20 | T012 | port | host | Export of a smart playlist writes its current evaluated results in order. |
| D-PLN-21 | T011 | port | host | Import requires the `#EXTM3U` header; a missing header is rejected without creating a playlist. |
| D-PLN-22 | T011 | port | host | Import maps paths to existing library tracks, preserves file order, and skips entries that do not resolve or are not audio; unresolved en... |
| D-PLN-23 | T011 | port | host | Imported files are watched for later availability; a file that reappears is picked up by the normal library reconciliation, not by the pl... |
| D-PLN-24 | T011 | port | host | Import/export caps the file at 16 MiB; larger files are rejected before parsing. |
| D-PLN-25 | T011 | port | host | Cancellation of an import leaves no playlist row and no membership rows. |
| D-PLN-26 | T011 | port | host | Favorites is represented by `tracks.is_favorite`, not a playlist row; membership is therefore never stale. |
| D-PLN-27 | T011 | port | host | The Favorites cover is derived from the first four favorite tracks; adding/removing a favorite refreshes only that cover. |
| D-PLN-28 | T011 | port | host | Favorite toggles are idempotent and survive a concurrent library cleanup or a failed cover replacement. |
| D-SRC-01 | T013 | port | host | Search is a local database query over a maintained index; there is no network call and no remote search. |
| D-SRC-02 | T013 | port | host | Text is folded with `LibraryPolicy.fold` (lowercase, accent-stripped, `đ→d`), so `Đêm` matches `dem`. |
| D-SRC-03 | T013 | port | host | Query terms are split on whitespace, folded, and used as **prefix** terms; every term must match (AND), not any. |
| D-SRC-04 | T013 | port | host | Stop words are **not** removed: `more than` still matches "More Than You Know". |
| D-SRC-05 | T013 | port | host | A phrase query ranks exact-phrase matches first, then all-terms matches. Phrase detection is on the folded query text. |
| D-SRC-06 | T013 | port | host | Result types include at least track and artist; artist search for `Queen` returns non-empty even when no title matches. |
| D-SRC-07 | T013 | port | host | A title match ranks the track first for a single distinctive title token (`Bohemian` → the Bohemian Rhapsody track, type `.track`). |
| D-SRC-08 | T013 | port | host | Search results carry `id` + `type`; the caller resolves display rows from the library, so a stale hit must not crash. |
| D-SRC-09 | T013 | port | host | The index is updated in the same transaction as track insert/update/delete and on delimiter re-split; a failed index update fails the tra... |
| D-SRC-10 | T018 | port | host | Metadata edits update the index (old tokens removed, new tokens added) within the same save path. |
| D-SRC-11 | T013 | port | host | The index stores folded, tokenized text plus the original display fields; it does not store raw audio or artwork. |
| D-SRC-12 | T013 | port | host | Empty or whitespace-only queries return no results (not the whole library). |
| D-SRC-13 | T013 | port | host | Query terms are bound parameters; wildcard/quote characters in user input are escaped so they cannot change query structure. |
| D-SRC-14 | T013 | port | host | Result ordering is deterministic: phrase/exact first, then prefix score, then a stable tie-break (type order, then name/id). |
| D-LST-01 | T014 | port | host | A listening session accrues active time only while playing; pauses are excluded. Minimum recorded session is **10 s**; checkpoints are wr... |
| D-LST-02 | T014 | port | host | A playback attempt starts when a track starts (including from a seek) and ends as completed, skipped, stopped, or failed. |
| D-LST-03 | T014 | port | host | Play count increments on a *completed* attempt, not on load or on a skip. |
| D-LST-04 | T014 | port | host | Session time is split at local midnight so daily aggregates never mix days. |
| D-LST-05 | T014 | port | host | Open attempts are recovered on startup (closed or resumed once) so a crash does not leave an infinite attempt. |
| D-LST-06 | T014 | port | host | Crossfade start finalizes the outgoing attempt and starts the incoming one at the fade boundary. |
| D-LST-07 | T014 | port | host | Seeking forward past the end of a track does not count as a completed play; only natural/gapless completion does. |
| D-LST-08 | T014 | port | host | Waiting/stopped states do not accrue session seconds. |
| D-LST-09 | T014 | port | host | Listening rows are keyed by `(track, source device, local date)` with seconds and play count; desktop and mobile sources are stored separ... |
| D-LST-10 | T014 | port | host | Analytics ranges are computed from local dates; the test fixture uses 2025-03-12 as "today" and distinguishes current vs previous windows. |
| D-LST-11 | T014 | port | host | Home analytics exposes totals (tracks, albums, artists, playlists, bytes), growth points, quality distribution, top genres/artists/tracks... |
| D-LST-12 | T014 | port | host | Streak counts consecutive local days with listening activity, ending today or yesterday; a gap breaks it. |
| D-LST-13 | T014 | port | host | Percent change is nil when the previous window is zero (not infinity/0). |
| D-LST-14 | T014 | port | host | Top lists are bounded and ordered by seconds then plays, with a stable tie-break. |
| D-LST-15 | T014 | port | host | Daily attempt stats are per source device and local date: `attempts, completed, skipped, stopped, listened_seconds`. |
| D-LST-16 | T014 | port | host | Attempt validation rejects impossible days. Exact message shape: `daily_attempt[0] 2027-01-15: more ended than attempts 1, completed 1, s... |
| D-LST-17 | T014 | port | host | Analytics queries read only local tables; nothing is sent anywhere. |
| D-LST-18 | T014 | port | host | Deleting a track removes or detaches its listening rows according to the FK policy, without corrupting aggregates. |
| D-LST-19 | T015 | port | host | Last.fm now-playing is sent once per track at position **3.0 s**, only while playing and authenticated. |
| D-LST-20 | T015 | port | host | Scrobble requires duration > **30 s** and either half the duration played or **240 s** played, whichever comes first. |
| D-LST-21 | T015 | port | host | A track skipped before the threshold is never scrobbled; a repeat play creates a new scrobble. |
| D-LST-22 | T015 | port | host | Submissions use an in-memory FIFO of 64 (`bufferingOldest`: new items are dropped when full). Events before the session loads wait; they... |
| D-LST-23 | T015 | port | host | Last.fm failure never blocks playback or listening-history writes. |
| D-LST-24 | T015 | port | host | An explicit favorite change sends Last.fm love (on) or unlove (off), through the same queue. |
| D-DB-01 | T003 | port | host | One app-scoped `SQLiteStore` actor owns the single connection; all services use repository ports, never a second connection. |
| D-DB-02 | T003 | port | host | `PRAGMA busy_timeout = 5000`, `foreign_keys = ON`, journal mode `WAL`, `synchronous = NORMAL`. Foreign keys are enforced per connection. |
| D-DB-03 | T003 | port | host | `application_id = 0x414D4E41` ("AMNA") marks an Airmedy native database. A database without this ID (e.g. a desktop Go DB) is rejected **... |
| D-DB-04 | T003 | difference | host | Release database path is `<Application Support>/misa198.airmedy/airmedy.sqlite`; DEBUG uses `misa198.airmedy-dev`. Android uses app-priva... |
| D-DB-05 | T003 | reference | none | On the first non-DEBUG open, a legacy `AirmedyNative` directory is moved to `misa198.airmedy` before creating the new directory or starti... |
| D-DB-06 | T003 | port | host | The development directory is never migrated into production and vice versa. |
| D-DB-07 | T003 | port | host | A corrupt database is not deleted or reset; opening fails and the error is reported. A later repair can reopen the same store instance. |
| D-DB-08 | T003 | port | host | Schema history is validated: unknown/future versions, gaps, or out-of-order migration IDs are rejected. |
| D-DB-09 | T003 | port | host | Migrations V001…V015 run in one `BEGIN IMMEDIATE` transaction; success records exactly one version row, failure rolls back every pending... |
| D-DB-10 | T003 | port | host | A failed *first* migration leaves the file unclaimed (no `application_id`/schema), so it is not mistaken for a valid DB. |
| D-DB-11 | T003 | port | host | Cancellation before commit rolls back; cancellation during an open/migration never creates a partial schema. |
| D-DB-12 | T003 | port | host | V001 native storage: `app_settings` (single row `id=1`), library folders, tracks, albums, artists/credits, genres, composers, join tables... |
| D-DB-13 | T003 | port | host | V002 library import: per-file scan state (path, size, mtime, generation) and folder/bookmark identity needed for incremental reconciliation. |
| D-DB-14 | T010 | port | host | V003 library analysis: track feature rows, analysis settings (enabled, workers), analysis/percentile generations, pending/failed counters. |
| D-DB-15 | T008 | port | host | V004 playback state: saved queue (original/active order, current, shuffle, repeat), position, volume, EQ profile, crossfade/rate. |
| D-DB-16 | T014 | port | host | V005 listening history: sessions, playback attempts with start/end/outcome, per-track play counts, daily per-device stats. |
| D-DB-17 | T011 | port | host | V006 playlists: playlist rows (kind, smart config JSON), ranked membership, pinned sidebar order. |
| D-DB-18 | T013 | port | host | V007 search index: maintained folded-token index over titles/artists/albums/genres/composers. |
| D-DB-19 | T017 | port | host | V008 lyrics plugins: installed provider rows, provider order, enabled flags, format order. |
| D-DB-20 | T016 | port | host | V009 lyrics: per-track cached lyric + parse metadata, local-lyrics settings (folder, subfolder, prefer-local). |
| D-DB-21 | T023 | removed | host | V010 mobile sync: sync scopes/plans, asset manifests, receipts, reconciliation state, daily attempt stats. |
| D-DB-22 | T017 | port | host | V011 artist artwork plugins: provider rows, order, enablement, automatic-fetch settings. |
| D-DB-23 | T015 | port | host | V012 MusicBrainz cache: response cache keyed by request identity with expiry. |
| D-DB-24 | T017 | port | host | V013 artist artwork lookup: resolved artist→artwork records and source metadata. |
| D-DB-25 | T015 | port | host | V014 MusicBrainz cache retention: retention/cleanup columns or indexes; expired cache rows are deleted, not kept forever. |
| D-DB-26 | T017 | port | host | V015 artist artwork automatic fetch: opt-in state and per-artist fetch bookkeeping. |
| D-DB-27 | T003 | port | host | `app_settings` is a single row (`id = 1`): `library_sync_interval`, `artist_delimiters`, `album_artist_delimiters`, `genre_delimiters`, `... |
| D-DB-28 | T003 | port | host | Settings are validated before saving; an invalid settings write leaves the previous row intact. |
| D-DB-29 | T003 | port | host | Saving settings and rebuilding relationships is one transaction; a failure in re-split does not leave new delimiters with old artist rows. |
| D-DB-30 | T003 | port | host | Playback/listening/analysis/lyrics/plugin preferences each have typed accessors; no service reads raw `app_settings` SQL. |
| D-DB-31 | T003 | port | host | Bound text parameters preserve quotes, Unicode and NUL bytes; no string interpolation into SQL. |
| D-DB-32 | T003 | port | host | Foreign keys and unique constraints are actually enforced; an FK violation rolls back the statement, not the whole connection. |
| D-DB-33 | T019 | port | host | Log subsystem is `misa198.airmedy`; log file rotates at **10 MiB**, keeps **7 days**, and rotated files are gzip-compressed ZIP archives. |
| D-DB-34 | T019 | port | host | Logging never blocks playback and never logs secrets (Last.fm session key, pairing private keys, full plugin payloads). |
| D-DB-35 | T019 | port | host | A logging failure is non-fatal; the app continues without file logs. |
| D-SYN-01 | T023 | removed | host | Library sync protocol version is **1**; the desktop accepts only version 1 from a mobile. |
| D-SYN-02 | T023 | removed | host | Pairing protocol version is **2**; v1 peers cannot pair with v2 peers. |
| D-SYN-03 | T023 | removed | host | MQTT topics are `airmedy/library-sync/v1/<desktop>/<mobile>/request`, `…/aborted`, receipt filter `…/<desktop>/+/receipt`; playlist recon... |
| D-SYN-04 | T023 | removed | host | Sync JSON is compact, field-ordered and signed over the re-encoded fields with an empty `signature`. Verifiers must re-encode identically. |
| D-SYN-05 | T023 | removed | host | Signatures are Ed25519 (Curve25519 signing) with raw 32-byte public keys and 64-byte signatures; hashing is SHA-256. |
| D-SYN-06 | T023 | removed | host | Base64URL without padding is used for keys, nonces and tokens. |
| D-SYN-07 | T023 | removed | host | Manifest bodies: **32 MiB** total (`32 << 20`); mutation batch: **512 KiB**; artwork: **10 MiB**. |
| D-SYN-08 | T023 | removed | host | Pairing payload: **16 KiB** maximum; oversized requests are rejected before parsing. |
| D-SYN-09 | T023 | removed | host | Pairing pending requests expire after **2 minutes**; resolved request IDs are remembered for **10 minutes** to reject replays. |
| D-SYN-10 | T023 | removed | host | Sync rejects timestamps outside a **5-minute** clock window; reconciliation has a **30 s** timeout; nonces live **300 s**. |
| D-SYN-11 | T023 | removed | host | Manifest hashing uses **4** digest workers; manifest order is deterministic so the hash is stable. |
| D-SYN-12 | T023 | removed | host | Local HTTP server limits: 16 KiB headers, 32 MiB + 1 body, 10 s header timeout, 256 KiB write chunks. |
| D-SYN-13 | T023 | removed | host | Manifest and reconciliation URLs are plain `http://<lan-host>:<port>/mobile-sync/v1/...`; TLS is not used on the LAN. Integrity/authentic... |
| D-SYN-14 | T023 | removed | host | Pairing is request/response over MQTT plus a QR/URI `airmedy://pair/v2?host=…&port=…&desktop_id=…&desktop_name=…&public_key=…` with `+` p... |
| D-SYN-15 | T023 | removed | host | Discovery advertises `_airmedy-pair._tcp` with TXT version 2 and a token `base64url(SHA-256("airmedy-discovery-v1" ‖ desktopPublicKey)[0.... |
| D-SYN-16 | T023 | removed | host | Request signing input is a domain-separated binary stream: context `airmedy.mobile-pairing.request.v2`, version byte, type, request ID, d... |
| D-SYN-17 | T023 | removed | host | Response signing input uses context `airmedy.mobile-pairing.response.v2` and includes request ID, decision, desktop ID, desktop key, mobi... |
| D-SYN-18 | T023 | removed | host | The desktop generates its own 32-byte nonce for the response; the mobile nonce is echoed. A missing/short nonce rejects the message. |
| D-SYN-19 | T023 | removed | host | Pairing decisions are persisted only after a valid signature; rejected requests do not create a trusted peer. |
| D-SYN-20 | T023 | removed | host | Pairing keys are stored in the Keychain on macOS (service `<bundle>.pairing`); Android must use Keystore-backed storage. |
| D-SYN-21 | T023 | removed | host | Re-pairing an existing mobile ID replaces the stored key only after the new request verifies; a failed re-pair leaves the old key usable. |
| D-SYN-22 | T023 | removed | host | Sync scope is `all` or an explicit selection of track IDs; the plan contains only in-scope assets and never the whole DB. |
| D-SYN-23 | T023 | removed | host | The desktop prepares a manifest of asset metadata (ID, size, path/hash) and serves it over the local HTTP server; the mobile downloads by... |
| D-SYN-24 | T023 | removed | host | Assets are content-addressed; a mobile receipt with a complete flag acknowledges one asset, and an incomplete receipt carries an error code. |
| D-SYN-25 | T023 | removed | host | `insufficient_storage` receipts require empty `asset_id`, `complete=false`, and non-negative `required_bytes`/`available_bytes`; any othe... |
| D-SYN-26 | T023 | removed | host | Duplicate/replayed receipts are idempotent: a second complete receipt for the same asset does not duplicate state. |
| D-SYN-27 | T023 | removed | host | A plan can be aborted (`failed` or `cancelled`); the mobile learns via the abort topic and does not wait forever. |
| D-SYN-28 | T023 | removed | host | Sync never deletes desktop library files and never mutates desktop playlists; it is a read/export path. |
| D-SYN-29 | T023 | removed | host | Sync is paused/suspended when the app has no LAN route; it resumes when an address becomes available. |
| D-SYN-30 | T023 | removed | host | Reconciliation request carries scope, batch URL, artwork URL and listening URL; all are under `/mobile-sync/v1/reconciliations/<id>`. |
| D-SYN-31 | T023 | removed | host | The mobile posts a mutation batch (≤ 512 KiB); the desktop responds with per-mutation `(mutation_id, status)` results in request order. |
| D-SYN-32 | T023 | removed | host | Mutations are applied idempotently by mutation ID; a retry of an applied mutation returns its prior status. |
| D-SYN-33 | T023 | removed | host | Reconciliation timeout is 30 s; on timeout the desktop keeps accepted mutations and reports the rest as not applied. |
| D-SYN-34 | T023 | removed | host | Listening upload (sessions, attempts, daily tracks, daily attempts) is validated before write; invalid daily rows are rejected with the m... |
| D-SYN-35 | T021 | difference | host | macOS media keys and Now Playing are local remote controls; they call the same playback service and never bypass queue rules. |
| D-SYN-36 | T023 | port | host | There is no cloud remote-control API, account, or telemetry endpoint in the desktop app. |
| D-APP-01 | T003 | port | host | Startup builds one object graph: `SQLiteStore` → repositories → audio output + spectrum → artwork cache/palette → listening/analytics → L... |
| D-APP-02 | T003 | port | host | The bootstrap is constructed synchronously; heavy work (DB open, migrations, restore) runs in an async `start()` and publishes `ready` on... |
| D-APP-03 | T003 | port | host | A startup failure surfaces as a blocking error state with the message; the app does not silently continue with a partial graph. |
| D-APP-04 | T001 | reference | none | A DEBUG-only database override is used for UI tests and hosted tests (`AIRMEDY_UI_TEST_PREFERENCES`, `XCTestConfigurationFilePath`), so t... |
| D-APP-05 | T008 | port | host | Shutdown flushes pending writes, stops playback/sync/network, closes the store and returns success/failure to the termination request. |
| D-APP-06 | T008 | port | host | Startup order guarantees playback restore has the library and DB ready before publishing a queue; analysis and library scheduling start a... |
| D-APP-07 | T021 | difference | host | There is one main window (id `main`) with the full UI; closing it does not terminate the app. |
| D-APP-08 | T021 | port | device | A single app-scoped playback model is shared by main window, mini player, tray and media keys. |
| D-APP-09 | T021 | difference | host | Tray is an `NSStatusItem` with a panel hosting the tray view; opening the main window from the tray hides the panel and activates the app. |
| D-APP-10 | T021 | difference | host | Mini player is a separate `NSWindow` hosting the same model. |
| D-APP-11 | T021 | port | device | Fullscreen player is window-local: entering fullscreen in one window does not change other windows; closing Settings dismisses fullscreen. |
| D-APP-12 | T021 | port | device | Drawers (queue/lyrics/info) toggle, replace each other, and close without restoring the previously open drawer. |
| D-APP-13 | T021 | difference | host | Sidebar width defaults to **250** pt; only valid persisted widths are restored; resizing clamps and saves only when the drag finishes. |
| D-APP-14 | T018 | port | host | A metadata editor request waits for fullscreen dismissal; a newer request supersedes an older one; a cancelled request never presents later. |
| D-APP-15 | T021 | port | host | Album detail navigation selects Albums in the sidebar; sidebar symbols are stable identifiers used by tests. |
| D-APP-16 | T015 | port | host | `airmedy://auth?token=…` URL callback is handled even with no window open; the token is exchanged for a Last.fm session and never logged... |
| D-APP-17 | T021 | port | device | Track-change notifications are posted via `UNUserNotificationCenter`; tapping the notification opens the main window. Only notifications... |
| D-APP-18 | T021 | difference | host | Reopening the app hides the tray panel and returns to the main window. |
| D-APP-19 | T019 | difference | host | App updates are checked at launch via `AppUpdates`; failure never blocks the app. |
| D-APP-20 | T021 | dropped | none | The app sets its own scrollbar behavior (`AppleShowScrollBars = WhenScrolling`) in a volatile argument domain, without changing the syste... |
| D-APP-21 | T021 | difference | host | Menu bar commands mirror playback commands; the Equalizer menu item gets a state-column icon before the menu opens. |
| D-NTV-01 | T017 | port | host | **Lua 5.4.7** is vendored and statically linked; source archive SHA-256 is `9fbf5e28ef86c69858f6d3d34eccc32e911c1a28b4120ff3e84aaa70cfbf1... |
| D-NTV-02 | T017 | port | host | NativeLua is a C shim (~716 lines) exposing a restricted `lua_State` per plugin, the host function table, JSON decode with depth 16/nesti... |
| D-NTV-03 | T017 | port | host | Lua memory limit is 64 MiB and stack limit 8 MiB per call; exceeding either aborts the call as a plugin failure. |
| D-NTV-04 | T004 | port | host | **TagLib 2.3.2** is fetched and compiled by SwiftPM; `NativeTagLib/Properties.cpp` adds bit depth, codec detection and `airmedy_set_pictu... |
| D-NTV-05 | T018 | port | host | TagLib writes preserve unknown frames/atoms where the format allows and rewrite only edited fields; the writer's round-trip verification... |
| D-NTV-06 | T009 | difference | host | **SFBAudioEngine 0.14.0** is vendored as an `.xcframework` for macOS (arm64 + x86_64) with FLAC, mpg123, ogg, opus, vorbis, wavpack; it i... |
| D-NTV-07 | T009 | difference | host | SFBAudioEngine supplies decoding, output, EQ hooks, crossfade buffer access and spectrum; the app's `AudioDeck`/`AudioEngineGraph` are th... |
| D-NTV-08 | T010 | port | device | **FFmpeg 9.0.2** is built statically for Darwin (arm64/x86_64) for analysis; a separate Android build script exists (`build-ffmpeg-androi... |
| D-NTV-09 | T010 | port | device | **aubio 0.4.9** is built statically against vendored **FFTW3F** so tempo/onset use FFTW rather than aubio's bundled Ooura FFT. |
| D-NTV-10 | T010 | port | device | NativeAnalysis is a C bridge (`bridge.c`, `ffmpeg_analyzer.h` 514 lines, `ffmpeg_shared_mu.c`) that decodes with FFmpeg and feeds PCM to... |
| D-NTV-11 | T010 | port | host | The analyzer timeout is 180 s and cancellation exits with code −5; partial output is discarded. |
| D-NTV-12 | T001 | reference | none | Native code is built per architecture; the macOS app ships arm64 + x86_64, Android ships `arm64-v8a` only (per `mobile/androidApp`). |
| D-NTV-13 | T019 | port | host | Third-party licenses are shipped with the app; any Android replacement must be license-compatible (LGPL/GPL boundaries matter for FFmpeg... |
| D-NTV-14 | T017 | port | host | The ZIP reader/writer is the system tool on macOS (`/usr/bin/unzip`/`zip` or `Archive`), not a bundled library; the app enforces its own... |
| D-NTV-15 | T001 | port | host | All pinned dependency downloads are verified by SHA-256 where the script defines one (Lua fixed hash; FFmpeg/aubio/TagLib use release tar... |
| D-TST-01 | T001 | reference | none | Test suite is host-only XCTest, `@testable import Airmedy`; there is no macOS UI automation in this directory. |
| D-TST-02 | T014 | port | host | Playback/queue: `PlaybackQueueTests` (7), `PlaybackPolicyTests` (2), `PlaybackCrossfadeTests` (6), `PlaybackPersistenceTests`, `Listening... |
| D-TST-03 | T018 | port | host | Library/metadata: `LibraryTests`, `LibraryServiceTests` (26), `MetadataEditTests` (12), `LibrarySettingsTests`, `SearchTests` (7), `SQLit... |
| D-TST-04 | T012 | port | host | Playlists: `PlaylistTests` (24) incl. LexoRank vectors, M3U8, smart rules, Favorites, mood density. |
| D-TST-05 | T017 | port | host | Lyrics: `LyricsParserTests` (8 parser cases), `LyricsTimelineTests`, `KaraokeLyricsTextTests`, `LyricsAuxiliaryTracksTests`, `LyricsPlugi... |
| D-TST-06 | T017 | port | host | Network (sync tests excluded: `MobileSyncTests` is original-only, covered by `D-TST-23` and `D-SYN`): `PlainHTTPPluginClientTests`, `Last... |
| D-TST-07 | T012 | port | host | Analysis/artwork: `AnalysisTests` (5), `MoodRadioTests`, `ArtworkPaletteTests`, `LivingArtworkTests`, `OutputSpectrumTests`, `AudioEngine... |
| D-TST-08 | T021 | port | host | UI-adjacent unit tests: `AirmedyTests` (layout/navigation), `MiniPlayerTests`, `FullscreenPlayerTests`, `TrayTests`, `TrackTableTests` (2... |
| D-TST-09 | T001 | port | host | `LibraryFixtures.bundle` contains 1-second 440 Hz / 44.1 kHz sine files: `sample.mp3, flac, m4a, wav, aif, aiff, ogg, opus, ape, wv, dsf,... |
| D-TST-10 | T001 | port | host | APE/WavPack/DSF/DFF/Ogg/Opus fixtures are copied from TagLib 2.3.2 `tests/data` (`mac-399-tagged.ape`, `click.wv`, `empty10ms.dsf`, `empt... |
| D-TST-11 | T001 | reference | none | The suite needs no external encoder at run time; fixtures are committed. |
| D-TST-12 | T019 | port | host | `RunningLogFile`/`RotatingLogFile` tests use synthetic lines and assert rotation/compression thresholds, not real elapsed days. |
| D-TST-13 | T014 | port | host | `ListeningTests` uses a `RecordingListeningRepository` and a deterministic clock starting at `1_800_000_000`; no wall-clock sleeps. |
| D-TST-14 | T012 | port | host | `PlaylistTests` uses a real temporary SQLite store and native M3U8 writer; ZIP export tests invoke `/usr/bin/zip` and assert `termination... |
| D-TST-15 | T021 | difference | host | Sidebar default width 250; restored widths only 180…260-ish valid range; resize clamp and save-on-end. |
| D-TST-16 | T008 | port | host | Queue: shuffle keeps `[a,b]` history; `[a,b,c,d] + playNext(a) → [b,a,c,d]`; capacity rules per `D-PLAY-05…08`. |
| D-TST-17 | T002 | port | host | LexoRank vectors from `D-DOM-18`, including `0\|0i0000:`, `0\|10000o:`, `0\|10004s:`, `0\|10006s:`, `0\|1000x4:`. |
| D-TST-18 | T011 | port | host | M3U8 header is exactly `#EXTM3U\n#EXTENC:UTF-8\n`; export preserves destination on failure. |
| D-TST-19 | T010 | port | host | Mood: `p50(rms) = -22.5` for `[-40,-5]`; `normalize(7,nil)=0.5`; high-feature track has strictly greater energy/danceability/brightness t... |
| D-TST-20 | T006 | port | host | Palette: `mostVibrant([3993,90,13])=0`; muted vectors per `D-ART-09`; average `(30,50,70)`; hex `#FF0000`/`#0000FF`; default primary `#E1... |
| D-TST-21 | T009 | port | host | Deck timeline/ring buffer vectors from `D-AUD-07/08`; spectrum ring written/read counts. |
| D-TST-22 | T016 | port | host | Lyrics LYS vectors from `D-LYR-14` (BG/duet flags, times, words). |
| D-TST-23 | T023 | removed | host | Sync JSON literal for empty listening snapshot and the sync request field order. |
| D-TST-24 | T017 | port | host | Plugin install keeps `.installation-id` across reinstall (`ids[0]==ids[1]`, `ids[2]==ids[3]`); versions `["1.0.0","2.3.4-beta.1",nil]`; h... |
| D-TST-25 | T017 | port | host | Plugin HTTP test server asserts status 429 propagation, redirect counts, and query percent-encoding. |
| D-TST-26 | T003 | port | host | SQLite tests assert one migration row, pragmas, rollback on failure, corrupt-file non-reset, legacy directory move. |
| D-TST-27 | T014 | port | host | Sync validation error text is exact (`daily_attempt[0] … more ended than attempts …`). |
| D-DEP-01 | T001 | reference | none | Swift tools 6.0; app/platform minimum macOS 13 (NativeSFB package declares macOS 14). |
| D-DEP-02 | T017 | port | host | Lua 5.4.7, SHA-256 `9fbf5e28ef86c69858f6d3d34eccc32e911c1a28b4120ff3e84aaa70cfbf1e30`, statically linked through NativeLua. |
| D-DEP-03 | T004 | port | host | TagLib 2.3.2, fetched from `taglib.org`, compiled by SwiftPM with a C++ shim. |
| D-DEP-04 | T009 | difference | host | SFBAudioEngine 0.14.0 `.xcframework` with FLAC, mpg123, ogg, opus, vorbis, wavpack; macOS only. |
| D-DEP-05 | T010 | port | host | FFmpeg 9.0.2 built statically from `ffmpeg.org/releases` for analysis. |
| D-DEP-06 | T010 | port | host | aubio 0.4.9 built from the PyPI source archive (GitHub tag archive lacks Waf), linked with FFTW3F. |
| D-DEP-07 | T010 | port | host | FFmpeg/aubio/FFTW are linked statically into `NativeAnalysis`; no runtime `.dylib` dependency. |
| D-DEP-08 | T023 | removed | host | Crypto is CryptoKit Curve25519 (Ed25519 signing) + SHA-256; no third-party crypto library. |
| D-DEP-09 | T017 | port | host | HTTP uses `URLSession` for HTTPS providers and a custom `NWConnection` HTTP/1.1 client for plain HTTP; there is no third-party HTTP stack. |
| D-DEP-10 | T023 | removed | host | MQTT is a narrow in-repo implementation (`MQTTSyncBroker`, 470 lines) of MQTT 3.1.1, not a general broker library. |
| D-DEP-11 | T017 | port | host | ZIP handling uses system `zip`/`unzip` on macOS in tests; app-side extraction enforces its own limits. |
| D-DEP-12 | T019 | port | host | Logging is `os.Logger` + a custom rotating file writer; no third-party logging. |
| D-DEP-13 | T023 | port | host | No analytics, crash-reporting, ads or telemetry SDK is linked. |
| D-DEP-14 | T001 | reference | none | Android toolchain observed for the parity target: NDK `30.0.16248370`, CMake `3.22.1`, ABI `arm64-v8a`, flavors `dev`/`prod`, `versionNam... |
| D-DEP-15 | T015 | port | host | Last.fm API: HTTPS, MD5-signed `api_sig` from sorted parameters + shared secret, session key from Keychain; service `<bundle>.lastfm.cli`... |
| D-DEP-16 | T015 | port | host | MusicBrainz API: HTTPS with a shared request pool and SQLite response cache; creating the service performs no request. |
| D-DEP-17 | T017 | port | host | Lyrics plugin `lrclib` talks only to `lrclib.net`. |
| D-DEP-18 | T017 | port | host | Lyrics plugin `lrc-red` talks only to `lrc.red`. |
| D-DEP-19 | T017 | port | host | Wikimedia artwork provider talks to `www.wikidata.org`, `commons.wikimedia.org`; image bytes only from `upload.wikimedia.org` and `thumb.... |
| D-DEP-20 | T023 | removed | host | LAN sync serves plain HTTP on an ephemeral port: `/mobile-sync/v1/plans/<id>/manifest` and `/mobile-sync/v1/reconciliations/<id>/{playlis... |
| D-DEP-21 | T023 | removed | host | Discovery advertises Bonjour service `_airmedy-pair._tcp` (TXT version 2) and an `airmedy://pair/v2` QR/URI. |
| D-DEP-22 | T023 | port | host | No other hosts are contacted. A plugin can only reach its manifest's `allowed_hosts`; redirects are limited to 4 GETs and must stay withi... |
| D-DEP-23 | T005 | difference | device | App sandbox with user-selected file read/write, security-scoped bookmarks for library folders. |
| D-DEP-24 | T023 | removed | host | Outgoing network client and incoming network server (LAN sync), local network usage description. |
| D-DEP-25 | T015 | difference | host | Keychain access for Last.fm session and pairing keys. |
| D-DEP-26 | T021 | port | device | User notifications for track changes. |
| D-DEP-27 | T023 | port | host | No microphone, camera, contacts, location or background-location permission. |
| D-LNX-01 | T001 | reference | none | Android debug build succeeded: `:androidApp:assembleDebug` (11 m 49 s) after installing `fonttools`+`brotli` in `.work/font-python` and a... |
| D-LNX-02 | T001 | reference | none | Host tests pass: sharedLogic 110/110, Android app 328/328 per flavor. |
| D-LNX-03 | T001 | reference | none | 285 instrumented tests / 56 `androidTest` files were **not** executed: `adb devices` empty, no emulator binary. |
| D-LNX-04 | T001 | reference | none | CGC graph is healthy: SQLite `integrity_check`/`quick_check` ok, `foreign_key_check` 0 rows, 54,406 nodes, 7,406 Function, 972 Class, 15,... |
| D-LNX-05 | T001 | reference | none | CGC self-check is 59/60: one legacy assertion about a `.work/` path fails. It does not affect source coverage claims. |
| D-LNX-06 | T001 | reference | none | Swift cannot be compiled/run on this Linux host: SwiftUI, AppKit, AVFoundation, CoreAudio, Security/Keychain and CryptoKit are unavailable. |
| D-LNX-07 | T001 | reference | none | The repository's macOS tests are XCTest targets linked against the app; they cannot be built with the Linux Swift toolchain as-is. |
| D-LNX-08 | T001 | reference | none | LexoRank vectors (all values in `D-DOM-18`) are pure string math and can be re-implemented/verified on Linux. |
| D-LNX-09 | T001 | reference | none | Queue algorithm vectors (`D-PLAY-03…09`) are pure Swift value semantics; transliterate to a small harness or Kotlin tests. |
| D-LNX-10 | T001 | reference | none | Lyrics parsers (LRC/TTML/LYS/YRC/QRC/LYL/plain) are pure text → model; fixtures and expected timings from `LyricsParserTests` can run in... |
| D-LNX-11 | T001 | reference | none | Mood math (`D-ANL-10…15`) is pure floating-point and can be checked against the asserted vectors. |
| D-LNX-12 | T001 | reference | none | Palette math (`D-ART-07…11`) is pure image math; fixtures plus expected hex/count vectors can be checked. |
| D-LNX-13 | T001 | reference | none | SQLite schema/migrations: SQL text is portable; `integrity_check`, FK enforcement, rollback, `application_id`, pragmas can be exercised w... |
| D-LNX-14 | T001 | reference | none | Search folding/tokenization/phrase ranking can be re-implemented and checked with the `SearchTests` fixtures (`Bohemian`, `Queen`, `more... |
| D-LNX-15 | T001 | reference | none | M3U8 export/import byte format (`D-PLN-17…22`) is pure file I/O; fixtures can be generated locally. |
| D-LNX-16 | T001 | reference | none | Plugin archive validation and sandbox policy can be tested with local ZIPs and a Lua 5.4.7 build (pinned hash) on Linux. |
| D-LNX-17 | T001 | reference | none | Plugin HTTP client behavior (limits, redirects, header allowlist, 429) can be tested with a local HTTP server; `PlainHTTPPluginClientTest... |
| D-LNX-18 | T001 | reference | none | Sync wire JSON, field order, Ed25519 signatures, nonce/timestamp rules and payload limits are pure data/crypto and can be checked against... |
| D-LNX-19 | T001 | reference | none | FFmpeg 9.0.2 + aubio 0.4.9 + FFTW3F can be built on Linux from the pinned sources; `NativeAnalysis` feature numbers can be compared on th... |
| D-LNX-20 | T001 | reference | none | Codec/tag behavior can be partially proven with FFmpeg/`ffprobe`/TagLib on Linux, but TagLib write semantics (alias purge, artwork round-... |
| D-LNX-21 | T001 | reference | none | Log rotation math (10 MiB, 7 days, gzip) is portable; `RotatingLogFileTests` logic can be re-run. |
| D-LNX-22 | T001 | reference | none | CoreAudio/SFBAudioEngine decoding, device format negotiation, real crossfade/EQ/stereo-width output, spectrum metering. |
| D-LNX-23 | T001 | reference | none | AppKit/SwiftUI window, tray, mini player, menus, keyboard shortcuts, fullscreen routing. |
| D-LNX-24 | T001 | reference | none | Keychain storage, `NSBookmark` security-scoped folders, `UNUserNotificationCenter`, media keys/Now Playing, sleep inhibition. |
| D-LNX-25 | T001 | reference | none | macOS `os.Logger` subsystem behavior and `/usr/bin/security`-backed Keychain item. |
| D-LNX-26 | T001 | reference | none | Bonjour `NWBrowser`/`NWListener` discovery and `Network.framework` HTTP server behavior on a real LAN. |
| D-LNX-27 | T001 | reference | none | Last.fm/MusicBrainz live API behavior (network access, rate limits, auth) — only request construction/signature logic is provable offline. |
| D-LNX-28 | T001 | reference | none | System `zip`/`unzip` behavior used by macOS tests; on Linux the tool exists but archive byte output may differ. |
| U-SHELL-01 | T021 | port | device | Main window and destination routing |
| U-SHELL-02 | T021 | port | device | Sidebar navigation |
| U-SHELL-03 | T021 | difference | device | Sidebar resize and playlist reorder |
| U-SHELL-04 | T020 | port | device | Library page header |
| U-SHELL-05 | T021 | port | device | Footer player |
| U-SHELL-06 | T021 | port | device | Right drawer stack |
| U-SHELL-07 | T021 | port | device | Fullscreen player presentation |
| U-SHELL-08 | T003 | port | device | Startup / storage failure |
| U-SHELL-09 | T021 | port | device | Player keyboard shortcuts |
| U-SHELL-10 | T021 | difference | device | macOS menu commands |
| U-SHELL-11 | T021 | difference | device | Main ↔ mini-player switching |
| U-SHELL-12 | T021 | difference | device | Window drag zones |
| U-SHELL-13 | T021 | port | device | App lifecycle, notifications and URL callbacks |
| U-HOME-01 | T020 | port | device | Home header and tab switch |
| U-HOME-02 | T020 | port | device | Home overview carousels |
| U-HOME-03 | T014 | port | device | Insight library metrics |
| U-HOME-04 | T014 | port | device | Insight listening metrics |
| U-HOME-05 | T020 | port | device | Recently Added |
| U-LIB-01 | T020 | port | device | Albums browser |
| U-LIB-02 | T020 | port | device | Albums options menu |
| U-LIB-03 | T020 | port | device | Album detail |
| U-LIB-04 | T020 | port | device | Album context menu |
| U-LIB-05 | T020 | port | device | Artists explorer |
| U-LIB-06 | T020 | port | device | Artist detail |
| U-LIB-07 | T017 | port | device | Artist artwork editor |
| U-LIB-08 | T020 | port | device | Genres explorer/detail |
| U-LIB-09 | T020 | port | device | Composers explorer/detail |
| U-LIB-10 | T020 | port | device | Tracks browser |
| U-LIB-11 | T020 | port | device | Track table options and columns |
| U-LIB-12 | T021 | port | device | Track context menu |
| U-LIB-13 | T012 | port | device | Playlists browser |
| U-LIB-14 | T012 | port | device | Playlist context menu and dialogs |
| U-LIB-15 | T012 | port | device | Playlist detail |
| U-LIB-16 | T012 | port | device | Smart playlist editor |
| U-LIB-17 | T013 | port | device | Search |
| U-LIB-18 | T021 | port | device | Create playlist from selection |
| U-PLAY-01 | T021 | difference | device | Mini-player layout |
| U-PLAY-02 | T021 | difference | device | Mini-player transport and panels |
| U-PLAY-03 | T021 | port | device | Fullscreen player |
| U-PLAY-04 | T021 | port | device | Fullscreen artwork and background |
| U-PLAY-05 | T016 | port | device | Lyrics panel |
| U-PLAY-06 | T016 | port | device | Timed lyrics interactions |
| U-PLAY-07 | T021 | port | device | Queue |
| U-PLAY-08 | T018 | port | device | Track Info |
| U-PLAY-09 | T017 | port | device | Find Lyrics |
| U-PLAY-10 | T018 | port | device | Metadata editor |
| U-PLAY-11 | T009 | port | device | Equalizer |
| U-PLAY-12 | T012 | port | device | Mood Radio |
| U-SET-01 | T019 | port | device | Settings shell |
| U-SET-02 | T019 | difference | device | General → behavior |
| U-SET-03 | T019 | port | device | Appearance |
| U-SET-04 | T021 | difference | device | Tray settings |
| U-SET-05 | T007 | port | device | Library → folders and actions |
| U-SET-06 | T010 | port | device | Library → analysis |
| U-SET-07 | T007 | port | device | Library → delimiters and interval |
| U-SET-08 | T021 | port | device | Playback → general |
| U-SET-09 | T021 | port | device | Playback → player appearance |
| U-SET-10 | T009 | port | device | Playback → song transition |
| U-SET-11 | T010 | port | device | Playback → normalization |
| U-SET-12 | T015 | port | device | Integrations → Last.fm |
| U-SET-13 | T016 | port | device | Integrations → local lyrics |
| U-SET-14 | T017 | port | device | Integrations → lyrics plugins |
| U-SET-15 | T017 | port | device | Integrations → artist artwork plugins |
| U-SET-16 | T023 | removed | host | Mobile devices |
| U-SET-17 | T023 | removed | host | Mobile library sync |
| U-SET-18 | T019 | port | device | About |
| U-SET-19 | T019 | difference | device | App updates |
| U-TRAY-01 | T021 | dropped | none | Status item / pill rendering |
| U-TRAY-02 | T021 | difference | device | Tray player panel |
| U-TRAY-03 | T021 | difference | device | Tray context menu |
| U-TRAY-04 | T021 | dropped | none | Pill spectrum rules |
| U-DLG-01 | T021 | port | device | Modal/dialog primitives |
| U-DLG-02 | T021 | port | device | Error and confirmation alerts |
| U-DLG-03 | T023 | removed | host | Pairing request |
| U-DLG-04 | T011 | port | device | Playlist editor |
| U-DLG-05 | T009 | port | device | Equalizer profile dialogs |
| G-01 | T005 | port | device | Local library root selection with persistent SAF permission and multiple roots |
| G-02 | T005 | port | host | Recursive scan, supported-format detection, hidden/system-file exclusions, cancellation, incremental rescans |
| G-03 | T004 | port | host | Tag/metadata extraction: title, artists, album artist, album, genre, composer, year/release/original date, track/disc, BPM, label, ISRC,... |
| G-04 | T005 | port | host | Stable local track identity, duplicate handling, moved/renamed file reconciliation |
| G-05 | T003 | port | host | Local relational schema for tracks, albums, artists, genres, composers, track-artist/genre/composer relations, favorites, playlists, play... |
| G-06 | T006 | port | host | Local artwork extraction/cache (embedded and sidecar), thumbnails, artist artwork |
| G-07 | T018 | port | host | Tag editing with crash-safe write, validation, artwork replace/export, lyrics tag editing |
| G-08 | T005 | port | host | Delimiter-based multi-value splitting and relationship rebuild (artists, album artists, genres, composers) |
| G-09 | T013 | port | host | Local search index (FTS or equivalent) built and updated by scans/edits |
| G-10 | T007 | port | host | "Recently added" from local file/first-seen timestamps |
| G-11 | T012 | port | host | Smart playlist rule engine, editor UI, mood editor, limits/live updating |
| G-12 | T011 | port | host | Local playlist authority: create/edit/delete/reorder/favorites without desktop mutation dependency; M3U/M3U8 import/export |
| G-13 | T011 | port | host | Local favorites authority and immediate persistence |
| G-14 | T010 | port | host | On-device LUFS/true-peak analysis (FFmpeg/aubio/FFTW port), resumable progress, failures/retry |
| G-15 | T010 | port | host | On-device mood features (energy, danceability, brightness, tempo) with versioning and coverage |
| G-16 | T010 | port | host | Normalization consumes local analysis and handles album continuity |
| G-17 | T012 | port | host | Mood Radio seed/refill from local analysis |
| G-18 | T010 | port | host | Library settings UI: folders, scan now, scan interval, analysis toggle/workers, delimiters, storage usage |
| G-19 | T010 | port | host | Scan/analysis progress, cancel, error and missing-folder states |
| G-20 | T005 | port | host | Missing/revoked file handling (mark unavailable, relink, remove from library, keep metadata) |
| G-21 | T005 | port | device | SAF permission revocation detection and recovery |
| G-22 | T020 | port | host | Track table parity: all desktop columns, sort/third-click clear, widths, compact, actions |
| G-23 | T020 | port | host | Album detail parity: copyright, release/original dates, album artist, multi-disc grouping |
| G-24 | T017 | port | host | Artist artwork editor and artist-artwork plugin manager (Lua) |
| G-25 | T016 | port | host | Local lyrics settings: prefer local, sidecar subfolder, dedicated folder, supported extensions |
| G-26 | T018 | port | host | Metadata edit UI and validation (info + lyrics tabs) |
| G-27 | T021 | port | host | Fullscreen appearance parity: square/vinyl artwork, separate lyrics background |
| G-28 | T021 | port | device | Playback settings parity: prevent sleep, auto-advance notifications, max queue size |
| G-29 | T021 | port | device | Platform shell differences (tray, startup login, keyboard, mini-player window) |
| G-30 | T023 | port | host | Sync/pairing UI disposition in a standalone product |
| G-31 | T024 | port | device | Reference fixtures/tests for the local pipeline (scan, tags, artwork, analysis, delimiters, smart rules) and device execution |
| D-01 | T021 | difference | device | Persistent left sidebar with resizable width and nested playlist list (`SidebarView`, `MainLayoutState`) |
| D-02 | T021 | difference | device | Separate mini-player window with pin, resize, placement per display (`MiniPlayerController`, `MiniPlayerGeometry`) |
| D-03 | T021 | difference | device | Menu-bar status item and 310×170 tray panel control playback from anywhere (`TrayController`, `TrayPanelView`) |
| D-04 | T021 | dropped | none | Tray pill renders a 60 Hz spectrum from live audio levels (`TrayPill`, `TrayRules`) |
| D-05 | T021 | port | device | Window-local keyboard shortcuts (Space, ⌘←/→/↑/↓, ⌘S/R/F, ⌘⌥ arrows) |
| D-06 | T021 | dropped | none | Drag empty window areas; resize mini-player edges; custom hidden title bar |
| D-07 | T019 | dropped | none | Start at login (`SMAppService`) |
| D-08 | T019 | difference | device | Sparkle updater with automatic checks and appcast (`AppUpdates`) |
| D-09 | T019 | port | device | In-app language picker with 12 languages (`AppearanceState.language`, `AppLanguage`) |
| D-10 | T019 | port | device | Primary accent color presets + custom picker (`AppearanceColorPicker`, `ThemeColor`) |
| D-11 | T018 | difference | device | "Show in Finder" for a track (`NSWorkspace.activateFileViewerSelecting`) |
| D-12 | T005 | difference | device | Add/remove watched folders with `NSOpenPanel` (`LibraryFoldersSection`) |
| D-13 | T005 | difference | device | Scan interval 15m/30m/1h/launch/manual (`LibrarySettingsView`, settings sync interval) |
| D-14 | T023 | removed | host | Desktop hosts pairing QR, trusted phones, approve/deny (`MobileDevicesSettingsView`, `PairingRequestModal`) |
| D-15 | T023 | removed | host | Desktop chooses whole library or selected artists/albums/genres/playlists and pushes it (`MobileLibrarySyncView`) |
| D-16 | T010 | difference | device | Analysis uses a user-chosen worker count capped by CPU (`AnalysisSettingsModel`, workers 1...max) |
| D-17 | T018 | difference | device | Album copyright footer and absolute file path in Track Info (`AlbumDetailView`, `TrackInfoDetails`) |
| D-18 | T021 | difference | device | Fullscreen player is an overlay inside the main window with a 0.5 s slide (`ContentView`) |
| D-19 | T021 | port | device | Vinyl artwork and Metal living-artwork shaders (`VinylArtwork`, `LivingArtwork.metal`, `BlurredArtwork.metal`) |
| D-20 | T021 | difference | device | Hover overlays, hover play buttons, pointer-accurate context menus |
| D-21 | T021 | difference | device | Right-click track/album menus at the pointer (`LiquidGlassContextMenuPresenter`) |
| D-22 | T021 | port | device | Multi-select track context menus (favorite/enqueue several tracks) (`TrackContextMenu.Actions.selection`) |
| D-23 | T011 | difference | device | Sidebar playlist pin/reorder and "Favorites pinned" toggle (`SidebarView`, `playlists.sidebarOrder`) |
| D-24 | T021 | difference | device | Tray menu "Show Airmedy" and "Quit" (`TrayController`) |
| D-25 | T009 | difference | device | Equalizer opens a separate utility window (`Window(id:"equalizer")`) |
| D-26 | T019 | difference | device | About opens the application data folder in Finder (`AboutSettingsView`) |
