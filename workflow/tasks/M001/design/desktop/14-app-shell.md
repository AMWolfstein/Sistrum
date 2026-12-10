# App shell and lifecycle (`D-APP`)

Sources: `Airmedy/AirmedyApp.swift` (245), `Airmedy/App/AppBootstrap.swift` (432),
`Airmedy/App/AppLifecycle.swift` (122), `catalog/architecture`, `catalog/ui`.
Tests: `AirmedyTests`, `FullscreenPlayerTests`, `MiniPlayerTests`, `TrayTests`.

## Bootstrap

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-APP-01 | Startup builds one object graph: `SQLiteStore` → repositories → audio output + spectrum → artwork cache/palette → listening/analytics → Last.fm → MusicBrainz → playback → library/playlists/search/analysis → plugin services → pairing/sync. Status is `loading → ready | failed(String)`. | `AppBootstrap.init`, `start()` | MUST. Android: single app-scoped container (Hilt/Koin) with the same ownership, not per-screen services. |
| D-APP-02 | The bootstrap is constructed synchronously; heavy work (DB open, migrations, restore) runs in an async `start()` and publishes `ready` only when usable. | `AppBootstrap` | MUST. Do not show a usable UI against a half-open DB. |
| D-APP-03 | A startup failure surfaces as a blocking error state with the message; the app does not silently continue with a partial graph. | `AirmedyApp` (`case .failed`), `AppBootstrap` | MUST. |
| D-APP-04 | A DEBUG-only database override is used for UI tests and hosted tests (`AIRMEDY_UI_TEST_PREFERENCES`, `XCTestConfigurationFilePath`), so tests never touch the real store. | `AirmedyApp.testDatabaseURL` | Informational; Android needs equivalent instrumentation isolation. |
| D-APP-05 | Shutdown flushes pending writes, stops playback/sync/network, closes the store and returns success/failure to the termination request. | `AppBootstrap.shutdown`, `AppLifecycle.applicationShouldTerminate` | MUST. Android: `onStop`/process death must not lose the queue or listening checkpoint. |
| D-APP-06 | Startup order guarantees playback restore has the library and DB ready before publishing a queue; analysis and library scheduling start after the UI is ready. | `AppBootstrap` | MUST. Restoring a queue before the tracks exist yields an empty queue. |

## Windows and surfaces

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-APP-07 | There is one main window (id `main`) with the full UI; closing it does not terminate the app. | `AirmedyApp`, `AppLifecycle.applicationShouldTerminateAfterLastWindowClosed = false` | MAY differ on Android (single Activity), but state must survive backgrounding. |
| D-APP-08 | A single app-scoped playback model is shared by main window, mini player, tray and media keys. | `AirmedyApp`, `MiniPlayerController`, `TrayController` | MUST. |
| D-APP-09 | Tray is an `NSStatusItem` with a panel hosting the tray view; opening the main window from the tray hides the panel and activates the app. | `TrayController`, `AppLifecycle.showMainWindow` | MAY (Android: notification/media session instead). |
| D-APP-10 | Mini player is a separate `NSWindow` hosting the same model. | `MiniPlayerController` | MAY. |
| D-APP-11 | Fullscreen player is window-local: entering fullscreen in one window does not change other windows; closing Settings dismisses fullscreen. | `AirmedyTests.testFullscreenIsWindowLocalAndSettingsDismissesIt` | SHOULD (Android full-screen is inherently per-activity). |
| D-APP-12 | Drawers (queue/lyrics/info) toggle, replace each other, and close without restoring the previously open drawer. | `AirmedyTests.testDrawersToggleReplaceAndCloseWithoutRestoring` | SHOULD for navigation parity. |
| D-APP-13 | Sidebar width defaults to **250** pt; only valid persisted widths are restored; resizing clamps and saves only when the drag finishes. | `AirmedyTests.testSidebarRestoresOnlyValidWidths`, `testResizeClampsAndSavesOnlyWhenFinished`; `MainLayoutState` | MAY (layout), but defaults/persistence rules are recorded. |
| D-APP-14 | A metadata editor request waits for fullscreen dismissal; a newer request supersedes an older one; a cancelled request never presents later. | `AirmedyTests.testMetadataEditorWaitsForFullscreenDismissalAndPreservesNewerRequests` | MUST for state correctness on Android (dialog + fullscreen routing). |
| D-APP-15 | Album detail navigation selects Albums in the sidebar; sidebar symbols are stable identifiers used by tests. | `AirmedyTests.testAlbumDetailSelectsAlbumsInSidebar`, `testSidebarSymbolsExist` | SHOULD. |

## Lifecycle and OS integration

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-APP-16 | `airmedy://auth?token=…` URL callback is handled even with no window open; the token is exchanged for a Last.fm session and never logged (only its length is logged on rejection). | `AppLifecycle.application(_:open:)`, `LastFmService.isCallback` | MUST if Last.fm is kept; Android uses a verified deep link. |
| D-APP-17 | Track-change notifications are posted via `UNUserNotificationCenter`; tapping the notification opens the main window. Only notifications with the track prefix are presented. | `AppLifecycle`, `MacTrackNotifier` | MAY. |
| D-APP-18 | Reopening the app hides the tray panel and returns to the main window. | `applicationShouldHandleReopen` | MAY. |
| D-APP-19 | App updates are checked at launch via `AppUpdates`; failure never blocks the app. | `AppLifecycle.updates` | MAY; Android distribution is separate. |
| D-APP-20 | The app sets its own scrollbar behavior (`AppleShowScrollBars = WhenScrolling`) in a volatile argument domain, without changing the system preference. | `AirmedyApp.init` | MAY (desktop-only). |
| D-APP-21 | Menu bar commands mirror playback commands; the Equalizer menu item gets a state-column icon before the menu opens. | `AppLifecycle.updateEqualizerMenuIcon` | MAY. |

## Service ownership map (for the Android container)

| Service | State it owns | Lifetime |
| --- | --- | --- |
| `PlaybackService` | queue, transport, crossfade, current lyric, saved snapshot | app |
| `LibraryService` | folders, scan scheduler, favorites, metadata edits | app |
| `PlaylistService` | manual/smart playlist edits, M3U8 | app |
| `SearchService` | query execution only | app (stateless) |
| `ListeningRecorder` | open session/attempt, scrobble handoff | app |
| `AnalyticsService` | aggregate queries | app (stateless) |
| `AnalysisService` | worker pool, analysis generations | app |
| `LyricsService` / `LyricsPluginService` | provider selection, install state | app |
| `ArtistArtworkPluginService` | provider order, automatic fetch | app |
| `MusicBrainzService` | request pool + cache | app |
| `LastFmService` | auth session, scrobble queue | app |
| `PairingService` / `MobileLibrarySyncService` | LAN server/broker, plans, reconciliation | app, stoppable |

No service may be recreated per screen; doing so would fork queue, listening session and
plugin installation state.
