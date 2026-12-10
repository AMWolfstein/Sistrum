# Settings, database and migrations (`D-DB`)

Sources: `Airmedy/Infrastructure/SQLite/**` (16 files + 15 migrations),
`Airmedy/Infrastructure/Logging/*`, `Airmedy/App/AppBootstrap.swift`,
`catalog/database`. Tests: `SQLiteTests` (452 lines), `RotatingLogFileTests`,
`LibrarySettingsTests`.

## Store identity and pragmas

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DB-01 | One app-scoped `SQLiteStore` actor owns the single connection; all services use repository ports, never a second connection. | `SQLiteStore.swift`, `AppBootstrap` | MUST. Android: one Room/SQLite database instance. |
| D-DB-02 | `PRAGMA busy_timeout = 5000`, `foreign_keys = ON`, journal mode `WAL`, `synchronous = NORMAL`. Foreign keys are enforced per connection. | `SQLiteConnection.swift`; `SQLiteTests.testFreshStoreAndReopenHaveOneMigrationAndRequiredPragmas` | MUST. |
| D-DB-03 | `application_id = 0x414D4E41` ("AMNA") marks an Airmedy native database. A database without this ID (e.g. a desktop Go DB) is rejected **without modification**. | `SQLiteConnection`, migration V001; `SQLiteTests.testUnmarkedDesktopDatabaseIsRejectedWithoutChanges` | MUST. Do not adopt an arbitrary SQLite file. |
| D-DB-04 | Release database path is `<Application Support>/misa198.airmedy/airmedy.sqlite`; DEBUG uses `misa198.airmedy-dev`. Android uses app-private storage with the same product-directory concept. | `SQLiteStore`; `catalog/database` | MUST (name/identity), platform path MAY differ. |
| D-DB-05 | On the first non-DEBUG open, a legacy `AirmedyNative` directory is moved to `misa198.airmedy` before creating the new directory or starting the file log. If the destination already exists, the legacy directory is left untouched. | `SQLiteStore`; `SQLiteTests.testMovingExistingStoragePreservesDatabaseAndArtwork`, `…ExistingDestinationDoesNotOverwriteOldStorage` | MUST for upgrade data retention. |
| D-DB-06 | The development directory is never migrated into production and vice versa. | `SQLiteTests.testProductMigrationLeavesDevelopmentStorageUntouched` | MUST. |
| D-DB-07 | A corrupt database is not deleted or reset; opening fails and the error is reported. A later repair can reopen the same store instance. | `SQLiteTests.testCorruptFileIsNotReset`, `testOpenFailureCanBeRepairedAndRetriedWithSameStore` | MUST. Silent data loss is forbidden. |
| D-DB-08 | Schema history is validated: unknown/future versions, gaps, or out-of-order migration IDs are rejected. | `SQLiteTests.testFutureOrGappedHistoryAndInvalidMigrationOrderAreRejected` | MUST. |

## Migrations

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DB-09 | Migrations V001…V015 run in one `BEGIN IMMEDIATE` transaction; success records exactly one version row, failure rolls back every pending change and can be retried. | `SQLiteMigrations.swift`; `SQLiteTests.testUpgradePreservesRecordsAndIsIdempotent`, `testFailedUpgradeRollsBackAllPendingChangesAndCanRetry` | MUST. |
| D-DB-10 | A failed *first* migration leaves the file unclaimed (no `application_id`/schema), so it is not mistaken for a valid DB. | `SQLiteTests.testFailedFirstMigrationLeavesDatabaseUnclaimed` | MUST. |
| D-DB-11 | Cancellation before commit rolls back; cancellation during an open/migration never creates a partial schema. | `SQLiteTests.testCancelledMigrationDoesNotCreateSchema`, `testCancellationBeforeCommitRollsBackWrites` | MUST. |
| D-DB-12 | V001 native storage: `app_settings` (single row `id=1`), library folders, tracks, albums, artists/credits, genres, composers, join tables, schema/version marker. | `SQLiteMigration+V001NativeStorage.swift` | MUST. Table/column names are the compatibility surface for imported data. |
| D-DB-13 | V002 library import: per-file scan state (path, size, mtime, generation) and folder/bookmark identity needed for incremental reconciliation. | `+V002LibraryImport` | MUST. |
| D-DB-14 | V003 library analysis: track feature rows, analysis settings (enabled, workers), analysis/percentile generations, pending/failed counters. | `+V003LibraryAnalysis` | MUST. |
| D-DB-15 | V004 playback state: saved queue (original/active order, current, shuffle, repeat), position, volume, EQ profile, crossfade/rate. | `+V004PlaybackState` | MUST. |
| D-DB-16 | V005 listening history: sessions, playback attempts with start/end/outcome, per-track play counts, daily per-device stats. | `+V005ListeningHistory` | MUST. |
| D-DB-17 | V006 playlists: playlist rows (kind, smart config JSON), ranked membership, pinned sidebar order. | `+V006Playlists` | MUST. |
| D-DB-18 | V007 search index: maintained folded-token index over titles/artists/albums/genres/composers. | `+V007SearchIndex` | MUST. |
| D-DB-19 | V008 lyrics plugins: installed provider rows, provider order, enabled flags, format order. | `+V008LyricsPlugins` | MUST. |
| D-DB-20 | V009 lyrics: per-track cached lyric + parse metadata, local-lyrics settings (folder, subfolder, prefer-local). | `+V009Lyrics` | MUST. |
| D-DB-21 | V010 mobile sync: sync scopes/plans, asset manifests, receipts, reconciliation state, daily attempt stats. | `+V010MobileSync` | MUST. |
| D-DB-22 | V011 artist artwork plugins: provider rows, order, enablement, automatic-fetch settings. | `+V011ArtistArtworkPlugins` | MUST. |
| D-DB-23 | V012 MusicBrainz cache: response cache keyed by request identity with expiry. | `+V012MusicBrainzCache` | MUST. |
| D-DB-24 | V013 artist artwork lookup: resolved artist→artwork records and source metadata. | `+V013ArtistArtworkLookup` | MUST. |
| D-DB-25 | V014 MusicBrainz cache retention: retention/cleanup columns or indexes; expired cache rows are deleted, not kept forever. | `+V014MusicBrainzCacheRetention` | SHOULD. |
| D-DB-26 | V015 artist artwork automatic fetch: opt-in state and per-artist fetch bookkeeping. | `+V015ArtistArtworkAutomaticFetch` | SHOULD. |

## Settings

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DB-27 | `app_settings` is a single row (`id = 1`): `library_sync_interval`, `artist_delimiters`, `album_artist_delimiters`, `genre_delimiters`, `composer_delimiters`, `delimiters_signature`. Delimiter lists are stored as ordered JSON. | `SQLiteStore` (`loadSettings`/`saveSettings`) | MUST. |
| D-DB-28 | Settings are validated before saving; an invalid settings write leaves the previous row intact. | `SQLiteStore.saveSettings`, `LibrarySettings.validate` | MUST. |
| D-DB-29 | Saving settings and rebuilding relationships is one transaction; a failure in re-split does not leave new delimiters with old artist rows. | `SQLiteStore.saveSettings` | MUST. |
| D-DB-30 | Playback/listening/analysis/lyrics/plugin preferences each have typed accessors; no service reads raw `app_settings` SQL. | `SQLitePlayback`, `SQLiteListening`, `SQLiteAnalysis`, `SQLiteLyrics`, `SQLiteLyricsPlugins` | SHOULD. Keeps schema changes local. |
| D-DB-31 | Bound text parameters preserve quotes, Unicode and NUL bytes; no string interpolation into SQL. | `SQLiteTests.testBoundTextPreservesQuotesUnicodeAndNullBytes` | MUST. |
| D-DB-32 | Foreign keys and unique constraints are actually enforced; an FK violation rolls back the statement, not the whole connection. | `SQLiteTests.testForeignKeysUniqueConstraintsAndTransactionRollback` | MUST. |

## Logging

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-DB-33 | Log subsystem is `misa198.airmedy`; log file rotates at **10 MiB**, keeps **7 days**, and rotated files are gzip-compressed ZIP archives. | `Infrastructure/Logging/AppLog.swift`, `RotatingLogFile.swift`; `RotatingLogFileTests` | SHOULD. Android: rotating file logger with the same retention. |
| D-DB-34 | Logging never blocks playback and never logs secrets (Last.fm session key, pairing private keys, full plugin payloads). | `AppLog`, `LastFmService`, `PairingService` | MUST. |
| D-DB-35 | A logging failure is non-fatal; the app continues without file logs. | `RotatingLogFile` | MUST. |
