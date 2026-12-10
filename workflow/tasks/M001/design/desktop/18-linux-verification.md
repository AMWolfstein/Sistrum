# Linux verification (`D-LNX`)

Purpose: state exactly which desktop contracts can be proven on this Linux host, with
which fixtures/harness, and which cannot be proven without macOS. This audit ran on
Linux; it did not modify source or execute any macOS-only path.

## Environment and what was actually run for M001 baseline

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LNX-01 | Android debug build succeeded: `:androidApp:assembleDebug` (11 m 49 s) after installing `fonttools`+`brotli` in `.work/font-python` and adding `python3=…/bin/python3` to untracked `mobile/local.properties`. | baseline build log | Environment fact; not a desktop-parity proof. |
| D-LNX-02 | Host tests pass: sharedLogic 110/110, Android app 328/328 per flavor. | baseline test logs | Android-side only. |
| D-LNX-03 | 285 instrumented tests / 56 `androidTest` files were **not** executed: `adb devices` empty, no emulator binary. | `adb devices` | Verification blocker; see `D-LNX-22`. |
| D-LNX-04 | CGC graph is healthy: SQLite `integrity_check`/`quick_check` ok, `foreign_key_check` 0 rows, 54,406 nodes, 7,406 Function, 972 Class, 15,258 CALLS, 49,336 CONTAINS. Coverage Swift 481/481, `.kt` 345/345, C/C++ 13/13, Lua 3/3, `.kts` 0/4. | `workflow/runtime/codegraph/cgc/` | Used only as cross-check, not evidence. |
| D-LNX-05 | CGC self-check is 59/60: one legacy assertion about a `.work/` path fails. It does not affect source coverage claims. | CGC run output | Known limitation. |
| D-LNX-06 | Swift cannot be compiled/run on this Linux host: SwiftUI, AppKit, AVFoundation, CoreAudio, Security/Keychain and CryptoKit are unavailable. | toolchain check | BLOCKED for direct execution. |
| D-LNX-07 | The repository's macOS tests are XCTest targets linked against the app; they cannot be built with the Linux Swift toolchain as-is. | `AirmedyTests` imports `@testable import Airmedy` | BLOCKED; port selected cases to a native harness. |

## Provable on Linux

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LNX-08 | LexoRank vectors (all values in `D-DOM-18`) are pure string math and can be re-implemented/verified on Linux. | `Domain/Playlists/LexoRank.swift` | PROVABLE. |
| D-LNX-09 | Queue algorithm vectors (`D-PLAY-03…09`) are pure Swift value semantics; transliterate to a small harness or Kotlin tests. | `PlaybackQueue.swift` | PROVABLE by re-implementation, not by running the Swift type. |
| D-LNX-10 | Lyrics parsers (LRC/TTML/LYS/YRC/QRC/LYL/plain) are pure text → model; fixtures and expected timings from `LyricsParserTests` can run in a Kotlin/Java harness. | `Infrastructure/Lyrics/*`, `LyricsParserTests` | PROVABLE. TTML is the highest-effort case. |
| D-LNX-11 | Mood math (`D-ANL-10…15`) is pure floating-point and can be checked against the asserted vectors. | `AnalysisMood.swift`, `AnalysisTests` | PROVABLE. Watch Double vs float rounding; desktop uses Double. |
| D-LNX-12 | Palette math (`D-ART-07…11`) is pure image math; fixtures plus expected hex/count vectors can be checked. | `ArtworkPalette.swift`, `ArtworkPaletteTests` | PROVABLE if k-means seeding/iteration order is matched. |
| D-LNX-13 | SQLite schema/migrations: SQL text is portable; `integrity_check`, FK enforcement, rollback, `application_id`, pragmas can be exercised with the system `sqlite3` or a test harness. | `Infrastructure/SQLite/Migrations` | PROVABLE (paths/legacy move adapted). |
| D-LNX-14 | Search folding/tokenization/phrase ranking can be re-implemented and checked with the `SearchTests` fixtures (`Bohemian`, `Queen`, `more than`). | `SQLiteSearch`, `SearchTests` | PROVABLE. |
| D-LNX-15 | M3U8 export/import byte format (`D-PLN-17…22`) is pure file I/O; fixtures can be generated locally. | `NativePlaylistFiles`, `PlaylistTests` | PROVABLE. |
| D-LNX-16 | Plugin archive validation and sandbox policy can be tested with local ZIPs and a Lua 5.4.7 build (pinned hash) on Linux. | `LyricsPluginArchive`, `Packages/NativeLua` | PROVABLE; Lua and ZIP tooling are available cross-platform. |
| D-LNX-17 | Plugin HTTP client behavior (limits, redirects, header allowlist, 429) can be tested with a local HTTP server; `PlainHTTPPluginClientTests` already uses a loopback server. | `PlainHTTPPluginClient`, tests | PROVABLE. |
| D-LNX-18 | Sync wire JSON, field order, Ed25519 signatures, nonce/timestamp rules and payload limits are pure data/crypto and can be checked against `MobileSyncTests` literals. | `MobileSyncProtocol`, `CryptoKitSyncCrypto` | PROVABLE with an Ed25519 library (e.g. libsodium/OpenSSL). |
| D-LNX-19 | FFmpeg 9.0.2 + aubio 0.4.9 + FFTW3F can be built on Linux from the pinned sources; `NativeAnalysis` feature numbers can be compared on the committed fixtures. | `scripts/build-*-darwin.sh`, `Packages/NativeAnalysis` | PROVABLE with a Linux port of the bridge (the C sources are portable; CoreAudio is not involved). This is the only way to prove analysis numbers without macOS. |
| D-LNX-20 | Codec/tag behavior can be partially proven with FFmpeg/`ffprobe`/TagLib on Linux, but TagLib write semantics (alias purge, artwork round-trip) need the same TagLib 2.3.2 build. | `TagLibMetadataWriter` | PARTIAL. |
| D-LNX-21 | Log rotation math (10 MiB, 7 days, gzip) is portable; `RotatingLogFileTests` logic can be re-run. | `RotatingLogFile` | PROVABLE. |

## Not provable without macOS

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LNX-22 | CoreAudio/SFBAudioEngine decoding, device format negotiation, real crossfade/EQ/stereo-width output, spectrum metering. | `Infrastructure/Audio/*` | BLOCKED. Android must be verified on a device/emulator with its own engine. |
| D-LNX-23 | AppKit/SwiftUI window, tray, mini player, menus, keyboard shortcuts, fullscreen routing. | `Airmedy/Presentation`, `AirmedyApp` | BLOCKED. Layout parity is `MAY` and unproven. |
| D-LNX-24 | Keychain storage, `NSBookmark` security-scoped folders, `UNUserNotificationCenter`, media keys/Now Playing, sleep inhibition. | `Infrastructure/Keychain`, `App`, audio macOS files | BLOCKED. Android analogues must be verified separately. |
| D-LNX-25 | macOS `os.Logger` subsystem behavior and `/usr/bin/security`-backed Keychain item. | `AppLog`, `SystemKeychainItem` | BLOCKED (portable logger tests are possible, platform binding is not). |
| D-LNX-26 | Bonjour `NWBrowser`/`NWListener` discovery and `Network.framework` HTTP server behavior on a real LAN. | `LocalNetwork`, `NWSyncHTTPServer` | BLOCKED; protocol logic is provable (`D-LNX-18`), transport behavior is not. |
| D-LNX-27 | Last.fm/MusicBrainz live API behavior (network access, rate limits, auth) — only request construction/signature logic is provable offline. | `LastFmHTTPClient`, `MusicBrainzHTTPClient` | PARTIAL. Do not depend on live calls for CI. |
| D-LNX-28 | System `zip`/`unzip` behavior used by macOS tests; on Linux the tool exists but archive byte output may differ. | `PlaylistTests` | PARTIAL; assert semantic content, not archive bytes. |

## Harness recommendation (read-only conclusion, no implementation here)

1. **Pure-logic conformance harness** (Kotlin/JVM): LexoRank, queue, search fold/rank,
   mood math, palette math, M3U8, wire JSON, sync validation, lyric parsers. Feed the
   exact vectors in `16-tests-and-fixtures.md`.
2. **Native audio harness** (Linux, C/C++ or Kotlin/JNI): build FFmpeg 9.0.2 + aubio
   0.4.9 + FFTW3F, port the `NativeAnalysis` bridge, run the committed fixtures and
   compare all seven features. This is the strongest available proof for `ANL`.
3. **SQLite harness**: run the migration DDL in order, then assert schema version,
   `application_id`, FK/unique behavior, rollback, and the “unmarked DB rejected” rule.
4. **Plugin harness**: Lua 5.4.7 from the pinned archive, local HTTP server, ZIP corpus
   (valid, oversized, traversal, symlink, encrypted, ZIP64), assert accept/reject and
   host allowlist.
5. **Android instrumented tests** remain required for decoder/MediaSession/SAF/notification
   behavior; they cannot substitute for macOS CoreAudio proof, and vice versa.

## Blocker summary

- No device/emulator: 285 Android instrumented tests unexecuted.
- No macOS: all AppKit/CoreAudio/Keychain paths are reference-only.
- Swift Linux toolchain cannot build the app or its XCTest targets.
- Analysis and TagLib write parity require native harnesses built from the pinned sources.
- UI/layout parity is out of this audit's scope (`Presentation` not read).
