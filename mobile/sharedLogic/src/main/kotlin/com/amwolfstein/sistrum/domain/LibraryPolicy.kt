package com.amwolfstein.sistrum.domain

class LibraryException(
    val error: LibraryError,
) : Exception(error.raw)

enum class LibraryError(
    val raw: String,
) {
    Busy("busy"),
    DuplicateFolder("duplicateFolder"),
    CoveredFolder("coveredFolder"),
    InvalidSettings("invalidSettings"),
    InvalidMetadata("invalidMetadata"),
    UnavailableFolder("unavailableFolder"),
    StorageClosed("storageClosed"),
    MissingTrack("missingTrack"),
}

data class LibrarySettings(
    var interval: String = "1h",
    var artists: List<String> = defaultDelimiters,
    var albumArtists: List<String> = defaultDelimiters,
    var genres: List<String> = defaultDelimiters,
    var composers: List<String> = defaultDelimiters,
) {
    val periodSeconds: Int?
        get() =
            when (interval) {
                "15s" -> 15
                "15m" -> 900
                "30m" -> 1_800
                "1h" -> 3_600
                else -> null
            }

    fun validate() {
        if (ValidIntervals.none { canonicalEquals(it, interval) }) {
            throw LibraryException(LibraryError.InvalidSettings)
        }
        for (list in listOf(artists, albumArtists, genres, composers)) {
            val seen = mutableSetOf<String>()
            for (delimiter in list) {
                val value = delimiter.trimUnicodeWhitespace()
                // Swift Set<String> compares canonically; keep the configured
                // spelling and scalar count but de-duplicate by canonical form.
                if (value.isEmpty() || unicodeScalarCount(value) > 5 || !seen.add(canonicalKey(value))) {
                    throw LibraryException(LibraryError.InvalidSettings)
                }
            }
        }
    }

    /**
     * JSON of the ordered four delimiter lists, matching Swift `JSONEncoder`
     * compact output. The interval is deliberately excluded.
     */
    fun signature(): String =
        buildString {
            append('[')
            val lists = listOf(artists, albumArtists, genres, composers)
            lists.forEachIndexed { listIndex, list ->
                if (listIndex > 0) append(',')
                append('[')
                list.forEachIndexed { index, value ->
                    if (index > 0) append(',')
                    append(swiftJsonString(value))
                }
                append(']')
            }
            append(']')
        }

    companion object {
        val defaultDelimiters = listOf(";", "\\\\", ",")
        val ValidIntervals = setOf("manual", "launch", "15s", "15m", "30m", "1h")
    }
}

/** Swift JSONEncoder default bytes: escapes slash plus the JSON control set. */
private fun swiftJsonString(value: String): String =
    buildString {
        append('"')
        for (character in value) {
            when (character) {
                '"' -> {
                    append("\\\"")
                }

                '\\' -> {
                    append("\\\\")
                }

                '/' -> {
                    append("\\/")
                }

                '\b' -> {
                    append("\\b")
                }

                '\u000C' -> {
                    append("\\f")
                }

                '\n' -> {
                    append("\\n")
                }

                '\r' -> {
                    append("\\r")
                }

                '\t' -> {
                    append("\\t")
                }

                else -> {
                    if (character < ' ') {
                        append("\\u").append(character.code.toString(16).padStart(4, '0'))
                    } else {
                        append(character)
                    }
                }
            }
        }
        append('"')
    }

private fun unicodeScalarCount(value: String): Int {
    var count = 0
    var index = 0
    while (index < value.length) {
        val high = value[index].code in 0xD800..0xDBFF
        val low = index + 1 < value.length && value[index + 1].code in 0xDC00..0xDFFF
        index += if (high && low) 2 else 1
        count++
    }
    return count
}

object LibraryPolicy {
    fun fold(value: String): String = foldUnicode(value)

    /** Delimiter equality exactly as [LibrarySettings.validate] compares tokens. */
    fun delimiterEquals(
        left: String,
        right: String,
    ): Boolean = canonicalEquals(left, right)

    fun normalizationKey(value: String): String = fold(value.lowercase().collapseUnicodeWhitespace())

    private val LeadingArticle = Regex("^(the|an|a)", RegexOption.IGNORE_CASE)

    private fun stripLeadingArticle(value: String): String {
        val match = LeadingArticle.find(value) ?: return value
        val rest = value.substring(match.range.last + 1)
        if (rest.isEmpty() || !rest.first().isUnicodeWhitespace()) return value
        return rest.dropWhile { it.isUnicodeWhitespace() }
    }

    fun sort(value: String): String {
        var result = stripLeadingArticle(value)
        result = fold(result)
        result = stripLeadingPunctuationSymbols(result)
        val matches = Regex("[0-9]+").findAll(result).toList().asReversed()
        for (match in matches) {
            val number = match.value
            result =
                result.replaceRange(
                    match.range.first,
                    match.range.last + 1,
                    "0".repeat(maxOf(0, 4 - number.length)) + number,
                )
        }
        return result.trimUnicodeWhitespace()
    }

    fun split(
        value: String,
        delimiters: List<String>,
    ): List<String> {
        var parts = listOf(value)
        for (delimiter in delimiters) {
            val trimmed = delimiter.trimUnicodeWhitespace()
            if (trimmed.isNotEmpty()) parts = parts.flatMap { it.split(trimmed) }
        }
        val seen = mutableSetOf<String>()
        // The pinned source de-duplicates by lowercased String, whose equality
        // is canonical; NFC keeps precomposed and decomposed spellings equal
        // without merging genuinely different accents.
        return parts.mapNotNull {
            val name = it.trimUnicodeWhitespace()
            if (name.isNotEmpty() && seen.add(canonicalKey(name.lowercase()))) name else null
        }
    }

    fun contains(
        root: String,
        path: String,
    ): Boolean {
        val canonicalRoot = canonicalKey(root)
        val canonicalPath = canonicalKey(path)
        return canonicalPath == canonicalRoot ||
            canonicalPath.startsWith(if (canonicalRoot == "/") "/" else "$canonicalRoot/")
    }

    fun build(
        metadata: MetadataRead,
        settings: LibrarySettings,
        identity: (String) -> String,
    ): TrackImport {
        if (!metadata.track.path.startsWith("/") || metadata.track.path.contains('\u0000')) {
            throw LibraryException(LibraryError.InvalidMetadata)
        }

        fun entities(
            raw: String,
            delimiters: List<String>,
        ): List<Artist> {
            val seen = mutableSetOf<String>()
            return split(raw, listOf("; ") + delimiters).mapNotNull { name ->
                val key = normalizationKey(name)
                if (!seen.add(key)) return@mapNotNull null
                Artist(id = identity(key), name = name, normalizationKey = key, sortName = sort(name))
            }
        }
        val track = metadata.track.copy()
        track.id = identity(track.path)
        val artists = entities(track.rawArtistNames, settings.artists)
        val albumArtists = entities(track.rawAlbumArtistNames, settings.albumArtists)
        val album = metadata.album.copy()
        if (album.title.isNotEmpty()) {
            album.normalizationKey = normalizationKey(album.title) + "|" +
                (albumArtists.firstOrNull()?.id ?: artists.firstOrNull()?.id ?: "")
            album.id = identity(album.normalizationKey)
            track.albumID = album.id
        } else {
            track.albumID = null
        }
        return TrackImport(
            track = track,
            album = album,
            artists = artists,
            albumArtists = albumArtists,
            genres =
                entities(track.rawGenreNames, settings.genres).map {
                    Genre(it.id, it.name, it.normalizationKey)
                },
            composers =
                entities(track.rawComposerNames, settings.composers).map {
                    Composer(it.id, it.name, it.normalizationKey)
                },
            lyrics = metadata.lyrics,
        )
    }
}
