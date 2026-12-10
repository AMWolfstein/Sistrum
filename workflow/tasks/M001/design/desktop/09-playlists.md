# Playlists and smart rules (`D-PLN`)

Sources: `Airmedy/Domain/Playlist/*`, `Airmedy/Application/Playlists/PlaylistService.swift`,
`Airmedy/Infrastructure/SQLite/SQLitePlaylists.swift`,
`Airmedy/Infrastructure/Library/NativePlaylistFiles.swift`, `catalog/playlists`.
Tests: `PlaylistTests` (920 lines), `LexoRank` vectors in `PlaylistTests`.

## Playlist model

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-PLN-01 | Three playlist kinds: manual, smart, and the virtual Favorites view. A playlist has its own ID, so duplicate names are distinct playlists. | `Domain/Playlists/Playlist.swift`; `catalog/playlists` | MUST. |
| D-PLN-02 | Membership is `(playlistID, trackID, rank)` with a LexoRank string; the same track cannot appear twice in one playlist. | `SQLitePlaylists`, `LexoRank` | MUST. Unique constraint on (playlist, track). |
| D-PLN-03 | New membership appends after the current last rank; moving an item computes a rank between its neighbours, not a full renumber. | `PlaylistService`; `PlaylistTests.testOrderingAppendsMovesAndKeepsLexicalOrder` | MUST. |
| D-PLN-04 | Deleting a track from the library cascades to playlist membership; deleting a playlist deletes its membership rows. | `SQLitePlaylists`; `PlaylistTests.testStoredMembershipOrderMovesAndCascades` | MUST. |
| D-PLN-05 | Creating a playlist with tracks preserves the supplied order and rolls back completely on failure. | `PlaylistTests.testCreatePlaylistWithTracksPreservesOrderAndRollsBackOnFailure` | MUST. |
| D-PLN-06 | Service validates names/rules before writing and publishes a change notification only after commit. | `PlaylistTests.testServiceValidatesBeforeWritingAndPublishesChanges` | MUST. |
| D-PLN-07 | Pinned sidebar order is independent of playlist membership ranking; dragging clamps at the ends and moves only crossed rows. | `PlaylistTests.testPinnedSidebarDragClampsAndSlidesOnlyCrossedRows` | SHOULD for UI. |
| D-PLN-08 | Browser filters localize "Favorites" and order duplicate names by playlist ID (stable, deterministic). | `PlaylistTests.testBrowserFiltersLocalizedFavoritesAndOrdersDuplicateNamesByID` | MUST for matching list order. |
| D-PLN-09 | The track context menu ends with a destructive "Remove from playlist" entry only for manual playlists; smart playlists do not offer destructive removal. | `PlaylistTests.testTrackMenuEndsWithDestructiveRemovalOnlyForManualPlaylists` | SHOULD for UI parity. |

## Smart playlists

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-PLN-10 | Smart rules support match `all`/`any` with nested groups; the desktop JSON is decoded as-is and re-encoded without losing unknown-but-tolerated structure. | `SmartPlaylistCreation.swift`; `PlaylistTests.testSmartConfigDecodesDesktopJSONAndValidates` | MUST. |
| D-PLN-11 | A rule is `(field, operator, value)` over track/album/artist metadata (title, artist, album, genre, year, duration, rating/play counts, favorite, date added). Operators include equals/not equals/contains/not contains/starts/ends/less/greater/between/in range. | `SmartPlaylist.swift` | MUST. Copy the operator set exactly; the UI and SQL translation both depend on it. |
| D-PLN-12 | The SQL translation is the desktop one, asserted by `testWhereClauseMatchesDesktopTranslation`; values are bound, never interpolated. | `SmartPlaylistCreation.swift`; `PlaylistTests` | MUST. |
| D-PLN-13 | Evaluation order: filter → sort → limit. `effectiveLimit` caps the result and treats 0/absent as unlimited per source. | `PlaylistTests.testEffectiveLimitAndOrder` | MUST. |
| D-PLN-14 | Smart playlists are *live*: they are re-evaluated from current library data on read, not materialized at creation. Favorites is frozen/live per the desktop rule. | `PlaylistTests.testSmartPlaylistsLiveFrozenAndFavorites` | MUST. |
| D-PLN-15 | Mood-generated playlists emit constrained rules only (feature ranges), so they remain editable smart playlists. | `PlaylistTests.testMoodPlaylistSelectionProducesOnlyConstrainedRules` | MUST. |
| D-PLN-16 | An invalid smart config is rejected at save time with a validation error; it is never stored and then ignored at read time. | `PlaylistTests.testSmartPlaylistFilterDraftValidatesAndPreservesGroups` | MUST. |

## M3U8 import/export

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-PLN-17 | Export writes UTF-8 with header `#EXTM3U` then `#EXTENC:UTF-8`, one entry per track in membership order. | `NativePlaylistFiles`, `PlaylistService`; `PlaylistTests.testM3U8ExportWritesOrderedUTF8MetadataAndSmartResults` | MUST. Byte-level assertion: header is exactly `"#EXTM3U\n#EXTENC:UTF-8\n"`. |
| D-PLN-18 | Each entry carries `#EXTINF:<whole seconds>,<artist> - <title>` followed by the absolute file path; durations are truncated to integer seconds. Missing artist/title degrade gracefully. | `NativePlaylistFiles`; `PlaylistTests` | MUST. |
| D-PLN-19 | Export is atomic: the destination file is replaced only after a complete successful write; failure or cancellation preserves the previous destination. | `PlaylistTests.testM3U8ExportPreservesDestinationOnFailureOrCancellation` | MUST. |
| D-PLN-20 | Export of a smart playlist writes its current evaluated results in order. | `PlaylistTests.testM3U8ExportWritesOrderedUTF8MetadataAndSmartResults` | MUST. |
| D-PLN-21 | Import requires the `#EXTM3U` header; a missing header is rejected without creating a playlist. | `PlaylistTests.testM3U8RejectsMissingHeaderAndCancellationDoesNotCreatePlaylist` | MUST. |
| D-PLN-22 | Import maps paths to existing library tracks, preserves file order, and skips entries that do not resolve or are not audio; unresolved entries do not fail the whole import. | `PlaylistTests.testM3U8ImportPreservesOrderAndValidatesWatchedFiles` | MUST. |
| D-PLN-23 | Imported files are watched for later availability; a file that reappears is picked up by the normal library reconciliation, not by the playlist itself. | `PlaylistTests`, `catalog/playlists` | SHOULD. |
| D-PLN-24 | Import/export caps the file at 16 MiB; larger files are rejected before parsing. | `NativePlaylistFiles` | MUST. |
| D-PLN-25 | Cancellation of an import leaves no playlist row and no membership rows. | `PlaylistTests.testM3U8RejectsMissingHeaderAndCancellationDoesNotCreatePlaylist` | MUST. |

## Favorites

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-PLN-26 | Favorites is represented by `tracks.is_favorite`, not a playlist row; membership is therefore never stale. | `SQLiteStore`, `PlaylistService` | MUST. |
| D-PLN-27 | The Favorites cover is derived from the first four favorite tracks; adding/removing a favorite refreshes only that cover. | `PlaylistTests.testFavoritesCoverImportSurvivesConcurrentCleanupAndFailedReplacement` | SHOULD. |
| D-PLN-28 | Favorite toggles are idempotent and survive a concurrent library cleanup or a failed cover replacement. | `PlaylistTests` | MUST. |
