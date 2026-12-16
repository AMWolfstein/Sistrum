package com.amwolfstein.sistrum.library.storage

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.SupportSQLiteConnection
import androidx.sqlite.execSQL

/**
 * The authoritative native schema, ported statement for statement from the
 * pinned desktop migrations `SQLiteMigration+V001NativeStorage.swift`,
 * `SQLiteMigration+V002LibraryImport.swift`,
 * `SQLiteMigration+V003LibraryAnalysis.swift`,
 * `SQLiteMigration+V006Playlists.swift` and
 * `SQLiteMigration+V007SearchIndex.swift`. The one Android-only addition
 * is the V003 column `app_settings.mood_formula_version` (D-ANL-17, see
 * `parity/corrections.md`).
 *
 * Table and column names are the compatibility surface: later Android tasks
 * append migrations and must keep these statements immutable.
 */
internal data class LocalMigration(
    val version: Int,
    val name: String,
    val statements: List<String>,
)

internal object AirmedyLocalSchema {
    val migrations: List<LocalMigration>
        get() = listOf(
            V001_NATIVE_STORAGE,
            V002_LIBRARY_IMPORT,
            V003_LIBRARY_ANALYSIS,
            V004_PLAYLISTS,
            V005_SEARCH_INDEX,
            V006_LISTENING_HISTORY,
            V007_MUSICBRAINZ_CACHE,
            V008_LOCAL_LYRICS,
            V009_ARTIST_ARTWORK,
            V010_LYRICS_PLUGINS,
        )

    private val V001_NATIVE_STORAGE = LocalMigration(
        version = 1,
        name = "native_storage",
        statements = listOf(
            """
            CREATE TABLE schema_migrations (
                version INTEGER PRIMARY KEY CHECK (version > 0),
                name TEXT NOT NULL,
                applied_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
            )
            """.trimIndent(),
        ),
    )

    private val V002_LIBRARY_IMPORT = LocalMigration(
        version = 2,
        name = "library_import",
        statements = listOf(
            """
            CREATE TABLE artists (
                id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, sort_name TEXT NOT NULL,
                normalization_key TEXT NOT NULL UNIQUE,
                artwork_key_manual TEXT, artwork_key_local TEXT, artwork_key_online TEXT,
                created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE albums (
                id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, sort_title TEXT NOT NULL,
                normalization_key TEXT NOT NULL UNIQUE,
                release_date TEXT NOT NULL DEFAULT '', original_date TEXT NOT NULL DEFAULT '',
                copyright TEXT NOT NULL DEFAULT '', artwork_key TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE genres (
                id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, normalization_key TEXT NOT NULL UNIQUE
            )
            """.trimIndent(),
            """
            CREATE TABLE composers (
                id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, normalization_key TEXT NOT NULL UNIQUE
            )
            """.trimIndent(),
            """
            CREATE TABLE tracks (
                id TEXT PRIMARY KEY NOT NULL, path TEXT NOT NULL UNIQUE,
                title TEXT NOT NULL, sort_title TEXT NOT NULL,
                album_id TEXT REFERENCES albums(id) ON DELETE SET NULL,
                release_date TEXT NOT NULL DEFAULT '', original_date TEXT NOT NULL DEFAULT '',
                track_number INTEGER NOT NULL DEFAULT 0,
                total_tracks INTEGER NOT NULL DEFAULT 0,
                disc_number INTEGER NOT NULL DEFAULT 0,
                total_discs INTEGER NOT NULL DEFAULT 0,
                duration INTEGER NOT NULL DEFAULT 0,
                bitrate INTEGER NOT NULL DEFAULT 0,
                sample_rate INTEGER NOT NULL DEFAULT 0,
                bit_depth INTEGER NOT NULL DEFAULT 0,
                format TEXT NOT NULL DEFAULT '',
                codec TEXT NOT NULL DEFAULT '',
                artwork_key TEXT NOT NULL DEFAULT '',
                raw_artist_names TEXT NOT NULL DEFAULT '',
                raw_album_artist_names TEXT NOT NULL DEFAULT '',
                raw_genre_names TEXT NOT NULL DEFAULT '',
                raw_composer_names TEXT NOT NULL DEFAULT '',
                copyright TEXT NOT NULL DEFAULT '',
                label TEXT NOT NULL DEFAULT '',
                isrc TEXT NOT NULL DEFAULT '',
                bpm INTEGER NOT NULL DEFAULT 0, play_count INTEGER NOT NULL DEFAULT 0,
                is_favorite INTEGER NOT NULL DEFAULT 0 CHECK (is_favorite IN (0, 1)),
                other_metadata TEXT NOT NULL DEFAULT '{}', file_size INTEGER NOT NULL DEFAULT 0,
                mtime INTEGER NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE watched_folders (
                id TEXT PRIMARY KEY NOT NULL, path TEXT NOT NULL UNIQUE,
                bookmark_data BLOB NOT NULL, created_at TEXT NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE track_artists (
                track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                artist_id TEXT NOT NULL REFERENCES artists(id) ON DELETE CASCADE,
                position INTEGER NOT NULL, PRIMARY KEY (track_id, artist_id)
            )
            """.trimIndent(),
            "CREATE INDEX idx_track_artists_artist_id ON track_artists(artist_id, track_id)",
            """
            CREATE TABLE track_album_artists (
                track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                artist_id TEXT NOT NULL REFERENCES artists(id) ON DELETE CASCADE,
                position INTEGER NOT NULL, PRIMARY KEY (track_id, artist_id)
            )
            """.trimIndent(),
            "CREATE INDEX idx_track_album_artists_artist_id ON track_album_artists(artist_id, track_id)",
            """
            CREATE TABLE track_genres (
                track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                genre_id TEXT NOT NULL REFERENCES genres(id) ON DELETE CASCADE,
                position INTEGER NOT NULL, PRIMARY KEY (track_id, genre_id)
            )
            """.trimIndent(),
            "CREATE INDEX idx_track_genres_genre_id ON track_genres(genre_id, track_id)",
            """
            CREATE TABLE track_composers (
                track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                composer_id TEXT NOT NULL REFERENCES composers(id) ON DELETE CASCADE,
                position INTEGER NOT NULL, PRIMARY KEY (track_id, composer_id)
            )
            """.trimIndent(),
            "CREATE INDEX idx_track_composers_composer_id ON track_composers(composer_id, track_id)",
            """
            CREATE TABLE album_artists (
                album_id TEXT NOT NULL REFERENCES albums(id) ON DELETE CASCADE,
                artist_id TEXT NOT NULL REFERENCES artists(id) ON DELETE CASCADE,
                position INTEGER NOT NULL, PRIMARY KEY (album_id, artist_id)
            )
            """.trimIndent(),
            "CREATE INDEX idx_album_artists_artist_id ON album_artists(artist_id, album_id)",
            """
            CREATE TABLE lyrics (
                track_id TEXT PRIMARY KEY NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                meta_content TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE app_settings (
                id INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
                library_sync_interval TEXT NOT NULL DEFAULT '1h'
                    CHECK (library_sync_interval IN ('manual', 'launch', '15s', '15m', '30m', '1h')),
                artist_delimiters TEXT NOT NULL DEFAULT '[";","\\\\",","]',
                album_artist_delimiters TEXT NOT NULL DEFAULT '[";","\\\\",","]',
                genre_delimiters TEXT NOT NULL DEFAULT '[";","\\\\",","]',
                composer_delimiters TEXT NOT NULL DEFAULT '[";","\\\\",","]'
             )
            """.trimIndent(),
            "INSERT INTO app_settings (id) VALUES (1)",
            """
            CREATE TABLE library_sync_state (
                id INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
                delimiters_signature TEXT NOT NULL DEFAULT '',
                metadata_schema_version INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL
            )
            """.trimIndent(),
            "INSERT INTO library_sync_state (id, updated_at) VALUES (1, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))",
            "CREATE INDEX idx_tracks_album_id ON tracks(album_id)",
            "CREATE INDEX idx_tracks_sort_title ON tracks(sort_title, id)",
        ),
    )

    private val V003_LIBRARY_ANALYSIS = LocalMigration(
        version = 3,
        name = "library_analysis",
        statements = listOf(
            "ALTER TABLE app_settings ADD COLUMN library_analysis_enabled INTEGER NOT NULL DEFAULT 0 CHECK (library_analysis_enabled IN (0,1))",
            "ALTER TABLE app_settings ADD COLUMN library_analysis_workers INTEGER NOT NULL DEFAULT 2",
            "ALTER TABLE app_settings ADD COLUMN mood_derivation_version INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE app_settings ADD COLUMN mood_formula_version INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE app_settings ADD COLUMN analysis_generation INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE app_settings ADD COLUMN percentile_generation INTEGER NOT NULL DEFAULT -1",
            "ALTER TABLE tracks ADD COLUMN analysis_pending_mask INTEGER NOT NULL DEFAULT 3",
            "CREATE INDEX idx_analysis_pending ON tracks(created_at,id) WHERE analysis_pending_mask != 0",
            """
            CREATE TABLE track_analysis_components (
                track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                component TEXT NOT NULL CHECK (component IN ('ffmpeg','aubio')),
                version INTEGER NOT NULL,
                status TEXT NOT NULL CHECK (status IN ('complete','failed')),
                PRIMARY KEY(track_id,component)
            )
            """.trimIndent(),
            """
            CREATE TABLE track_features (
                track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
                analyzed_at TEXT NOT NULL,
                loudness_lufs REAL, loudness_range REAL, true_peak REAL, rms REAL, crest REAL,
                spectral_centroid REAL, spectral_rolloff REAL, spectral_flatness REAL, spectral_flux REAL, zcr REAL,
                tempo REAL, onset_variance REAL,
                energy REAL, danceability REAL, brightness REAL, mood_version INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            """
            CREATE TABLE feature_percentiles (
                feature_name TEXT PRIMARY KEY,
                p1 REAL NOT NULL, p5 REAL NOT NULL, p50 REAL NOT NULL, p95 REAL NOT NULL, p99 REAL NOT NULL,
                computed_at TEXT NOT NULL
            )
            """.trimIndent(),
        ),
    )

    /**
     * Desktop V006 at its final shape: playlist rows (including the seeded
     * Favorites system row), ranked membership with cascades, pinned order and
     * the numeric smart-rule indexes. Timestamps are ISO-8601 UTC text.
     */
    private val V004_PLAYLISTS = LocalMigration(
        version = 4,
        name = "playlists",
        statements = listOf(
            """
            CREATE TABLE playlists (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                artwork_key TEXT,
                pinned_at TEXT,
                is_smart INTEGER NOT NULL DEFAULT 0 CHECK (is_smart IN (0,1)),
                rules TEXT,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                CHECK ((is_smart = 1) = (rules IS NOT NULL))
            )
            """.trimIndent(),
            "CREATE INDEX idx_playlists_pinned_at ON playlists(pinned_at)",
            """
            CREATE TABLE playlist_tracks (
                playlist_id TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                position TEXT NOT NULL,
                PRIMARY KEY (playlist_id, track_id)
            )
            """.trimIndent(),
            "CREATE INDEX idx_playlist_tracks_order ON playlist_tracks(playlist_id, position, track_id)",
            "CREATE INDEX idx_playlist_tracks_track_id ON playlist_tracks(track_id)",
            "CREATE INDEX idx_tracks_release_year ON tracks(CAST(substr(release_date,1,4) AS INTEGER))",
            "CREATE INDEX idx_tracks_bpm ON tracks(bpm)",
            "CREATE INDEX idx_tracks_duration ON tracks(duration)",
            "CREATE INDEX idx_tracks_bitrate ON tracks(bitrate)",
            "CREATE INDEX idx_tracks_play_count ON tracks(play_count)",
            "CREATE INDEX idx_tracks_created_at ON tracks(created_at)",
            "CREATE INDEX idx_track_features_energy ON track_features(energy)",
            "CREATE INDEX idx_track_features_danceability ON track_features(danceability)",
            "CREATE INDEX idx_track_features_brightness ON track_features(brightness)",
            """
            INSERT INTO playlists (id, name, created_at, updated_at)
            VALUES ('favorites', 'Favorites', strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
            """.trimIndent(),
        ),
    )

    /**
     * Desktop V007 equivalent: a folded-token table over the same document
     * fields. A plain index keeps the build host and every supported Android
     * SQLite build on the same path; token and phrase ranking are applied by
     * LocalSearchIndex after the indexed prefix lookup.
     */
    private val V005_SEARCH_INDEX = LocalMigration(
        version = 5,
        name = "search_index",
        statements = listOf(
            """
            CREATE TABLE search_documents (
                id INTEGER PRIMARY KEY,
                doc_type TEXT NOT NULL CHECK (doc_type IN ('track','album','artist','playlist','composer')),
                entity_id TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                name TEXT NOT NULL DEFAULT '',
                artist_names TEXT NOT NULL DEFAULT '',
                album_name TEXT NOT NULL DEFAULT '',
                genres TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                length INTEGER NOT NULL DEFAULT 0,
                UNIQUE (doc_type, entity_id)
            )
            """.trimIndent(),
            """
            CREATE TABLE search_tokens (
                doc_id INTEGER NOT NULL REFERENCES search_documents(id) ON DELETE CASCADE,
                field TEXT NOT NULL,
                position INTEGER NOT NULL,
                token TEXT NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE search_index_state (
                id INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
                initial_complete INTEGER NOT NULL DEFAULT 0 CHECK (initial_complete IN (0,1)),
                document_count INTEGER NOT NULL DEFAULT 0,
                total_length INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            """
            INSERT INTO search_index_state (id, initial_complete)
            SELECT 1, CASE WHEN (SELECT count(*) FROM tracks) > 0
                            OR (SELECT count(*) FROM playlists) > 1 THEN 0 ELSE 1 END
            """.trimIndent(),
            "CREATE INDEX idx_search_tokens_token ON search_tokens(token, doc_id)",
            "CREATE INDEX idx_search_tokens_doc ON search_tokens(doc_id, field, position)",
            """
            CREATE TRIGGER search_documents_after_insert AFTER INSERT ON search_documents BEGIN
                UPDATE search_index_state
                SET document_count = document_count + 1,
                    total_length = total_length + NEW.length
                WHERE id = 1;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER search_documents_after_length_update AFTER UPDATE OF length ON search_documents BEGIN
                UPDATE search_index_state
                SET total_length = total_length - OLD.length + NEW.length
                WHERE id = 1;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER search_documents_after_delete AFTER DELETE ON search_documents BEGIN
                UPDATE search_index_state
                SET document_count = document_count - 1,
                    total_length = total_length - OLD.length
                WHERE id = 1;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER tracks_search_after_delete AFTER DELETE ON tracks BEGIN
                DELETE FROM search_documents WHERE doc_type = 'track' AND entity_id = old.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER albums_search_after_delete AFTER DELETE ON albums BEGIN
                DELETE FROM search_documents WHERE doc_type = 'album' AND entity_id = old.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER artists_search_after_delete AFTER DELETE ON artists BEGIN
                DELETE FROM search_documents WHERE doc_type = 'artist' AND entity_id = old.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER composers_search_after_delete AFTER DELETE ON composers BEGIN
                DELETE FROM search_documents WHERE doc_type = 'composer' AND entity_id = old.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER playlists_search_after_delete AFTER DELETE ON playlists BEGIN
                DELETE FROM search_documents WHERE doc_type = 'playlist' AND entity_id = old.id;
            END
            """.trimIndent(),
        ),
    )

    /**
     * Listening history keeps the migrated sync-store table shape so records
     * written before T014 survive. The desktop FK cascade is provided by the
     * trigger: removing a track removes its raw history and per-day listening
     * rows, while source/day attempt totals stay as playback history.
     */
    private val V006_LISTENING_HISTORY = LocalMigration(
        version = 6,
        name = "listening_history_cleanup",
        statements = listOf(
            // The sync schema created these tables before the native ledger;
            // IF NOT EXISTS also makes this migration self-contained for a
            // native-only V001/V002 database used by recovery tests.
            """
            CREATE TABLE IF NOT EXISTS listening_sessions (
                id TEXT PRIMARY KEY NOT NULL, sourceDeviceId TEXT NOT NULL, trackId TEXT NOT NULL,
                startedAt INTEGER NOT NULL, endedAt INTEGER NOT NULL,
                listenedSeconds INTEGER NOT NULL, qualifiedPlay INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS playback_attempts (
                id TEXT PRIMARY KEY NOT NULL, sourceDeviceId TEXT NOT NULL, trackId TEXT NOT NULL,
                startedAt INTEGER NOT NULL, endedAt INTEGER NOT NULL, startPositionMs INTEGER NOT NULL,
                listenedSeconds INTEGER NOT NULL, endReason TEXT
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS daily_track_listening_stats (
                sourceDeviceId TEXT NOT NULL, localDate TEXT NOT NULL, trackId TEXT NOT NULL,
                listenedSeconds INTEGER NOT NULL, playCount INTEGER NOT NULL,
                PRIMARY KEY(sourceDeviceId, localDate, trackId)
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS daily_playback_attempt_stats (
                sourceDeviceId TEXT NOT NULL, localDate TEXT NOT NULL,
                attempts INTEGER NOT NULL, completed INTEGER NOT NULL, skipped INTEGER NOT NULL,
                stopped INTEGER NOT NULL, listenedSeconds INTEGER NOT NULL,
                PRIMARY KEY(sourceDeviceId, localDate)
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS listening_track_snapshots (
                track_id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL,
                album_title TEXT NOT NULL DEFAULT '',
                artwork_key TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS listening_track_snapshot_artists (
                track_id TEXT NOT NULL,
                artist_id TEXT NOT NULL,
                name TEXT NOT NULL,
                position INTEGER NOT NULL,
                PRIMARY KEY(track_id, artist_id)
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS listening_track_snapshot_genres (
                track_id TEXT NOT NULL,
                genre_id TEXT NOT NULL,
                name TEXT NOT NULL,
                position INTEGER NOT NULL,
                PRIMARY KEY(track_id, genre_id)
            )
            """.trimIndent(),
            """
            INSERT OR REPLACE INTO listening_track_snapshots
                (track_id, title, album_title, artwork_key)
            SELECT t.id, t.title, COALESCE(al.title, ''), COALESCE(t.artwork_key, '')
            FROM tracks t LEFT JOIN albums al ON al.id = t.album_id
            """.trimIndent(),
            """
            INSERT OR REPLACE INTO listening_track_snapshot_artists
                (track_id, artist_id, name, position)
            SELECT ta.track_id, a.id, a.name, ta.position
            FROM track_artists ta JOIN artists a ON a.id = ta.artist_id
            """.trimIndent(),
            """
            INSERT OR REPLACE INTO listening_track_snapshot_genres
                (track_id, genre_id, name, position)
            SELECT tg.track_id, g.id, g.name, tg.position
            FROM track_genres tg JOIN genres g ON g.id = tg.genre_id
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS listening_deleted_tracks (track_id TEXT PRIMARY KEY NOT NULL)
            """.trimIndent(),
            """
            CREATE TRIGGER IF NOT EXISTS tracks_listening_after_insert AFTER INSERT ON tracks BEGIN
                DELETE FROM listening_deleted_tracks WHERE track_id = new.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER IF NOT EXISTS tracks_listening_after_delete AFTER DELETE ON tracks BEGIN
                INSERT OR IGNORE INTO listening_deleted_tracks (track_id) VALUES (old.id);
                DELETE FROM listening_sessions WHERE trackId = old.id;
                DELETE FROM playback_attempts WHERE trackId = old.id;
                DELETE FROM daily_track_listening_stats WHERE trackId = old.id;
            END
            """.trimIndent(),
        ),
    )

    /** MusicBrainz response cache. Expiry is checked by readers and cleaned by retention. */
    private val V007_MUSICBRAINZ_CACHE = LocalMigration(
        version = 7,
        name = "musicbrainz_cache",
        statements = listOf(
            """
            CREATE TABLE IF NOT EXISTS musicbrainz_cache (
                request_key TEXT PRIMARY KEY NOT NULL,
                payload BLOB NOT NULL,
                fetched_at INTEGER NOT NULL,
                expires_at INTEGER
            )
            """.trimIndent(),
            """
            CREATE INDEX IF NOT EXISTS musicbrainz_cache_expiry ON musicbrainz_cache(expires_at)
            """.trimIndent(),
        ),
    )

    /**
     * Desktop V009 lyrics at its final shape: the cached provider result and
     * the local-lyrics settings. Android stores the dedicated folder as a
     * persisted tree URI (`lyrics_folder_uri`) instead of a bookmark blob.
     */
    private val V008_LOCAL_LYRICS = LocalMigration(
        version = 8,
        name = "local_lyrics",
        statements = listOf(
            "ALTER TABLE lyrics ADD COLUMN content TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE lyrics ADD COLUMN source TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE lyrics ADD COLUMN format TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE lyrics ADD COLUMN meta TEXT NOT NULL DEFAULT '{}'",
            "ALTER TABLE lyrics ADD COLUMN credit TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE app_settings ADD COLUMN prefer_local_lyrics INTEGER NOT NULL DEFAULT 1 CHECK (prefer_local_lyrics IN (0,1))",
            "ALTER TABLE app_settings ADD COLUMN lyrics_subfolder_enabled INTEGER NOT NULL DEFAULT 0 CHECK (lyrics_subfolder_enabled IN (0,1))",
            "ALTER TABLE app_settings ADD COLUMN lyrics_subfolder_name TEXT NOT NULL DEFAULT 'lyrics'",
            "ALTER TABLE app_settings ADD COLUMN lyrics_folder_enabled INTEGER NOT NULL DEFAULT 0 CHECK (lyrics_folder_enabled IN (0,1))",
            "ALTER TABLE app_settings ADD COLUMN lyrics_folder_path TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE app_settings ADD COLUMN lyrics_folder_uri TEXT NOT NULL DEFAULT ''",
            // T015 wrote its cached provider result to the sync store. Copy it once so a
            // post-upgrade track keeps the selected lyric; the sync tables leave in T023.
            "CREATE TABLE IF NOT EXISTS provider_lyrics (trackId TEXT NOT NULL PRIMARY KEY, content TEXT NOT NULL, source TEXT NOT NULL, format TEXT, credit TEXT)",
            """
            INSERT OR REPLACE INTO lyrics (track_id, meta_content, content, source, format, meta, credit, created_at, updated_at)
            SELECT p.trackId, COALESCE(l.meta_content, ''), p.content, p.source, COALESCE(p.format, ''),
                   CASE WHEN COALESCE(p.credit, '') = '' THEN '{}'
                        ELSE '{"credit":"' || replace(replace(replace(replace(replace(replace(replace(
                                 p.credit,
                                 '\', '\\'),
                                 '"', '\"'),
                                 char(10), '\n'),
                                 char(13), '\r'),
                                 char(9), '\t'),
                                 char(8), '\b'),
                                 char(12), '\f') || '"}'
                   END,
                   COALESCE(p.credit, ''),
                   strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
            FROM provider_lyrics p LEFT JOIN lyrics l ON l.track_id = p.trackId
            WHERE p.content != '' AND EXISTS (SELECT 1 FROM tracks t WHERE t.id = p.trackId)
            """.trimIndent(),
        ),
    )

    /**
     * Desktop V011/V013/V015 artist artwork at their final shape. Provider order and the
     * automatic-fetch switch live in `app_settings`; each artist keeps the lookup result,
     * provider and attribution page.
     */
    private val V009_ARTIST_ARTWORK = LocalMigration(
        version = 9,
        name = "artist_artwork",
        statements = listOf(
            "ALTER TABLE app_settings ADD COLUMN artist_artwork_providers TEXT NOT NULL DEFAULT '[]'",
            "ALTER TABLE app_settings ADD COLUMN artist_artwork_automatic_fetch INTEGER NOT NULL DEFAULT 0 CHECK (artist_artwork_automatic_fetch IN (0,1))",
            "ALTER TABLE artists ADD COLUMN artwork_lookup_attempted INTEGER NOT NULL DEFAULT 0 CHECK (artwork_lookup_attempted IN (0,1))",
            "ALTER TABLE artists ADD COLUMN artwork_provider_online TEXT",
            "ALTER TABLE artists ADD COLUMN artwork_source_online TEXT",
        ),
    )

    /** Desktop V008 lyrics plugin preferences, stored in the settings row instead of DataStore. */
    private val V010_LYRICS_PLUGINS = LocalMigration(
        version = 10,
        name = "lyrics_plugins",
        statements = listOf(
            "ALTER TABLE app_settings ADD COLUMN lyrics_providers TEXT NOT NULL DEFAULT '[{\"id\":\"lrc-red\",\"enabled\":true},{\"id\":\"lrclib\",\"enabled\":true}]'",
            "ALTER TABLE app_settings ADD COLUMN lyrics_format_order TEXT NOT NULL DEFAULT '[\"TTML\",\"LRC\",\"PLAIN_TEXT\"]'",
            // One-time copy of the old DataStore preferences (including enable_lrclib). Zero means
            // the legacy read has not run yet; after it runs only the database is consulted.
            "ALTER TABLE app_settings ADD COLUMN lyrics_plugins_migrated INTEGER NOT NULL DEFAULT 0 CHECK (lyrics_plugins_migrated IN (0,1))",
            // Existing rows default to manual so a metadata reindex never destroys a selection
            // whose origin predates this marker. New automatic provider caches write 0.
            "ALTER TABLE lyrics ADD COLUMN manual INTEGER NOT NULL DEFAULT 1 CHECK (manual IN (0,1))",
        ),
    )
}

internal class SchemaHistoryException(message: String) : IllegalStateException(message)

/**
 * Applies native migrations in one SQLite transaction and records exactly one
 * `schema_migrations` row per version. The same engine runs inside Room's
 * version-13 upgrade, in Room's `onCreate` callback and in host tests.
 *
 * Room 2.8 drives migrations through `SQLiteConnection`; the
 * `SupportSQLiteDatabase` overload wraps it for the legacy callback path.
 */
internal object LocalSchemaMigrator {
    fun validatePlan(migrations: List<LocalMigration>) {
        if (migrations.isEmpty()) throw SchemaHistoryException("Migrations must not be empty")
        val versions = migrations.map { it.version }
        if (versions != (1..migrations.size).toList()) {
            throw SchemaHistoryException("Migrations must be consecutive and start at version 1")
        }
        if (migrations.map { it.name }.any { it.isBlank() }) {
            throw SchemaHistoryException("Every migration needs a name")
        }
    }

    fun appliedVersions(connection: SQLiteConnection): List<Int> {
        if (!tableExists(connection, "schema_migrations")) return emptyList()
        return connection.prepare("SELECT version FROM schema_migrations ORDER BY version").useStatement { statement ->
            buildList { while (statement.step()) add(statement.getInt(0)) }
        }
    }

    fun appliedVersions(db: SupportSQLiteDatabase): List<Int> =
        appliedVersions(SupportSQLiteConnection(db))

    /**
     * Checks that an already-open database carries the complete native
     * history. A version-14 Room file opens without running Migration13To14,
     * so the production open path calls this after Room is open; a removed,
     * gapped or future ledger must stop startup instead of reaching Ready.
     */
    fun validate(connection: SQLiteConnection, migrations: List<LocalMigration> = AirmedyLocalSchema.migrations) {
        validatePlan(migrations)
        val applied = appliedVersions(connection)
        if (applied != migrations.take(applied.size).map { it.version }) {
            throw SchemaHistoryException("Unsupported or inconsistent native schema history")
        }
        if (applied.size != migrations.size) {
            throw SchemaHistoryException("Native schema history is incomplete")
        }
    }

    fun validate(db: SupportSQLiteDatabase, migrations: List<LocalMigration> = AirmedyLocalSchema.migrations) =
        validate(SupportSQLiteConnection(db), migrations)

    /**
     * The desktop `SQLiteMigrations.apply` runs every newer native migration
     * when a store opens. Room's version stays 14, so an already-open file
     * whose ledger is an exact prefix of at least V001-V002 (the history every
     * shipped Android version-14 file carries) receives the later migrations
     * here, in one transaction. A removed, gapped, future or missing ledger is
     * left untouched for [validate] to reject.
     */
    fun upgrade(
        db: SupportSQLiteDatabase,
        migrations: List<LocalMigration> = AirmedyLocalSchema.migrations,
        checkCancelled: () -> Unit = {},
    ) {
        validatePlan(migrations)
        val applied = appliedVersions(db)
        if (applied.size < 2 || applied.size >= migrations.size) return
        if (applied != migrations.take(applied.size).map { it.version }) return
        apply(db, migrations, checkCancelled = checkCancelled)
    }

    /**
     * Same check for Room's pooled connection API (the transaction wrapper
     * Room hands to `useWriterConnection` is a [androidx.room.PooledConnection],
     * not a raw `SQLiteConnection`).
     */
    suspend fun validate(connection: androidx.room.PooledConnection, migrations: List<LocalMigration> = AirmedyLocalSchema.migrations) {
        validatePlan(migrations)
        val applied = connection.usePrepared("SELECT version FROM schema_migrations ORDER BY version") { statement ->
            buildList { while (statement.step()) add(statement.getInt(0)) }
        }
        if (applied != migrations.take(applied.size).map { it.version }) {
            throw SchemaHistoryException("Unsupported or inconsistent native schema history")
        }
        if (applied.size != migrations.size) {
            throw SchemaHistoryException("Native schema history is incomplete")
        }
    }

    /**
     * @param ownsTransaction `null` detects the caller's transaction. A Room
     * migration or `onCreate` callback supplies its own transaction; host tests
     * run this method directly and get an explicit `BEGIN IMMEDIATE`.
     */
    fun apply(
        connection: SQLiteConnection,
        migrations: List<LocalMigration> = AirmedyLocalSchema.migrations,
        ownsTransaction: Boolean? = null,
        checkCancelled: () -> Unit = {},
        checkBeforeCommit: () -> Unit = checkCancelled,
    ) {
        validatePlan(migrations)
        val applied = appliedVersions(connection)
        if (applied != migrations.take(applied.size).map { it.version }) {
            throw SchemaHistoryException("Unsupported or inconsistent native schema history")
        }
        val pending = migrations.drop(applied.size)
        if (pending.isEmpty()) {
            checkCancelled()
            return
        }

        val ownTransaction = ownsTransaction ?: !connection.inTransaction()
        if (ownTransaction) connection.execSQL("BEGIN IMMEDIATE")
        try {
            for (migration in pending) {
                checkCancelled()
                for (statement in migration.statements) connection.execSQL(statement)
                connection.prepare("INSERT INTO schema_migrations (version, name) VALUES (?, ?)").useStatement { statement ->
                    statement.bindLong(1, migration.version.toLong())
                    statement.bindText(2, migration.name)
                    statement.step()
                }
            }
            connection.prepare("PRAGMA foreign_key_check").useStatement { statement ->
                if (statement.step()) throw SchemaHistoryException("Foreign key validation failed")
            }
            // The last statement this callback controls before Room commits.
            checkBeforeCommit()
            if (ownTransaction) connection.execSQL("COMMIT")
        } catch (failure: Throwable) {
            if (ownTransaction) runCatching { connection.execSQL("ROLLBACK") }
            throw failure
        }
    }

    fun apply(
        db: SupportSQLiteDatabase,
        migrations: List<LocalMigration> = AirmedyLocalSchema.migrations,
        ownsTransaction: Boolean? = null,
        checkCancelled: () -> Unit = {},
        checkBeforeCommit: () -> Unit = checkCancelled,
    ) = apply(SupportSQLiteConnection(db), migrations, ownsTransaction, checkCancelled, checkBeforeCommit)

    fun tableExists(connection: SQLiteConnection, name: String): Boolean =
        connection.prepare("SELECT 1 FROM sqlite_master WHERE type IN ('table','view') AND name = ? LIMIT 1").useStatement { statement ->
            statement.bindText(1, name)
            statement.step()
        }

    fun tableExists(db: SupportSQLiteDatabase, name: String): Boolean =
        tableExists(SupportSQLiteConnection(db), name)

    private inline fun <T> SQLiteStatement.useStatement(block: (SQLiteStatement) -> T): T =
        try {
            block(this)
        } finally {
            close()
        }
}
