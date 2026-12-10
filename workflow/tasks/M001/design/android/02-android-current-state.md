# Android current state and gap list

Audited tree: `mobile/` at baseline `e03ae81`. Version `2.0.1` (`versionCode 15`),
namespace `me.misa198.airmedy`, min SDK 31, compile/target SDK 37.1/37, Kotlin
2.4.21, Compose Multiplatform 1.13.0, Room 2.8.5, FFmpeg 9.0.2, NDK
`30.0.16248370`.

Scope: Android UI, `sharedLogic`, NativeLua integration, Room schema and
migrations, sync/pairing dependencies, existing tests. Domain/Application/
Infrastructure of the macOS app is Thoth's audit.

## Snapshot

| Item | Value |
| --- | --- |
| Kotlin source (androidApp main + sharedLogic commonMain) | 194 files, 34,148 lines |
| UI destinations | Home, Insight, Library, Settings (independent per-destination stacks) |
| Library screens | 6 entity browsers + details + search + playlists + playlist detail |
| Playback | Local FFmpeg 9.0.2 decoder + AAudio, queue/crossfade/EQ/normalization, MediaSession, background service |
| Persistence | One Room DB `library-sync.db`, version 13, 14 entities, migrations 2→13 |
| Local file model | Only files pulled by desktop sync into app storage; no SAF/MediaStore scanning |
| Metadata | Parsed from desktop manifest JSON, not read from audio tags |
| Analysis | Consumed from synced `analysis` documents; not computed on device |
| Tests in tree | 146 files, 723 `@Test` annotations (285 androidTest, 328 app unit, 110 sharedLogic) |
| Verified baseline | sharedLogic 110/110, Android 328/328 per flavor; 285 device cases not executed; CGC 59/60 (legacy path assertion) |

## A-SHELL — application shell and screens

Status legend: **local** = works without desktop; **sync** = needs a synced
library snapshot; **partial** = present but limited or coupled; **none** =
absent.

| ID | Surface / symbols | Status | Current behavior and limits |
| --- | --- | --- | --- |
| A-SHELL-01 | `App.kt` (`App`), `MainActivity.kt`, `MainViewModel.kt` (`AppUiState`, `AppIntent`), `AppDestination.kt` | local | Four destinations with independent back stacks; floating bottom navigation; theme/reduce-transparency; page state invalidation on pop; mini player + fullscreen overlay; update dialog. |
| A-SHELL-02 | `ui/navigation/AppDestinationContent.kt`, `NavigationChrome.kt`, `StackPageLayout.kt`, `AppNavigationMetadata.kt` | local | Page routing for Library/Settings stacks; shared large-title header with blur; back handling; per-page list state. |
| A-SHELL-03 | `ui/components/HomeContent.kt`, `ui/screens/LibraryTracksViewModel.kt` (`HomeUiState`) | sync | Greeting; Keep Listening (last-listened), Most Played (play count), Forgotten (lowest play count/updated). Empty state says "No synced music yet". No Overview/Analytics switch inside Home (Insight is a separate destination). |
| A-SHELL-04 | `ui/screens/InsightContent.kt`, `InsightViewModel.kt`, `InsightCharts.kt`, `InsightComponents.kt` | sync/partial | Library metrics (size, albums, artists, playlists, growth, audio quality) and listening history (total time/plays/change, streak, genres, outcomes, average session, top artists/tracks), 7D/30D/All, device filter. Library side needs synced metadata; listening side uses local history plus imported desktop history. |
| A-SHELL-05 | `ui/screens/LibraryContent.kt` | sync | Plain list of Search, Artists, Albums, Tracks, Genres, Composers, Playlists; Recently Added grid from `createdAt`. Empty state says "Start Sync on your connected desktop". |
| A-SHELL-06 | `ui/screens/LibrarySearchContent.kt`, `LibrarySearchViewModel.kt`, `LibraryTextSearch.kt` | sync | Debounced text search over tracks, albums, artists, playlists, composers using Room FTS + in-memory metadata; opens detail or plays track. |
| A-SHELL-07 | `LibraryArtistsContent.kt`, `LibraryArtistsViewModel.kt` | sync | Sort/filter artist list with artwork from synced assets; play/shuffle/queue/context; opens detail. |
| A-SHELL-08 | `ArtistDetailsContent.kt`, `ArtistDetailsViewModel.kt` | sync/partial | Hero (circular artwork), album list, track context menu, play/shuffle. No artist artwork edit, no artwork search/plugins, no local artist identity beyond synced documents. |
| A-SHELL-09 | `LibraryAlbumsContent.kt`, `LibraryAlbumsViewModel.kt` | sync | Grid/list, sort name/artist/year/date added, layout persisted; open detail; play/shuffle. No per-column toggles/widths like desktop. |
| A-SHELL-10 | `AlbumDetailsContent.kt`, `AlbumDetailsViewModel.kt` | sync | Hero with artwork/year/artist/track count/duration, Play/Shuffle, track rows with context menus. No copyright footer and no editable metadata. |
| A-SHELL-11 | `LibraryTracksContent.kt`, `LibraryTracksViewModel.kt` | sync | Rows show artwork, title, artist and an overflow menu; sorting supports name, artist, album, duration, year, release/original date, play count, disc, track, album artist, composer and date added; play all/shuffle; recently added. Missing the desktop table's configurable columns/widths (genre, favorite, listened time, actions) and compact row mode. |
| A-SHELL-12 | `LibraryGenresContent.kt`, `LibraryGenresViewModel.kt` | sync | Sort/filter genre list; play/queue; opens detail. |
| A-SHELL-13 | `GenreDetailsContent.kt`, `GenreDetailsViewModel.kt` | sync | Hero, album/track list, play/shuffle, context. |
| A-SHELL-14 | `LibraryComposersContent.kt`, `LibraryComposersViewModel.kt` | sync | Sort/filter composer list; play/queue; opens detail. |
| A-SHELL-15 | `ComposerDetailsContent.kt`, `ComposerDetailsViewModel.kt` | sync | Hero, album/track list, play/shuffle, context. |
| A-SHELL-16 | `LibraryPlaylistsContent.kt`, `LibraryPlaylistsViewModel.kt` | sync/partial | Favorites derived from track favorites; playlists from desktop; create/edit/delete/artwork; play/shuffle/queue. All edits are queued mutations for the desktop; no smart playlists, no M3U8 import/export, no pin-to-navigation order. |
| A-SHELL-17 | `PlaylistDetailsContent.kt`, `PlaylistDetailsViewModel.kt` | sync/partial | Hero/cover, play/shuffle, search/sort, manual reorder, remove track, edit/delete playlist. Reorder is a desktop mutation; no smart-rule editor. |
| A-SHELL-18 | `ui/components/TrackContextMenu.kt`, `ContextActionMenu.kt`, `AirmedyBottomSheet.kt` | sync/local | Rich bottom sheet: play next, add to queue, remove from queue, info, find lyrics, mood radio (when eligible), favorite, add to playlist with membership toggles/create, go to album/artist(s), remove from playlist. No edit metadata, no refresh lyrics action, no "show in files". |
| A-SHELL-19 | `ui/components/TrackInfoContent.kt` | sync | Artwork, title, artist/album, quality badge, details from synced metadata (artist, genre, year, composer, disc, track, play count, label, release/original date, copyright, ISRC, duration, format, bitrate, sample rate, bit depth, codec, BPM, file size; file path not shown). |
| A-SHELL-20 | `ui/components/FindLyricsContent.kt`, `FindLyricsPreviewContent.kt` | local/network | Search title/artist/duration, provider results, raw/preview, select/apply. Export/save-to-file is desktop-only and absent. |

## A-PLAY — playback

| ID | Surface / symbols | Status | Current behavior and limits |
| --- | --- | --- | --- |
| A-PLAY-01 | `ui/navigation/MiniPlayer.kt` | local | 56 dp pill with artwork, title/artist marquee, previous/play/next, favorite, swipe up to fullscreen, swipe down to dismiss, horizontal metadata swipe. Context bottom sheet. |
| A-PLAY-02 | `ui/navigation/FullScreenPlayer.kt`, `PhonePlayerLayout.kt`, `SquarePlayerLayout.kt`, `WidePlayerLayout.kt`, `AdaptivePlayerContent.kt` | local | Phone/Square/Wide layouts based on window size; foldable posture support; expand/collapse drag; system bars; keep-screen-on for lyrics. |
| A-PLAY-03 | `FullScreenPlayerControls.kt`, `FullScreenPlayerMetadata.kt`, `FullScreenPlayerArtwork.kt`, `FullScreenPlayerGestures.kt` | local | Shuffle/previous/play/next/repeat, seek, volume, favorite, quality badge, cast/media-output switcher, track context menu, queue/lyrics tabs; horizontal swipe previous/next. |
| A-PLAY-04 | `FullScreenPlayerLyricsPanel.kt`, `FullScreenPlayerLyricLine.kt`, `LyricsControlsAutoHide.kt` | local/network | Timed/plain lyrics, word-level karaoke, duet alignment, interlude dots, follow-on-scroll, click-to-seek, translation/romanization menu, glow, auto-hiding controls on phone. |
| A-PLAY-05 | `FullScreenPlayerQueuePanel.kt` | local | Queue list, current marker, drag reorder, remove, favorite, go to album/artist, shuffle/repeat, scroll-to-current, mood indicator. |
| A-PLAY-06 | `player/PlaybackService.kt`, `PlaybackController.kt`, `FfmpegDecoder.kt`, `player/AndroidPlaybackRuntime.kt`, `cpp/ffmpeg_player.cpp` | local | Foreground playback service; FFmpeg decodes file descriptors into AAudio; queue semantics from `sharedLogic`; gapless preload, crossfade, EQ/DSP, normalization gains, playback persistence. Audio files must be synced assets in app storage. |
| A-PLAY-07 | `PlaybackService` MediaSession/notification, `AndroidManifest.xml` | local | MediaSession metadata/actions, notification channel, audio focus, becoming-noisy, output disconnect recovery, queue restore, session persistence. |
| A-PLAY-08 | `PlaybackService` Mood Radio + `sharedLogic/mood/MoodRadio.kt` | sync | Mood Radio uses `energy`, `danceability`, `brightness`, `tempo` from synced analysis documents. No local analysis means no Mood Radio on an unsynced library. |
| A-PLAY-09 | `player/EqualizerPreferences.kt`, `ui/screens/PlaybackSettingsContent.kt` (`EqualizerContent`) | local | 10-band EQ 32 Hz...16 kHz, ±12 dB, 31 presets matching desktop, user profiles (create/reset/delete). Native DSP accepts preamp and stereo width, but Android has no UI for them. Persisted in DataStore. |
| A-PLAY-10 | `player/NormalizationPreferences.kt`, `sharedLogic/player/VolumeNormalization.kt` | partial | Track/album modes, target −30...−5 LUFS (default −14), prevent clipping; gain math mirrors desktop, but `TrackAnalysis` comes only from synced analysis documents. |
| A-PLAY-11 | `PlaybackPreferences.kt`, `PlaybackSessionStore.kt` | local | Crossfade 0...12 s (default off, last enabled 4 s), blend artwork during crossfade, artwork background/living style, quality badge, keep-screen-on, theme; queue/session restore. |

## A-SET — settings

| ID | Surface / symbols | Status | Current behavior and limits |
| --- | --- | --- | --- |
| A-SET-01 | `ui/screens/SettingsContent.kt`, `SettingsDestinationModel` | local | Root list: Appearance, Sync, Playback, Integration, About. |
| A-SET-02 | `AppearanceContent.kt`, `settings/ThemePreferences.kt` | local | Theme System/Light/Dark/OLED; reduce transparency. No in-app language picker, no accent color. |
| A-SET-03 | `PlaybackSettingsContent.kt` | local | Song transition, Volume normalization, Equalizer, quality badge, keep screen on for lyrics, lyrics glow, fullscreen background solid/living, living style mesh/blurred. |
| A-SET-04 | `SongTransitionContent`, `CrossfadeDurationSlider.kt` | local | Crossfade toggle, 1...12 s slider, blend artwork. |
| A-SET-05 | `VolumeNormalizationContent`, `LufsTargetSlider.kt` | partial | Enable, prevent clip, track/album mode, target slider; disabled when no analysis. |
| A-SET-06 | `EqualizerContent`, `EqualizerProfileSheets.kt` | local | Enable, preset, 10 bands, profile create/delete. Preamp and stereo width are accepted by the native DSP config but have no Android UI (desktop exposes them). |
| A-SET-07 | `IntegrationContent.kt` | local | Last.fm and Lyrics entries. No artist artwork provider entry. |
| A-SET-08 | `LastFmContent`, `lastfm/LastFmService.kt` | local/network | Connect/disconnect, account avatar/status, scrobbling and favorite sync; credentials/config from build. |
| A-SET-09 | `LyricsContent`, `LyricsPluginCards.kt`, `lyrics/*` | local/network | Preferred source Desktop/Auto fetch; provider cards with priority drag, enable, install ZIP, remove, homepage, formats order. |
| A-SET-10 | `SyncContent.kt`, `SyncViewModel.kt`, `sync/LibrarySyncService.kt` | sync | Pair/revoke desktop, local-network permission, connection badge, sync progress, last synced, analysis progress, help link, errors, insufficient storage. This whole screen exists only to feed the synced library. |
| A-SET-11 | `SyncScannerContent.kt`, CameraX/MLKit, clipboard paste | sync | QR scan or `airmedy://pair/v2?...` link. Camera permission. |
| A-SET-12 | `AboutContent.kt`, `update/AppUpdate*`, `update/GitHubAppReleaseSource.kt` | local/network | Version, GitHub/Sponsor/License/Notices links; GitHub release update check and "Update available" dialog. |

### Android settings/default register

| Setting | Default |
| --- | --- |
| Theme | `System` (options System/Light/Dark/OLED) |
| Reduce transparency | `false` |
| Crossfade | `0` (off), last enabled `4` s, range 0...12 s |
| Blend artwork during crossfade | `true` |
| Show fullscreen quality badge | `true` |
| Living artwork background / style | `true` / `Mesh` |
| Keep screen on for lyrics | `false` |
| Lyrics glow / preferred source | `true` / `Desktop` |
| Normalization | off, track mode, `-14` LUFS, prevent clip `true` |
| Equalizer | off, `flat`, 10 bands at 0 dB |
| Library sort (tracks/albums/artists/genres/composers) | name ascending |
| Album layout | list |
| Sync | no paired desktop until the user scans a QR/link |


## A-DATA — data, platform adapters and tests

| ID | Surface / symbols | Status | Current behavior and limits |
| --- | --- | --- | --- |
| A-DATA-01 | `sync/SyncDatabase.kt` (`SyncDatabase`, 14 entities, `SyncDao`) | sync | Room DB `library-sync.db` v13. Tables: `sync_plans`, `sync_assets`, `sync_tracks`, `sync_playlists`, `library_search_fts` (FTS4), `playlist_mutations`, `local_playlists`, `playlist_artwork_staging`, `sync_documents`, `provider_lyrics`, `listening_sessions`, `playback_attempts`, `daily_track_listening_stats`, `daily_playback_attempt_stats`. No tracks/albums/artists/genres/composers tables owned by the device. |
| A-DATA-02 | `SyncDatabase.Migration2To3` ... `Migration12To13`, `fallbackToDestructiveMigration()` | sync | Adds disc/track numbers, album id, sync order; playlist mutations; artwork staging; local playlists; artwork sha; listening tables; FTS; provider lyrics; lyric format/credit. Only upgrades from v2+; older or unknown schemas are destroyed. |
| A-DATA-03 | `AndroidLibrarySyncStore` (`tracks`, `artists`, `albums`, `genres`, `composers`, `playlists`, `artworkPaths`) | sync | Projects all library entities from active plan documents/tracks + synced artwork assets. Artists/albums/genres/composers are derived from `sync_documents` JSON. Search documents come from the manifest. |
| A-DATA-04 | `PlaylistMutation*`, `AndroidPlaylistReconciliation`, `local_playlists` | sync | All playlist edits create signed mutations for desktop reconciliation: CREATE, UPDATE, DELETE, ADD/REMOVE/MOVE_TRACK, SET/REMOVE_ARTWORK, SET_FAVORITE. Local playlists are provisional until the desktop acknowledges. UI strings explicitly say deletion happens on the next desktop sync. |
| A-DATA-05 | `ListeningTracker`, listening tables, `ListeningSync.kt` | local | Local sessions/attempts, qualified play rule (`duration ≥ 30 s` and (`position ≥ 50%` or `≥ 240 s`)), daily aggregates, play-count patch into sync tracks; syncs listening history to desktop when paired. |
| A-DATA-06 | `AndroidLibrarySyncPuller`, `resolveSyncedAudioFile`, `PlaybackSessionStore` | sync | Manifest and assets fetched over signed HTTP, SHA-256 verified, stored under `filesDir/library-sync/assets`; playback resolves `audioPath` relative to `filesDir`. No original file URI is retained. |
| A-DATA-07 | `provider_lyrics`, `AndroidLyricsPlugins`, `LuaPluginRuntime`, `lyrics_plugin_jni.cpp` | local/network | Desktop lyrics arrive as `sync_documents.kind='lyric'`; provider results cached in `provider_lyrics`; bundled and ZIP-installed Lua providers run in a sandbox with allowed hosts, deadlines, memory cap. Supported formats: TTML, LQE, LYS, YRC, QRC, SPL, LRC, LYL, PLAIN_TEXT. |
| A-DATA-08 | `mobile/NativeLua` + `lyrics_plugin_jni.cpp` + `CMakeLists.txt` | local | Same Lua 5.4.7 C sources as iOS, compiled into `libairmedy_lyrics.so`; text-only chunks; base/table/string/math; JNI host bridge. |
| A-DATA-09 | Test tree | local | 723 `@Test`: 285 instrumentation (Compose UI/navigation, playback, sync, lyrics), 328 Android unit (view models, sorting, formatting, context menus, themes, parsing), 110 shared common/host (queue, normalization, lyrics parsers, listening, pairing, playlist sync, update). Verified baseline: all host tests pass; 285 device cases not executed. |
| A-DATA-10 | `gradle/libs.versions.toml`, `androidApp/build.gradle.kts`, `sharedLogic/build.gradle.kts` | local | Compose 1.13, Room 2.8.5, Haze 2.1, CameraX 1.7 + ML Kit barcode, HiveMQ 1.4.2, EdDSA 0.3, Vico 3.4, Markwon 4.6.2, OkHttp 5.5.1, Robolectric/Room testing; FFmpeg prebuilt per ABI. |

## Shared Android primitives and adapters

These files implement the surfaces above and are the reuse points for M001.

| Group | Files | Role |
| --- | --- | --- |
| Compose primitives | `ui/components/ActionList.kt`, `AirmedyDialog.kt`, `AirmedyBottomSheet.kt`, `AirmedyBottomSheetStack.kt`, `AirmedyIconButton.kt`, `AirmedyMarqueeText.kt`, `AirmedyPillButton.kt`, `AirmedyPlayingIndicator.kt`, `AirmedyTextField.kt`, `AirmedyTrackSlider.kt`, `AnimatedPlayPauseSymbol.kt`, `AnimatedSkipSymbol.kt`, `AnchoredPopupMenu.kt`, `Card.kt`, `DetailHero.kt`, `DiscCard.kt`, `DiscGrid.kt`, `HeroCard.kt`, `IconTile.kt`, `InsetListDivider.kt`, `LabeledCard.kt`, `LiquidGlass.kt`, `MaterialSymbols.kt`, `RadioList.kt`, `Selection.kt`, `TextHelper.kt`, `TrackRow.kt`, `TrackSortHeaderButton.kt`, `AlphabeticalIndex.kt`, `LibraryVirtualList.kt`, `LibraryTextFilter.kt`, `LyricsCreditText.kt` | Shared lists, cards, dialogs, sheets, fields, sliders, tabs, animated play/skip symbols, alphabetical index, glass surfaces. |
| Entity rows and menus | `AlbumRow.kt`, `AlbumTrackRow.kt`, `ArtistRow.kt`, `ComposerRow.kt`, `GenreRow.kt`, `PlaylistRow.kt`, `CreatePlaylistDialog.kt`, `AlbumContextMenu.kt`, `ArtistContextMenu.kt`, `ComposerContextMenu.kt`, `GenreContextMenu.kt`, `PlaylistContextMenu.kt`, `LibraryPlaybackActions.kt` | Row presentation, playlist create/edit sheets, and play/queue/playlist actions shared by browsers/details. |
| Navigation chrome | `ui/navigation/FloatingNavigationBar.kt`, `NavigationChrome.kt`, `NavigationChromeScrollState.kt`, `StackPageLayout.kt`, `PlaceholderContent.kt`, `ArtworkDither.kt`, `PlayerSeekState.kt`, `QueueTransportAvailability.kt`, `LivingArtworkBackground.kt`, `LivingArtworkMesh.kt`, `LivingArtworkScenes.kt`, `LivingArtworkShader.kt` | Floating navigation, blurred headers, page transitions, placeholders, artwork dithering, seek/queue affordances, living-artwork shaders. |
| Theme | `ui/theme/AirmedyTheme.kt`, `settings/ThemePreferences.kt` | Theme modes, palette, typography, dynamic light/dark/OLED. |
| Playback contract | `player/PlaybackModels.kt`, `player/PlaybackQueue.kt` (shared), `player/AndroidPlaybackSession.kt`, `player/PlaybackSessionStore.kt` | Queue/state models, session restore, transport helpers. |
| Lyrics and plugins | `lyrics/Lyric.kt`, `LyricsTimeline.kt`, `LyricsAuxiliaryTracks.kt`, `LyricsMatching.kt`, `PrepareLyrics.kt`, `LrcLyricsParser.kt`, `TtmlLyricsParser.kt`, `AdditionalLyricsParser.kt`, `LyricsXml.kt`, `LyricsParsingText.kt`, `AndroidLyricsService.kt`, `AndroidLyricsPlugins.kt`, `LyricsPluginHttp.kt`, `LuaPluginRuntime.kt`, `LyricsPluginService.kt` (shared), `LyricsPluginSettingsViewModel.kt`, `LyricsPreferences.kt` | Format parsing, timeline/auxiliary tracks, provider ranking, Lua sandbox, settings. |
| Pairing and sync | `pairing/PairingProtocol.kt`, `MobilePairingUseCase.kt`, `SyncSession.kt`, `HiveMqPairingTransport.kt`, `HiveMqSyncSession.kt`, `TrustedDesktopDiscovery.kt`, `PairingPreferences.kt`, `AndroidPairingPlatform.kt`, `AndroidNetworkChanges.kt`, `LocalNetworkAccess.kt`; `sync/LibrarySync.kt` (shared), `ListeningSync.kt`, `PlaylistSync.kt`, `SyncCompatibility.kt`, `AndroidLibrarySyncPuller.kt`, `AndroidPlaylistReconciliation.kt`, `PlaylistArtworkStorage.kt` | Signed pairing, MQTT session, discovery, sync state machine, asset pull, playlist reconciliation, listening sync. |
| App/update support | `AirmedyApplication.kt`, `AppIntent.kt`, `AppDestinationModels.kt`, `Greeting.kt`, `GreetingUtil.kt`, `update/AppUpdateDialog.kt`, `AppUpdateViewModel.kt`, `CheckForAppUpdate.kt`, `GitHubAppReleaseSource.kt`, `ReleaseNotesMarkdown.kt`, `ReleaseNotesUrl.kt`, `UpdateNoticePreferences.kt` | Application wiring, greeting, GitHub release updates. |
| Shared domain | `sharedLogic/player/ListeningTracker.kt`, `ui/LibraryAlphabeticalOrder.kt`, `screens/LibraryDisplayPreferences.kt`, `lastfm/LastFmScrobbleTracker.kt`, `Platform.kt` | Listening accounting, alphabetical comparator, persisted sort/layout, scrobble qualification, platform locale. |

## Sync dependency map (what M001 must replace)

```text
Desktop Airmedy
  pairing QR/link ── MQTT (HiveMQ) + LAN discovery ──> Android pairing/trust
  sync plan ──────── signed MQTT request/receipt ────> LibrarySyncService
  manifest ───────── signed HTTP ────────────────────> SyncDatabase (tracks/playlists/documents)
  assets ─────────── signed HTTP + SHA-256 ──────────> filesDir/library-sync/assets
  analysis ───────── manifest documents ─────────────> normalization + Mood Radio
  lyrics ─────────── manifest documents ─────────────> lyrics panel
  playlist edits <── signed mutations ─────────────── Android local UI
  listening history → signed sync ───────────────────> desktop (optional)
```

Consequences for standalone operation:

- With no desktop ever paired, `tracks`, `albums`, `artists`, `genres`,
  `composers`, `playlists`, search, Home, Insight, and playback queues are
  empty. Only settings, theme, lyrics providers, Last.fm, About and updates
  function.
- With a completed sync, library data and audio are local and playable offline.
  Playlist creation/editing queues mutations, but the authoritative response
  never arrives; local provisional state remains and the UI still says "next
  desktop sync".
- Analysis, normalization, Mood Radio and "recently added" semantics are
  desktop-derived. A standalone library needs local equivalents.
- Artwork is copied from desktop assets; there is no extraction from local
  audio tags and no hand-editing of artist/album/playlist covers except playlist
  artwork.

## Gap register (G-*)

Each gap is a capability M001 needs for the standalone Android player. "Area"
points to the affected `A-*` rows.

| ID | Gap | Area | Why it blocks parity |
| --- | --- | --- | --- |
| G-01 | Local library root selection with persistent SAF permission and multiple roots | A-SHELL-05, A-SET-10 | No way to choose device music folders without desktop sync. |
| G-02 | Recursive scan, supported-format detection, hidden/system-file exclusions, cancellation, incremental rescans | A-SHELL-05, A-DATA-03 | Library discovery currently exists only as a desktop manifest. |
| G-03 | Tag/metadata extraction: title, artists, album artist, album, genre, composer, year/release/original date, track/disc, BPM, label, ISRC, copyright, duration, codec, bitrate, sample rate, bit depth, embedded artwork | A-SHELL-05/10/19 | All displayed metadata currently comes from desktop JSON; local files have none. |
| G-04 | Stable local track identity, duplicate handling, moved/renamed file reconciliation | A-DATA-03 | Desktop IDs do not exist for locally discovered files. |
| G-05 | Local relational schema for tracks, albums, artists, genres, composers, track-artist/genre/composer relations, favorites, playlists, playlist tracks, folders, scans and settings | A-DATA-01 | Current Room schema is a sync mirror, not a local library. |
| G-06 | Local artwork extraction/cache (embedded and sidecar), thumbnails, artist artwork | A-SHELL-08, A-SHELL-10, A-DATA-03 | Artwork is available only as synced assets. |
| G-07 | Tag editing with crash-safe write, validation, artwork replace/export, lyrics tag editing | A-SHELL-18, A-SHELL-19 | Desktop has a full metadata editor; Android has none. |
| G-08 | Delimiter-based multi-value splitting and relationship rebuild (artists, album artists, genres, composers) | A-SHELL-07...15 | Current JSON relationships are precomputed by desktop. |
| G-09 | Local search index (FTS or equivalent) built and updated by scans/edits | A-SHELL-06, A-DATA-01 | FTS table is populated only by sync documents. |
| G-10 | "Recently added" from local file/first-seen timestamps | A-SHELL-03/05 | `createdAt` is a desktop field. |
| G-11 | Smart playlist rule engine, editor UI, mood editor, limits/live updating | A-SHELL-16/17 | Entire desktop feature family is absent. |
| G-12 | Local playlist authority: create/edit/delete/reorder/favorites without desktop mutation dependency; M3U/M3U8 import/export | A-SHELL-16/17, A-DATA-04 | Current edits are pending mutations and UI promises desktop deletion. |
| G-13 | Local favorites authority and immediate persistence | A-SHELL-16, A-DATA-04 | Favorites are a special synced playlist plus mutation patches. |
| G-14 | On-device LUFS/true-peak analysis (FFmpeg/aubio/FFTW port), resumable progress, failures/retry | A-PLAY-10, A-SHELL-04 | Normalization data exists only for synced tracks. |
| G-15 | On-device mood features (energy, danceability, brightness, tempo) with versioning and coverage | A-PLAY-08, A-SHELL-04 | Mood Radio and mood playlists need analysis. |
| G-16 | Normalization consumes local analysis and handles album continuity | A-PLAY-10 | Current analysis source is sync documents only. |
| G-17 | Mood Radio seed/refill from local analysis | A-PLAY-08 | No local candidate set without sync. |
| G-18 | Library settings UI: folders, scan now, scan interval, analysis toggle/workers, delimiters, storage usage | A-SET-03/05/10 | Android settings has no library section. |
| G-19 | Scan/analysis progress, cancel, error and missing-folder states | A-SHELL-05, A-SET-10 | Only sync progress exists. |
| G-20 | Missing/revoked file handling (mark unavailable, relink, remove from library, keep metadata) | A-DATA-03/06 | Synced assets are either present or playback fails. |
| G-21 | SAF permission revocation detection and recovery | G-01, A-DATA-06 | No persisted URI permissions exist today. |
| G-22 | Track table parity: all desktop columns, sort/third-click clear, widths, compact, actions | A-SHELL-11 | Android list exposes fewer columns and no width/visibility control. |
| G-23 | Album detail parity: copyright, release/original dates, album artist, multi-disc grouping | A-SHELL-10 | Missing fields and footer. |
| G-24 | Artist artwork editor and artist-artwork plugin manager (Lua) | A-SHELL-08 | Desktop can search/upload/plugin; Android can only display synced artwork. |
| G-25 | Local lyrics settings: prefer local, sidecar subfolder, dedicated folder, supported extensions | A-SET-09 | Android only chooses Desktop vs Auto fetch. |
| G-26 | Metadata edit UI and validation (info + lyrics tabs) | A-SHELL-18 | Entire feature absent. |
| G-27 | Fullscreen appearance parity: square/vinyl artwork, separate lyrics background | A-SET-03 | Android has living background/style only. |
| G-28 | Playback settings parity: prevent sleep, auto-advance notifications, max queue size | A-SET-03 | Missing rows/semantics. |
| G-29 | Platform shell differences (tray, startup login, keyboard, mini-player window) | U-SHELL/U-TRAY/U-SET | See `03-platform-differences.md`; several need user approval. |
| G-30 | Sync/pairing UI disposition in a standalone product | A-SET-10/11 | The screen has no purpose after local library takeover; needs an approved removal or an "import from desktop" replacement. |
| G-31 | Reference fixtures/tests for the local pipeline (scan, tags, artwork, analysis, delimiters, smart rules) and device execution | A-DATA-09 | Existing tests cover the sync app; no local-library tests exist, and 285 device cases remain unexecuted. |

## What already works fully offline today

- App shell, navigation, theme, settings, lyrics plugin management, Last.fm
  connection/scrobbling, About, update check (network optional).
- Playback of any fully synced asset: FFmpeg decoding, gapless/crossfade, queue,
  repeat/shuffle, EQ, stereo width, normalization when analysis is present,
  MediaSession/notification, session restore.
- Synced lyrics plus provider fetch/search, including TTML/LRC/YRC/QRC/etc.,
  karaoke, translation/romanization and interlude rendering.
- Local listening history and Insight calculations over synced metadata.
- Favorites and playlist edits (locally visible, but still queued for desktop).
