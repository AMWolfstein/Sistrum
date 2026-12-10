# M001 reference lock

## Pinned original

| Item | Value |
| --- | --- |
| Upstream | `misa198/airmedy`, version 2.1.1, upstream commit `d53d767` |
| Imported as | `b04fc9a` (`chore: import Airmedy 2.1.1`) |
| M001 baseline | `e03ae81` (adds only the workflow) |
| Desktop reference (read-only) | `Airmedy/`, `AirmedyTests/`, `AirmedyUITests/`, `Packages/`, `catalog/` |
| Android starting point | `mobile/androidApp`, `mobile/sharedLogic`, `mobile/NativeLua`, `plugins/` |
| Frozen reference | `mobile/iosApp` |

The original source is the contract. The audit documents below point into it; when an audit and the
source disagree, the source wins and the correction is listed here.

## Where each part of the contract is recorded

Each document lists behaviors with exact upstream paths, symbols, formulas, constants, defaults,
errors and tests.

| Area | Document | Rows |
| --- | --- | --- |
| Domain types and policies | [01-domain-model](design/desktop/01-domain-model.md) | `D-DOM` |
| Library import and metadata | [02-library-and-metadata](design/desktop/02-library-and-metadata.md) | `D-LIB` |
| Queue and transport | [03-playback](design/desktop/03-playback.md) | `D-PLAY` |
| Audio engine and DSP | [04-audio-engine](design/desktop/04-audio-engine.md) | `D-AUD` |
| Analysis and mood | [05-analysis](design/desktop/05-analysis.md) | `D-ANL` |
| Artwork and palette | [06-artwork](design/desktop/06-artwork.md) | `D-ART` |
| Lyrics | [07-lyrics](design/desktop/07-lyrics.md) | `D-LYR` |
| Lua plugins | [08-lyrics-plugins](design/desktop/08-lyrics-plugins.md) | `D-LPL` |
| Playlists | [09-playlists](design/desktop/09-playlists.md) | `D-PLN` |
| Search | [10-search](design/desktop/10-search.md) | `D-SRC` |
| Listening, analytics, Last.fm | [11-listening-and-analytics](design/desktop/11-listening-and-analytics.md) | `D-LST` |
| Settings, database, logging | [12-settings-and-database](design/desktop/12-settings-and-database.md) | `D-DB` |
| Sync and pairing (to be replaced) | [13-sync-and-pairing](design/desktop/13-sync-and-pairing.md) | `D-SYN` |
| App shell | [14-app-shell](design/desktop/14-app-shell.md) | `D-APP` |
| Native packages | [15-native-packages](design/desktop/15-native-packages.md) | `D-NTV` |
| Original tests and fixtures | [16-tests-and-fixtures](design/desktop/16-tests-and-fixtures.md) | `D-TST` |
| Dependencies and network hosts | [17-dependencies-and-network](design/desktop/17-dependencies-and-network.md) | `D-DEP` |
| What can be verified on Linux | [18-linux-verification](design/desktop/18-linux-verification.md) | `D-LNX` |
| Desktop screens and actions | [01-ui-inventory-desktop](design/android/01-ui-inventory-desktop.md) | `U-*` |
| Android today and its gaps | [02-android-current-state](design/android/02-android-current-state.md) | `A-*`, `G-*` |
| Platform differences | [03-platform-differences](design/android/03-platform-differences.md) | `D-NN` |

[PARITY.md](PARITY.md) assigns every row (616) to one task. [PLAN.md](PLAN.md) orders the tasks.

### Audit limits

Some large desktop test suites and a few large visual files were searched, not read line by line.
Every task starts by reading, in full, the upstream files and test files its rows cite. A behavior
found there that has no row is ported in that task and recorded as a `note:` on the nearest row.
Later corrections go to `mobile/parity/corrections.md`; this file is locked at planning.

## Corrections to the audits

| Rows | Audit says | Source says (this wins) |
| --- | --- | --- |
| `D-PLAY-29`, `D-PLAY-30`, `D-LIB-15` | Gain and peak come from ReplayGain tags; album gain needs a continuous album run | No ReplayGain tag is read anywhere. `Domain/Playback/Normalization.swift` uses analyzed integrated loudness (LUFS) and true peak: `gain = target - loudness`; with prevent-clip `gain = min(gain, -truePeak)`; album mode uses the album average only when the **next** track has the same non-nil album ID; no metrics or a non-finite result gives 0. Metrics come from `SQLitePlayback.gainMetrics`. |
| `D-NTV-06`, `D-AUD-01`, `D-AUD-13`, `D-DEP-04` | Replace the engine with Media3 or ExoPlayer | The user requires FFmpeg. The existing FFmpeg + AAudio engine stays and is extended. |
| `D-LST-22`, `D-LST-24` | Offline scrobbles are durable and retried | In-memory queue of 64 only; favorite changes send love or unlove. Rows rewritten from `LastFmService`. |
| `D-PLAY-01` | Queue holds 1000 | 1000 is the default; choices are 100, 500, 1000, 2000, 3000. |
| `D-05`, `U-SHELL-09` | System-wide shortcuts | The desktop shortcuts are window-local, so they are ported. |
| `G-22` | Columns, sort, widths | Column order is also changed by dragging headers and is persisted. |
| `D-LIB-04` | Identity from the path | Keep the exact `LibraryIdentity` hash. The Android input is the canonical storage path described below. |

## Libraries and versions

| Library | Version | Use | Rule |
| --- | --- | --- | --- |
| FFmpeg | 9.0.2 | Decode, playback, analysis | Keep. Existing `scripts/build-ffmpeg-android.sh`; analysis filters are enabled, not substituted. |
| aubio | 0.4.9 | Tempo and onsets | Build for NDK and for the host harness, linked to FFTW3F. |
| FFTW (single precision) | 3.3.11 | aubio FFT backend | Same as desktop. |
| TagLib | 2.3.2 | Tag read and write | Same shim semantics as `Packages/NativeTagLib`. |
| Lua | 5.4.7 | Plugins | Same limits and sandbox as `Packages/NativeLua`. |
| Compose, Room, OkHttp | repository versions | UI, storage, HTTP | Keep Kotlin Compose. |

Download pins and SHA-256 values come from the original `scripts/fetch-*.sh` and
`scripts/build-*.sh`. Licenses and notices (`LICENSE`, `NOTICES`, library license files) are kept,
and every newly linked library is added to the notices shipped in the app. The project is licensed
GPL-3.0 (`LICENSE`), which is compatible with linking GPL aubio and FFTW.

## Reference fixtures and provenance

| Fixture | Source | Provenance |
| --- | --- | --- |
| `AirmedyTests/LibraryFixtures.bundle/*` | Pinned original, listed in `checks.json` as immutable | Described by its own `README.md`. Android tests read these files in place; cleanup keeps them. |
| Analyzer outputs (T001) | Unmodified `Packages/NativeAnalysis` C sources built on Linux with the pinned FFmpeg, aubio, FFTW | Committed under `mobile/androidApp/src/test/resources/parity/analysis/` with versions, compiler, flags and input hashes. |
| Tag read outputs (T001) | Unmodified `Packages/NativeTagLib` C++ shim built on Linux with TagLib 2.3.2 | `.../parity/tags/`, same provenance record. |
| Behavior vectors (T001) | String and number literals of the original XCTest files (queue, LexoRank, M3U8, mood, palette, lyrics, timeline), extracted by `tools/gate.py init-vectors` | `.../parity/vectors/`, keyed by source test file and method. |
| Analyzer signals (T001) | Nine fixed signals from `tools/signals.py` | Outputs in `.../parity/analysis/signal-<name>.json`. |

Swift cannot run on this Linux host. Pure Swift logic is therefore verified against the literal
values asserted by the original tests and against the source formulas. A Swift behavior with neither
is verified by a test derived from the source and marked `note: source-derived` in
`mobile/parity/status.tsv`. It is
never reported as executed against the original.

Expected values are never produced by the Android port. A committed fixture is never rewritten
(the gate enforces this through the append-only manifest `mobile/parity/golden.sha256`).
After cleanup, original sources and tests are read from the pinned commit with `git show e03ae81:<path>`.

## Tolerances (fixed before porting)

| Quantity | Tolerance |
| --- | --- |
| Text, integers, ordering, enum values, file bytes, ranks, IDs | Exact |
| Pure arithmetic (percentiles, mood, gain, palette math) | Absolute 1e-9 |
| Analyzer floats, host build against the host reference | Relative 1e-6 |
| Loudness, loudness range, true peak, on an arm64 device | Absolute 0.1 dB / LU |
| Other analyzer floats on an arm64 device | Relative 1e-3 |
| Tempo on an arm64 device | Absolute 0.5 BPM |
| Playback position and crossfade timing on a device | 50 ms |

## Android differences

Approved by the user on 2026-12-10:

| Desktop | Android |
| --- | --- |
| Menu-bar item, tray panel and live sound-bar animation | Media notification and lock-screen controls **plus a home-screen player widget**. The animation is dropped. |
| Start at login | Dropped. |
| Movable always-on-top mini window | In-app mini player. |
| System-wide keyboard shortcuts (none exist: the desktop keys are window-local) | The desktop keys are ported to hardware keyboards; headset and media buttons also work. |
| Show in Finder | File details plus open or share. |
| Automatic self-update | Update notice plus manual download. |
| Menu-bar icon style (menu or pill) and pill color theme | Dropped. The widget keeps its own on/off and theme settings. |
| Exact background rescan every 15, 30 or 60 minutes | Exact while the app is open; in the background Android may run a scan late to save battery. |

Required by the request itself: desktop sync, pairing and remote control are replaced by local
Android implementations; FFmpeg stays.

Necessary platform forms (same behavior, Android mechanism):

- **Folders:** Storage Access Framework tree grants replace bookmarks. The canonical path
  (`/storage/<volume>/...`) derived from the granted document is used for identity, containment,
  M3U8 entries and sidecar lookup.
- **Scan interval:** the same five choices in settings (`15m`, `30m`, `1h`, `launch`, `manual`);
  the domain also accepts `15s`, which the desktop UI does not offer. While the app process is
  alive timers are exact. In the background Android schedules periodic work (15 minutes at least)
  and may delay it to save battery (approved above).
- **Menu-bar settings:** "show menu-bar icon" becomes a widget on/off switch and "panel theme" the
  widget theme. "Mode" and "pill theme" are dropped (approved above); the media notification is drawn by Android and cannot be turned off during playback.
- **Listening source filter:** All, This device, and any other source found in migrated history.
- **Long analysis and scans:** run in a foreground service with progress and cancel. Worker setting,
  defaults and results are unchanged.
- **Secrets:** Android Keystore replaces the Keychain.
- **Layout:** phone navigation, long-press menus and bottom sheets replace sidebar, hover and
  right-click. Every desktop action stays reachable.
- **Database file:** app-private storage; dev and prod stay separate applications.

Any other difference that would change behavior needs the user's approval before it is implemented.

## Baseline issues recorded, not fixed in M001

- CGC regression suite 59/60: `workflow/codegraph/test_cgc_adapter.py:484` still expects a `.work/`
  cache path.
- Android instrumentation: 285 test annotations, APKs assemble, never executed on a device. First
  full execution is T022, before any sync code is removed (earlier if a phone is connected).
- Host unit tests need the Lua JNI library; the gate builds it into `mobile/build/host-jni`.
- Four `.kts` files have no CGC graph nodes.

Verified baseline: dev and prod debug APKs build; sharedLogic 110/110; Android unit 328/328 per
flavor.
