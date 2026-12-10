# Tests, fixtures and expected values (`D-TST`)

Sources: `AirmedyTests/**` — 51 Swift files, 15,464 lines, **537** `func test…` cases,
plus `LibraryFixtures.bundle` (576 KiB, 16 files). The desktop tests are the best
executable specification of parity behavior.

## Suite inventory

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-TST-01 | Test suite is host-only XCTest, `@testable import Airmedy`; there is no macOS UI automation in this directory. | `AirmedyTests/*.swift` | Android needs its own host + instrumented tests; do not assume UI coverage. |
| D-TST-02 | Playback/queue: `PlaybackQueueTests` (7), `PlaybackPolicyTests` (2), `PlaybackCrossfadeTests` (6), `PlaybackPersistenceTests`, `ListeningTests`. | see files | MUST port the queue and crossfade cases first. |
| D-TST-03 | Library/metadata: `LibraryTests`, `LibraryServiceTests` (26), `MetadataEditTests` (12), `LibrarySettingsTests`, `SearchTests` (7), `SQLiteTests` (21). | see files | MUST for import/edit/DB parity. |
| D-TST-04 | Playlists: `PlaylistTests` (24) incl. LexoRank vectors, M3U8, smart rules, Favorites, mood density. | `PlaylistTests.swift` | MUST. |
| D-TST-05 | Lyrics: `LyricsParserTests` (8 parser cases), `LyricsTimelineTests`, `KaraokeLyricsTextTests`, `LyricsAuxiliaryTracksTests`, `LyricsPluginTests` (~100 cases, 1,949 lines). | see files | MUST for parsers; plugin tests double as archive/sandbox conformance. |
| D-TST-06 | Network (sync tests excluded: `MobileSyncTests` is original-only, covered by `D-TST-23` and `D-SYN`): `PlainHTTPPluginClientTests`, `LastFmTests`, `MusicBrainzTests`, `ArtistArtworkLookupTests`, `ArtistArtworkPluginTests`. | see files | MUST for wire formats; these encode exact JSON and header behavior. |
| D-TST-07 | Analysis/artwork: `AnalysisTests` (5), `MoodRadioTests`, `ArtworkPaletteTests`, `LivingArtworkTests`, `OutputSpectrumTests`, `AudioEngineTests`. | see files | MUST for numbers; palette/analysis vectors are exact. |
| D-TST-08 | UI-adjacent unit tests: `AirmedyTests` (layout/navigation), `MiniPlayerTests`, `FullscreenPlayerTests`, `TrayTests`, `TrackTableTests` (23), `RecentlyAddedGridCellTests`, `AppSliderTests`, `MarqueeTextTests`, `BlurredArtworkTests`, `KaraokeLyricsTextTests`, `LyricsLineSpringTests`, `VolumeIconTests`, `PlayerShortcutTests`, `LiquidGlassContextMenuTests`, `TrackInfoTests`, `TrackNotificationTests`, `HomeOverviewTests`, `HomeAnalyticsTests`, `AppearanceTests`, `ArtistDetailsTests`, `AlbumsTests`, `RotatingLogFileTests`, `NativeAudioStartupTests`. | see files | SHOULD for behavior; layout assertions are macOS-specific and `MAY` be skipped. |

## Fixtures

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-TST-09 | `LibraryFixtures.bundle` contains 1-second 440 Hz / 44.1 kHz sine files: `sample.mp3, flac, m4a, wav, aif, aiff, ogg, opus, ape, wv, dsf, dff`, plus `lossless.m4a`, `multi.flac`, `cover.mp3`. | `LibraryFixtures.bundle/README.md` | Reuse for Android decoder/tag tests. |
| D-TST-10 | APE/WavPack/DSF/DFF/Ogg/Opus fixtures are copied from TagLib 2.3.2 `tests/data` (`mac-399-tagged.ape`, `click.wv`, `empty10ms.dsf`, `empty10ms.dff`, `test.ogg`, `correctness_gain_silent_output.opus`). | README | Attribute TagLib license; do not re-encode (some are deliberately tiny/empty). |
| D-TST-11 | The suite needs no external encoder at run time; fixtures are committed. | README | Good: usable on Linux once wrapped in a harness. |
| D-TST-12 | `RunningLogFile`/`RotatingLogFile` tests use synthetic lines and assert rotation/compression thresholds, not real elapsed days. | `RotatingLogFileTests` | Portable to Linux. |
| D-TST-13 | `ListeningTests` uses a `RecordingListeningRepository` and a deterministic clock starting at `1_800_000_000`; no wall-clock sleeps. | `ListeningTests.swift` | MUST replicate with an injectable clock. |
| D-TST-14 | `PlaylistTests` uses a real temporary SQLite store and native M3U8 writer; ZIP export tests invoke `/usr/bin/zip` and assert `terminationStatus == 0`. | `PlaylistTests` | Linux harness must substitute `zip`/`unzip` or provide compatible binaries. |

## Exact expected values already asserted

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-TST-15 | Sidebar default width 250; restored widths only 180…260-ish valid range; resize clamp and save-on-end. | `AirmedyTests` | UI detail. |
| D-TST-16 | Queue: shuffle keeps `[a,b]` history; `[a,b,c,d] + playNext(a) → [b,a,c,d]`; capacity rules per `D-PLAY-05…08`. | `PlaybackQueueTests` | Port verbatim. |
| D-TST-17 | LexoRank vectors from `D-DOM-18`, including `0\|0i0000:`, `0\|10000o:`, `0\|10004s:`, `0\|10006s:`, `0\|1000x4:`. | `PlaylistTests` | Port verbatim. |
| D-TST-18 | M3U8 header is exactly `#EXTM3U\n#EXTENC:UTF-8\n`; export preserves destination on failure. | `PlaylistTests` | Byte-level. |
| D-TST-19 | Mood: `p50(rms) = -22.5` for `[-40,-5]`; `normalize(7,nil)=0.5`; high-feature track has strictly greater energy/danceability/brightness than low. | `AnalysisTests` | Exact. |
| D-TST-20 | Palette: `mostVibrant([3993,90,13])=0`; muted vectors per `D-ART-09`; average `(30,50,70)`; hex `#FF0000`/`#0000FF`; default primary `#E11D48`, appearance `#EA580C`. | `ArtworkPaletteTests`, `AppearanceTests` | Exact. |
| D-TST-21 | Deck timeline/ring buffer vectors from `D-AUD-07/08`; spectrum ring written/read counts. | `AudioEngineTests`, `OutputSpectrumTests` | Exact. |
| D-TST-22 | Lyrics LYS vectors from `D-LYR-14` (BG/duet flags, times, words). | `LyricsParserTests` | Exact. |
| D-TST-23 | Sync JSON literal for empty listening snapshot and the sync request field order. | `MobileSyncTests` | Byte-level; drives Ed25519 signing input. |
| D-TST-24 | Plugin install keeps `.installation-id` across reinstall (`ids[0]==ids[1]`, `ids[2]==ids[3]`); versions `["1.0.0","2.3.4-beta.1",nil]`; homepage string preserved. | `LyricsPluginTests` | Portable. |
| D-TST-25 | Plugin HTTP test server asserts status 429 propagation, redirect counts, and query percent-encoding. | `PlainHTTPPluginClientTests` | Portable. |
| D-TST-26 | SQLite tests assert one migration row, pragmas, rollback on failure, corrupt-file non-reset, legacy directory move. | `SQLiteTests` | Portable (paths adapted). |
| D-TST-27 | Sync validation error text is exact (`daily_attempt[0] … more ended than attempts …`). | `MobileSyncTests` | Must be copied, not paraphrased. |

## Gaps for the Android parity plan

- No test asserts audible output, device sample-rate negotiation or real CoreAudio
  behavior; `NativeAudioStartupTests` only constructs the graph.
- No test covers macOS Keychain failure modes beyond the session-store abstraction.
- No test drives a real UI (no XCUITest target in `AirmedyTests`).
- Presentation layout/behavior is largely untested; the `MAY` items in `D-APP` cannot be
  proven by these tests.
- The 537 cases are the reference; the Android suite currently has different tests and
  must be extended where these behaviors are claimed.
