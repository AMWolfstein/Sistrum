# Sistrum Mobile Feature Catalog

This catalog documents the behavior, ownership, and verification of Sistrum on
Android. The app uses the Android library `sharedLogic` for domain rules and
owns its Compose UI, platform adapters, and lifecycle. For setup and quick
commands, see the [mobile README](../README.md).

## Feature index

| Page | Covers | Shared | Android |
| --- | --- | --- | --- |
| [Architecture](architecture/README.md) | Module boundaries, composition, and concurrency | [SharedLogic build](../sharedLogic/build.gradle.kts) | [AirmedyApplication](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/AirmedyApplication.kt) |
| [Build and release](build-and-release/README.md) | App identity, native dependencies, versioning, CI, and distribution | [Gradle settings](../settings.gradle.kts) | [App build](../androidApp/build.gradle.kts) |
| [App shell](app-shell/README.md) | Tab stacks, navigation chrome, themes, and reusable controls | — | [App](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt) |
| [Settings](settings/README.md) | Settings routes, preferences, plugins, and About | — | [SettingsContent](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/SettingsContent.kt) |
| [Library](library/README.md) | Home, browse, Search, sorting, entity detail, and Track Info | [Library models](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/domain/Library.kt) | [LibraryContent](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryContent.kt) |
| [Playlists](playlists/README.md) | Manual playlists, Favorites, smart playlists, and M3U8 | [Smart playlists](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/smart/SmartPlaylist.kt) | [LocalPlaylistRepository](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/LocalPlaylistRepository.kt) |
| [Playback](playback/README.md) | Queue, audio engines, transitions, EQ, normalization, and restore | [PlaybackQueue](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt) | [PlaybackService](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) |
| [Player UI](player-ui/README.md) | Mini player, fullscreen layouts, gestures, Queue, and Living artwork | [PlaybackQueue](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt) | [FullScreenPlayer](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayer.kt) |
| [Mood Radio](mood-radio/README.md) | Analysis eligibility, seed selection, and queue refill | [MoodRadio](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/mood/MoodRadio.kt) | [PlaybackService](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) |
| [Listening](listening/README.md) | Listening sessions, playback attempts, retention, and local history | [ListeningTracker](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/ListeningTracker.kt) | [LocalListeningRepository](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalListeningRepository.kt) |
| [Insight](insight/README.md) | Library and History metrics, filters, charts, and rankings | [ListeningTracker](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/ListeningTracker.kt) | [InsightViewModel](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/InsightViewModel.kt) |
| [Lyrics](lyrics/README.md) | Sources, Find Lyrics, parsing, timelines, and rendering | [PrepareLyrics](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PrepareLyrics.kt) | [LyricsLibraryService](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsLibraryService.kt) |
| [Lyrics plugins](lyrics-plugins/README.md) | Provider installation, ranking, and Lua runtime | [LyricsPluginService](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginService.kt) | [AndroidLyricsPlugins](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsPlugins.kt) |
| [Last.fm](lastfm/README.md) | Account authorization, Now Playing, scrobbling, and Favorites | [LastFmScrobbleTracker](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmScrobbleTracker.kt) | [LastFmService](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmService.kt) |
| [App updates](app-update/README.md) | Startup checks, release channel, and update notices | [CheckForAppUpdate](../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdate.kt) | [AppUpdateViewModel](../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdateViewModel.kt) |

## Feature capabilities

| Capability | Android |
| --- | --- |
| Navigation and appearance | Compose tab stacks and floating glass navigation. System, Light, Dark, and OLED themes, preset or custom accent, Reduce transparency. |
| Library and Search | Local folders through Storage Access Framework, Home, browse, sorting, entity details, and Room-backed Search. |
| Playlists | Manual playlist editing, membership reordering, covers, Favorites, pinning, M3U8 import/export, and rule-based smart playlists. |
| Playback | FFmpeg and AAudio. MediaSession, notification, widget, and resumption controls. Gapless playback, crossfade, equalizer, and volume normalization. |
| Fullscreen layout and output | Phone, Square, and Wide layouts. Living artwork background animation, optional vinyl artwork, and system output switcher. |
| Mood Radio | Seed and refill from eligible tracks in the local library with complete analysis features. |
| Listening and Insight | Room-backed local history and daily aggregates. Vico charts in Insight. |
| Lyrics and providers | Local lyrics, embedded lyrics, and Lua provider lyrics; shared timeline rendered by Compose and a Room provider cache. |
| Last.fm | Account linking, Now Playing, scrobbles, and love/unlove from the player's Favorites toggle. |
| Update notices | Production builds check the Android release channel. The dialog supports Markdown and images and opens the GitHub release page for manual download. |

## Catalog maintenance

- Read the owning page before changing a mobile feature. For navigation, themes, shared controls, screen layout, accessibility, or UI verification, start with App shell and the page for the affected screen.
- Update the owning page in the same change when behavior, business rules, invariants, ownership, setup, persistence, or lifecycle change.
- Keep pages in English and organize them by feature. Describe shared rules once, with a concrete example and links to the owning source. Record Android-specific behavior in the Android section.
- Keep setup and quick commands in the mobile README and record focused tests on the feature page. Verify local links and whitespace after documentation edits.
- Do not document removed features such as desktop sync, pairing, MQTT, QR pairing, or iOS targets as current behavior.

## Feature page template

Use the sections that apply to the feature.

```markdown
# <Feature>

Summarize the feature, its owner, and its scope. Link the main source files.

## Ownership and data flow

Trace the operation from the caller through the service and ports to the
adapters. List the owning components and link their source files.

## Shared contract

Document the common rules with concrete examples.

## Behavior

Describe observable actions, outcomes, and relevant failure cases.

## Android

Describe Android-specific behavior and ownership.

## Persistence and lifecycle

Describe storage, migration, cancellation, and cleanup where applicable.

## Invariants

List the guarantees that changes must preserve.

## Verification

List the focused Gradle suites and any required manual or device checks.
```
