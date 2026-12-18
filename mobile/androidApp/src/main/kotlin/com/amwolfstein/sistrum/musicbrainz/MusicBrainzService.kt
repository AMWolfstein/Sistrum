package com.amwolfstein.sistrum.musicbrainz

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.util.Locale

internal class MusicBrainzService(
    private val cache: MusicBrainzCache,
    transport: MusicBrainzTransport,
    private val baseUrl: String = MusicBrainzRequest.DefaultBase,
    clock: MusicBrainzClock = MusicBrainzClock.continuous,
    private val now: () -> Long = System::currentTimeMillis,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val serviceJob = SupervisorJob(scope.coroutineContext[Job])
    private val serviceScope = CoroutineScope(scope.coroutineContext + serviceJob)
    private val pool = MusicBrainzRequestPool(transport, clock)
    private val inFlight = mutableMapOf<String, CompletableDeferred<MusicBrainzRequest.Response>>()
    private val stateLock = Any()

    @Volatile private var closed = false

    init {
        serviceScope.launch { runCatching { cache.deleteExpired(now()) } }
    }

    suspend fun matchRecording(query: MusicBrainzRecordingQuery): MusicBrainzMatch<MusicBrainzRecording> {
        val title = musicBrainzWords(query.title)
        val artists = query.artistNames.map(::musicBrainzWords).filter(String::isNotEmpty)
        val recordingId = query.recordingId?.takeIf(String::isNotBlank)
        if (recordingId != null) {
            val response = response(MusicBrainzRequest.lookup(MusicBrainzRequest.Entity.Recording, recordingId, base = baseUrl))
            if (response is MusicBrainzRequest.Response.Recordings) {
                response.values.firstOrNull()?.let { recording ->
                    val titleConflicts =
                        title.isNotEmpty() &&
                            musicBrainzNormalized(title) != musicBrainzNormalized(recording.title)
                    val hasCredit = recording.artistCredit.orEmpty().isNotEmpty()
                    val creditConflicts =
                        hasCredit && (artists.isNotEmpty() || query.artistId != null) &&
                            creditRank(recording, artists, query.artistId) == 0
                    return if (titleConflicts || creditConflicts) {
                        MusicBrainzMatch.Candidates(response.values)
                    } else {
                        MusicBrainzMatch.Matched(recording)
                    }
                }
            }
        }
        val isrc = musicBrainzWords(query.isrc).filter { it != '-' && !it.isWhitespace() }.uppercase(Locale.ROOT)
        val validIsrc = isrc.length == 12 && isrc.all { it in '0'..'9' || it in 'A'..'Z' }
        if (validIsrc) {
            val response =
                response(
                    MusicBrainzRequest.search(MusicBrainzRequest.Entity.Recording, "isrc:$isrc", base = baseUrl),
                )
            if (response is MusicBrainzRequest.Response.Recordings && response.values.isNotEmpty()) {
                if (response.total == 1 && title.isNotEmpty()) {
                    val recording = response.values.first()
                    if (musicBrainzNormalized(title) == musicBrainzNormalized(recording.title) &&
                        creditRank(recording, artists, query.artistId) == 2
                    ) {
                        return MusicBrainzMatch.Matched(recording)
                    }
                }
                return MusicBrainzMatch.Candidates(ranked(response.values, query, artists))
            }
        }
        if (title.isEmpty() || (artists.isEmpty() && query.artistId == null)) {
            if (recordingId != null || validIsrc) return MusicBrainzMatch.NotFound
            throw MusicBrainzError.InsufficientMetadata
        }
        val credit =
            query.artistId?.let { "arid:" + it.lowercase(Locale.ROOT) }
                ?: "(" + artists.joinToString(" OR ") { "artistname:" + MusicBrainzRequest.quoted(it) } + ")"
        val search = "recording:" + MusicBrainzRequest.quoted(title) + " AND " + credit
        val response = response(MusicBrainzRequest.search(MusicBrainzRequest.Entity.Recording, search, base = baseUrl))
        if (response !is MusicBrainzRequest.Response.Recordings || response.values.isEmpty()) {
            return MusicBrainzMatch.NotFound
        }
        return MusicBrainzMatch.Candidates(ranked(response.values, query, artists))
    }

    suspend fun matchArtist(query: MusicBrainzArtistQuery): MusicBrainzMatch<MusicBrainzArtist> {
        val name = musicBrainzWords(query.name)
        val artistId = query.artistId?.takeIf(String::isNotBlank)
        if (artistId != null) {
            val response = response(MusicBrainzRequest.lookup(MusicBrainzRequest.Entity.Artist, artistId, base = baseUrl))
            if (response is MusicBrainzRequest.Response.Artists) {
                response.values.firstOrNull()?.let { artist ->
                    return if (name.isEmpty() || artistRank(artist, name) > 0) {
                        MusicBrainzMatch.Matched(artist)
                    } else {
                        MusicBrainzMatch.Candidates(response.values)
                    }
                }
            }
        }
        if (name.isEmpty()) {
            if (artistId != null) return MusicBrainzMatch.NotFound
            throw MusicBrainzError.InsufficientMetadata
        }
        val term = MusicBrainzRequest.quoted(name)
        val response =
            response(
                MusicBrainzRequest.search(MusicBrainzRequest.Entity.Artist, "artist:$term OR alias:$term", base = baseUrl),
            )
        if (response !is MusicBrainzRequest.Response.Artists || response.values.isEmpty()) {
            return MusicBrainzMatch.NotFound
        }
        return MusicBrainzMatch.Candidates(
            response.values.sortedWith { left, right ->
                val leftRank = artistRank(left, name) to (left.score ?: 0)
                val rightRank = artistRank(right, name) to (right.score ?: 0)
                if (leftRank == rightRank) {
                    left.id.compareTo(right.id)
                } else {
                    if (leftRank.first != rightRank.first) {
                        rightRank.first.compareTo(leftRank.first)
                    } else {
                        rightRank.second.compareTo(leftRank.second)
                    }
                }
            },
        )
    }

    suspend fun artworkArtists(query: MusicBrainzArtistQuery): List<MusicBrainzArtist> {
        query.artistId?.takeIf(String::isNotBlank)?.let { id ->
            return listOfNotNull(artistWithUrlRelations(id))
        }
        val name = query.name.trim()
        if (name.isEmpty()) throw MusicBrainzError.InsufficientMetadata
        val response = response(MusicBrainzRequest.artistArtworkSearch(name, baseUrl))
        if (response !is MusicBrainzRequest.Response.Artists) return emptyList()
        val matches = response.values.take(5)
        val exact = matches.filter { it.name.equals(name, ignoreCase = true) }
        val others = matches.filterNot { it.name.equals(name, ignoreCase = true) }
        val seen = mutableSetOf<String>()
        val artists = mutableListOf<MusicBrainzArtist>()
        for (match in exact + others) {
            if (!seen.add(match.id)) continue
            artistWithUrlRelations(match.id)?.let(artists::add)
        }
        return artists
    }

    suspend fun purgeExpiredCache() {
        // Same gate as a lookup: nothing after close, and close waits for a running purge.
        val purge =
            synchronized(stateLock) {
                if (closed) return
                serviceScope.launch { cacheQuietly { cache.deleteExpired(now()) } }
            }
        purge.join()
    }

    suspend fun shutdown() {
        val waiters =
            synchronized(stateLock) {
                closed = true
                inFlight.values.toList().also { inFlight.clear() }
            }
        pool.shutdown()
        for (deferred in waiters) deferred.completeExceptionally(CancellationException())
        serviceJob.cancelAndJoin()
    }

    private suspend fun artistWithUrlRelations(id: String): MusicBrainzArtist? {
        val response =
            response(
                MusicBrainzRequest.lookup(MusicBrainzRequest.Entity.Artist, id, includes = "url-rels", base = baseUrl),
            )
        if (response !is MusicBrainzRequest.Response.Artists) return null
        val artist = response.values.firstOrNull() ?: return null
        if (!artist.id.equals(id, ignoreCase = true)) throw MusicBrainzError.InvalidResponse
        return artist
    }

    private suspend fun response(request: MusicBrainzRequest): MusicBrainzRequest.Response {
        val deferred =
            synchronized(stateLock) {
                if (closed) throw CancellationException()
                inFlight[request.key] ?: CompletableDeferred<MusicBrainzRequest.Response>().also { created ->
                    inFlight[request.key] = created
                    serviceScope.launch {
                        try {
                            created.complete(load(request))
                        } catch (cancelled: CancellationException) {
                            created.completeExceptionally(cancelled)
                        } catch (error: Throwable) {
                            created.completeExceptionally(error)
                        } finally {
                            synchronized(stateLock) { if (inFlight[request.key] === created) inFlight.remove(request.key) }
                        }
                    }
                }
            }
        return deferred.await()
    }

    private suspend fun load(request: MusicBrainzRequest): MusicBrainzRequest.Response {
        // Retention runs with normal traffic, not only at construction.
        cacheQuietly { cache.deleteExpired(now()) }
        cacheOrNull { cache.payload(request.key, now()) }?.let { payload ->
            runCatching { request.decode(payload, cached = true) }.onSuccess { return it }
            // A corrupt cached row must fall back to the network.
            cacheQuietly { cache.delete(request.key) }
        }
        val http = pool.send(request.url)
        if (closed) throw CancellationException()
        val payload: ByteArray
        val result: MusicBrainzRequest.Response
        when (http.status) {
            200 -> {
                payload = http.body
                result = request.decode(payload)
            }

            404 -> {
                if (!request.isLookup) throw MusicBrainzError.HttpStatus(404)
                payload = MusicBrainzRequest.MissingPayload
                result = MusicBrainzRequest.Response.Missing
            }

            else -> {
                throw MusicBrainzError.HttpStatus(http.status)
            }
        }
        if (closed) throw CancellationException()
        val fetchedAt = now()
        val expiresAt = if (result.isEmpty) fetchedAt + 86_400_000 else null
        cacheQuietly { cache.save(request.key, payload, fetchedAt, expiresAt) }
        return result
    }

    private suspend fun <T> cacheOrNull(block: suspend () -> T): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }

    private suspend fun cacheQuietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
        }
    }

    private fun artistRank(
        artist: MusicBrainzArtist,
        name: String,
    ): Int {
        val normalized = musicBrainzNormalized(name)
        if (musicBrainzNormalized(artist.name) == normalized) return 2
        return if (artist.aliases.orEmpty().any { musicBrainzNormalized(it.name) == normalized }) 1 else 0
    }

    private fun creditRank(
        recording: MusicBrainzRecording,
        names: List<String>,
        id: String?,
    ): Int {
        val credits = recording.artistCredit.orEmpty()
        if (id != null && credits.none { it.artist.id.equals(id, ignoreCase = true) }) return 0
        val normalized = names.map(::musicBrainzNormalized)
        if (normalized.isEmpty()) return if (id == null) 0 else 2
        val combined = credits.joinToString("") { it.name + it.joinphrase }
        if (normalized == listOf(musicBrainzNormalized(combined))) return 2
        val creditNames =
            credits.map {
                setOf(musicBrainzNormalized(it.name), musicBrainzNormalized(it.artist.name))
            }
        if (creditNames.size == normalized.size && normalized.indices.all { creditNames[it].contains(normalized[it]) }) return 2
        val any = normalized.any { name -> creditNames.any { it.contains(name) } }
        return if (any || id != null) 1 else 0
    }

    private fun ranked(
        items: List<MusicBrainzRecording>,
        query: MusicBrainzRecordingQuery,
        artists: List<String>,
    ): List<MusicBrainzRecording> {
        data class Rank(
            val title: Int,
            val credit: Int,
            val album: Int,
            val duration: Double,
            val score: Int,
        ) : Comparable<Rank> {
            override fun compareTo(other: Rank): Int {
                if (title != other.title) return title.compareTo(other.title)
                if (credit != other.credit) return credit.compareTo(other.credit)
                if (album != other.album) return album.compareTo(other.album)
                if (duration != other.duration) return duration.compareTo(other.duration)
                return score.compareTo(other.score)
            }
        }
        val title = musicBrainzNormalized(query.title)
        val album = musicBrainzNormalized(query.albumTitle)
        val duration = query.durationSeconds?.takeIf { it > 0 }?.toDouble()
        return items
            .map { item ->
                val titleMatches = title.isNotEmpty() && musicBrainzNormalized(item.title) == title
                val albumMatches = album.isNotEmpty() && item.releases.orEmpty().any { musicBrainzNormalized(it.title) == album }
                val credit = creditRank(item, artists, query.artistId)
                val difference =
                    if (duration != null && item.length != null && item.length > 0) {
                        -kotlin.math.abs(duration - item.length / 1_000.0)
                    } else {
                        Double.NEGATIVE_INFINITY
                    }
                item to Rank(if (titleMatches) 1 else 0, credit, if (albumMatches) 1 else 0, difference, item.score ?: 0)
            }.sortedWith { left, right ->
                val comparison = right.second.compareTo(left.second)
                if (comparison != 0) comparison else left.first.id.compareTo(right.first.id)
            }.map { it.first }
    }
}
