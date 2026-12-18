package com.amwolfstein.sistrum.musicbrainz

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URI
import java.text.Normalizer
import java.util.Locale

internal sealed interface MusicBrainzMatch<out T> {
    data class Matched<T>(
        val value: T,
    ) : MusicBrainzMatch<T>

    data class Candidates<T>(
        val values: List<T>,
    ) : MusicBrainzMatch<T>

    data object NotFound : MusicBrainzMatch<Nothing>
}

internal sealed class MusicBrainzError(
    message: String,
) : Exception(message) {
    data object InsufficientMetadata : MusicBrainzError("MusicBrainz lookup needs more metadata")

    data object InvalidResponse : MusicBrainzError("MusicBrainz returned an invalid response")

    data class HttpStatus(
        val status: Int,
    ) : MusicBrainzError("MusicBrainz returned HTTP $status")
}

internal data class MusicBrainzRecordingQuery(
    val recordingId: String? = null,
    val artistId: String? = null,
    val isrc: String = "",
    val title: String = "",
    val artistNames: List<String> = emptyList(),
    val albumTitle: String = "",
    val durationSeconds: Int? = null,
)

internal data class MusicBrainzArtistQuery(
    val artistId: String? = null,
    val name: String = "",
)

@Serializable
internal data class MusicBrainzArtist(
    val id: String,
    val name: String,
    val aliases: List<Name>? = null,
    val disambiguation: String? = null,
    val area: Name? = null,
    val type: String? = null,
    val score: Int? = null,
    val relations: List<Relation>? = null,
) {
    @Serializable
    data class Name(
        val name: String,
    )

    @Serializable
    data class Relation(
        val type: String,
        val url: Link? = null,
    )

    @Serializable
    data class Link(
        val resource: String,
    )

    val wikidataId: String?
        get() {
            for (relation in relations.orEmpty()) {
                if (relation.type != "wikidata") continue
                val uri = runCatching { URI(relation.url?.resource.orEmpty()) }.getOrNull() ?: continue
                if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) continue
                if (uri.host?.lowercase(Locale.ROOT) !in setOf("wikidata.org", "www.wikidata.org")) continue
                if (uri.userInfo != null || uri.port != -1) continue
                Regex("""/wiki/(Q[0-9]+)""").matchEntire(uri.path.orEmpty())?.let { return it.groupValues[1] }
            }
            return null
        }
}

@Serializable
internal data class MusicBrainzRecording(
    val id: String,
    val title: String,
    val length: Int? = null,
    val disambiguation: String? = null,
    @SerialName("artist-credit") val artistCredit: List<ArtistCredit>? = null,
    val releases: List<Release>? = null,
    val score: Int? = null,
) {
    @Serializable
    data class ArtistCredit(
        val artist: MusicBrainzArtist,
        val name: String,
        val joinphrase: String = "",
    )

    @Serializable
    data class Release(
        val id: String,
        val title: String,
    )
}

internal fun musicBrainzWords(value: String): String {
    val words = mutableListOf<String>()
    val current = StringBuilder()
    for (character in value) {
        if (character.isWhitespace() || Character.isSpaceChar(character) || character == '\u0085') {
            if (current.isNotEmpty()) {
                words += current.toString()
                current.clear()
            }
        } else {
            current.append(character)
        }
    }
    if (current.isNotEmpty()) words += current.toString()
    return words.joinToString(" ")
}

/**
 * Desktop ignores only letter case (ß equals SS), character width and canonical form. Full NFKC
 * would also equate different names, such as a circled digit and a plain one.
 */
internal fun musicBrainzNormalized(value: String): String {
    val narrowed =
        buildString {
            for (char in musicBrainzWords(value)) {
                // Halfwidth and Fullwidth Forms block.
                if (char in '\uFF00'..'\uFFEF') {
                    append(Normalizer.normalize(char.toString(), Normalizer.Form.NFKC))
                } else {
                    append(char)
                }
            }
        }
    val folded =
        Normalizer
            .normalize(narrowed, Normalizer.Form.NFC)
            // Dotless ı has no case fold; uppercasing it would turn it into i.
            .split('ı')
            .joinToString("ı") { it.lowercase(Locale.ROOT).uppercase(Locale.ROOT).lowercase(Locale.ROOT) }
    return Normalizer.normalize(folded, Normalizer.Form.NFC)
}
