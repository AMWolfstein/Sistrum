package com.amwolfstein.sistrum.library.search

import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import com.amwolfstein.sistrum.library.storage.SistrumDatabaseIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ln

/**
 * Port of desktop `SQLiteSearch` over the native V007-equivalent schema.
 * Documents are written through the same transaction as their rows and entity
 * deletion triggers remove them, so the index cannot drift from committed data.
 *
 * SQLite on the build host has no FTS5, so the same BM25 weights FTS5 uses are
 * computed from the folded token table. Document statistics are stored on every
 * index write; a search reads them and ranks the prefix matches inside one read
 * snapshot, so a concurrent rebuild cannot mix two index generations.
 */
internal class LocalSearchIndex(
    private val database: SistrumDatabase,
) {
    /** Test seam: runs after the request signal is registered and before the first query. */
    internal var searchSignalHook: ((CancellationSignal) -> Unit)? = null

    /** Test seam: runs after the snapshot reads and before the ranked statement. */
    internal var searchSnapshotHook: (suspend () -> Unit)? = null

    /** Test seam: observes the ranked statement for an `EXPLAIN QUERY PLAN` assertion. */
    internal var searchStatementHook: ((String, Array<Any>) -> Unit)? = null

    fun upsert(
        db: SupportSQLiteDatabase,
        document: SearchDocument,
    ) {
        val fields = document.fields()
        val tokensByField = fields.map { (field, text) -> field to SearchPolicy.tokens(text) }
        val length = tokensByField.sumOf { it.second.size }
        db.execSQL(
            """
            INSERT INTO search_documents
                (doc_type,entity_id,title,name,artist_names,album_name,genres,description,length)
            VALUES (?,?,?,?,?,?,?,?,?)
            ON CONFLICT(doc_type,entity_id) DO UPDATE SET
                title=excluded.title, name=excluded.name, artist_names=excluded.artist_names,
                album_name=excluded.album_name, genres=excluded.genres,
                description=excluded.description, length=excluded.length
            """.trimIndent(),
            arrayOf<Any>(
                document.type.raw,
                document.id,
                document.title,
                document.name,
                document.artistNames.joinToString("\n"),
                document.albumName,
                document.genres.joinToString("\n"),
                document.description,
                length.toLong(),
            ),
        )
        val docId =
            db
                .query(
                    "SELECT id FROM search_documents WHERE doc_type=? AND entity_id=?",
                    arrayOf(document.type.raw, document.id),
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else return
                }
        db.execSQL("DELETE FROM search_tokens WHERE doc_id=?", arrayOf(docId))
        val statement =
            db.compileStatement(
                "INSERT INTO search_tokens(doc_id,field,position,token) VALUES (?,?,?,?)",
            )
        try {
            for ((field, tokens) in tokensByField) {
                for ((position, token) in tokens.withIndex()) {
                    statement.clearBindings()
                    statement.bindLong(1, docId)
                    statement.bindString(2, field)
                    statement.bindLong(3, position.toLong())
                    statement.bindString(4, token)
                    statement.executeInsert()
                }
            }
        } finally {
            statement.close()
        }
    }

    /** Desktop `indexImport`: track, album, credited artists and composers in one transaction. */
    fun indexImport(
        db: SupportSQLiteDatabase,
        value: TrackImport,
        track: com.amwolfstein.sistrum.domain.Track,
    ) {
        upsert(
            db,
            SearchDocument.track(
                id = track.id,
                title = track.title,
                artists = value.artists.map { it.name },
                album = if (track.albumID == null) "" else value.album.title,
                genres = value.genres.map { it.name },
            ),
        )
        val albumID = track.albumID
        if (albumID != null) {
            val albumArtists = if (value.albumArtists.isEmpty()) value.artists else value.albumArtists
            upsert(db, SearchDocument.album(albumID, value.album.title, albumArtists.map { it.name }))
        }
        for (artist in value.artists + value.albumArtists) {
            upsert(db, SearchDocument.artist(artist.id, artist.name))
        }
        for (composer in value.composers) {
            upsert(db, SearchDocument.composer(composer.id, composer.name))
        }
    }

    fun upsertPlaylist(
        db: SupportSQLiteDatabase,
        id: String,
        name: String,
        description: String,
    ) {
        upsert(db, SearchDocument.playlist(id, name, description))
    }

    suspend fun documentCount(): Int =
        withContext(Dispatchers.IO) {
            database.openHelper.writableDatabase
                .query(
                    "SELECT document_count FROM search_index_state WHERE id=1",
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        }

    suspend fun isInitialIndexComplete(): Boolean =
        withContext(Dispatchers.IO) {
            isInitialIndexComplete(database.openHelper.writableDatabase)
        }

    fun isInitialIndexComplete(db: SupportSQLiteDatabase): Boolean =
        db.query("SELECT initial_complete FROM search_index_state WHERE id=1").use { cursor ->
            cursor.moveToFirst() && cursor.getInt(0) == 1
        }

    /**
     * Desktop `search`: every term must match, the exact multi-term phrase ranks
     * first, then BM25, then the document row id.
     *
     * The read uses its own read-only connection and one deferred transaction.
     * The app database keeps a single framework connection, so reading there
     * would delay favorites and scans, and wait behind an index rebuild. A WAL
     * reader sees the last committed index and takes no write lock. Cancelling
     * the coroutine interrupts the SQLite statement immediately, not only after
     * the job unwinds.
     */
    suspend fun search(query: SearchQuery): List<SearchHit> =
        withContext(Dispatchers.IO) {
            if (query.isEmpty) return@withContext emptyList()
            val signal = CancellationSignal()
            // A child coroutine runs its finally block as soon as the request's job
            // is cancelled, including while this coroutine is blocked in SQLite.
            // Job completion handlers fire too late to interrupt the statement.
            val watcher =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        signal.cancel()
                    }
                }
            try {
                openReader().use { reader ->
                    // SAVEPOINT starts a deferred transaction. Android turns BEGIN
                    // into an exclusive one. Closing the connection ends it.
                    reader.execSQL("SAVEPOINT search_snapshot")
                    searchSnapshot(reader, query, signal)
                }
            } catch (_: OperationCanceledException) {
                throw CancellationException("Search was cancelled")
            } finally {
                watcher.cancel()
            }
        }

    private fun openReader(): SQLiteDatabase {
        // Creates, migrates and admits the database before a second handle sees it.
        database.openHelper.writableDatabase
        val reader =
            SQLiteDatabase.openDatabase(
                checkNotNull(database.openHelper.databaseName),
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                // The default handler deletes a corrupt file; this one keeps it for repair.
                SistrumDatabaseIdentity.NoDeleteOnCorruption,
            )
        reader.rawQuery("PRAGMA busy_timeout = 5000", null).use { it.moveToFirst() }
        return reader
    }

    private suspend fun searchSnapshot(
        db: SQLiteDatabase,
        query: SearchQuery,
        signal: CancellationSignal,
    ): List<SearchHit> {
        currentCoroutineContext().ensureActive()
        searchSignalHook?.invoke(signal)
        currentCoroutineContext().ensureActive()

        val (documentCount, totalLength) =
            db
                .rawQuery(
                    "SELECT document_count, total_length FROM search_index_state WHERE id=1",
                    null,
                    signal,
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) to cursor.getLong(1) else 0 to 0L
                }
        if (documentCount <= 0) return emptyList()
        val averageLength = totalLength.toDouble() / documentCount

        // A repeated term adds its BM25 part once per repeat, as in FTS5.
        val terms =
            query.terms
                .groupingBy { it }
                .eachCount()
                .entries
                .toList()
        val matches = matchTables(terms.map { it.key })

        // FTS5 computes each query phrase's document frequency over the whole index.
        val documentFrequencies = IntArray(terms.size)
        db
            .rawQuery(
                "WITH $matches SELECT term, count(DISTINCT doc_id) FROM occurrences GROUP BY term",
                null,
                signal,
            ).use { cursor ->
                while (cursor.moveToNext()) documentFrequencies[cursor.getInt(0)] = cursor.getInt(1)
            }
        if (documentFrequencies.any { it <= 0 }) return emptyList()

        searchSnapshotHook?.invoke()
        currentCoroutineContext().ensureActive()

        val weights =
            terms.indices.map { term ->
                terms[term].value * idf(documentFrequencies[term], documentCount)
            }
        val phrase =
            query.terms
                .takeIf { it.size > 1 }
                ?.flatten()
                .orEmpty()
        val sql = rankedStatement(matches, weights, phrase, averageLength)
        searchStatementHook?.invoke(sql, emptyArray())
        return db.rawQuery(sql, null, signal).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val type = SearchDocumentType.fromRaw(cursor.getString(0)) ?: continue
                    val phraseBonus = if (cursor.getInt(2) == 1) 2.0 else 1.0
                    add(SearchHit(id = cursor.getString(1), type = type, score = cursor.getDouble(3) * phraseBonus))
                }
            }
        }
    }

    /**
     * The `occurrences` table: one row per place a term matches. A term with
     * several tokens (`ac/dc`) needs them adjacent in one field, the last as a
     * prefix. Adjacency is found by grouping on the start position, so the
     * number of words never reaches SQLite's 64-table join limit.
     *
     * Tokens are inlined: [SearchPolicy.tokens] yields letters and digits only,
     * and old Android SQLite allows just 999 bound arguments.
     */
    private fun matchTables(terms: List<List<String>>): String {
        val rows =
            terms.withIndex().joinToString(",") { (term, tokens) ->
                tokens.indices.joinToString(",") { offset ->
                    val token = tokens[offset]
                    // The upper bound covers every prefix match, or only the token itself.
                    val bound = if (offset == tokens.lastIndex) 0x10FFFF else 1
                    "($term,$offset,${tokens.size},'$token','$token'||char($bound))"
                }
            }
        return """
            q(term, off, len, low, high) AS (VALUES $rows),
            occurrences AS (
                SELECT q.term AS term, search_tokens.doc_id AS doc_id
                FROM q CROSS JOIN search_tokens
                    ON search_tokens.token >= q.low AND search_tokens.token < q.high
                GROUP BY search_tokens.doc_id, q.term, search_tokens.field, search_tokens.position - q.off
                HAVING count(*) = max(q.len)
            )
        """.trimIndent()
    }

    private fun rankedStatement(
        matches: String,
        weights: List<Double>,
        phrase: List<String>,
        averageLength: Double,
    ): String {
        fun number(value: Double) = String.format(Locale.ROOT, "%.17g", value)
        val weightRows = weights.withIndex().joinToString(",") { (term, weight) -> "($term,${number(weight)})" }
        val phraseTables =
            if (phrase.isEmpty()) {
                ""
            } else {
                val rows = phrase.withIndex().joinToString(",") { (offset, token) -> "($offset,'$token')" }
                """
            , p(off, token) AS (VALUES $rows),
            phrases AS (
                SELECT search_tokens.doc_id AS doc_id
                FROM p CROSS JOIN search_tokens ON search_tokens.token = p.token
                GROUP BY search_tokens.doc_id, search_tokens.field, search_tokens.position - p.off
                HAVING count(*) = ${phrase.size}
            )
            """.trimIndent()
            }
        val isPhrase = if (phrase.isEmpty()) "0" else "d.id IN (SELECT doc_id FROM phrases)"
        // `frequencies` is ordered by document and term, so equal documents add
        // their parts in the same order and tie exactly.
        return """
            WITH
            $matches,
            frequencies AS (SELECT doc_id, term, count(*) AS tf FROM occurrences GROUP BY doc_id, term),
            w(term, weight) AS (VALUES $weightRows)
            $phraseTables
            SELECT d.doc_type AS doc_type, d.entity_id AS entity_id, $isPhrase AS phrase,
                   sum(w.weight * f.tf * 2.2 /
                       (f.tf + 1.2 * (0.25 + 0.75 * d.length / ${number(averageLength)}))) AS score
            FROM frequencies f
            JOIN w ON w.term = f.term
            JOIN search_documents d ON d.id = f.doc_id
            GROUP BY d.id
            HAVING count(*) = ${weights.size}
            ORDER BY phrase DESC, score DESC, d.id
            LIMIT ${SearchQuery.Limit}
        """.trimIndent()
    }

    private fun idf(
        documentFrequency: Int,
        documentCount: Int,
    ): Double {
        val value = ln((documentCount - documentFrequency + 0.5) / (documentFrequency + 0.5))
        // SQLite FTS5 replaces a zero or negative IDF with a tiny positive value.
        return if (value <= 0) 1e-6 else value
    }

    /** Desktop `rebuildSearchIndex`, cancellable and transactional as a whole. */
    suspend fun rebuild() =
        database.withTransaction {
            rebuildInTransaction(database.openHelper.writableDatabase)
        }

    suspend fun rebuildInTransaction(db: SupportSQLiteDatabase) {
        currentCoroutineContext().ensureActive()
        db.execSQL("DELETE FROM search_documents")

        fun names(sql: String): Map<String, List<String>> {
            val result = linkedMapOf<String, MutableList<String>>()
            db.query(sql).use { cursor ->
                while (cursor.moveToNext()) {
                    result.getOrPut(cursor.getString(0)) { mutableListOf() }.add(cursor.getString(1))
                }
            }
            return result
        }
        val trackArtists =
            names(
                """
            SELECT j.track_id AS owner, a.name FROM track_artists j
            JOIN artists a ON a.id=j.artist_id ORDER BY j.track_id, j.position
            """.trimIndent(),
            )
        val trackGenres =
            names(
                """
            SELECT j.track_id AS owner, g.name FROM track_genres j
            JOIN genres g ON g.id=j.genre_id ORDER BY j.track_id, j.position
            """.trimIndent(),
            )
        currentCoroutineContext().ensureActive()
        db
            .query(
                """
            SELECT t.id AS id, t.title AS title, COALESCE(a.title,'') AS album
            FROM tracks t LEFT JOIN albums a ON a.id=t.album_id
            """.trimIndent(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val id = cursor.getString(0)
                    upsert(
                        db,
                        SearchDocument.track(
                            id = id,
                            title = cursor.getString(1),
                            artists = trackArtists[id].orEmpty(),
                            album = cursor.getString(2),
                            genres = trackGenres[id].orEmpty(),
                        ),
                    )
                }
            }
        val albumArtists =
            names(
                """
            SELECT j.album_id AS owner, a.name FROM album_artists j
            JOIN artists a ON a.id=j.artist_id ORDER BY j.album_id, j.position
            """.trimIndent(),
            )
        db.query("SELECT id,title FROM albums").use { cursor ->
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id = cursor.getString(0)
                upsert(db, SearchDocument.album(id, cursor.getString(1), albumArtists[id].orEmpty()))
            }
        }
        db.query("SELECT id,name FROM artists").use { cursor ->
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                upsert(db, SearchDocument.artist(cursor.getString(0), cursor.getString(1)))
            }
        }
        db.query("SELECT id,name FROM composers").use { cursor ->
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                upsert(db, SearchDocument.composer(cursor.getString(0), cursor.getString(1)))
            }
        }
        db.query("SELECT id,name,description FROM playlists").use { cursor ->
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                upsertPlaylist(db, cursor.getString(0), cursor.getString(1), cursor.getString(2))
            }
        }
        db.execSQL("UPDATE search_index_state SET initial_complete=1 WHERE id=1")
    }
}
