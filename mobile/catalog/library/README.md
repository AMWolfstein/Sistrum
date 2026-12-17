# Library

Home and Library let listeners browse their local music, search its metadata, and start playback from the current selection. Android owns its browse state and reads from the local Room library. [Playlists](../playlists/README.md) owns manual and smart playlist membership.

## Platform status

| Surface | Shared | Android |
| --- | --- | --- |
| Home and Recently Added | Track identity and library models | Compose sections and Library grid backed by Room |
| Browse, sort, and alphabetical index | Metadata models and validation | ViewModels and lazy lists |
| Library Search | Projected playlists and search rules | Room candidate lookup and Kotlin ranking |
| Detail actions | Playback queue and playlist mutation contracts | Compose menus and sheets |

## Ownership and data flow

```mermaid
flowchart LR
    Library["Local Room library"] --> Browse["Android Library ViewModels"]
    History["Local listening history"] --> Browse
    Playlists["Playlist projection"] --> Browse
    Browse --> UI["Home, Library, Search, and details"]
    UI -->|"Ordered track IDs and selection"| Playback["PlaybackController"]
    UI -->|"Favorites and membership edits"| Edits["PlaylistService"]
```

| Owner | Responsibility |
| --- | --- |
| Shared | [Library.kt](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/domain/Library.kt) defines track, artist, album, genre, composer, and folder models. [SmartPlaylist.kt](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/smart/SmartPlaylist.kt) defines rule configs. |
| Android | [LocalLibraryRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt) exposes Room projections. [LibraryTracksViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryTracksViewModel.kt) and the other Library ViewModels prepare results for Compose. |

## Shared contract

The local library supplies stable track IDs and metadata. Browse hands playback a collection of track IDs and a starting selection. For example, tapping `t2` in a filtered list of `[t1, t2, t3]` selects `t2` in that collection. Playback resolves those IDs against local files. [Local library repository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt) · [Shared playback queue](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt)

## Behavior

### Home and Recently Added

Home shows up to 28 tracks per section. **Keep listening** uses recent listening activity, newest first. **Most played** includes positive play counts, highest first. **You seem to have forgotten** sorts by fewest plays, then oldest metadata update. Sort title and track ID break remaining ties. A newly added track with zero plays and no sessions can appear in You seem to have forgotten while the other two sections are hidden. A section with one track uses one row, and larger sections use two horizontally scrolling rows. Tapping a card starts playback from that track in its section. [Home](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/HomeContent.kt) · [Home queries](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryDao.kt)

Library links to Search, Artists, Albums, Tracks, Genres, Composers, and Playlists. Below the links, Recently Added shows up to 50 local tracks, newest by creation date first. It is hidden when empty. Tapping a card starts playback from that track in the grid's order. A missing cover uses the music-note fallback. [Library](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryContent.kt)

### Browse and sort

Tracks and Albums open with playback controls above the results. Pull down to reveal the inline filter. It matches displayed title and artist without regard to case or diacritics. Artist, Genre, and Composer lists filter by displayed name. For example, `di giua` finds `Đi Giữa Trời`. The alphabetical index follows the filtered rows and uses the current alphabetical sort key. Tracks and Albums show it for Name and Artist. Artists, Genres, and Composers show it for Name. An album grid index jump targets the row containing the first matching album. [Virtual list](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/LibraryVirtualList.kt)

| List | Sort options in both directions |
| --- | --- |
| Tracks | Name, Artist, Duration, Album, Year, Release Date, Original Date, Play Count, Disc Number, Track Number, Album Artist, Composer, Date Added |
| Albums | Name, Artist, Year, Date Added |
| Artists, Genres, Composers | Name, Date Added |

Track and album Name sorts use the projected sort title, then sort artist and ID. Other track and album sorts break ties with sort title and ID, apart from Android's undated track group described below. Track Album uses the album sort title when supplied. Album Year comes from the album release date, and Album Date Added can fall back to track creation date. Sort field and direction are stored separately for each list. [Track sort](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryTracksViewModel.kt) · [Album sort](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryAlbumsViewModel.kt)

| Track sort | Date source in priority order |
| --- | --- |
| Year | Track release date → track original date → album release date, compared by year |
| Release Date | Track release date → track original date → album release date, compared at stored precision |
| Original Date | Track original date → track release date → album original date → album release date, compared at stored precision |

For a track with an original date of `1998-06`, an album release date of `2001`, and a blank track release date, Year uses `1998` and Release Date uses `1998-06`. Items without an effective date sort first ascending and last descending. Android keeps the undated track group newest-added first in either direction, then uses title and ID. [Track comparator](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryTracksViewModel.kt)

### Search

Library Search shows horizontal sections for Tracks, Albums, Artists, Playlists, and Composers, with tracks arranged three per column. Android debounces nonempty input by 200 ms. A blank query shows a prompt, and a completed query with no matches shows an empty state. Search folds case and diacritics and requires every query token to prefix a word in the item's searchable fields. Exact field matches rank first, then field phrase prefixes, then other token matches. Sort name and ID break ties. Track fields include title, artist, album, and genres. Albums match title and artist, playlists match name and description, and artists and composers match name. For example, `dc elec` can match an AC/DC track tagged Electronic. [Search model](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibrarySearchViewModel.kt) · [Search index](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/search/LocalSearchService.kt)

Tapping a track plays the ranked track results from that track. Tapping an album, artist, playlist, or composer opens its detail by ID. Returning to Search retains the query. [Search screen](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibrarySearchContent.kt)

### Detail pages and playback order

| Detail | Track selection and order |
| --- | --- |
| Album | Groups by album ID. Rows follow disc number, track number, then stored order, with missing numbers last. The hero sums nonnegative durations, displaying `4:43` for 283 seconds or `1:00:00` for 3,600 seconds. |
| Artist, Genre, Composer | Group by entity ID. Albums sort by sort title, sort artist, and ID. Group actions use the entity's tracks in album and disc/track order. An artist with one track on a compilation plays that track from Artist Details. Opening the compilation shows the full album. |
| Playlist | Resolves current membership against available library rows in membership order. A playlist containing `[t2, missing, t1]` shows `[t2, t1]` when only those two tracks exist in the library. Favorites and editing follow the [playlist contract](../playlists/README.md). |

Play and Shuffle use the displayed collection. A track tap starts from the selected row in that collection. On the Albums browse screen the collection follows the visible album order, with each album's tracks in detail order. [Album details](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/AlbumDetailsViewModel.kt) · [Artist details](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/ArtistDetailsViewModel.kt) · [Playlist details](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaylistDetailsViewModel.kt)

### Track Info and context actions

Track Info uses local metadata and can show an audio quality badge before the audio file is available. The subtitle prefers the tagged album artist, then the track artist, alongside the album title when present. Populated rows appear in the following order.

1. Artist, Genre, Year, Composer, Disc, Track, Play Count, and Label
2. Release Date, Original Date, Copyright, and ISRC
3. Duration, Format, Bitrate, Sample Rate, Bit Depth, Codec, BPM, and File Size

Release Date and Original Date show the stored track values at their original precision. For example, `1998-06` remains `1998-06`, and a blank Original Date has no row even if the sort can fall back to another date. [Track Info](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/TrackInfoContent.kt)

Track menus provide Play Next, Add to Queue, Track Info, Find Lyrics, a Favorites toggle, and Add to Playlist where the surface supports them. The current track hides both queue actions. A different track already in the queue can still move to Play Next. Go to Album and Go to Artist resolve library IDs. Multiple linked artists open a submenu. Playlist detail track menus omit Add to Playlist and retain the Favorites toggle. Editable manual playlist details also offer Remove from Playlist. Album menus apply actions to the album's ordered tracks, and Add to Queue appears when at least one can be added. For example, removing track 8 from a manual playlist changes that playlist's membership while the album continues to show track 8. [Track menu](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/TrackContextMenu.kt) · [Album menu](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/AlbumContextMenu.kt)

## Android

Compose uses keyed lazy rows and grids so a filter or index jump can work without eagerly creating the full list. Long presses and More Options route through the shared Compose action menu, which delegates queue and playlist changes through callbacks. Track Info and Find Lyrics open sheets. Adding a track to Favorites requests confirmation haptic feedback. [Virtual list](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/LibraryVirtualList.kt) · [Track context menu](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/TrackContextMenu.kt)

## Persistence and lifecycle

- Android observes Room flows and stores each list's sort and the album layout in [LibraryDisplayPreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryDisplayPreferences.kt). Search switches candidate streams as the debounced query changes.
- Folder scans add, update, and remove local tracks in the Room library; playlist edits update the local projection immediately. [Local library repository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt) · [Playlist behavior](../playlists/README.md#behavior)

## Invariants

- Group and navigate by library IDs. Identically titled albums or identically named artists remain distinct.
- Use the displayed result order for playback and resolve row actions against the current selection. Keep entity playback scoped when an album contains tracks by multiple artists.
- Preserve stored date precision in Track Info and apply date fallbacks only when building sort keys.

## Verification

- Android host coverage includes [track sorting and Home](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/LibraryTracksViewModelTest.kt), [album browse](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/LibraryAlbumsViewModelTest.kt), [Search](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/LibrarySearchViewModelTest.kt), [saved display preferences](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryDisplayPreferencesTest.kt), and [Track Info](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/components/TrackInfoContentTest.kt).
- Parity host tests cover browse sorting, search, and library screens under [parity/browse](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/browse) and [parity/search](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/search).
- For UI changes, use a populated local library to check the pull-down filter, index jumps after filtering, opening a detail and returning to Search, the selected track and queue order, and menu previews and feedback on supported hardware. The connected device suite ran on an Android 15 ARM64 phone for the M002 local verification pass; the manual populated-library checks above were not performed.
