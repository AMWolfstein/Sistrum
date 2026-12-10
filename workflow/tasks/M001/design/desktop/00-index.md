# M001 Desktop Reference Audit — Airmedy (macOS)

Read-only behavioral audit of the macOS application used as the parity reference for the
Android-only, offline-first player. This is a design input, not an implementation plan and
not a port. Android code is out of scope.

- Reference baseline: commit `e03ae81`, branch `rebase`.
- Mandatory rules: `workflow/REFERENCE_LOCK.md` (read in full before this audit).
- Written output: this directory only.
- No source file outside this directory was modified.

## Method

Every file below was read directly from the repository, not inferred from the code graph.
The CGC graph under `workflow/runtime/codegraph/cgc/` was used only as a cross-check
(file coverage, call edges), never as the primary evidence.

Read in full:

- `Airmedy/Domain` — 26 files, 2,695 lines.
- `Airmedy/Application` — 30 files, 7,121 lines.
- `Airmedy/Infrastructure` — 84 files, 11,202 lines.
- `Airmedy/App` — 2 files, 554 lines.
- `Airmedy/AirmedyApp.swift` — 245 lines.
- `Packages` — NativeLua, NativeTagLib, NativeSFB, NativeAnalysis (1,580 lines).
- `plugins/` — all bundled Lua provider bundles and manifests (415 lines).
- `docs/plugins/` — plugin authoring contracts (269 lines).
- `catalog/` — all 19 product-level pages (3,391 lines).
- `AirmedyTests` — 51 files, 15,464 lines (names, fixtures and expected literals extracted
  per test; large files read selectively).
- `scripts/` — pinned native dependency builds.

Not read (explicitly out of the mandated list):

- `Airmedy/Presentation` — 143 files of SwiftUI/AppKit views. UI layout parity therefore
  cannot be claimed from this audit. The audit records the data contracts the views
  consume (snapshots, settings, commands) but not pixel/layout parity. See `APP` and
  `LNX` for the consequence.

## Stable IDs

`D-<AREA>-<NN>`. IDs are stable for the M001 design set; later audits may append but must
not renumber. One row per distinct feature, rule, constant or failure behavior.

| Area | Prefix | File |
| --- | --- | --- |
| Domain model and policies | `DOM` | `01-domain-model.md` |
| Library import and metadata | `LIB` | `02-library-and-metadata.md` |
| Playback queue and transport | `PLAY` | `03-playback.md` |
| Audio engine and DSP | `AUD` | `04-audio-engine.md` |
| Analysis and mood | `ANL` | `05-analysis.md` |
| Artwork and palette | `ART` | `06-artwork.md` |
| Lyrics parsing and timeline | `LYR` | `07-lyrics.md` |
| Lyrics plugins (Lua) | `LPL` | `08-lyrics-plugins.md` |
| Playlists and smart rules | `PLN` | `09-playlists.md` |
| Search | `SRC` | `10-search.md` |
| Listening and analytics | `LST` | `11-listening-and-analytics.md` |
| Settings, database, migrations | `DB` | `12-settings-and-database.md` |
| Sync, pairing, remote control | `SYN` | `13-sync-and-pairing.md` |
| App shell and lifecycle | `APP` | `14-app-shell.md` |
| Native packages and third-party | `NTV` | `15-native-packages.md` |
| Tests and fixtures | `TST` | `16-tests-and-fixtures.md` |
| Dependencies and network surface | `DEP` | `17-dependencies-and-network.md` |
| Linux verifiability | `LNX` | `18-linux-verification.md` |

Totals (counted from the table rows, not from cross-references):

| Area | IDs | Count |
| --- | --- | --- |
| DOM | D-DOM-01…33 | 33 |
| LIB | D-LIB-01…34 | 34 |
| PLAY | D-PLAY-01…35 | 35 |
| AUD | D-AUD-01…23 | 23 |
| ANL | D-ANL-01…21 | 21 |
| ART | D-ART-01…24 | 24 |
| LYR | D-LYR-01…30 | 30 |
| LPL | D-LPL-01…28 | 28 |
| PLN | D-PLN-01…28 | 28 |
| SRC | D-SRC-01…14 | 14 |
| LST | D-LST-01…23 | 23 |
| DB | D-DB-01…35 | 35 |
| SYN | D-SYN-01…36 | 36 |
| APP | D-APP-01…21 | 21 |
| NTV | D-NTV-01…15 | 15 |
| TST | D-TST-01…27 | 27 |
| DEP | D-DEP-01…27 | 27 |
| LNX | D-LNX-01…28 | 28 |
| **Total** | | **482** |

No ID is duplicated across files, and every referenced ID has a row.

## Reading the audit

Each row has the shape:

`ID | Behavior/contract | Evidence | Parity note`

- **Behavior/contract** states what the macOS app does, with exact values where the
  value is part of observable behavior (constants, formulas, limits, error text, wire
  JSON).
- **Evidence** is a repo-relative path plus symbol. Line numbers are omitted on purpose:
  they drift, symbols do not.
- **Parity note** marks `MUST`, `SHOULD`, `MAY`, or `BLOCKED` and any platform caveat.

`MUST` means Android parity requires the same observable result. `SHOULD` means the result
is user-visible but the implementation may differ. `MAY` means desktop-only detail that
Android can omit. `BLOCKED` means the behavior cannot be executed on Linux and needs the
native harness or a documented exception.

## What is desktop-specific

These are recorded so they are not mistaken for parity requirements:

- SwiftUI/AppKit window, tray, mini-player, menus and keyboard shortcuts.
- AVFoundation/CoreAudio/SFBAudioEngine playback and macOS media keys, Now Playing,
  sleep inhibition.
- Keychain (Last.fm session, pairing keys), `UserDefaults`, `NSBookmark` folder access.
- Bonjour `NWBrowser`/`NWListener` discovery and MQTT transport as implemented with
  `Network.framework`.
- macOS log subsystem, `/usr/bin/security`, ZIP extraction via `/usr/bin/unzip`.

The Android equivalent must reproduce the *contract* (formats, ordering, limits, wire
protocol, persisted state), not these APIs.

## Verification status

- Host tests (Swift) exist and encode most expected values; they are the primary fixture
  source for `TST`.
- Android host tests pass (sharedLogic 110/110, Android app 328/328 per flavor) but are
  not proof of desktop parity.
- 285 device tests could not be executed: no attached device and no emulator binary.
- macOS-only code paths cannot run on this Linux host. `LNX` lists, per area, what a
  native Linux harness can prove (FFmpeg/aubio/FFTW, Lua, SQLite, ZIP, HTTP, M3U8,
  LexoRank, parsers) and what cannot (CoreAudio, Keychain, AppKit).
