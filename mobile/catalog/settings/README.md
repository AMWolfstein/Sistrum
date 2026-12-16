# Settings

Settings is the entry point for general behavior, appearance, library, playback, integrations, and app information. The Settings stack belongs to the app shell. Preference adapters and feature models own the values and effects behind each control. [App shell](../app-shell/README.md)

## Platform status

| Settings path | Shared contract | Android |
| --- | --- | --- |
| General | Queue-size choices and update checks | Max queue size, automatic update checks, and **Check for updates now**. [GeneralContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/GeneralContent.kt) |
| Appearance | System, Light, Dark, and OLED use stored mode values; accent color and language persist. | Theme, preset or custom accent, Reduce transparency, language. [AppearanceContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/AppearanceContent.kt) |
| Library | Local folder grants, scan interval, delimiters, and library analysis | Folders, scan/optimize actions, analysis controls. [LibrarySettingsContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibrarySettingsContent.kt) |
| Playback | Song Transition, Volume Normalization, and Equalizer open child pages. Fullscreen background, quality badge, lyrics glow, keep-screen-on, widget, and sleep/artwork controls live on the Playback page. | Compose controls feed playback preferences. [PlaybackSettingsContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaybackSettingsContent.kt) · [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) |
| Integration → [Last.fm](../lastfm/README.md) | Each service owns account authorization and session state. | [LastFmService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmService.kt) |
| Integration → [Lyrics](../lyrics/README.md) | Local lyrics options, provider order, and format priorities use the shared plugin service. | [IntegrationContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/IntegrationContent.kt) · [LyricsPluginService](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginService.kt) |
| Integration → [Artist artwork](../lyrics-plugins/README.md) | Provider order, enable switches, and automatic fetch | [ArtistArtworkContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/ArtistArtworkContent.kt) |
| About | Installed version, GitHub link, app data size, storage settings, and bundled license texts | [AboutContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/AboutContent.kt) |

## Ownership and data flow

The Settings root shows General, Appearance, Library, Playback, Integration, and About in that order. Opening Integration and then Lyrics pushes two pages; one Back action returns to Integration. Android routes through `AppIntent.OpenPage` and `MainViewModel`. [SettingsContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/SettingsContent.kt) · [AppDestinationContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/AppDestinationContent.kt) · [AppDestination](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/AppDestination.kt)

The Lyrics page includes an info sheet explaining that lyrics can prefer local files or be fetched automatically from providers. Android Settings uses the shared Compose `IconTile` for decorative symbols and artwork. The row label remains the accessible name. [IconTile](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/IconTile.kt) · [App](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt)

### Applying a preference

Selecting OLED updates the shell immediately and restores OLED on the next launch. Android dispatches `SetThemeMode`, writes through `ThemePreferences`, and renders the resulting DataStore flow in the shell state. Missing or unknown values fall back to System. Android's Reduce Transparency defaults to off and switches the glass treatment to opaque surfaces when enabled. Accent color accepts presets or a `#RRGGBB` value; language uses the platform per-app locale on API 33+ and the stored preference on API 31–32. [MainViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainViewModel.kt) · [ThemePreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/settings/ThemePreferences.kt) · [AccentColor](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/settings/AccentColor.kt) · [AppLanguage](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/settings/AppLanguage.kt) · [App shell appearance](../app-shell/README.md)

```mermaid
flowchart LR
    Picker["Android theme picker"] --> MainViewModel
    MainViewModel --> Preferences["ThemePreferences / DataStore"]
    Preferences -->|Preference flow| MainViewModel
    MainViewModel -->|AppUiState| Shell["Compose app shell"]
```

### Android foreground service lifecycle

A preference edit leaves foreground service startup to the operation that needs it. For example, changing Crossfade with an empty queue writes DataStore without opening a media notification. If playback is already running, `PlaybackService` observes the settings and refreshes the preload when no fade is in progress. A fade already underway keeps its timing. [PlaybackController](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackController.kt) · [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)

## Persistence

| Preference | Android DataStore |
| --- | --- |
| Appearance | `appearance` holds `appearance.theme` (with legacy `theme_mode` read fallback), `appearance.primaryColor`, `appearance.language`, and `reduce_transparency`. [ThemePreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/settings/ThemePreferences.kt) |
| Playback and fullscreen | `playback_preferences` is shared by the playback, normalization, and equalizer adapters. Lyrics glow is stored with lyrics preferences. [PlaybackPreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackPreferences.kt) · [NormalizationPreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/NormalizationPreferences.kt) · [EqualizerPreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/EqualizerPreferences.kt) |
| General | `update_notices` and the automatic update checks preference store update history and the automatic check switch. Queue size is stored in `playback_preferences` with legacy session fallback. [AppUpdatePreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdatePreferences.kt) · [UpdateNoticePreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/UpdateNoticePreferences.kt) |
| Lyrics and plugins | Local lyrics settings (prefer local, subfolder, dedicated folder) and plugin provider/format order live in the app database `app_settings` row. The `lyrics` DataStore holds `lyrics_glow` and legacy keys (`lyrics_plugin_preferences`, `enable_lrclib`, `preferred_source`); the plugin keys are read once during migration. [LyricsLibraryViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LyricsLibraryViewModel.kt) · [LyricsPreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPreferences.kt) · [AndroidLyricsPlugins](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsPlugins.kt) · [LocalLibraryRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt) |
| Last.fm | Dedicated `lastfm` DataStore holds the username, the AES-GCM-encrypted session key with the key in Android Keystore, and the relative avatar path. [LastFmSessionStore](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmSessionStore.kt) · [LastFmService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmService.kt) |

## About

Android reads the installed version from `BuildConfig.VERSION_NAME` (currently `1.0.0`). GitHub opens the project repository; App data size shows the app-private data size and Storage settings opens the system storage screen for the app. License entries open the bundled license documents read from the APK assets. [AboutContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/AboutContent.kt) · [LicenseAssets](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/settings/LicenseAssets.kt) · [LICENSE](../../../LICENSE) · [NOTICES](../../../NOTICES)

## Verification

- Android host coverage checks theme fallback, settings navigation, preference updates flowing through the ViewModel with a test store, language defaults, and license assets. [ThemeModeTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/settings/ThemeModeTest.kt) · [MainViewModelTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/MainViewModelTest.kt) · [SettingsDefaultsParityTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/settings/SettingsDefaultsParityTest.kt) · [SettingsTranslationParityTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/settings/SettingsTranslationParityTest.kt) · [LicenseAssetsParityTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/settings/LicenseAssetsParityTest.kt)
- Android instrumented coverage exercises Settings scrolling, appearance selection, lyrics source and plugin controls, and About URL intents. Instrumented tests require an authorized device or emulator and were not run for the M002 local verification pass. [AppNavigationTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/AppNavigationTest.kt) · [AppearanceContentTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/screens/AppearanceContentTest.kt) · [IntegrationContentTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/screens/IntegrationContentTest.kt)
