# Platform differences requiring an Android decision

These are desktop behaviors that cannot be reproduced literally on Android.
Each row gives the desktop evidence, the reason, the proposed Android form and
whether the user must decide. "Auto" means the mapping is a direct platform
adaptation with no product loss; "Decision" means the proposed form changes a
user-visible behavior and needs M001 approval.

| ID | Desktop behavior (evidence) | Why Android differs | Proposed Android form | Status |
| --- | --- | --- | --- | --- |
| D-01 | Persistent left sidebar with resizable width and nested playlist list (`SidebarView`, `MainLayoutState`) | Phone width cannot host a permanent 250 pt sidebar; tablets can. | Keep the floating 4-destination navigation on phones; on wide/foldable layouts optionally show a navigation rail with the same destinations and pinned playlists. Sidebar resize is irrelevant. | Auto |
| D-02 | Separate mini-player window with pin, resize, placement per display (`MiniPlayerController`, `MiniPlayerGeometry`) | Android apps cannot open arbitrary desktop-style windows. | Existing in-app 56 dp mini player over the navigation, swipe up to fullscreen, swipe down to dismiss. Pinning/placement have no meaning. | Auto (already implemented) |
| D-03 | Menu-bar status item and 310×170 tray panel control playback from anywhere (`TrayController`, `TrayPanelView`) | Android has no menu bar; the system media notification/lock screen is the global surface. | MediaSession notification with artwork, title/artist, seek, previous/play/next and favorite where supported; lock-screen/quick-settings media controls. No custom tray panel. This keeps global transport but drops the always-visible pill. | **Decision** |
| D-04 | Tray pill renders a 60 Hz spectrum from live audio levels (`TrayPill`, `TrayRules`) | No status-item canvas on Android. | Do not port the spectrum. Optionally a static monochrome notification icon; no live bars. | **Decision** (visual-only drop) |
| D-05 | Window-local keyboard shortcuts (Space, ⌘←/→/↑/↓, ⌘S/R/F, ⌘⌥ arrows) | The desktop shortcuts are window-local (`PlayerShortcuts.swift`), not system-wide. | Port every `U-SHELL-09` key for hardware keyboards with the same text-editor and sheet rules; headset and media buttons via MediaSession. | Port |
| D-06 | Drag empty window areas; resize mini-player edges; custom hidden title bar | Android window chrome is owned by the system. | Standard edge-to-edge Compose window; system bars; no custom drag zones. | Auto |
| D-07 | Start at login (`SMAppService`) | Android has no login items. | No equivalent. Optionally a "resume playback on headset connect" behavior is *not* a replacement and should not be invented. | **Decision** (drop) |
| D-08 | Sparkle updater with automatic checks and appcast (`AppUpdates`) | Android distributes APKs outside Google Play in this project. | Existing GitHub release check + "Update available" dialog with manual download. Keep the version check; no silent self-update. | Auto (already implemented) |
| D-09 | In-app language picker with 12 languages (`AppearanceState.language`, `AppLanguage`) | Android normally follows the system language; per-app locale is supported but must be exposed. | Add a per-app language picker using Android per-app locales (API 33+) with an AppCompat fallback, default "System". This preserves the desktop capability. | **Decision** (feature parity) |
| D-10 | Primary accent color presets + custom picker (`AppearanceColorPicker`, `ThemeColor`) | Android theme is Material-based; dynamic color may override accents. | Add an accent color choice (presets + custom hex) that feeds `AirmedyTheme`; disable Material You dynamic color when a custom accent is chosen. Default stays the desktop rose `#E11D48`. | **Decision** (feature parity) |
| D-11 | "Show in Finder" for a track (`NSWorkspace.activateFileViewerSelecting`) | Android scoped storage exposes content URIs, not guaranteed file-manager paths. | Replace with a "File information" sheet showing file name, folder/relative path, size, format; offer "Open with" / share via `Intent.ACTION_VIEW`/`ACTION_SEND` when a content URI is available. | **Decision** (label/behavior change) |
| D-12 | Add/remove watched folders with `NSOpenPanel` (`LibraryFoldersSection`) | Android uses the Storage Access Framework. | `ACTION_OPEN_DOCUMENT_TREE` picker, persist URI permission per root, show a friendly root name, allow multiple roots, detect revoked permission. | Auto |
| D-13 | Scan interval 15m/30m/1h/launch/manual (`LibrarySettingsView`, settings sync interval) | Android background limits prevent exact desktop-style timers. | Manual "Scan now" plus WorkManager periodic scan (minimum 15 min) constrained to charging/battery-not-low where appropriate; rescan on app start and when a root changes. Document that "launch" means app launch, not device boot. | Auto + documented difference |
| D-14 | Desktop hosts pairing QR, trusted phones, approve/deny (`MobileDevicesSettingsView`, `PairingRequestModal`) | This is the desktop side of mobile sync; a standalone Android player has no phone clients. | Remove the host-side pairing UI from Android (it never existed there); the desktop remains the reference implementation. | **Decision** (drop sync feature family) |
| D-15 | Desktop chooses whole library or selected artists/albums/genres/playlists and pushes it (`MobileLibrarySyncView`) | Standalone Android owns its library locally; there is no desktop to push from. | Replace the Sync screen with "Library" settings: folders, scan, storage, analysis. If desktop import is still wanted, add a one-time "Import from desktop" flow later. | **Decision** (replace feature) |
| D-16 | Analysis uses a user-chosen worker count capped by CPU (`AnalysisSettingsModel`, workers 1...max) | Android thermal/battery policy and SAF I/O differ. | Keep a worker setting but default to a conservative value, pause on battery saver/thermal status, run as a foreground service with progress and cancel. | Auto |
| D-17 | Album copyright footer and absolute file path in Track Info (`AlbumDetailView`, `TrackInfoDetails`) | SAF paths are not absolute or stable; copyright may be absent in tags. | Show copyright only when the tag exists; show file name + relative folder instead of an absolute path; never claim a desktop path. | Auto |
| D-18 | Fullscreen player is an overlay inside the main window with a 0.5 s slide (`ContentView`) | Android uses a full-screen activity/overlay with system bar changes. | Existing fullscreen Compose overlay with expand/collapse drag, immersive bars and back handling. | Auto (already implemented) |
| D-19 | Vinyl artwork and Metal living-artwork shaders (`VinylArtwork`, `LivingArtwork.metal`, `BlurredArtwork.metal`) | Metal is Apple-only. | Existing Compose/AGSL living artwork shader and blurred style; square artwork. Vinyl mode is missing and needs either a Compose rotation implementation or an approved drop. | **Decision** (vinyl parity) |
| D-20 | Hover overlays, hover play buttons, pointer-accurate context menus | Touch has no hover. | Long-press for context menus/bottom sheets; visible overflow buttons; press states; no hover-only actions. | Auto |
| D-21 | Right-click track/album menus at the pointer (`LiquidGlassContextMenuPresenter`) | No mouse right-click on phones. | Existing anchored overflow menu and modal bottom sheets; tablet mouse right-click can map to the same menu. | Auto (already implemented) |
| D-22 | Multi-select track context menus (favorite/enqueue several tracks) (`TrackContextMenu.Actions.selection`) | Android UI currently acts on one row at a time. | Add a selection mode (long-press → select, checkboxes, contextual action bar) for batch favorite, play next, add to queue, add to playlist. Needed for parity with album/entity menus. | **Decision** (new UI) |
| D-23 | Sidebar playlist pin/reorder and "Favorites pinned" toggle (`SidebarView`, `playlists.sidebarOrder`) | Android navigation has no playlist sidebar. | Reorder pinned playlists inside the Library > Playlists screen (drag), with a "Pinned" section; favorites always first. No global sidebar. | **Decision** (new UI) |
| D-24 | Tray menu "Show Airmedy" and "Quit" (`TrayController`) | No menu-bar item. | Launcher icon/notification tap opens the app; system back/recents manage the task; no custom Quit. Playback service stops from the notification or system task swipe per Android policy. | Auto |
| D-25 | Equalizer opens a separate utility window (`Window(id:"equalizer")`) | Android uses one activity and settings pages. | Existing Settings > Playback > Equalizer page with the same controls. | Auto (already implemented) |
| D-26 | About opens the application data folder in Finder (`AboutSettingsView`) | Android app-private storage is not user-browsable. | Show storage usage and a "System app storage" link (`ACTION_APPLICATION_DETAILS_SETTINGS`); never expose internal paths. | Auto |

## Behaviors that are products of macOS, not features to port

These should be recorded as intentionally absent, not as missing functionality:

- Hidden title bar, window drag zones, native window restore, and multi-display
  mini-player placement.
- Sparkle appcast/EdDSA update signatures and login-item approval.
- Menu-bar semantics (left-click panel vs right-click menu, nonactivating
  panel, status item hiding).
- AppKit virtual tables/grids; Android already uses Compose lazy lists/grids
  with equivalent recycling.

## Open user decisions (summary)

1. **D-03/D-04**: Is the standard Android media notification enough to replace
   the menu-bar tray (including the live spectrum pill)?
2. **D-07**: Confirm that "start at login" is dropped (no Android equivalent).
3. **D-09/D-10**: Add in-app language and accent-color settings for parity, or
   accept system language + Material theme?
4. **D-11**: Replace "Show in Finder" with file information + Open with/share?
5. **D-14/D-15**: Confirm removal of desktop-host pairing/mobile-sync screens
   from the Android product, replaced by local library settings (and possibly a
   one-time desktop import).
6. **D-19**: Port vinyl artwork rotation, or keep square artwork only?
7. **D-22/D-23**: Add multi-select batch actions and pinned-playlist ordering
   inside Library?
