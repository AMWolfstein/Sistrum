# Library import and metadata (`D-LIB`)

Sources: `Airmedy/Domain/Library/*`, `Airmedy/Application/Library/*`,
`Airmedy/Infrastructure/Library/*`, `Airmedy/Infrastructure/Metadata/*`,
`Airmedy/Infrastructure/SQLite/SQLiteStore.swift`, `catalog/library`, `catalog/metadata`.
Tests: `LibraryServiceTests`, `MetadataEditTests`, `LibraryTests`, `SQLiteTests`.

## Import pipeline

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LIB-01 | A library is a set of *folders* (security-scoped bookmarks on macOS), not a parent/child tree of independent roots. Adding a folder that duplicates or is covered by an existing folder fails with `duplicateFolder`/`coveredFolder`. | `Application/Library/LibraryService.swift`; `LibraryServiceTests.testParentReplacesChildWithoutDeletingTracksAndDuplicatesFail` | MUST. Android needs an equivalent URI/tree identity and the same containment check. |
| D-LIB-02 | Recognized audio extensions are exactly `mp3, flac, m4a, wav, ogg, opus, aiff, aif, ape, wv, dsf, dff` (lowercased path extension). | `Infrastructure/Library/NativeLibraryFiles.swift` (`extensions`) | MUST. |
| D-LIB-03 | Directory walks do not follow symlinks and reject symlinked entries; hidden/non-audio files are skipped. Unreadable subdirectories do not abort the whole scan. | `NativeLibraryFiles.swift` | MUST for safety; error behavior should match (skip file, continue). |
| D-LIB-04 | A file's identity is derived from its path: `LibraryIdentity` hashes the path (MD5) into a deterministic UUIDv3-shaped ID. The same path imported again yields the same track ID. | `Infrastructure/Library/LibraryIdentity.swift` | MUST. Sync and playlists depend on stable IDs. |
| D-LIB-05 | Import reconciliation is incremental per folder: unchanged files (same path, size, mtime) are not re-extracted; changed files are re-extracted in place; files that disappeared are deleted; new files are inserted. | `LibraryService`, `NativeLibraryFiles` | MUST. Play counts and favorites must survive a re-scan. |
| D-LIB-06 | Extraction runs with bounded concurrency (single library run at a time); a second concurrent run is rejected as `busy`, not queued. | `LibraryService`; `LibraryServiceTests.testCancellationSingleRunAndBoundedWorkersDoNotPurgeExistingTracks` | MUST. |
| D-LIB-07 | Cancelling an import never purges existing tracks. An *accepted* add (already committed request) survives cancellation of the originating UI task. | `LibraryServiceTests.testAcceptedAddSurvivesOriginatingTaskCancellation` | MUST. |
| D-LIB-08 | A per-file extraction failure is recorded and does not abort the folder; the remaining files import. | `LibraryServiceTests.testMultiFolderBackfillAndPerFileFailure` | SHOULD. Surface failed-file counts the same way. |
| D-LIB-09 | If a folder is temporarily inaccessible, its tracks are **not** deleted and the schema/scan generation is not advanced. | `LibraryServiceTests.testInaccessibleFolderDoesNotDeleteTracksOrAdvanceSchemaVersion` | MUST. Otherwise a detached SD card wipes the library. |
| D-LIB-10 | An interval scheduler triggers background syncs at the validated interval; it has a startup delay, a manual trigger, and reschedules when the interval changes. | `LibraryService`; `LibraryServiceTests.testSchedulerStartupDelayManualLaunchAndIntervalReschedule` | SHOULD. Android should use WorkManager with the same interval set. |
| D-LIB-11 | Re-splitting raw tags after a delimiter change does not re-read files; it only recomputes entity rows from the stored raw strings. | `LibraryService`; `LibraryServiceTests.testAddSkipChangedAndRemovedFilesAndResplitWithoutReextracting` | MUST. |
| D-LIB-12 | Changing the delimiter signature invalidates and rebuilds artist/album-artist/genre/composer relationships in the same transaction as the settings save. | `SQLiteStore.saveSettings`; `LibraryService` | MUST. |
| D-LIB-13 | Deleting a folder is a *committed library deletion*: it removes its tracks, fixes the preload/current track, and rewrites a saved queue. | `LibraryServiceTests.testCommittedLibraryDeletionsUpdatePreloadCurrentTrackAndSavedQueue` | MUST. |
| D-LIB-14 | Favorites are toggled through `LibraryService` and notify only favorite listeners, not the whole library. | `LibraryServiceTests.testToggleFavoritePersistsAndNotifiesOnlyFavoriteListeners` | MUST. |

## Tag extraction

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LIB-15 | Tags are read through TagLib, exposed via the `NativeTagLib` package. Fields map to title, sort title, artists, album artist, album, genre, composer, year/original date, track/disc number, duration, bit depth, sample rate, codec, format, ReplayGain tags, embedded lyrics. | `Infrastructure/Library/TagLibMetadataExtractor.swift`; `Packages/NativeTagLib` | MUST. Android must map its extractor into the same field set, including disc/track totals. |
| D-LIB-16 | Embedded artwork is accepted only for JPEG/PNG, at most 32 MiB, at most 16384 px per side, at most 40 megapixels. Other formats/sizes are ignored, not fatal. | `Airmedy/Infrastructure/Library/NativeMetadataArtworkFiles.swift` | MUST. |
| D-LIB-17 | Artwork is cached content-addressed at 64 px and 640 px variants; the hash of the source bytes names the files. Missing variants are regenerated on demand. | `Infrastructure/Library/DiskArtworkCache.swift` | MUST. Cache is disposable; DB must not point at absolute paths. |
| D-LIB-18 | Artist images fetched from plugins are capped at 32 MiB before decode. | `Infrastructure/Library/NativeLibraryFiles.swift` (artist cap) | MUST. |
| D-LIB-19 | Missing or malformed tags fall back to file-name-derived values; extraction never throws away an otherwise valid audio file. | `TagLibMetadataExtractor`, `NativeLibraryFiles` | SHOULD. Record exact fallback fields in implementation tests. |
| D-LIB-20 | Track duration comes from decoded audio metadata, not from file size estimates; analysis and playback trust the same duration. | `TagLibMetadataExtractor`, `SQLiteStore` | MUST. |

## Metadata editing

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LIB-21 | Edits are validated before any write: dates per `D-DOM-32`, numbers numeric, and required fields non-empty. Invalid input is rejected without touching the file. | `MetadataUpdate.swift`; `MetadataEditTests.testFormLoadsRawTagsAndRejectsInvalidInputWithoutWriting` | MUST. |
| D-LIB-22 | The writer preserves unedited tags. Only fields present in the edit payload are rewritten; date aliases (e.g. `DATE`, `YEAR`, `ORIGINALDATE`) are cleared so no stale alias survives. | `Infrastructure/Library/TagLibMetadataWriter.swift`; `MetadataEditTests.testRoundTripFormatsRetainsUneditedTagsAndClearsDateAliases` | MUST. The alias purge list is the desktop contract. |
| D-LIB-23 | After writing, the file is re-read and the written values are verified by round-trip. A mismatch is an error, not a silent success. | `TagLibMetadataWriter`; `MetadataEditTests` | MUST. |
| D-LIB-24 | Artwork replacement is all-or-nothing; a failed write leaves the original bytes intact. Removing artwork is distinct from not touching it. | `NativeMetadataArtworkFiles`; `MetadataEditTests.testArtworkPreservationReplacementAndFailedWritesLeaveOriginalBytes` | MUST. |
| D-LIB-25 | Concurrent metadata saves are rejected (`busy`); a writer failure restores the previous playback state. | `LibraryService`; `MetadataEditTests.testConcurrentSaveIsRejectedAndWriterFailureRestoresPlayback` | MUST. |
| D-LIB-26 | If the file write commits but the DB update fails, the error identifies the committed file and a retry reconciles DB and file instead of rewriting tags blindly. | `LibraryService`; `MetadataEditTests.testDatabaseFailureReportsCommittedFileAndRetryReconciles` | MUST. This is the crash-consistency boundary. |
| D-LIB-27 | A successful edit updates relationships and the search index, clears stored lyrics for that track (the audio may now be different), and preserves user data (favorites, play counts, playlist membership). | `LibraryService`; `MetadataEditTests.testSaveUpdatesRelationshipsSearchAndClearsLyricsPreservingUserData` | MUST. |
| D-LIB-28 | Playback is reconciled after an edit: unchanged current track keeps playing; position is clamped to a shortened duration; an edited preload is closed; a new selection wins over an in-flight edit. | `MetadataEditTests.testPlaybackRestoresStatesAndClampsPositionToUpdatedDuration`, `…NewPlaybackSelectionWins…` | MUST. |
| D-LIB-29 | The native decoder reopens the file after metadata replacement; it must not keep decoding the replaced inode. | `MetadataEditTests.testNativeDecoderReopensFileAfterMetadataReplacement` | MUST for Android's decoder lifecycle. |

## Home overview, entity details, sorting

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LIB-30 | Home overview ranks tracks by stored play/listening signals and hydrates rows after a library sync; it is a DB query, not a view computation. | `Infrastructure/SQLite/SQLiteHomeOverview.swift`; `LibraryServiceTests.testHomeOverviewRanksTracksAndHydratesAfterLibrarySync` | MUST. |
| D-LIB-31 | Entity details (artist/album/genre/composer) de-duplicate credit paths and group in playback order; large albums are not truncated by the detail query. | `SQLiteEntityDetails.swift`; `ArtistDetailsTests` | MUST. |
| D-LIB-32 | Albums use ordered album credits when present, otherwise de-duplicated track credits; grouping falls back to creation date for undated albums. | `SQLiteStore`; `ArtistDetailsTests.testGroupedOrderMatchesPlaybackAndDoesNotTruncateLargeAlbums` | MUST. |
| D-LIB-33 | Album release/original dates are stored as partial dates (`2023-08`, `1991`) and must not be normalized to full dates. | `MetadataEditTests`; `ArtistDetailsTests` | MUST. |
| D-LIB-34 | Recently-added uses creation order, a limit, and album artwork as fallback when the track has none. | `SQLiteStore`; `SQLiteTests.testRecentlyAddedUsesCreationOrderLimitAndAlbumArtworkFallback` | SHOULD. |
