# Dependencies and network surface (`D-DEP`)

Sources: `Package.swift`, `Packages/*/Package.swift`, `scripts/*`, `mobile/androidApp`,
`Airmedy/Infrastructure/**`, `docs/plugins/**`. Read-only inventory.

## Build and runtime dependencies

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DEP-01 | Swift tools 6.0; app/platform minimum macOS 13 (NativeSFB package declares macOS 14). | `Package.swift` (`swift-tools-version: 6.0`, `.macOS(.v13)`); `Packages/NativeSFB/Package.swift` | Informational; Android is Kotlin/Java, not Swift. |
| D-DEP-02 | Lua 5.4.7, SHA-256 `9fbf5e28ef86c69858f6d3d34eccc32e911c1a28b4120ff3e84aaa70cfbf1e30`, statically linked through NativeLua. | `scripts/fetch-lua.sh` | MUST for plugin compatibility. |
| D-DEP-03 | TagLib 2.3.2, fetched from `taglib.org`, compiled by SwiftPM with a C++ shim. | `scripts/fetch-taglib.sh`, `Packages/NativeTagLib` | MUST (same tag semantics). |
| D-DEP-04 | SFBAudioEngine 0.14.0 `.xcframework` with FLAC, mpg123, ogg, opus, vorbis, wavpack; macOS only. | `Packages/NativeSFB/README.md`, `scripts/setup-sfb.sh` | BLOCKED on Android; use Media3. |
| D-DEP-05 | FFmpeg 9.0.2 built statically from `ffmpeg.org/releases` for analysis. | `scripts/build-ffmpeg-darwin.sh` | MUST for analysis; an Android build script already exists. |
| D-DEP-06 | aubio 0.4.9 built from the PyPI source archive (GitHub tag archive lacks Waf), linked with FFTW3F. | `scripts/build-aubio-darwin.sh`, `build-fftw3-darwin.sh` | MUST; FFT backend affects tempo/onset results. |
| D-DEP-07 | FFmpeg/aubio/FFTW are linked statically into `NativeAnalysis`; no runtime `.dylib` dependency. | `scripts/build-analysis-deps.sh` | SHOULD for Android packaging. |
| D-DEP-08 | Crypto is CryptoKit Curve25519 (Ed25519 signing) + SHA-256; no third-party crypto library. | `CryptoKitSyncCrypto.swift` | Android: Ed25519 + SHA-256 with raw 32-byte keys. |
| D-DEP-09 | HTTP uses `URLSession` for HTTPS providers and a custom `NWConnection` HTTP/1.1 client for plain HTTP; there is no third-party HTTP stack. | `PlainHTTPPluginClient.swift`, `LyricsPluginHTTP` | Android: OkHttp with the same host/limit policy. |
| D-DEP-10 | MQTT is a narrow in-repo implementation (`MQTTSyncBroker`, 470 lines) of MQTT 3.1.1, not a general broker library. | `Infrastructure/MobileSync/MQTTSyncBroker.swift` | MUST if implementing the same LAN protocol; no cloud broker. |
| D-DEP-11 | ZIP handling uses system `zip`/`unzip` on macOS in tests; app-side extraction enforces its own limits. | `LyricsPluginArchive`, `PlaylistTests` | SHOULD; Android can use `ZipInputStream` + pre-checks. |
| D-DEP-12 | Logging is `os.Logger` + a custom rotating file writer; no third-party logging. | `AppLog`, `RotatingLogFile` | SHOULD. |
| D-DEP-13 | No analytics, crash-reporting, ads or telemetry SDK is linked. | repository dependency list | MUST for offline-first/privacy. |
| D-DEP-14 | Android toolchain observed for the parity target: NDK `30.0.16248370`, CMake `3.22.1`, ABI `arm64-v8a`, flavors `dev`/`prod`, `versionName 2.0.1`, `versionCode 15`. | `mobile/androidApp/build.gradle.kts` | Informational; not modified by this audit. |

## Network endpoints

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DEP-15 | Last.fm API: HTTPS, MD5-signed `api_sig` from sorted parameters + shared secret, session key from Keychain; service `<bundle>.lastfm.cli` (`.dev` for DEBUG, `.test` for test hosts). | `LastFmHTTPClient`, `KeychainLastFmSessionStore` | MUST if scrobbling is kept. |
| D-DEP-16 | MusicBrainz API: HTTPS with a shared request pool and SQLite response cache; creating the service performs no request. | `MusicBrainzService`, `MusicBrainzHTTPClient`, `SQLiteMusicBrainzCache` | MUST; respect rate limits and cache. |
| D-DEP-17 | Lyrics plugin `lrclib` talks only to `lrclib.net`. | `plugins/LyricsPlugins.bundle/lrclib/plugin.json` | MUST for bundled provider. |
| D-DEP-18 | Lyrics plugin `lrc-red` talks only to `lrc.red`. | `plugins/LyricsPlugins.bundle/lrc-red/plugin.json` | MUST for bundled provider. |
| D-DEP-19 | Wikimedia artwork provider talks to `www.wikidata.org`, `commons.wikimedia.org`; image bytes only from `upload.wikimedia.org` and `thumb.wikimedia.org`. | `plugins/ArtistArtworkPlugins.bundle/wikimedia/plugin.json` | MUST. |
| D-DEP-20 | LAN sync serves plain HTTP on an ephemeral port: `/mobile-sync/v1/plans/<id>/manifest` and `/mobile-sync/v1/reconciliations/<id>/{playlist-mutations,playlist-artwork,listening}`. | `MobileLibrarySyncService`, `MobileSyncProtocol` | MUST for wire compatibility. |
| D-DEP-21 | Discovery advertises Bonjour service `_airmedy-pair._tcp` (TXT version 2) and an `airmedy://pair/v2` QR/URI. | `PairingProtocol`, `LocalNetwork` | MUST for pairing UX; Android uses NSD/mDNS. |
| D-DEP-22 | No other hosts are contacted. A plugin can only reach its manifest's `allowed_hosts`; redirects are limited to 4 GETs and must stay within policy. | `LyricsPluginHTTP`, `docs/plugins/plugin.md` | MUST. Audit host list before shipping. |

## Permissions and entitlements (macOS reference)

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DEP-23 | App sandbox with user-selected file read/write, security-scoped bookmarks for library folders. | Xcode project entitlements / `NativeLibraryFiles` | Android: SAF tree URIs + persisted permission. |
| D-DEP-24 | Outgoing network client and incoming network server (LAN sync), local network usage description. | `NWSyncHTTPServer`, `LocalNetwork` | Android: INTERNET + nearby/LAN permissions as required by OS version. |
| D-DEP-25 | Keychain access for Last.fm session and pairing keys. | `KeychainLastFmSessionStore`, `KeychainPairingKeyStore` | Android: EncryptedSharedPreferences/Keystore. |
| D-DEP-26 | User notifications for track changes. | `MacTrackNotifier` | Android 13+ POST_NOTIFICATIONS. |
| D-DEP-27 | No microphone, camera, contacts, location or background-location permission. | entitlements | MUST keep Android manifest minimal. |

## Version pinning risks

- FFmpeg 9.0.2 is recent; Android Media3's FFmpeg extension may lag. Analysis parity must
  be tested with the same decoder where feature numbers matter.
- aubio 0.4.9 + FFTW3F is load-bearing for tempo/onset variance; substituting a Java DSP
  library will change mood results.
- TagLib 2.3.2 writes specific aliases; Android tag writers must reproduce the
  alias-purge behavior (`D-LIB-22`), not just the visible fields.
- Lua 5.4.7 semantics (integer/float split, `string.format`, pattern matching) are
  observable in plugin results; Lua 5.1/5.3 will break bundled providers.
