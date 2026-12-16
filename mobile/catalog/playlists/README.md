# Playlists

Android shows playlists from the local library and edits them immediately on the device. The app owns its editor, ordering, and local projection. Shared logic defines the smart-playlist rules, limits, and assessment helpers. There is no remote reconciliation or desktop sync. [SmartPlaylist](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/smart/SmartPlaylist.kt) · [LocalPlaylistRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/LocalPlaylistRepository.kt)

## Platform status

| Capability | Shared | Android |
| --- | --- | --- |
| Create, rename, delete, add or remove tracks, and set or clear covers | — | Compose dialogs and Room projection |
| Favorites | — | Star actions and derived membership from the track flag |
| Reorder membership | — | Drag handles in playlist detail, lexicographic ranking |
| Smart playlists | Rule model, validation, JSON codec, and ordering | Rule editor and SQLite rule queries |
| Pin and reorder playlists | — | Pin any playlist except Favorites; drag within the pinned section; order stored locally |
| M3U8 import/export | — | System file picker and M3U8 codec |

## Ownership and data flow

| Layer | Ownership |
| --- | --- |
| SharedLogic | `SmartPlaylistConfig`, rule fields, operators, groups, limit/sort options, validation, and JSON encoding. [Smart playlists](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/smart/SmartPlaylist.kt) |
| Android | `LibraryPlaylistsViewModel` and `PlaylistDetailsViewModel` edit playlists through `PlaylistService`, which writes to `LocalPlaylistRepository` and the local database. `PlaylistService` emits change events for readers. [List model](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryPlaylistsViewModel.kt) · [Detail model](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaylistDetailsViewModel.kt) · [Playlist service](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/PlaylistService.kt) · [Repository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/LocalPlaylistRepository.kt) |

## Shared contract

Manual playlist membership is stored in saved order using lexicographic positions, so moves rewrite only the moved row. Smart playlists evaluate configured rules each time they are opened when `liveUpdating` is enabled (otherwise they serve the snapshot taken when rules were saved). A smart playlist can contain up to 16 rules; rules combine with All/Any groups. Fields include Genre, Artist, Year, BPM, Play Count, Duration, Bitrate, Energy, Danceability, Brightness, Is Favorite, and Added At. Limits support track count and ordering by Random, Album, Artist, Genre, Title, or Most Played. [Smart playlist model](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/smart/SmartPlaylist.kt) · [SQL projection](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/SmartPlaylistSql.kt)

A mutation affects only the local device. Removing `t2` from playlist `p` removes that membership; adding `[t1, t2, t3]` in order appends accordingly. Favorites membership is derived from the track favorite flag, so a favorite change updates Favorites without editing manual playlist memberships. [Playlist service](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/PlaylistService.kt)

## Behavior

- **Browsing and playback.** Favorites appears first (localized), with remaining playlists ordered by pinned section then name and ID. Playlist details use saved membership order and skip tracks absent from the local library. For membership `[t2, missing, t1]`, the visible order is `[t2, t1]` and tapping the second row starts at `t1`. [Browser ordering](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/PlaylistBrowser.kt) · [Detail model](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaylistDetailsViewModel.kt)
- **Creation and membership.** Saving `  Road Trip  ` from the Playlists editor opens a local manual playlist named `Road Trip`, with an optional photo cover. Track choices update the local projection. Adding `[t1, t2, t3]` in that order to `[t2]` displays `[t2, t1, t3]`. Removing `t2` then displays `[t1, t3]`. [List model](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryPlaylistsViewModel.kt) · [Repository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/LocalPlaylistRepository.kt)
- **Favorites.** The star represents the track favorite flag. Starring an unfavorited track in the player adds it immediately. Favorites supports cover editing and has fixed metadata and derived membership order. [Favorite updates](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/FavoriteUpdates.kt)
- **Cover selection.** A custom cover takes precedence. Clearing it falls back to the first four distinct member covers as a two-by-two mosaic, the first cover if one to three are available, or a placeholder. Favorites uses a star placeholder. [Playlist cover rules](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/artwork/PlaylistCover.kt) · [Cover request](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/PlaylistCoverRequest.kt)
- **Smart playlists.** Create or edit rules from the playlists area. Live-updating lists rerun their rule query on open; mood rules require Library Analysis to be enabled and can filter on Energy, Danceability, and Brightness. Unsupported saved rule shapes stay unchanged until edited. [Smart editor](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/SmartPlaylistEditorSheet.kt) · [Smart playlist draft](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/SmartPlaylistDraft.kt)
- **Pinning and M3U8.** Playlists except Favorites can be pinned and reordered inside the pinned section; Favorites is fixed outside that section. Playlist export writes an M3U8 file through the system picker; import previews an M3U8 file, resolves its entries against the local library, and creates a local playlist. [Pinned order](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/PinnedPlaylistOrder.kt) · [M3U8 codec](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/M3U8Codec.kt) · [Export picker](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/PlaylistExportPicker.kt)

## Android

Reorder is available from the detail menu, with drag handles and a Done action. Holding a handle lifts its row; while it is held the list scrolls only by reorder auto-scroll, which starts at the edges of the area left visible by the page header and navigation chrome. Dropping a track queues one local membership move using lexicographic ranking. Favorites omits Reorder, and smart playlists keep their membership locked. [Detail controls](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaylistDetailsContent.kt) · [Reorder model](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaylistDetailsViewModel.kt) · [Playlist ordering](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/PlaylistOrdering.kt)

The creation and edit dialogs accept an optional photo. An unreadable Android picker selection is ignored, so creation can still save the playlist without a custom cover. The list and detail menus offer Edit and Delete for manual playlists, and Delete asks for confirmation. [Dialog](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/CreatePlaylistDialog.kt) · [List actions](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryPlaylistsViewModel.kt)

## Persistence and lifecycle

Room stores playlists, membership rows with lexicographic ranks, smart rules JSON, and artwork keys in the app database. Pending-list ordering and local edits are stored on device only; no playlist data is sent over the network. [Local playlist DAO](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/playlists/LocalPlaylistDao.kt) · [Local library storage](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt)

## Invariants

- Keep playlist IDs and track IDs stable across edits on the device.
- Use track favorite state for Favorites membership. A favorite removal removes the track from Favorites while preserving its membership in manual playlists.
- Smart rule JSON validates fields, operators, and value shapes; unknown names are rejected rather than reaching storage queries.

## Verification

- Shared tests cover smart playlist validation, encoding, and rule behavior. [SmartPlaylistParityTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/smart/SmartPlaylistParityTest.kt) · [PlaylistParityTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/playlists/PlaylistParityTest.kt)
- Android host tests cover list and detail models, visible membership, drag-to-anchor mapping, and export/restore. [LibraryPlaylistsViewModelTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/LibraryPlaylistsViewModelTest.kt) · [PlaylistDetailsViewModelTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/screens/PlaylistDetailsViewModelTest.kt) · [PlaylistDetailsReorderTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/screens/PlaylistDetailsReorderTest.kt) · [PlaylistExportRestoreTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/playlists/PlaylistExportRestoreTest.kt)
- Compose tests cover list and detail controls. Instrumented tests require an authorized device or emulator and were not run for the M002 local verification pass. [LibraryPlaylistsContentTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryPlaylistsContentTest.kt) · [PlaylistDetailsContentTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/screens/PlaylistDetailsContentTest.kt)

Focused runtime checks from the repository root:

```bash
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest --tests '*Smart*'
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests '*PlaylistParityTest' --tests '*PlaylistDetailsReorderTest' \
  --tests '*PlaylistDetailsViewModelTest' --tests '*LibraryPlaylistsViewModelTest'
```
