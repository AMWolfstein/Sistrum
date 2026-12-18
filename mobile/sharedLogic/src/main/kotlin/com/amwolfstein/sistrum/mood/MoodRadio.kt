package com.amwolfstein.sistrum.mood

import kotlin.math.sqrt

const val MoodRadioCandidateLimit = 80
const val MoodRadioBatchSize = 15
const val MoodRadioRefillThreshold = 3

data class MoodRadioTrack(
    val id: String,
    val albumId: String = "",
    val primaryArtistId: String = "",
    val energy: Double?,
    val danceability: Double?,
    val brightness: Double?,
    val tempo: Double?,
)

/**
 * Legacy seed form used by the baseline iOS bridge. It ranks by the same
 * feature distance as the desktop SQL and then applies the pinned desktop
 * [selectMoodRadioCandidates] diversity policy.
 */
fun selectMoodRadio(
    seedId: String,
    tracks: Iterable<MoodRadioTrack>,
    excludedIds: Set<String>,
    limit: Int = MoodRadioBatchSize,
    random: () -> Double = { kotlin.random.Random.nextDouble() },
): List<MoodRadioTrack> {
    val seed = tracks.firstOrNull { it.id == seedId }?.takeIf(::hasMoodFeatures) ?: return emptyList()
    val nearest =
        tracks
            .filter { it.id != seedId && it.id !in excludedIds && hasMoodFeatures(it) }
            .map { moodDistance(seed, it) to it }
            .sortedWith(compareBy<Pair<Double, MoodRadioTrack>> { it.first }.thenBy { it.second.id })
            .take(MoodRadioCandidateLimit)
            .map { it.second }
    return selectMoodRadioCandidates(nearest, limit, random)
}

/**
 * Port of pinned desktop `MoodRadio.select(from:random:)` at e03ae81.
 *
 * [ranked] is the already distance-ranked candidate list (desktop
 * `similarTracks`). The first three draws only see the nearest 20 candidates;
 * albums and the last three artists are avoided when possible, with a
 * `1 / sqrt(rank + 1)` weighted random draw. Tracks lacking a feature are
 * never selected because [ranked] contains only eligible rows.
 */
fun selectMoodRadioCandidates(
    ranked: List<MoodRadioTrack>,
    limit: Int = MoodRadioBatchSize,
    random: () -> Double = { kotlin.random.Random.nextDouble() },
): List<MoodRadioTrack> {
    if (limit <= 0) return emptyList()
    val candidates = ranked.toMutableList()
    val selected = mutableListOf<MoodRadioTrack>()
    val albums = mutableSetOf<String>()
    val artists = ArrayDeque<String>()
    while (selected.size < limit && candidates.isNotEmpty()) {
        val window = if (selected.size < 3) candidates.take(20) else candidates
        val index = pickCandidate(window, albums, artists, random)
        val track = candidates.removeAt(index)
        selected += track
        track.albumId.takeIf(String::isNotBlank)?.let(albums::add)
        track.primaryArtistId.takeIf(String::isNotBlank)?.let { artist ->
            artists.addLast(artist)
            if (artists.size > 3) artists.removeFirst()
        }
    }
    return selected
}

fun hasMoodFeatures(track: MoodRadioTrack): Boolean =
    track.energy != null && track.danceability != null && track.brightness != null && track.tempo != null

private fun moodDistance(
    a: MoodRadioTrack,
    b: MoodRadioTrack,
): Double =
    sqrt(
        sq(a.energy!! - b.energy!!) + sq(a.danceability!! - b.danceability!!) +
            sq(a.brightness!! - b.brightness!!) + sq((a.tempo!! - b.tempo!!) / 200.0),
    )

private fun sq(value: Double) = value * value

private fun pickCandidate(
    window: List<MoodRadioTrack>,
    albums: Set<String>,
    artists: Collection<String>,
    random: () -> Double,
): Int {
    for ((avoidAlbum, avoidArtist) in listOf(true to true, false to true, false to false)) {
        val eligible =
            window.indices.filter { index ->
                val track = window[index]
                (!avoidAlbum || track.albumId.isBlank() || track.albumId !in albums) &&
                    (!avoidArtist || track.primaryArtistId.isBlank() || track.primaryArtistId !in artists)
            }
        if (eligible.isNotEmpty()) {
            var target = random() * eligible.sumOf { 1 / sqrt((it + 1).toDouble()) }
            eligible.forEach { index ->
                target -= 1 / sqrt((index + 1).toDouble())
                if (target <= 0) return index
            }
            return eligible.last()
        }
    }
    return 0
}
