package com.amwolfstein.sistrum.library.storage

import android.database.Cursor
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.AnalysisFailure
import com.amwolfstein.sistrum.library.analysis.AnalysisPercentile
import com.amwolfstein.sistrum.library.analysis.AnalysisProgress
import com.amwolfstein.sistrum.library.analysis.AnalysisRepository
import com.amwolfstein.sistrum.library.analysis.AnalysisSettings
import com.amwolfstein.sistrum.library.analysis.AnalysisTrack
import com.amwolfstein.sistrum.library.analysis.GainMetrics
import com.amwolfstein.sistrum.library.analysis.MoodValues
import com.amwolfstein.sistrum.library.analysis.TrackFeatures
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import com.amwolfstein.sistrum.smart.MoodDensityGrid
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/**
 * Port of desktop `SQLiteStore: AnalysisRepository` and `gainMetrics`
 * (pinned e03ae81). The SQL is the desktop SQL against the V003 tables.
 * Statements run on the Room writer inside `withTransaction`, so they share
 * the transaction thread and connection.
 *
 * Desktop turns playback normalization off inside the same transaction when
 * analysis is disabled. Android keeps that setting in DataStore, so
 * [onAnalysisDisabled] runs right after the commit.
 */
internal class LocalAnalysisRepository(
    private val database: SistrumDatabase,
    private val onAnalysisDisabled: suspend () -> Unit = {},
) : AnalysisRepository {
    private val db: SupportSQLiteDatabase get() = database.openHelper.writableDatabase

    override suspend fun analysisSettings(): AnalysisSettings =
        database.withTransaction {
            db
                .query(
                    "SELECT library_analysis_enabled,library_analysis_workers,mood_derivation_version,mood_formula_version,analysis_generation,percentile_generation FROM app_settings WHERE id=1",
                ).use { row ->
                    if (!row.moveToFirst()) throw LibraryException(LibraryError.InvalidSettings)
                    AnalysisSettings(
                        enabled = row.getLong(0) != 0L,
                        workers = row.getLong(1).toInt(),
                        moodVersion = row.getLong(2).toInt(),
                        formulaVersion = row.getLong(3).toInt(),
                        generation = row.getLong(4).toInt(),
                        percentileGeneration = row.getLong(5).toInt(),
                    )
                }
        }

    /** Desktop `SQLitePlayback.analysisEnabled`. */
    suspend fun analysisEnabled(): Boolean =
        database.withTransaction {
            db.query("SELECT library_analysis_enabled FROM app_settings WHERE id=1").use {
                it.moveToFirst() && !it.isNull(0) && it.getLong(0) == 1L
            }
        }

    override suspend fun saveAnalysisSettings(
        enabled: Boolean?,
        workers: Int?,
    ) {
        database.withTransaction {
            if (enabled != null) {
                db.execSQL("UPDATE app_settings SET library_analysis_enabled=? WHERE id=1", arrayOf<Any>(if (enabled) 1L else 0L))
            }
            if (workers != null) {
                db.execSQL("UPDATE app_settings SET library_analysis_workers=? WHERE id=1", arrayOf<Any>(workers.toLong()))
            }
        }
        if (enabled == false) {
            // The SQLite switch is already committed. Finish the linked
            // playback setting and let the service stop its workers even when
            // the caller (the settings view model) is cancelled meanwhile.
            withContext(NonCancellable) {
                try {
                    onAnalysisDisabled()
                } catch (error: Exception) {
                    // Playback normalization also turns itself off lazily when
                    // it reads `analysisEnabled`; a DataStore failure must not
                    // skip the worker stop that follows this commit.
                    Log.w("SistrumAnalysis", "Unable to turn playback normalization off", error)
                }
            }
        }
    }

    override suspend fun markAnalysisChanged() {
        database.withTransaction {
            db.execSQL("UPDATE app_settings SET analysis_generation=analysis_generation+1 WHERE id=1")
        }
    }

    override suspend fun pendingAnalysis(limit: Int): List<String> =
        database.withTransaction {
            db
                .query(
                    "SELECT id FROM tracks WHERE analysis_pending_mask != 0 ORDER BY created_at,id LIMIT ?",
                    arrayOf<Any>(limit.toLong()),
                ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        }

    override suspend fun analysisTrack(id: String): AnalysisTrack? =
        database.withTransaction {
            db
                .query(
                    """
            SELECT t.id,t.path,t.file_size,t.mtime,t.analysis_pending_mask,
                   w.id AS folder_id,w.path AS folder_path,w.bookmark_data
            FROM tracks t JOIN watched_folders w ON
              (t.path = w.path OR substr(t.path,1,length(w.path)+1) = w.path || '/')
            WHERE t.id=? ORDER BY length(w.path) DESC LIMIT 1
            """.trimIndent(),
                    arrayOf<Any>(id),
                ).use { row ->
                    if (!row.moveToFirst()) return@use null
                    AnalysisTrack(
                        id = id,
                        path = row.getString(1),
                        size = row.getLong(2),
                        mtime = row.getLong(3),
                        folder = AccessibleFolder(id = row.getString(5), path = row.getString(6), bookmark = row.getBlob(7)),
                        pending = AnalysisComponents(row.getLong(4).toInt()),
                    )
                }
        }

    private fun stampMatches(
        id: String,
        stamp: Pair<Long, Long>,
    ): Boolean =
        db.query("SELECT file_size,mtime FROM tracks WHERE id=?", arrayOf<Any>(id)).use {
            it.moveToFirst() && it.getLong(0) == stamp.first && it.getLong(1) == stamp.second
        }

    override suspend fun saveFeatures(
        id: String,
        stamp: Pair<Long, Long>,
        features: TrackFeatures,
        components: AnalysisComponents,
    ): Boolean =
        database.withTransaction {
            if (!stampMatches(id, stamp)) return@withTransaction false
            val fields =
                if (AnalysisComponents.Ffmpeg in components) {
                    listOf(
                        "loudness_lufs" to features.loudnessLUFS,
                        "loudness_range" to features.loudnessRange,
                        "true_peak" to features.truePeak,
                        "rms" to features.rms,
                        "crest" to features.crest,
                        "spectral_centroid" to features.spectralCentroid,
                        "spectral_rolloff" to features.spectralRolloff,
                        "spectral_flatness" to features.spectralFlatness,
                        "spectral_flux" to features.spectralFlux,
                        "zcr" to features.zcr,
                    )
                } else {
                    emptyList()
                }
            val rhythm =
                if (AnalysisComponents.Aubio in components) {
                    listOf("tempo" to features.tempo, "onset_variance" to features.onsetVariance)
                } else {
                    emptyList()
                }
            val columns = fields + rhythm
            val names = columns.map { it.first }
            db.execSQL(
                "INSERT INTO track_features(track_id,analyzed_at,${names.joinToString(",")}) " +
                    "VALUES (?,strftime('%Y-%m-%dT%H:%M:%fZ','now'),${names.joinToString(",") { "?" }}) " +
                    "ON CONFLICT(track_id) DO UPDATE SET analyzed_at=excluded.analyzed_at,mood_version=0,energy=NULL,danceability=NULL,brightness=NULL," +
                    names.joinToString(",") { "$it=excluded.$it" },
                (listOf<Any>(id) + columns.map { it.second }).toTypedArray(),
            )
            for ((bit, name) in ComponentNames) {
                if (bit !in components) continue
                db.execSQL(
                    "INSERT INTO track_analysis_components(track_id,component,version,status) VALUES (?,?,1,'complete') " +
                        "ON CONFLICT(track_id,component) DO UPDATE SET version=1,status='complete'",
                    arrayOf<Any>(id, name),
                )
            }
            db.execSQL(
                "UPDATE tracks SET analysis_pending_mask=analysis_pending_mask & ? WHERE id=?",
                arrayOf<Any>(components.rawValue.inv().toLong(), id),
            )
            db.execSQL("UPDATE app_settings SET analysis_generation=analysis_generation+1 WHERE id=1")
            true
        }

    override suspend fun failAnalysis(
        id: String,
        stamp: Pair<Long, Long>,
        components: AnalysisComponents,
    ) {
        database.withTransaction {
            if (!stampMatches(id, stamp)) return@withTransaction
            for ((bit, name) in ComponentNames) {
                if (bit !in components) continue
                db.execSQL(
                    "INSERT INTO track_analysis_components(track_id,component,version,status) VALUES (?,?,1,'failed') " +
                        "ON CONFLICT(track_id,component) DO UPDATE SET version=1,status='failed'",
                    arrayOf<Any>(id, name),
                )
            }
            db.execSQL(
                "UPDATE tracks SET analysis_pending_mask=analysis_pending_mask & ? WHERE id=?",
                arrayOf<Any>(components.rawValue.inv().toLong(), id),
            )
        }
    }

    override suspend fun analysisProgress(
        done: Int,
        active: Boolean,
    ): AnalysisProgress =
        database.withTransaction {
            val pending = integer("SELECT count(*) FROM tracks WHERE analysis_pending_mask != 0")
            val total = integer("SELECT count(*) FROM tracks")
            val complete =
                integer(
                    """
            SELECT count(*) FROM tracks t WHERE t.analysis_pending_mask=0
            AND (SELECT count(*) FROM track_analysis_components c WHERE c.track_id=t.id AND c.status='complete' AND c.version=1)=2
            """.trimIndent(),
                )
            val failed = integer("SELECT count(DISTINCT track_id) FROM track_analysis_components WHERE status='failed' AND version=1")
            AnalysisProgress(
                done = done,
                total = done + pending,
                libraryDone = complete,
                libraryTotal = total,
                failed = failed,
                state = if (active && pending > 0) AnalysisProgress.State.Analyzing else AnalysisProgress.State.Done,
            )
        }

    override suspend fun failedAnalysis(): List<AnalysisFailure> = database.withTransaction { failures() }

    private fun failures(): List<AnalysisFailure> =
        db
            .query(
                """
        SELECT t.id,t.title,t.path,
          sum(CASE WHEN c.component='ffmpeg' THEN 1 ELSE 0 END) AS ffmpeg,
          sum(CASE WHEN c.component='aubio' THEN 1 ELSE 0 END) AS aubio
        FROM track_analysis_components c JOIN tracks t ON t.id=c.track_id
        WHERE c.status='failed' AND c.version=1 GROUP BY t.id ORDER BY t.title,t.id
        """.trimIndent(),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        var mask = 0
                        if (cursor.getLong(3) != 0L) mask = mask or AnalysisComponents.Ffmpeg.rawValue
                        if (cursor.getLong(4) != 0L) mask = mask or AnalysisComponents.Aubio.rawValue
                        add(AnalysisFailure(cursor.getString(0), cursor.getString(1), cursor.getString(2), AnalysisComponents(mask)))
                    }
                }
            }

    override suspend fun retryAnalysis(): List<String> =
        database.withTransaction {
            val failures = failures()
            for (failure in failures) {
                db.execSQL(
                    "UPDATE tracks SET analysis_pending_mask=analysis_pending_mask | ? WHERE id=?",
                    arrayOf<Any>(failure.components.rawValue.toLong(), failure.id),
                )
                db.execSQL("DELETE FROM track_analysis_components WHERE track_id=? AND status='failed'", arrayOf<Any>(failure.id))
            }
            failures.map { it.id }
        }

    override suspend fun rawFeatures(): List<Pair<String, TrackFeatures>> =
        database.withTransaction {
            db
                .query(
                    """
            SELECT f.* FROM track_features f JOIN tracks t ON t.id=f.track_id
            WHERE t.analysis_pending_mask=0 AND
             (SELECT count(*) FROM track_analysis_components c WHERE c.track_id=t.id AND c.status='complete' AND c.version=1)=2
            ORDER BY t.created_at,t.id
            """.trimIndent(),
                ).use { row ->
                    buildList {
                        while (row.moveToNext()) {
                            fun double(name: String) =
                                row.getColumnIndexOrThrow(name).let { if (row.isNull(it)) 0.0 else row.getDouble(it) }
                            val features =
                                TrackFeatures(
                                    loudnessLUFS = double("loudness_lufs"),
                                    loudnessRange = double("loudness_range"),
                                    truePeak = double("true_peak"),
                                    rms = double("rms"),
                                    crest = double("crest"),
                                    spectralCentroid = double("spectral_centroid"),
                                    spectralRolloff = double("spectral_rolloff"),
                                    spectralFlatness = double("spectral_flatness"),
                                    spectralFlux = double("spectral_flux"),
                                    zcr = double("zcr"),
                                    tempo = double("tempo"),
                                    onsetVariance = double("onset_variance"),
                                )
                            add(row.getString(row.getColumnIndexOrThrow("track_id")) to features)
                        }
                    }
                }
        }

    override suspend fun saveMood(
        values: List<MoodValues>,
        version: Int,
        generation: Int,
    ): Boolean =
        database.withTransaction {
            val current =
                db.query("SELECT analysis_generation FROM app_settings WHERE id=1").use {
                    if (it.moveToFirst()) it.getLong(0) else null
                }
            if (current != generation.toLong()) return@withTransaction false
            for (value in values) {
                currentCoroutineContext().ensureActive()
                db.execSQL(
                    "UPDATE track_features SET energy=?,danceability=?,brightness=?,mood_version=? WHERE track_id=?",
                    arrayOf<Any>(value.energy, value.danceability, value.brightness, version.toLong(), value.id),
                )
            }
            true
        }

    override suspend fun savePercentiles(
        values: Map<String, AnalysisPercentile>,
        moodVersion: Int,
        formulaVersion: Int,
        generation: Int,
    ) {
        database.withTransaction {
            db.execSQL("DELETE FROM feature_percentiles")
            for ((name, p) in values) {
                db.execSQL(
                    "INSERT INTO feature_percentiles VALUES (?,?,?,?,?,?,strftime('%Y-%m-%dT%H:%M:%fZ','now'))",
                    arrayOf<Any>(name, p.p1, p.p5, p.p50, p.p95, p.p99),
                )
            }
            db.execSQL(
                "UPDATE app_settings SET mood_derivation_version=?,mood_formula_version=? WHERE id=1",
                arrayOf<Any>(moodVersion.toLong(), formulaVersion.toLong()),
            )
            // A new percentile set is unfinished until finishMood commits the
            // last per-track batch. -1 is the schema's never-computed value.
            db.execSQL("UPDATE app_settings SET percentile_generation=-1 WHERE id=1")
        }
    }

    override suspend fun finishMood(generation: Int): Boolean =
        database.withTransaction {
            val current =
                db.query("SELECT analysis_generation FROM app_settings WHERE id=1").use {
                    if (it.moveToFirst()) it.getLong(0) else null
                }
            if (current != generation.toLong()) return@withTransaction false
            db.execSQL("UPDATE app_settings SET percentile_generation=? WHERE id=1", arrayOf<Any>(generation.toLong()))
            true
        }

    override suspend fun percentiles(): Pair<Map<String, AnalysisPercentile>, Instant?> =
        database.withTransaction {
            db.query("SELECT * FROM feature_percentiles").use { row ->
                val values = LinkedHashMap<String, AnalysisPercentile>()
                var date: Instant? = null
                var first = true
                while (row.moveToNext()) {
                    fun double(name: String) = row.getDouble(row.getColumnIndexOrThrow(name))
                    values[row.getString(row.getColumnIndexOrThrow("feature_name"))] =
                        AnalysisPercentile(double("p1"), double("p5"), double("p50"), double("p95"), double("p99"))
                    if (first) {
                        first = false
                        date = runCatching { Instant.parse(row.getString(row.getColumnIndexOrThrow("computed_at"))) }.getOrNull()
                    }
                }
                values to date
            }
        }

    /** Desktop `SQLiteAnalysis.moodDensityGrid`: 32 x 32 buckets, missing features excluded. */
    override suspend fun moodDensityGrid(): MoodDensityGrid =
        database.withTransaction {
            val counts = MutableList(MoodDensityGrid.Size) { MutableList(MoodDensityGrid.Size) { 0 } }
            var analyzed = 0
            var total = 0
            db
                .query(
                    """
            WITH buckets AS (
                SELECT max(0, min(CAST(danceability * 32 AS INTEGER), 31)) AS x,
                       max(0, min(CAST(energy * 32 AS INTEGER), 31)) AS y,
                       COUNT(*) AS count
                FROM track_features
                WHERE energy IS NOT NULL AND danceability IS NOT NULL
                GROUP BY x, y
            )
            SELECT total.count AS total, buckets.x, buckets.y, buckets.count
            FROM (SELECT COUNT(*) AS count FROM tracks) AS total
            LEFT JOIN buckets ON TRUE
            """.trimIndent(),
                ).use { row ->
                    while (row.moveToNext()) {
                        total = row.getInt(row.getColumnIndexOrThrow("total"))
                        if (row.isNull(row.getColumnIndexOrThrow("count"))) continue
                        val x = row.getInt(row.getColumnIndexOrThrow("x"))
                        val y = row.getInt(row.getColumnIndexOrThrow("y"))
                        val count = row.getInt(row.getColumnIndexOrThrow("count"))
                        counts[x][y] = count
                        analyzed += count
                    }
                }
            MoodDensityGrid(counts, analyzed, total)
        }

    /**
     * Desktop `SQLitePlayback.similarTracks`: only complete feature rows rank,
     * exclusions apply before the limit, and equal distances fall back to id.
     */
    suspend fun similarTrackIDs(
        seedID: String,
        excluding: List<String>,
        limit: Int,
    ): List<String> {
        if (limit <= 0) return emptyList()
        val excluded = Json.encodeToString(ListSerializer(String.serializer()), excluding)
        return database.withTransaction {
            db
                .query(
                    """
                WITH differences AS (
                    SELECT candidate.track_id AS id,
                           candidate.energy - seed.energy AS energy,
                           candidate.danceability - seed.danceability AS danceability,
                           candidate.brightness - seed.brightness AS brightness,
                           (candidate.tempo - seed.tempo) / 200.0 AS tempo
                    FROM track_features seed CROSS JOIN track_features candidate
                    WHERE seed.track_id = ?
                      AND candidate.track_id != seed.track_id
                      AND seed.energy IS NOT NULL AND candidate.energy IS NOT NULL
                      AND seed.danceability IS NOT NULL AND candidate.danceability IS NOT NULL
                      AND seed.brightness IS NOT NULL AND candidate.brightness IS NOT NULL
                      AND seed.tempo IS NOT NULL AND candidate.tempo IS NOT NULL
                      AND candidate.track_id NOT IN (SELECT value FROM json_each(?))
                )
                SELECT id FROM differences
                ORDER BY energy * energy + danceability * danceability + brightness * brightness + tempo * tempo, id
                LIMIT ?
                """.trimIndent(),
                    arrayOf<Any>(seedID, excluded, limit.toLong()),
                ).use { row ->
                    buildList { while (row.moveToNext()) add(row.getString(0)) }
                }
        }
    }

    /** Desktop `SQLitePlayback.gainMetrics`. */
    suspend fun gainMetrics(
        trackId: String,
        albumId: String?,
    ): GainMetrics? =
        database.withTransaction {
            val (loudness, peak) =
                db
                    .query(
                        "SELECT loudness_lufs,true_peak FROM track_features WHERE track_id=?",
                        arrayOf<Any>(trackId),
                    ).use { row ->
                        if (!row.moveToFirst() || row.getType(0) != Cursor.FIELD_TYPE_FLOAT) return@withTransaction null
                        row.getDouble(0) to (if (row.getType(1) == Cursor.FIELD_TYPE_FLOAT) row.getDouble(1) else null)
                    }
            var albumAverage: Double? = null
            if (!albumId.isNullOrEmpty()) {
                db
                    .query(
                        """
                SELECT AVG(f.loudness_lufs) AS loudness FROM track_features f
                JOIN tracks t ON t.id=f.track_id WHERE t.album_id=? AND f.loudness_lufs IS NOT NULL
                """.trimIndent(),
                        arrayOf<Any>(albumId),
                    ).use { row ->
                        if (row.moveToFirst() && row.getType(0) == Cursor.FIELD_TYPE_FLOAT) albumAverage = row.getDouble(0)
                    }
            }
            GainMetrics(loudnessLUFS = loudness, truePeak = peak, albumAverageLUFS = albumAverage)
        }

    private fun integer(sql: String): Int = db.query(sql).use { if (it.moveToFirst()) it.getLong(0).toInt() else 0 }

    private companion object {
        val ComponentNames = listOf(AnalysisComponents.Ffmpeg to "ffmpeg", AnalysisComponents.Aubio to "aubio")
    }
}
