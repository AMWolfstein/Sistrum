package com.amwolfstein.sistrum.library.listening

import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.ArtistReference
import com.amwolfstein.sistrum.domain.AudioQuality
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryTimestamp
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Port of the pinned desktop `SQLiteAnalytics` over the local tables. */
internal class LocalAnalyticsRepository(
    private val database: SistrumDatabase,
    private val library: LocalLibraryRepository,
) : AnalyticsRepository {
    override suspend fun libraryInsights(
        range: ListeningRange,
        now: Long,
    ): LibraryInsights {
        val period = AnalyticsPeriod(range, now)
        val db = database.openHelper.readableDatabase
        val summary =
            db
                .query(
                    """
            SELECT COUNT(*) AS tracks, COALESCE(SUM(file_size), 0) AS bytes,
                   (SELECT COUNT(*) FROM albums) AS albums,
                   (SELECT COUNT(*) FROM artists) AS artists,
                   (SELECT COUNT(*) FROM playlists WHERE id != 'favorites') AS playlists
            FROM tracks
            """.trimIndent(),
                ).use { cursor ->
                    cursor.moveToFirst()
                    Summary(
                        tracks = cursor.getInt(0),
                        bytes = cursor.getLong(1),
                        albums = cursor.getInt(2),
                        artists = cursor.getInt(3),
                        playlists = cursor.getInt(4),
                    )
                }

        val quality = mutableMapOf<AnalyticsQuality, Int>()
        db
            .query(
                """
            SELECT lower(format) AS format, lower(codec) AS codec, bit_depth, sample_rate, COUNT(*) AS count
            FROM tracks GROUP BY lower(format), lower(codec), bit_depth, sample_rate
            """.trimIndent(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val kind =
                        qualityOf(
                            format = cursor.getString(0).orEmpty(),
                            codec = cursor.getString(1).orEmpty(),
                            bitDepth = cursor.getInt(2),
                            sampleRate = cursor.getLong(3),
                        )
                    quality[kind] = (quality[kind] ?: 0) + cursor.getInt(4)
                }
            }

        return LibraryInsights(
            tracks = summary.tracks,
            albums = summary.albums,
            artists = summary.artists,
            playlists = summary.playlists,
            bytes = summary.bytes,
            growth = libraryGrowth(db, period),
            quality = quality,
        )
    }

    override suspend fun listeningInsights(
        range: ListeningRange,
        sourceIds: Set<String>?,
        now: Long,
    ): ListeningInsights {
        val period = AnalyticsPeriod(range, now)
        val db = database.openHelper.readableDatabase
        val sourceArgs = sourceIds?.toList().orEmpty()
        val device =
            when {
                sourceIds == null -> ""
                sourceIds.isEmpty() -> " AND 0"
                else -> " AND d.sourceDeviceId IN (${sourceArgs.joinToString(",") { "?" }})"
            }
        val rangeFilter = if (period.start != null) " AND d.localDate >= ? AND d.localDate <= ?" else ""
        val filter = "WHERE 1=1$device$rangeFilter"
        val snapshotFilter = "WHERE NOT EXISTS (SELECT 1 FROM tracks t WHERE t.id = d.trackId)$device$rangeFilter"
        val rangeArgs = if (period.start == null) emptyList() else listOf(period.key(period.start), period.key(period.today))
        val args = (sourceArgs + rangeArgs).toTypedArray()

        val summary =
            db
                .query(
                    """
            SELECT COALESCE(SUM(d.listenedSeconds), 0) AS seconds, COALESCE(SUM(d.playCount), 0) AS plays
            FROM daily_track_listening_stats d $filter
            """.trimIndent(),
                    args,
                ).use { cursor ->
                    cursor.moveToFirst()
                    cursor.getInt(0) to cursor.getInt(1)
                }

        val attempts =
            db
                .query(
                    """
            SELECT COALESCE(SUM(d.completed), 0) AS completed, COALESCE(SUM(d.skipped), 0) AS skipped,
                   COALESCE(SUM(d.stopped), 0) AS stopped, COALESCE(SUM(d.listenedSeconds), 0) AS seconds
            FROM daily_playback_attempt_stats d $filter
            """.trimIndent(),
                    args,
                ).use { cursor ->
                    cursor.moveToFirst()
                    Attempts(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2), cursor.getInt(3))
                }

        val outcomes =
            mapOf(
                PlaybackEndReason.COMPLETED to attempts.completed,
                PlaybackEndReason.SKIPPED to attempts.skipped,
                PlaybackEndReason.STOPPED to attempts.stopped,
            )
        val finalized = attempts.completed + attempts.skipped + attempts.stopped
        val change: Double? =
            if (period.start != null && period.dayCount != null) {
                val previousStart = period.start.minusDays(period.dayCount.toLong())
                val previousArgs = (listOf(period.key(previousStart), period.key(period.start)) + sourceArgs).toTypedArray()
                val previous =
                    db
                        .query(
                            """
                SELECT COALESCE(SUM(d.listenedSeconds), 0) AS seconds
                FROM daily_track_listening_stats d
                WHERE d.localDate >= ? AND d.localDate < ?$device
                """.trimIndent(),
                            previousArgs,
                        ).use { cursor ->
                            cursor.moveToFirst()
                            cursor.getInt(0)
                        }
                if (previous > 0) (summary.first - previous).toDouble() / previous else null
            } else {
                null
            }

        val bucket = if (range == ListeningRange.ALL) "substr(d.localDate, 1, 7)" else "d.localDate"
        val activityRows =
            db
                .query(
                    """
            SELECT $bucket AS day, SUM(d.listenedSeconds) AS value
            FROM daily_track_listening_stats d $filter GROUP BY day ORDER BY day
            """.trimIndent(),
                    args,
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getInt(1))
                    }
                }
        val activity =
            if (range == ListeningRange.ALL) {
                activityRows.mapNotNull { (day, value) -> period.month(day)?.let { AnalyticsPoint(it.toString(), value) } }
            } else {
                val counts = activityRows.toMap()
                period.days.map { day -> AnalyticsPoint(period.key(day), counts[period.key(day)] ?: 0) }
            }

        val streakDays =
            db
                .query(
                    """
            SELECT d.localDate AS day FROM daily_track_listening_stats d
            WHERE d.localDate <= ?$device
            GROUP BY day HAVING SUM(d.listenedSeconds) > 0 ORDER BY day DESC
            """.trimIndent(),
                    (listOf(period.key(period.today)) + sourceArgs).toTypedArray(),
                ).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }

        return ListeningInsights(
            seconds = summary.first,
            plays = summary.second,
            streak = period.streak(streakDays),
            change = change,
            activity = activity,
            outcomes = outcomes,
            averageSessionSeconds = if (finalized > 0) attempts.seconds / finalized else null,
            genres = genres(db, filter, args, snapshotFilter),
            topArtists = topArtists(db, filter, args, snapshotFilter),
            topTracks = topTracks(db, filter, args),
        )
    }

    private fun libraryGrowth(
        db: SupportSQLiteDatabase,
        period: AnalyticsPeriod,
    ): List<AnalyticsPoint> {
        val start = period.start
        if (start != null) {
            val bounds =
                arrayOf<Any?>(
                    LocalLibraryTimestamp.format(start.atStartOfDay(period.zone).toInstant()),
                    LocalLibraryTimestamp.format(
                        period.today
                            .plusDays(1)
                            .atStartOfDay(period.zone)
                            .toInstant(),
                    ),
                )
            var total =
                db
                    .query(
                        "SELECT COUNT(*) AS value FROM tracks WHERE created_at < ?",
                        arrayOf<Any?>(bounds[0]),
                    ).use { cursor ->
                        cursor.moveToFirst()
                        cursor.getInt(0)
                    }
            val additions =
                db
                    .query(
                        """
                SELECT date(created_at, 'localtime') AS day, COUNT(*) AS value
                FROM tracks WHERE created_at >= ? AND created_at < ? GROUP BY day
                """.trimIndent(),
                        bounds,
                    ).use { cursor ->
                        buildMap {
                            while (cursor.moveToNext()) put(cursor.getString(0).orEmpty(), cursor.getInt(1))
                        }
                    }
            return period.days.map { day ->
                total += additions[period.key(day)] ?: 0
                AnalyticsPoint(period.key(day), total)
            }
        }
        val additions =
            db
                .query(
                    """
            SELECT strftime('%Y', created_at, 'localtime') AS day, COUNT(*) AS value
            FROM tracks GROUP BY day ORDER BY day
            """.trimIndent(),
                ).use { cursor ->
                    buildMap {
                        while (cursor.moveToNext()) put(cursor.getString(0).orEmpty(), cursor.getInt(1))
                    }
                }
        val currentYear = period.today.year
        val firstYear = additions.keys.mapNotNull(String::toIntOrNull).minOrNull() ?: return emptyList()
        if (firstYear > currentYear) return emptyList()
        var total = 0
        return (firstYear..currentYear).map { year ->
            total += additions[year.toString()] ?: 0
            AnalyticsPoint(String.format(java.util.Locale.ROOT, "%04d-01-01", year), total)
        }
    }

    private fun genres(
        db: SupportSQLiteDatabase,
        filter: String,
        args: Array<String>,
        snapshotFilter: String,
    ): List<ListeningInsights.Genre> {
        val totals = linkedMapOf<String, GenreTotal>()
        db
            .query(
                """
            SELECT g.id, g.name, SUM(d.listenedSeconds) AS seconds
            FROM daily_track_listening_stats d
            JOIN track_genres tg ON tg.track_id = d.trackId JOIN genres g ON g.id = tg.genre_id
            $filter GROUP BY g.id
            """.trimIndent(),
                args,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    totals[id] = GenreTotal(cursor.getString(1).orEmpty(), cursor.getInt(2))
                }
            }
        db
            .query(
                """
            SELECT s.genre_id, s.name, SUM(d.listenedSeconds) AS seconds
            FROM daily_track_listening_stats d
            JOIN listening_track_snapshot_genres s ON s.track_id = d.trackId
            $snapshotFilter GROUP BY s.genre_id, s.name
            """.trimIndent(),
                args,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val seconds = cursor.getInt(2)
                    totals[id] = totals[id]?.let { it.copy(seconds = it.seconds + seconds) }
                        ?: GenreTotal(cursor.getString(1).orEmpty(), seconds)
                }
            }
        val ordered =
            totals.entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, GenreTotal>> { it.value.seconds }
                        .thenBy { it.value.name }
                        .thenBy { it.key },
                )
        val result = ordered.take(5).map { ListeningInsights.Genre(it.key, it.value.name, it.value.seconds) }.toMutableList()
        val other = ordered.drop(5).sumOf { it.value.seconds }
        if (other > 0) result += ListeningInsights.Genre(null, "", other)
        return result
    }

    private fun topArtists(
        db: SupportSQLiteDatabase,
        filter: String,
        args: Array<String>,
        snapshotFilter: String,
    ): List<ListeningInsights.Artist> {
        val totals = linkedMapOf<String, ArtistTotal>()
        db
            .query(
                """
            SELECT a.id, a.name, COALESCE(a.artwork_key_manual, a.artwork_key_local, a.artwork_key_online, '') AS artwork,
                   SUM(d.listenedSeconds) AS seconds
            FROM daily_track_listening_stats d
            JOIN track_artists ta ON ta.track_id = d.trackId JOIN artists a ON a.id = ta.artist_id
            $filter GROUP BY a.id
            """.trimIndent(),
                args,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    totals[cursor.getString(0)] =
                        ArtistTotal(
                            cursor.getString(1).orEmpty(),
                            cursor.getString(2).orEmpty(),
                            cursor.getInt(3),
                        )
                }
            }
        db
            .query(
                """
            SELECT s.artist_id, s.name, t.artwork_key, SUM(d.listenedSeconds) AS seconds
            FROM daily_track_listening_stats d
            JOIN listening_track_snapshot_artists s ON s.track_id = d.trackId
            JOIN listening_track_snapshots t ON t.track_id = d.trackId
            $snapshotFilter GROUP BY s.artist_id, s.name
            """.trimIndent(),
                args,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val seconds = cursor.getInt(3)
                    totals[id] = totals[id]?.let { it.copy(seconds = it.seconds + seconds) }
                        ?: ArtistTotal(cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty(), seconds)
                }
            }
        return totals.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, ArtistTotal>> { it.value.seconds }
                    .thenBy { it.value.name }
                    .thenBy { it.key },
            ).take(50)
            .map { ListeningInsights.Artist(it.key, it.value.name, it.value.artwork, it.value.seconds) }
    }

    private suspend fun topTracks(
        db: SupportSQLiteDatabase,
        filter: String,
        args: Array<String>,
    ): List<ListeningInsights.RankedTrack> {
        val rows =
            db
                .query(
                    """
            SELECT d.trackId, SUM(d.playCount) AS plays, SUM(d.listenedSeconds) AS seconds
            FROM daily_track_listening_stats d
            LEFT JOIN tracks t ON t.id = d.trackId
            LEFT JOIN listening_track_snapshots s ON s.track_id = d.trackId
            $filter GROUP BY d.trackId
            ORDER BY plays DESC, seconds DESC, COALESCE(t.title, s.title, d.trackId), d.trackId
            LIMIT 50
            """.trimIndent(),
                    args,
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(Triple(cursor.getString(0), cursor.getInt(1), cursor.getInt(2)))
                    }
                }
        if (rows.isEmpty()) return emptyList()
        val local = library.playbackTracks(rows.map { it.first }).associateBy { it.id }
        val snapshots = snapshotTracks(db, rows.map { it.first }.filterNot(local::containsKey))
        return rows.mapNotNull { (id, plays, seconds) ->
            val track = local[id] ?: snapshots[id] ?: Track(id = id, title = id)
            ListeningInsights.RankedTrack(track, plays, seconds)
        }
    }

    private fun snapshotTracks(
        db: SupportSQLiteDatabase,
        ids: List<String>,
    ): Map<String, Track> {
        if (ids.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, Track>()
        for (batch in ids.distinct().chunked(500)) {
            val placeholders = batch.joinToString(",") { "?" }
            db
                .query(
                    """
                SELECT track_id, title, album_title, artwork_key
                FROM listening_track_snapshots WHERE track_id IN ($placeholders)
                """.trimIndent(),
                    batch.toTypedArray(),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        result[id] =
                            Track(
                                id = id,
                                title = cursor.getString(1).orEmpty().ifBlank { id },
                                albumTitle = cursor.getString(2).orEmpty(),
                                artworkKey = cursor.getString(3).orEmpty(),
                            )
                    }
                }
            db
                .query(
                    """
                SELECT track_id, artist_id, name
                FROM listening_track_snapshot_artists
                WHERE track_id IN ($placeholders) ORDER BY position
                """.trimIndent(),
                    batch.toTypedArray(),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val track = result[cursor.getString(0)] ?: continue
                        track.artists = (track.artists + ArtistReference(cursor.getString(1), cursor.getString(2))).toMutableList()
                    }
                }
        }
        return result
    }

    private fun qualityOf(
        format: String,
        codec: String,
        bitDepth: Int,
        sampleRate: Long,
    ): AnalyticsQuality =
        when (AudioQuality.from(format, codec, bitDepth, sampleRate)) {
            AudioQuality.Lossy -> AnalyticsQuality.Lossy
            AudioQuality.Lossless -> AnalyticsQuality.Lossless
            AudioQuality.HiRes -> AnalyticsQuality.HiRes
            AudioQuality.Dsd -> AnalyticsQuality.Dsd
            null -> AnalyticsQuality.Unknown
        }

    private data class Summary(
        val tracks: Int,
        val albums: Int,
        val artists: Int,
        val playlists: Int,
        val bytes: Long,
    )

    private data class Attempts(
        val completed: Int,
        val skipped: Int,
        val stopped: Int,
        val seconds: Int,
    )

    private data class ArtistTotal(
        val name: String,
        val artwork: String,
        val seconds: Int,
    )

    private data class GenreTotal(
        val name: String,
        val seconds: Int,
    )
}

private class AnalyticsPeriod(
    range: ListeningRange,
    now: Long,
) {
    val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val dayCount: Int? = range.dayCount
    val start: LocalDate? = dayCount?.let { today.minusDays(it.toLong() - 1) }

    val days: List<LocalDate>
        get() {
            val start = start ?: return emptyList()
            val count = dayCount ?: return emptyList()
            return (0 until count).map { start.plusDays(it.toLong()) }
        }

    fun key(date: LocalDate): String = date.toString()

    fun month(key: String): LocalDate? {
        val parts = key.split('-').mapNotNull(String::toIntOrNull)
        if (parts.size != 2 || parts[1] !in 1..12) return null
        return LocalDate.of(parts[0], parts[1], 1)
    }

    fun streak(keys: List<String>): Int {
        val active = keys.toSet()
        var day = if (key(today) in active) today else today.minus(1, ChronoUnit.DAYS)
        var count = 0
        while (key(day) in active) {
            count += 1
            day = day.minus(1, ChronoUnit.DAYS)
        }
        return count
    }
}
