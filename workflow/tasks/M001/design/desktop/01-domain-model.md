# Domain model and policies (`D-DOM`)

Sources: `Airmedy/Domain/**` (26 files, read in full). These types are the parity
contract: Application services and Infrastructure stores are written around them, and the
original tests assert their exact semantics.

## Library entities

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DOM-01 | `Track` identity is a stable string `id` plus filesystem `path`; the path is the import key, not the title. | `Domain/Library/Library.swift` (`Track`) | MUST. Android must keep a stable ID across re-imports of the same file. |
| D-DOM-02 | Track metadata is stored raw *and* split: `rawArtistNames`, `rawAlbumArtistNames`, `rawGenreNames`, `rawComposerNames` are kept alongside resolved entity rows. The raw strings are the source for re-splitting when delimiters change. | `Library.swift`, `MetadataUpdate.swift` | MUST. Re-splitting must not require re-extracting tags. |
| D-DOM-03 | `LibrarySettings.defaultDelimiters = [";", "\\\\", ","]` (semicolon, two backslashes, comma). `interval` defaults to `"1h"`. | `Library.swift` (`LibrarySettings`) | MUST. Note the desktop default literally contains a double backslash delimiter. |
| D-DOM-04 | Valid sync intervals are exactly `manual`, `launch`, `15s`, `15m`, `30m`, `1h`. `period` maps them to 15 s / 900 s / 1800 s / 3600 s, `manual` and `launch` to nil. | `LibrarySettings.period`, `validate()` | MUST. |
| D-DOM-05 | Every delimiter must be non-empty, at most 5 Unicode scalars, and unique within its list. Any violation throws `LibraryError.invalidSettings`. | `LibrarySettings.validate()` | MUST. |
| D-DOM-06 | The delimiter signature is the JSON encoding of the ordered four lists `[artists, albumArtists, genres, composers]`; the interval is excluded. The signature decides when the library must be re-split. | `LibrarySettings.signature` | MUST. Byte-identical JSON order matters. |
| D-DOM-07 | Splitting trims whitespace, drops empties, and de-duplicates by normalization key while preserving first-seen order. | `Library.swift` (`LibraryPolicy`/split) | MUST. |
| D-DOM-08 | Normalization key = lowercase, collapse whitespace, Unicode NFD, strip nonspacing marks, recompose NFC, then map `đ`→`d` and `Đ`→`D`. | `LibraryPolicy.normalizationKey` | MUST. This is the accent-insensitive matching rule used by search, sort and dedupe. |
| D-DOM-09 | Sort key = strip leading English article `the|a|an` (case-insensitive), apply fold, drop leading punctuation/symbols/whitespace; numeric runs are compared numerically (natural sort). | `LibraryPolicy.sort` | MUST. |
| D-DOM-10 | `LibraryError` cases are exactly `busy, duplicateFolder, coveredFolder, invalidSettings, invalidMetadata, unavailableFolder, storageClosed, missingTrack`. | `Library.swift` | MUST for user-visible error mapping. |

## Audio quality

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DOM-11 | Quality tiers: `lossy`, `lossless`, `hiRes`, `dsd`. Format mapping: mp3/aac/ogg/opus → lossy; dsf/dff → dsd; m4a/mp4 → lossless only when codec is `alac`, else lossy; flac/wav/aiff/ape/wv → lossless tier; anything else → nil. | `Domain/Library/AudioQuality.swift` | MUST. m4a without a codec yields nil, not lossy. |
| D-DOM-12 | Lossless is promoted to hi-res when `bitDepth > 16` **or** `sampleRate > 48_000`. | `AudioQuality.losslessTier` | MUST. Threshold is strictly greater, 48 kHz/16-bit stays lossless. |

## Queue and transport enums

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DOM-13 | `PlaybackState` raw values are `playing`, `paused`, `stopped`. | `Domain/Playback/PlaybackQueue.swift` | MUST, persisted. |
| D-DOM-14 | `RepeatMode` raw values are `off`, `one`, `all`. The control cycles **off → all → one → off**. | `RepeatMode.next` | MUST. The cycle order is observable UI behavior. |
| D-DOM-15 | `PlaybackQueue.maxSize` defaults to **1000**; all replace/restore/insert paths truncate to it. `trim` never removes the current item. | `PlaybackQueue.swift` | MUST. |
| D-DOM-16 | `next` with repeat `.one` returns the current track; at the end, `.all` wraps to first, `.off` returns nil. `previous` at index 0 wraps only for `.all`, otherwise stays at 0. | `PlaybackQueue.next`/`previous` | MUST. |

## Playlists

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DOM-17 | `LexoRank` alphabet is base-62 (`0-9A-Za-z`), format `0\|<6 chars>:`. Fixed values: min `0\|000000:`, max `0\|zzzzzz:`, middle `0\|hzzzzz:`. | `Domain/Playlists/LexoRank.swift`; test `PlaylistTests.testLexoRankMatchesDesktopVectors` | MUST. These literals are asserted against the desktop implementation. |
| D-DOM-18 | Rank vectors asserted by tests: `min.between(min.next())` = `0\|0i0000:`; `max.between(max.previous())` = `0\|yzzzzz:`; steps `(0,1)`→`0\|0i0000:`, `(3,5)`→`0\|10000o:`, `(15,30)`→`0\|10004s:`, `(31,32)`→`0\|10006s:`, `(100,200)`→`0\|1000x4:`. | `LexoRank`; `PlaylistTests` | MUST. Use as port conformance vectors. |
| D-DOM-19 | Invalid rank strings produce nil; parsing rejects wrong length/prefix/separator. | `LexoRank.init?` | MUST. |
| D-DOM-20 | Smart playlist match modes are `all` / `any`; rules support nested groups so arbitrary depth-2 boolean trees survive desktop JSON. | `Domain/Playlists/SmartPlaylist*.swift` | MUST. Decoder must accept desktop JSON, including unknown-but-ignored keys per source. |
| D-DOM-21 | Smart playlist where-clause translation is defined desktop-side and asserted by `PlaylistTests.testWhereClauseMatchesDesktopTranslation`; filtering, sorting and limit are applied in that order, with limit resolved by `effectiveLimit`. | `SmartPlaylistCreation.swift`; `PlaylistTests` | MUST. |
| D-DOM-22 | Favorites is a virtual playlist (flag on track), not a row in `playlists`. Pinned ordering is separate from manual playlist ranking. | `Domain/Playlists/Playlist.swift`; `PlaylistService` | MUST. |

## Mood radio

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DOM-23 | `MoodRadio` selects tracks from analysis features toward energy/danceability targets with constrained randomness; it never selects tracks without features. | `Domain/Playback/MoodRadio.swift` | MUST. Exact selection algorithm is in the file; Android must reuse the same targets/tolerances. |
| D-DOM-24 | Mood playlist generation emits only rules that the smart-playlist evaluator can express (no opaque score predicate). | `MoodRadio.swift`; `PlaylistTests.testMoodPlaylistSelectionProducesOnlyConstrainedRules` | MUST. |

## Search, lyrics, Last.fm, sync value types

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DOM-25 | `SearchHit` carries `id` and `type` (`track`, `album`, `artist`, `playlist`, …); ranking is service-owned, not type-owned. | `Domain/Search/Search.swift` | MUST. |
| D-DOM-26 | Lyrics formats are exactly `TTML, LQE, LYS, YRC, QRC, SPL, LRC, LYL, PLAIN_TEXT` (raw values as in `LyricsFormat`). | `Domain/Lyrics/Lyric.swift`, `LyricsPlugins.swift`; `docs/plugins/plugin.md` | MUST. Unknown formats are dropped from a provider's supported list, not fatal. |
| D-DOM-27 | Bundled provider IDs are `lrclib` and `lrc-red`. Default provider order is defined by `LyricsPluginPreferences.defaultProviders`; default format order is `LyricsFormat.allCases`. | `Domain/Lyrics/LyricsPlugins.swift` | MUST. |
| D-DOM-28 | Plugin timeouts surface as `LyricsPluginError("plugin timed out")`; lyric payload cap is `1 << 20` bytes (1 MiB). | `LyricsPlugins.swift` | MUST. |
| D-DOM-29 | Last.fm scrobble eligibility: track longer than 30 s, played at least half its duration or 240 s, whichever comes first; now-playing is sent at position 3.0 s. | `Domain/Listening/Listening.swift` (`minimumScrobbleDuration`, `scrobbleCapPosition`, `nowPlayingPosition`); `Domain/LastFm/LastFm.swift` | MUST. |
| D-DOM-30 | Listening session rules: minimum session 10 s, checkpoint every 60 s, play count increments on a completed playback attempt, not on load. | `Domain/Listening/Listening.swift` | MUST. |
| D-DOM-31 | Sync scopes are `all` or an explicit selected-ID set (`MobileSyncScope.all` has empty `selectedIDs`). | `Domain/MobileSync/MobileLibrarySync.swift` | MUST. |
| D-DOM-32 | Track metadata update validates dates as `YYYY`, `YYYY-MM` or `YYYY-MM-DD` with optional `T`/space time, optional seconds/fraction and `Z`/±HH:MM offset; year must be > 0. Numbers are validated without requiring a year field. | `Domain/Library/MetadataUpdate.swift`; `MetadataEditTests.testDatesAndNumbersValidateWithoutYearField` | MUST. |
| D-DOM-33 | Theme colors are hex-parsed into a color plus a computed foreground; invalid hex fails parsing. Fallback palette colors are `#E11D48`, `#6B7280`, `#1F2937`. | `Domain/Playback/ThemeColors.swift`; `ArtworkPalette` | MUST for persisted appearance. |

## Notes for Android

- All enums above are persisted or sent on the wire; keep raw string values byte-identical.
- `LibraryPolicy.fold` is the single accent-folding implementation; do not substitute
  `java.text.Normalizer` defaults without also handling `đ/Đ`.
- LexoRank is the only ordering scheme; integer positions would silently break M3U8 and
  sync ordering.
