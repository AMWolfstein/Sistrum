# M001 design: target architecture

Android becomes the only authority for files, library, playback, analysis, playlists, settings and
plugins. The desktop layering is mirrored so each Swift unit has one Kotlin home.

```mermaid
flowchart LR
  SAF[Granted folders] --> Scan[Scanner]
  Scan --> Tags[TagLib JNI]
  Scan --> DB[(Room: local library)]
  DB --> Services[Application services]
  Analysis[FFmpeg + aubio JNI] --> DB
  Plugins[Lua 5.4 sandbox] --> Services
  Services --> UI[Compose screens]
  Services --> Player[Playback service]
  Player --> Engine[FFmpeg + AAudio]
  Player --> System[MediaSession, notification, widget]
```

| Desktop layer | Android home | Content |
| --- | --- | --- |
| `Domain/*` | `mobile/sharedLogic/src/commonMain` | Pure Kotlin: policies, queue, ranks, parsers, formulas. No Android types. |
| `Application/*` | `mobile/androidApp/.../<area>` | Services with injected repositories, clock and dispatcher. |
| `Infrastructure/SQLite` | Room database | One database object; typed DAOs per area. |
| `Infrastructure/Library`, `Metadata` | `library/` + `cpp/` TagLib JNI | SAF access, scan, tags, artwork cache. |
| `Infrastructure/Audio` | `player/` + `cpp/ffmpeg_player.cpp` | Existing engine, extended. |
| `Packages/NativeAnalysis` | `mobile/NativeAnalysis` | Byte-identical copy of the C sources, built for NDK and host. |
| `Presentation/*` | `ui/` | Compose. UI work follows the functional parity of its area. |

## Rules

- One process-wide playback owner (existing service). No per-screen players.
- All persisted enum strings, setting keys and JSON shapes match the desktop.
- Native code that parses files runs off the main thread and reports errors, never crashes the app.
- Network use is limited to Last.fm, MusicBrainz, update check and the `allowed_hosts` of enabled
  plugins. Everything else works offline.
- The sync code stays working until T021 replaces it, so the app is usable after every task.

## Database strategy

The current Room database `library-sync.db` (version 13) mirrors the desktop. M001 adds a local
authoritative schema by forward Room migrations that keep existing rows. T003 creates the local
tables; area tasks add their own migrations. T021 converts previously synced tracks, favorites,
playlists, listening history and lyrics into local data, then drops sync tables. No destructive
migration fallback is allowed; a database that cannot open is reported, never reset.

## Folder access

Persisted tree URI grants. Canonical path is derived from the `externalstorage` document ID
(`primary:` or volume UUID). Files are opened through `ContentResolver` file descriptors, handed to
TagLib and FFmpeg as descriptors. A revoked or unmounted folder marks tracks unavailable and never
deletes them (`D-LIB-09`).
