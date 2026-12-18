package com.amwolfstein.sistrum.domain

data class MetadataUpdate(
    var title: String = "",
    var artist: String = "",
    var albumArtist: String = "",
    var albumTitle: String = "",
    var genre: String = "",
    var composer: String = "",
    var releaseDate: String = "",
    var originalDate: String = "",
    var trackNumber: Int = 0,
    var totalTracks: Int = 0,
    var discNumber: Int = 0,
    var totalDiscs: Int = 0,
    var bpm: Int = 0,
    var label: String = "",
    var isrc: String = "",
    var lyrics: String = "",
    /** nil preserves existing pictures; a value replaces embedded pictures. */
    var artwork: ByteArray? = null,
    /** Removes every embedded picture. Distinct from nil artwork (preserve). */
    var removeArtwork: Boolean = false,
) {
    constructor(metadata: MetadataRead) : this(
        title = metadata.track.title,
        artist = metadata.track.rawArtistNames,
        albumArtist = metadata.track.rawAlbumArtistNames,
        albumTitle = metadata.album.title,
        genre = metadata.track.rawGenreNames,
        composer = metadata.track.rawComposerNames,
        releaseDate = metadata.track.releaseDate,
        originalDate = metadata.track.originalDate,
        trackNumber = metadata.track.trackNumber,
        totalTracks = metadata.track.totalTracks,
        discNumber = metadata.track.discNumber,
        totalDiscs = metadata.track.totalDiscs,
        bpm = metadata.track.bpm,
        label = metadata.track.label,
        isrc = metadata.track.isrc,
        lyrics = metadata.lyrics,
    )

    fun validate() {
        for (value in listOf(releaseDate, originalDate)) {
            if (value.isEmpty()) continue
            val parsed = PartialMetadataDate.parse(value)
            if (parsed == null || !canonicalEquals(parsed, value) ||
                !PartialMetadataDate.DATE_ONLY.matches(value)
            ) {
                throw MetadataEditException(MetadataEditError.InvalidDate)
            }
        }
        if (listOf(trackNumber, totalTracks, discNumber, totalDiscs, bpm).any { it < 0 }) {
            throw MetadataEditException(MetadataEditError.InvalidNumber)
        }
        if (listOf(title, artist, albumArtist, albumTitle, genre, composer, label, isrc, lyrics)
                .any { it.contains('\u0000') }
        ) {
            throw LibraryException(LibraryError.InvalidMetadata)
        }
        if (removeArtwork && artwork != null) {
            throw MetadataEditException(MetadataEditError.InvalidArtwork)
        }
    }
}

class MetadataEditException(
    val error: MetadataEditError,
) : Exception(error.raw)

enum class MetadataEditError(
    val raw: String,
) {
    InvalidDate("invalidDate"),
    InvalidNumber("invalidNumber"),
    InvalidArtwork("invalidArtwork"),
    UnsupportedWrite("unsupportedWrite"),
    FileChanged("fileChanged"),
    InsufficientSpace("insufficientSpace"),
    RecoveryConflict("recoveryConflict"),
}

object PartialMetadataDate {
    val DATE_ONLY = Regex("[0-9]{4}(?:-[0-9]{2}(?:-[0-9]{2})?)?")

    private val DATE = Regex("([0-9]{4})(?:-([0-9]{2})(?:-([0-9]{2}))?)?")
    private val CLOCK =
        Regex(
            "[T ][0-9]{2}(?::[0-9]{2}(?::[0-9]{2}(?:\\.[0-9]+)?)?)?(?:Z|[+-][0-9]{2}:?[0-9]{2})?",
        )

    fun parse(raw: String): String? {
        val value = raw.trimUnicodeWhitespace()
        val date = value.takeWhile { it != 'T' && it != ' ' }
        val match = DATE.matchEntire(date) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        if (year <= 0) return null
        val month = match.groupValues[2].takeIf(String::isNotEmpty)?.toInt()
        val day = match.groupValues[3].takeIf(String::isNotEmpty)?.toInt()
        if (month == 0 || day == 0) return null
        val time = value.substring(date.length)
        if (time.isNotEmpty() && (day == null || !CLOCK.matches(time))) return null
        if (!validGregorianDate(year, month ?: 1, day ?: 1)) return null
        return date
    }

    private fun validGregorianDate(
        year: Int,
        month: Int,
        day: Int,
    ): Boolean {
        if (month !in 1..12 || day < 1) return false
        val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        val days =
            when (month) {
                2 -> if (leap) 29 else 28
                4, 6, 9, 11 -> 30
                else -> 31
            }
        return day <= days
    }
}
