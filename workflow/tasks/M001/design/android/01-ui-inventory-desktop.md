# Desktop UI inventory (Airmedy 2.1.1)

Reference commit: `b04fc9a` (`chore: import Airmedy 2.1.1`). All paths are
relative to the repository root. `U-*` IDs are stable for M001 planning; do not
renumber later.

This file inventories the macOS **Presentation** layer and its UI catalog. It
deliberately excludes Domain/Application/Infrastructure internals (Thoth's
audit) but records UI-owned state, actions, defaults and the behavior that a
Compose port must reproduce.

## Reading key

- **Paths/symbols**: the files and Swift types/functions that own the surface.
- **Actions**: every user-triggered operation, including context menus and
  accessibility actions.
- **State/defaults**: initial values, persistence keys and constraints that are
  defined in the UI layer. Where a value comes from `PlaybackService`,
  `LibraryService` or another Application service, the cell says
  "service-owned" and Thoth's audit is authoritative.
- Platform-specific rows are marked **(macOS-only)**.

## Global shell defaults

| Key | Default | Source |
| --- | --- | --- |
| `layout.sidebarWidth` | `250`, clamped 180...260 | `MainLayoutState.swift` |
| `albums.viewMode` | `grid` | `AlbumsView.swift`, `ContentView.swift` |
| `albums.compact` | `false` | `AlbumsView.swift` |
| `albums.sortColumn` | `title` ascending | `AlbumsView.swift` |
| `albums.showArtist` / `showYear` / `showDateAdded` | `true` / `true` / `false` | `AlbumsView.swift` |
| `albums.columnWidths` | empty (derived defaults) | `AlbumsView.swift` |
| `trackTable.compact` | `false` | `PlaybackTrackList.swift`, `AlbumDetailView.swift` |
| `trackTable.options` | empty data → `TrackTableOptions()` | `PlaybackTrackList.swift` |
| `playlists.favoritesPinned` | `true` | `ContentView.swift` |
| `playlists.sidebarOrder` | empty data | `SidebarView.swift` |
| `lyrics.find.renderPreview` | `false` | `FindLyricsModal.swift` |

## U-SHELL — application shell

| ID | Surface / entry | Paths and symbols | Actions and behavior | State / defaults |
| --- | --- | --- | --- | --- |
| U-SHELL-01 | Main window and destination routing | `Airmedy/AirmedyApp.swift` (`AirmedyApp`, `Window("Airmedy", id:"main")`), `Airmedy/Presentation/Layout/ContentView.swift` (`ContentView`, `destinationContent`) | Single window, min 1000×768, default 1280×800, hidden title bar. Destinations: search, home, recently added, artists, albums, tracks, genres, composers, all playlists, playlist(id), settings, album/artist/genre/composer detail. Album browser is kept mounted while a detail from Albums is open. | `Window` scene; `.windowResizability(.contentMinSize)`; fullscreen overlay disabled/hidden when open. |
| U-SHELL-02 | Sidebar navigation | `Layout/SidebarView.swift` (`SidebarView`, `SidebarDestination`), `Layout/MainLayoutState.swift` | Search row; Home, Recently Added, Artists, Albums, Tracks, Genres, Composers; playlists section header with create button; All Playlists; pinned playlists; Settings row. Track row double-click/accessibility action shuffles the whole library. Playlist rows open, context-menu and reorder. | Width 250 (180...260). Playlist order persisted. Selected destination drives the content stack; detail back paths kept in `detailBackPath`. |
| U-SHELL-03 | Sidebar resize and playlist reorder | `ContentView.sidebarDivider`, `SidebarView.playlistReorderGesture`, `VerticalReorderDrag` | Drag divider 180...260 pt; accessibility increment/decrement 10 pt; playlist drag reorder with live neighbor offsets; move up/down accessibility actions. | Width saved on drag end; order saved as `playlists.sidebarOrder`. |
| U-SHELL-04 | Library page header | `Shared/LibraryPageLayout.swift`, `Shared/LibraryTableStyle.swift`, `Shared/CarouselPageControls.swift` | Shared page title/header, optional trailing actions, filter menu, search field, scroll-edge treatment and page transitions. | Used by Albums, Tracks, Recently Added, Playlists, entity screens. |
| U-SHELL-05 | Footer player | `ContentView.PlayerFooterPlaceholder`, `FooterArtwork`, `FooterFavoriteButton`, `Shared/PlaybackButtons.swift`, `Shared/VolumeIcon.swift` | Artwork opens Track Info; artwork right-click opens current-track menu. Title/artist marquee. Favorite toggle. Shuffle, previous, play/pause, next, repeat. Seek slider with drag preview; elapsed/duration. Mute + volume slider. Lyrics and Queue drawer buttons. Mini-player button. Fullscreen button. | Height 72; progress/volume service-owned; repeat cycles off→all→one; favorite disabled while pending. |
| U-SHELL-06 | Right drawer stack | `ContentView.DrawerLayer`, `LayoutDrawer`, `DrawerHeader`, `MainLayoutState.Drawer` | Lyrics, Queue, Track Info panels slide in at 320 pt; switching panel replaces the active drawer; nested layers animate beneath; header icon/title/count/mood indicator/close; drawer inset animates content width. | Queue/Lyrics toggle closes on second press; Track Info opens only via a track; closing fullscreen restores the drawer. |
| U-SHELL-07 | Fullscreen player presentation | `ContentView` overlay, `Playback/FullscreenPlayerView.swift` | Slides from bottom (0.5 s timing curve) unless Reduce Motion; closes with Escape/close button. Disables the main window while open. | `layout.isFullscreenPlayerOpen`; panel resets on each open. |
| U-SHELL-08 | Startup / storage failure | `Startup/StorageStartupView.swift`, `App/AppBootstrap.swift`, `AirmedyApp` switch | Loading spinner; failure message with Retry that calls `storage.start`; main UI only after `.ready`. | No UI until storage ready. |
| U-SHELL-09 | Player keyboard shortcuts | `Layout/PlayerShortcuts.swift` (`PlayerShortcut`, `PlayerShortcutMonitor`) | Space play/pause; ⌘→ next; ⌘← previous; ⌘↑ volume up; ⌘↓ volume down; ⌘S shuffle; ⌘R repeat; ⌘F search; ⌘⌥→ fast-forward; ⌘⌥← rewind; ⌘⌥↓ mute. Repeats allowed for next/previous/seek/volume. Text editors and sheets keep their keys. | Monitor installed per window; hardware key codes for arrows/space. |
| U-SHELL-10 | macOS menu commands | `AirmedyApp.PlaybackCommands`, `SettingsCommands` | App menu: Check for Updates (Sparkle). Playback menu with the same shortcuts/dividers. Audio menu: Equalizer window, Prevent Sleep, Crossfade, Normalization toggles. Settings ⌘,; Navigation menu opens Library, Integrations, Playback, Mobile Devices settings. Replaces toolbar/sidebar command groups. | Commands disabled until storage ready; settings commands fall back to a pending request + open main window. |
| U-SHELL-11 | Main ↔ mini-player switching | `AirmedyApp.MiniPlayerWindowSwitch`, `MiniPlayer/MiniPlayerWindow.swift` (`MiniPlayerController`) | Footer PiP action opens the mini-player window and dismisses the main window. Closing the mini player reopens main. Placement, mode, pin state restored per display. | Mini window 320×320 default, min 320×155, max width 600; pinned = floating level; saved under `layout.miniPlayerPlacement`. |
| U-SHELL-12 | Window drag zones | `Layout/WindowDragZone.swift`, `MiniPlayerWindowDragRegion` | Empty title-bar areas drag the window; mini player only drags from its background and excludes controls. **(macOS-only)** | Transparent draggable NSView overlays. |
| U-SHELL-13 | App lifecycle, notifications and URL callbacks | `App/AppLifecycle.swift`, `App/AppBootstrap.swift` (`Status`), `lastfm/LastFmService` | Dock reopen hides the tray panel; closing the last window keeps the app/tray/playback alive; Quit awaits storage/playback shutdown and shows an alert on failure; track notifications show a banner and open main on click; Last.fm OAuth callback arrives by `airmedy://auth` URL even with no window. | Terminate is deferred until shutdown completes; no termination after last window close; notification delegate registered before launch. **(macOS shell)** |

## U-HOME — Home and Insight

| ID | Surface / entry | Paths and symbols | Actions and behavior | State / defaults |
| --- | --- | --- | --- | --- |
| U-HOME-01 | Home header and tab switch | `Library/HomeView.swift` (`HomeView`, `Tab`, header) | Greeting by local hour: 0–11 morning, 12–16 afternoon, 17–20 evening, else night. Subtitle rotates by `hour % 3` (welcome / ready / discover). Liquid-glass Overview/Analytics switch when analytics exists. | Default tab `.overview`; greeting uses `Calendar.current`. |
| U-HOME-02 | Home overview carousels | `HomeView.carousel`, `HomeOverviewModel`, `Shared/PagedCarousel.swift`, `RecentlyAddedGridCell` | Three horizontal carousels: Keep Listening, Smart Mix, Forgotten. Carousel header Play starts the full carousel list; clicking a card plays that track. Cards open album/artist via context; right-click action menu; favorite toggle. Empty state shows Open Library Settings. Error shows Retry. Reloads after library scans, favorite changes. | Data from `LibraryService.homeOverview()`; each carousel hidden when empty; 16 MB artwork cache. |
| U-HOME-03 | Insight library metrics | `Library/HomeAnalyticsView.swift`, `HomeAnalyticsCharts.swift` | Library range 7 days / 30 days / all. Metrics: library size, albums, artists, playlists; growth line/timeline; audio-quality donut. Retry on failure. | `libraryRange = .sevenDays`; columns 4/2/1 by width; reloads on library/playlist changes. |
| U-HOME-04 | Insight listening metrics | `HomeAnalyticsView` listening section | Refresh; device filter (all / this Mac / trusted devices); range 7/30/all. Total time + plays + change; streak; genre donut; playback outcomes (completed/skipped/stopped); average session; top artists; top tracks table with listened time/play count. | `listeningRange = .sevenDays`, `source = .all`; silently keeps stale results while refreshing; tracks table uses `TrackTableOptions.analytics`. |
| U-HOME-05 | Recently Added | `Library/RecentlyAddedView.swift`, `RecentlyAddedGridCell` | Virtual grid of recently added tracks; click plays from that list; context menu; empty placeholder; refresh after scans. | 16 MB/32-image cache; scroll state deallocated with page. |

## U-LIB — Library, playlists and search

| ID | Surface / entry | Paths and symbols | Actions and behavior | State / defaults |
| --- | --- | --- | --- | --- |
| U-LIB-01 | Albums browser | `Library/AlbumsView.swift` (`AlbumsView`, `Mode`, `AlbumFilter`) | Grid/list switch; search albums by title/artist; sort title/artist/year/date added, asc/desc; list columns artist/year/date added with width resize; compact rows; open album; play album; context menu; create playlist sheet. Keeps grid and list scroll positions independently. | Default grid, sort title asc, artist+year columns on, date added off, compact off; widths persisted; 100 ms filter debounce; 16 MB/64-image cache. |
| U-LIB-02 | Albums options menu | `AlbumsView.filterItems`, `LibraryFilterMenu` | Layout submenu, sort submenu with direction, column toggles, compact toggle. | Options persisted under `albums.*`. |
| U-LIB-03 | Album detail | `Library/AlbumDetailView.swift` (`AlbumDetailView`, `FilterRequest`) | Header with artwork, artist links, year, track count, total duration, Play, Shuffle, ellipsis/right-click menu. Search/filter tracks; sortable track table; copyright footer. Reloads on library revision. | Track table visible columns artist+duration; compact from `trackTable.compact`; artwork color gradient 1.5 s. |
| U-LIB-04 | Album context menu | `Library/AlbumContextMenu.swift`, `CreateAlbumPlaylistSheet` | Play, Shuffle, Play Next, Add to Queue, Add to Favorites (all album tracks), Add to Playlist submenu (existing manual playlists, New Playlist, empty state). | Manual playlists exclude Favorites and smart playlists. |
| U-LIB-05 | Artists explorer | `Library/EntityExplorerView.swift`, `LibraryEntityKind` | Split view: searchable artist list with artwork thumbnails and hover play icon; selection shows detail; right pane placeholder when none. Reloads on scan; artist artwork revision. | List width 252; normalization-aware filter; selected row scrolls into view. |
| U-LIB-06 | Artist detail | `Library/EntityDetailView.swift`, `GroupedAlbumTracksView` | Hero with circular artwork, album/track counts, duration, Play, Shuffle, Edit Cover, ellipsis menu; tracks grouped by album/disc; track context menus; favorite state stream. | Artist artwork lookup on selection; artwork updates; `editCover` only for artists. |
| U-LIB-07 | Artist artwork editor | `Library/ArtistArtworkEditModal.swift` | Shows current and draft preview; choose PNG/JPEG file; online search by name; result grid; partial-provider warning; save/cancel. | Draft required to save; search query capped at 8192 UTF-8 bytes; modal width 540. |
| U-LIB-08 | Genres explorer/detail | `EntityExplorerView`, `EntityDetailView` with `LibraryEntityKind.genres` | Searchable genre list; detail hero; grouped album/track rows; play/shuffle; track context menu. | No artwork edit; same grouped-track pipeline as artists/composers. |
| U-LIB-09 | Composers explorer/detail | `EntityExplorerView`, `EntityDetailView` with `.composers` | Searchable composer list; detail hero; grouped album/track rows; play/shuffle; context menu. | Uses composer facet from track metadata. |
| U-LIB-10 | Tracks browser | `Playback/PlaybackTrackList.swift` (`PlaybackTrackList`), `Playback/TrackTable.swift`, `TrackTableViewport` | Paginated library tracks (500/page) in a virtual table; search; sort/column options; compact; double/primary click plays from visible list; current-row indicator; favorites. | Waits for library revision; 500-row pages; scroll position preserved; virtual table reuses AppKit cells. |
| U-LIB-11 | Track table options and columns | `Playback/TrackTableOptions.swift` (`TrackColumn`, `TrackTableOptions`) | Sort any sortable column (third click clears); toggle optional columns; resize widths; compact rows. Columns: #, title, artist, duration, album, year, release date, original date, genre, favorite, play count, disc, track, album artist, composer, date added, actions, listened time. | Default visible: artist, duration, album, year, favorite. Required: number, title, actions. Minimum widths per column. |
| U-LIB-12 | Track context menu | `Playback/TrackContextMenu.swift` (`TrackContextMenu.Actions.items`) | Play Next (unless current), Add to Queue (unless current/already queued), Remove from Queue, Track Info, Refresh Lyrics, Find Lyrics, Start Mood Radio, Add/Remove Favorite (multi-select aware), Add to Playlist submenu with membership toggles/new playlist, Go to Album, Go to Artist(s), Edit Metadata, Show in Finder, Remove from Playlist. | Menu variants hide main-window-only actions in mini player; entity/album groups add Play/Shuffle; current/queue state gates items. |
| U-LIB-13 | Playlists browser | `Playlists/PlaylistsView.swift` (`PlaylistsView`, `PlaylistBrowserModel`), `PlaylistRow` | Virtual grid; search; create menu (new playlist, smart playlist, import M3U8); favorites pinned as first card; play/shuffle; context menu; cover mosaics; empty state. | Search filters display name; favorites derived from track favorites; pinned favorites toggle persisted. |
| U-LIB-14 | Playlist context menu and dialogs | `Playlists/PlaylistsView.swift` (`playlistMenuItems`), `PlaylistDialog.swift` | Play, Shuffle, Play Next, Add to Queue, Pin/Unpin, Rename, Edit Rules (smart), Export M3U8, Delete (confirm). Dialogs: create, create from tracks, rename, import M3U8 preview (name), smart create/edit. | Favorites cannot rename/export/delete/edit rules; manual playlists only for membership; export filename `<name>_<epoch>.m3u8`. |
| U-LIB-15 | Playlist detail | `Playlists/PlaylistDetailView.swift` | Hero with mosaic/custom artwork, description, track count/duration, Play/Shuffle, Edit Cover/Remove Cover, smart Edit Rules, ellipsis menu; search/sort; reorder when showing playlist order; track table; remove track. | Reorder only for manual, non-favorites, unsorted/no-search, >1 track; cover JPEG/PNG; missing playlist placeholder. |
| U-LIB-16 | Smart playlist editor | `Playlists/SmartPlaylistCreationView.swift`, `SmartPlaylistFilters.swift`, `SmartPlaylistMood.swift` | Name; Filters/Mood tabs. Filters: match all/any across groups, add/remove groups and rules; fields genre, artist, year, BPM, play count, duration, bitrate, favorite, addedAt; operators is/isNot/contains/gt/lt/gte/lte/between/inLastDays. Mood: energy/danceability heatmap drag + range sliders, brightness range, coverage. Limit toggle with count + order; live updating. | Default limit count 25; new rules empty; live updating true; max rules from `SmartPlaylistConfig.maxRules`; custom locale number parsing; mood requires analysis enabled. |
| U-LIB-17 | Search | `Search/SearchView.swift`, `Search/SearchModel.swift` | Debounced search input (300 ms); sections for tracks (3-row carousel), albums, artists, playlists (mosaic), composers; play track from result list; context menus; open detail; retry on error; empty state; keeps query/results across navigation. | Results refresh after library/playlist/favorite changes without clearing visible results; composer result opens composer explorer (detail shortcut not ported). |
| U-LIB-18 | Create playlist from selection | `ContentView` environment `createPlaylistFromTracks`, `PlaylistBrowserModel.dialog`, `PlaylistDialog` | Any track context menu/album menu can open New Playlist seeded with selected track IDs; create then opens the new playlist. | Dialog selection list bypasses track-table selection. |

## U-PLAY — playback surfaces

| ID | Surface / entry | Paths and symbols | Actions and behavior | State / defaults |
| --- | --- | --- | --- | --- |
| U-PLAY-01 | Mini-player layout | `MiniPlayer/MiniPlayerView.swift`, `MiniPlayerLayout.swift`, `MiniPlayerMainControl` | Normal (square artwork) and compact modes; resize edges/corners; only bottom edge changes panel height; pin/unpin; close reopens main; saved placement/display; panels lyrics/queue; hover overlay controls. | Normal control height = width; compact 155; min 320×155; panel min 200; width 320...600; normal artwork crossfade. |
| U-PLAY-02 | Mini-player transport and panels | `MiniPlayerPlaybackControls`, `MiniPlayerPanelControls`, `MiniPlayerFavoriteButton`, `MiniPlayerNormalControl`, `MiniPlayerCompactControl` | Artwork/title/artist, favorite, seek with elapsed/duration, shuffle/previous/play/next/repeat. Lyrics/Queue glass tabs; volume button expands a 5 s auto-collapsing slider; language menu when timed lyrics carry translations/romanization. Right-click track menu omits main-window actions. | Volume expanded/collapsed width 150.8/88; tab selection; panel height remembered per window until closed. |
| U-PLAY-03 | Fullscreen player | `Playback/FullscreenPlayerView.swift` (`FullscreenPlayerView`, `FullscreenPlayerControls`, `FullscreenPlayerLayout`) | Close/Escape; "Now Playing" header; Lyrics/Up Next tabs; artwork, title/artist (opens Track Info), favorite, seek, shuffle/previous/play/next/repeat, mute/volume. Responsive scale 1...1.45; max 900 height; 640 max side. | Panel defaults nil for square layouts, lyrics for wide; controls scale with window; open/close animation 0.5 s. |
| U-PLAY-04 | Fullscreen artwork and background | `FullscreenPlayerView.artwork`, `VinylArtwork`, `BlurredArtworkBackground`, `LivingArtworkBackground`, `LivingArtworkMesh`, `SolidArtworkBackground` | Artwork square vs vinyl; living vs solid background; living style mesh vs blurred; artwork crossfade; play scale animation; vinyl rotation. Right-click artwork opens current-track menu. | Settings defaults: square, living, mesh, crossfade on. Metal-backed backgrounds. |
| U-PLAY-05 | Lyrics panel | `Playback/LyricsPlaybackPanel.swift`, `PlaybackLyricsView`, `FullscreenLyricsView`, `PreparedPlaybackLyrics` | Loads current lyric, parses credit, builds auxiliary tracks; plain text scroll or timed view; empty/loading/invalid states; header language menu. | Per-track preparation cancellation; plain text selectable; credit links limited to http(s). |
| U-PLAY-06 | Timed lyrics interactions | `PlaybackLyricsView`, `FullscreenLyricsView`, `PlaybackLyricLine`, `KaraokeLyricsText`, `LyricsInterludeDots`, `LyricsFollowState`, `LyricsLineSpring`, `LyricsAuxiliaryMenu` | Follow current line; user scroll pauses following and resumes after 3 s idle; click a line to seek; word-level karaoke sweep; duet right alignment; background-vocal secondary lines; interlude dots; romanization (aligned per word when possible); translation; credit row; glow; reduced motion/contrast adaptations. | Follow anchor 112 (64 compact); UI refresh per frame for word timing, 30 Hz for line timing; language choices persist across tracks. |
| U-PLAY-07 | Queue | `Playback/QueueDrawer.swift`, `FullscreenPlayerView.queuePanel`, `TrackTable` queue mode | Header count/mood indicator/scroll-to-current/close. Current marker + playing bars; click selects; drag reorder; right-click menu (remove/play next/queue/favorite/navigation); artwork thumbnails. | Queue max size service-owned; reorder before next id; reveals current on request. |
| U-PLAY-08 | Track Info | `Playback/TrackInfoDrawer.swift`, `TrackInfoSelection`, `TrackInfoDetails` | Scrollable artwork, title, album/artist, quality badge (Lossy/Lossless/Hi-Res/DSD), details rows: artist, genre, year, composer, disc, track, play count, label, release/original date, copyright, ISRC, duration, format, bitrate, sample rate, bit depth, codec, BPM, file size, path. Loading/unavailable states. | Track re-read from library on revision; selection text enabled; empty rows hidden. |
| U-PLAY-09 | Find Lyrics | `Playback/FindLyricsModal.swift`, `LyricsSearchPreview` | Title/artist/duration form; Search; results list with provider/format/duration; raw/preview toggle; select to apply; optional export/save-to-file switch; error states. | Width 896, height 600; preview preference persisted (`lyrics.find.renderPreview` false); save-file toggle. |
| U-PLAY-10 | Metadata editor | `Playback/MetadataEditModal.swift`, `MetadataEditModel.swift` | Info/Lyrics tabs. Info fields: title, artist, album, album artist, genre, composer, release date, original date, track/total, disc/total, BPM, label, ISRC; change/export artwork; save/cancel/reload. Lyrics tab is a monospaced plain-text editor. | Loads metadata + original artwork; numeric fields digits-only; date validation; save returns write/refresh/playback failure stages. |
| U-PLAY-11 | Equalizer | `Playback/PlaybackEqualizerSection.swift`, separate `Window(id:"equalizer")` | Power toggle; preset picker; profile menu (new/rename/delete); preamp + 10 band vertical sliders −12...+12 dB; stereo-width gauge/slider 0...200%; profile name dialogs. | Presets service-owned; built-ins cannot rename/delete; stereo width disabled when unavailable. |
| U-PLAY-12 | Mood Radio | `TrackContextMenu`, `QueueDrawer.MoodRadioIndicator`, `HomeAnalytics`, `PlaybackModel.startMoodRadio` | Start Mood Radio from an analyzed track; queue header shows active indicator; context menu item only when analysis enabled and track is eligible. | Eligibility and batch/refill behavior are Domain/shared; UI shows state only. |

## U-SET — Settings

| ID | Surface / entry | Paths and symbols | Actions and behavior | State / defaults |
| --- | --- | --- | --- | --- |
| U-SET-01 | Settings shell | `Settings/SettingsView.swift`, `SettingsSection.swift`, `SettingsCategory` | Left category list: General, Library, Integrations, Playback, Mobile Devices, About. Right content; placeholder when a service is missing. Category can be requested from the menu (`showSettings`). | Default category General; switching destination away resets to General. |
| U-SET-02 | General → behavior | `GeneralSettingsView.swift` (`BehaviorSettingsSection`) | Start at login switch (SMAppService; approve link when required); automatic update checks switch. | Start-at-login reflects macOS; disabled in UI tests. Updates service-owned. |
| U-SET-03 | Appearance | `AppearanceSettingsSection.swift`, `AppearanceColorPicker.swift`, `AppearanceState.swift` | Language picker (12 languages); theme system/light/dark/black; primary color presets/custom picker. | Defaults: English, system theme, `#E11D48`. Persisted under `appearance.*`. |
| U-SET-04 | Tray settings | `TraySettingsSection.swift`, `TrayPreferences.swift` | Show menu-bar icon; mode menu or pill; pill theme; panel theme. Rows hidden when icon off. | showIcon true, mode menu, both themes system. **(macOS-only)** |
| U-SET-05 | Library → folders and actions | `LibrarySettingsView.swift`, `LibraryFoldersSection.swift`, `LibrarySettingsModel` | Add folder (NSOpenPanel), remove folder (confirm), Optimize Search, Sync Library; busy/progress modal with current path and Cancel; failure list with reasons. | Folder list service-owned; controls disabled while locked; progress modal non-dismissable. |
| U-SET-06 | Library → analysis | `LibraryAnalysisSection.swift`, `AnalysisSettingsModel` | Enable analysis; analyzed/total and percent; failures list with paths and Retry; worker slider 1...`maxWorkers`, saved on release. | Initial UI worker 2; enabled false until service loads; controls disabled while busy. |
| U-SET-07 | Library → delimiters and interval | `LibrarySettingsView` delimiters section, `DelimiterInput.swift` | Editable token lists for artists, album artists, genres, composers; pending-resync warning; scan interval 15m/30m/1h/launch/manual. | Delimiters service-owned; save briefly locks library; interval options fixed. |
| U-SET-08 | Playback → general | `PlaybackGeneralSection.swift` | Prevent sleep; auto-advance notifications; max queue size 100/500/1000/2000/3000. | Service-owned snapshot; toggles disabled without playback. |
| U-SET-09 | Playback → player appearance | `PlaybackSettingsView.PlaybackPlayerSection` | Fullscreen artwork square/vinyl; fullscreen background living/solid; lyrics background solid/living; living style mesh/blurred; lyrics glow; artwork crossfade. | Defaults: square, living, living, mesh, glow on, crossfade on; living style disabled when neither background is living. |
| U-SET-10 | Playback → song transition | `PlaybackTransitionSection.swift` | Crossfade switch; duration 1...12 s; remembers last enabled duration. | Default 4 s; switch off keeps last duration; disabled slider when off. |
| U-SET-11 | Playback → normalization | `PlaybackNormalizationSection.swift` | Enable (requires analysis); mode track/album; target LUFS slider −24...−6 with marks at −20/−14/−10/−8; prevent clipping. | Defaults service-owned; disabled without analysis; target snapped to integer. |
| U-SET-12 | Integrations → Last.fm | `IntegrationsSettingsView.swift`, `LastFmSettingsModel` | Connect (opens browser), Connecting, Disconnect; connected username/avatar; failure view with dismiss; not-configured state. | Connection state service-owned; connect disabled while completing. |
| U-SET-13 | Integrations → local lyrics | `LocalLyricsSettingsSection.swift` | Prefer local lyrics; sidecar subfolder toggle + name; dedicated lyrics folder toggle + folder picker; supported extension list; save errors. | Settings service-owned; default initial values from service; subfolder name validated. |
| U-SET-14 | Integrations → lyrics plugins | `LyricsPluginsSettingsSection.swift`, `LyricsPluginsSettingsModel` | Install ZIP; provider list with enable switch, bundled/installed/version/status/homepage, drag reorder, remove; global format priority reorder. | New providers enabled; bundled providers reorderable/disableable; errors shown under providers. |
| U-SET-15 | Integrations → artist artwork plugins | `ArtistArtworkPluginsSettingsSection.swift` | Automatic fetch toggle; install ZIP; provider list with enable switch, version/status/homepage, drag reorder, remove. | Automatic fetch service-owned; new providers enabled; bundled/invalid markers. |
| U-SET-16 | Mobile devices | `MobileDevicesSettingsView.swift`, `MobileDevicesModel`, `PairingRequestModal` | Pairing QR with copy link/refresh; local addresses (Wi-Fi/Ethernet/VPN/link-local/other); 30 s discovery status/retry; trusted device list with online badge, platform/version/fingerprint, incompatibility, last sync; open device sync; revoke. Pairing request modal approves/denies a phone. | QR high error correction with centered app icon; pairing URI includes selected address; revoke disabled while syncing. **(desktop-host role)** |
| U-SET-17 | Mobile library sync | `MobileLibrarySyncView.swift`, `MobileLibrarySyncModel` | Back; device name/online; Sync/Cancel; scope entire library or selected artists/albums/genres/playlists; search/select rows; progress; last synced; replace confirmation; insufficient-storage modal. | Default scope `.all`; selection per kind; ignores older plan snapshots; sync requires online device + host. **(desktop-host role)** |
| U-SET-18 | About | `AboutSettingsView.swift` | App icon/name/version; GitHub, Sponsor, License, Third-Party Licenses links; Open Application Data Folder. | Data folder disabled when unknown. **(macOS-specific links)** |
| U-SET-19 | App updates | `AppUpdates.swift`, `AirmedyApp` app menu | Check for Updates (Sparkle); automatic checks toggle; unavailable state hides/disables. | Sparkle only when configured with a 32-byte public key. **(macOS-only updater)** |

### Settings/default register

Defaults defined in UI/Presentation files (service-owned values are marked and
are recorded by Thoth's audit):

| Setting | Default |
| --- | --- |
| Start at login | macOS `SMAppService` current status (off until registered) |
| Automatic update checks | Sparkle saved preference; disabled when updater unavailable |
| App language | `en` |
| Theme | `system` |
| Primary color | `#E11D48` |
| Show menu-bar icon | `true` |
| Tray mode / theme / panel theme | `menu` / `system` / `system` |
| Library scan interval | `1h` (options 15m/30m/1h/launch/manual) |
| Delimiters (artists, album artists, genres, composers) | `[";", "\\", ","]` |
| Analysis enabled / workers (UI initial) | `false` / `2` (max from service) |
| Prevent sleep | `false` (service snapshot) |
| Auto-advance notifications | `true` (service snapshot) |
| Max queue size | `1000` (options 100/500/1000/2000/3000) |
| Fullscreen artwork | `square` |
| Fullscreen background | `living` |
| Lyrics background | `living` |
| Living artwork style | `mesh` |
| Lyrics glow | `true` |
| Artwork crossfade | `true` |
| Crossfade | `0` (off); enabling uses `4` s; range 1...12 s |
| Normalization | `false`, track mode, `-14` LUFS, prevent clip `true` |
| Equalizer | `false`, `flat`, preamp `0`, stereo width `100` |
| Local lyrics | prefer local `true`, sidecar subfolder `false` (`lyrics`), dedicated folder `false` |
| Smart playlist limit | disabled, count `25`, order `random`; live updating `true` |
| Find Lyrics preview | `false` |


## U-TRAY — menu bar

| ID | Surface / entry | Paths and symbols | Actions and behavior | State / defaults |
| --- | --- | --- | --- | --- |
| U-TRAY-01 | Status item / pill rendering | `Tray/TrayController.swift`, `Tray/TrayPill.swift`, `TrayPreferences.swift` | Menu-bar item with template icon or Now Playing pill; pill shows title • artist, artwork, play state, spectrum bars; theme resolution; click toggles panel; right/Control-click opens menu. | Item shown by default; pill width/height fixed by renderer; 60 Hz spectrum. **(macOS-only)** |
| U-TRAY-02 | Tray player panel | `Tray/TrayPanelView.swift`, `TrayPanelState`, `TrayPanelPalette` | 310×170 rounded panel: artwork (opens app), title/artist marquee, favorite, seek bar with preview and 1.5 s pending fallback, shuffle/previous/play/next/repeat; scale/fade 0.24 s; hides on outside click; keeps panel open on item click focus loss. | Panel theme independent; black/light/dark palettes; no track shows "No track playing". **(macOS-only)** |
| U-TRAY-03 | Tray context menu | `TrayController.showMenu` | Show Airmedy, Quit. Show restores/raises an eligible player window, else opens main. | Quit awaits shutdown. **(macOS-only)** |
| U-TRAY-04 | Pill spectrum rules | `TrayRules` in `TrayPreferences.swift` | Bar height = `maxHeight · level · arch^(1−level)`, arch = `0.35 + 0.65·sin^1.5`, rise rate 0.25+0.45·response, fall 0.08+0.22·response; response peaks at 40%; no levels rest at 2 pt. | Pure rules unit-testable. **(macOS-only)** |

## U-DLG — shared dialogs and primitives

| ID | Surface / entry | Paths and symbols | Actions and behavior | State / defaults |
| --- | --- | --- | --- | --- |
| U-DLG-01 | Modal/dialog primitives | `Shared/Modal/AppModal.swift`, `AppButton`, `AppTextField`, `AppSelect`, `AppSlider`, `AppTabs`, `LiquidGlass*` | Consistent glass modal chrome, title/header trailing, content + actions, cancel/default shortcuts, field labels, search fields, sliders, tabs, menus, tooltips. | Default/cancel keyboard shortcuts; interactive-dismiss disabled during saves. |
| U-DLG-02 | Error and confirmation alerts | `ContentView` alerts; feature views | Playlist delete confirm, export error, library errors, player error, metadata errors, plugin errors, sync errors. Standard OK/Cancel, destructive roles. | Localized keys; errors surfaced as alert text. |
| U-DLG-03 | Pairing request | `Settings/PairingRequestModal.swift` | Show requesting device name/platform/fingerprint; Approve/Deny. | Timeout/response handled by PairingService. |
| U-DLG-04 | Playlist editor | `Playlists/PlaylistDialog.swift` | Text field, create/rename/import confirmation, progress, errors; disable empty name/saving. | Name trimmed; import preview seeds name. |
| U-DLG-05 | Equalizer profile dialogs | `PlaybackEqualizerSection` | New/rename profile name dialog; delete confirmation. | Confirm disabled for empty name; built-ins protected. |

## Shared UI primitives and visual machinery

These files are used by the rows above; they are listed once so the port does
not re-invent shared pieces.

| Group | Files | Used by | Contract |
| --- | --- | --- | --- |
| Controls and glass chrome | `Shared/AppButton.swift`, `AppSelect.swift`, `AppSlider.swift`, `AppTextField.swift`, `AppTabs.swift`, `AppTabsBackdrop.swift`, `AppTabSwitcher.swift`, `LiquidGlassButtonGroup.swift`, `LiquidGlassButton.swift`, `LiquidGlassIconButton.swift`, `LiquidGlassInput.swift`, `LiquidGlassSelect.swift`, `LiquidGlassTabGroup.swift`, `LiquidGlassMenuPopover.swift`, `LiquidGlassContextMenu.swift`, `StaticButtonStyle.swift` | Every screen and dialog | Consistent focus/press states, default/cancel shortcuts, glass materials, menu sections, selection traits. |
| Layout and identity | `Shared/DetailHero.swift`, `ArtworkCard.swift`, `TrackCard.swift`, `EmptyPlaceholder.swift`, `MarqueeText.swift`, `PlayPauseIcon.swift`, `Theme/ThemePalette.swift`, `LibraryScrollPosition.swift`, `Layout/DrawerContentInset.swift` | Home, library headers, footer, drawers | Hero artwork/title/play/shuffle/cover-edit slots; marquee with fade/pause; scroll restoration by ID; animated content inset. |
| Lists and drag | `Shared/VirtualTable.swift`, `VirtualGrid.swift`, `Playback/TrackTableViewport.swift`, `Library/AlbumListCell.swift`, `Library/RecentlyAddedGridCell.swift`, `Library/GroupedAlbumTracks.swift`, `Library/GroupedAlbumTracksView.swift`, `Shared/VerticalReorderDrag.swift`, `Settings/PluginReorderRow.swift` | Library, queue, recently added, plugin settings | Reusable AppKit cells, selection/reveal by ID, artwork cancellation on reuse, grouped album/disc rows, drag reorder with neighbor offsets. |
| Lyrics rendering | `Playback/PlaybackLyricsView.swift`, `FullscreenLyricsView.swift`, `PlaybackLyricLine.swift`, `KaraokeLyricsText.swift`, `LyricsAuxiliaryMenu.swift`, `Shared/LyricsDisplayNames.swift`, `LyricsFollowState.swift`, `LyricsInterludeDots.swift`, `LyricsLineSpring.swift`, `FullscreenLyricAppearance.swift`, `LyricsSearchPreview.swift`, `RawLyricsPanel.swift` | Player, mini player, Find Lyrics | Plain/timed content, follow/browse state, word sweep, duet/background lines, interlude dots, translation/romanization, credit, preview. |
| Mini-player internals | `MiniPlayer/MiniPlayerMainControl.swift`, `MiniPlayerNormalControl.swift`, `MiniPlayerCompactControl.swift`, `MiniPlayerPanelControls.swift`, `MiniPlayerPlaybackControls.swift`, `MiniPlayerFavoriteButton.swift`, `MiniPlayerTransitionControl.swift` | Mini player | Mode crossfade, hover controls, volume expansion, glass tabs, transport. |
| Playback visuals | `Playback/PlaybackArtworkImage.swift`, `BlurredArtworkBackground.swift`, `LivingArtworkBackground.swift`, `LivingArtworkMesh.swift`, `VinylArtwork.swift`, `SeekPreviewState.swift` | Fullscreen, mini player, footer | Artwork crossfade, blurred/living backgrounds, vinyl rotation, seek preview/pending semantics. |
| Settings models and rows | `Settings/PlaybackSettingsView.swift`, `Playback/PlaybackSettingRows.swift`, `Library/AnalysisSettingsModel.swift`, `Library/LibrarySettingsModel.swift`, `Settings/LastFmSettingsModel.swift`, `Settings/LyricsPluginsSettingsModel.swift`, `Settings/MobileDevicesModel.swift`, `Playback/PlaybackModel.swift` | Settings and player | Observable models that observe services, serialize commands, surface errors and own transient UI state. |

## Screens/actions not represented by a unique surface ID

These are cross-cutting behaviors already covered by the rows above; they are
listed so the port does not lose them:

- Marquee text with fade and optional pause (used in footer, mini player, tray).
- Context-click target that opens menus at the pointer on cards and artwork.
- Drag-to-reorder for playlists (sidebar), queue, playlist tracks and plugin
  providers/formats.
- Accessibility identifiers and custom actions throughout; every row action
  exposes a "Track options" custom action.
- Reduced motion, reduced transparency and increased contrast branches.
- Localized number/date/duration formatting via the current locale.
