package com.amwolfstein.sistrum.musicbrainz

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl

internal data class MusicBrainzRequest(
    val entity: Entity,
    val isLookup: Boolean,
    val url: String,
    val key: String,
) {
    enum class Entity(
        val value: String,
    ) {
        Artist("artist"),
        Recording("recording"),
    }

    sealed interface Response {
        data object Missing : Response

        data class Artists(
            val values: List<MusicBrainzArtist>,
        ) : Response

        data class Recordings(
            val values: List<MusicBrainzRecording>,
            val total: Int,
        ) : Response

        val isEmpty: Boolean
            get() =
                when (this) {
                    Missing -> true
                    is Artists -> values.isEmpty()
                    is Recordings -> values.isEmpty()
                }
    }

    companion object {
        const val DefaultBase = "https://musicbrainz.org"
        val MissingPayload = "null".toByteArray()
        private val json = Json { ignoreUnknownKeys = true }

        fun lookup(
            entity: Entity,
            id: String,
            includes: String? = null,
            base: String = DefaultBase,
        ): MusicBrainzRequest =
            build(entity, id, listOf("inc" to (includes ?: if (entity == Entity.Artist) "aliases" else "artist-credits")), base)

        fun search(
            entity: Entity,
            query: String,
            limit: Int = 25,
            base: String = DefaultBase,
        ): MusicBrainzRequest = build(entity, null, listOf("limit" to limit.toString(), "query" to query), base)

        fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        fun artistArtworkSearch(
            name: String,
            base: String = DefaultBase,
        ): MusicBrainzRequest {
            val special = setOf('+', '-', '&', '|', '!', '(', ')', '{', '}', '[', ']', '^', '"', '~', '*', '?', ':', '\\', '/')
            val escaped = name.map { if (it in special) "\\$it" else it.toString() }.joinToString("")
            return search(Entity.Artist, "artist:\"$escaped\"", limit = 5, base = base)
        }

        private fun build(
            entity: Entity,
            id: String?,
            parameters: List<Pair<String, String>>,
            base: String,
        ): MusicBrainzRequest {
            val builder =
                (base.trimEnd('/') + "/ws/2/" + entity.value + (id?.let { "/" + it.lowercase() } ?: ""))
                    .toHttpUrl()
                    .newBuilder()
            (parameters + ("fmt" to "json"))
                .sortedBy { it.first }
                .forEach { (name, value) -> builder.addQueryParameter(name, value) }
            val url = builder.build().toString()
            return MusicBrainzRequest(entity, id != null, url, builder.build().encodedPath + "?" + builder.build().encodedQuery)
        }
    }

    fun decode(
        payload: ByteArray,
        cached: Boolean = false,
    ): Response {
        if (cached && isLookup && payload.contentEquals(MissingPayload)) return Response.Missing
        val text = payload.toString(Charsets.UTF_8)
        return when (entity) {
            Entity.Artist -> {
                if (isLookup) {
                    Response.Artists(listOf(json.decodeFromString<MusicBrainzArtist>(text)))
                } else {
                    val root = json.parseToJsonElement(text)
                    val count = root.jsonObject["count"]?.jsonPrimitive?.int ?: throw MusicBrainzError.InvalidResponse
                    val artists =
                        json
                            .decodeFromJsonElement<List<MusicBrainzArtist>>(
                                root.jsonObject["artists"] ?: throw MusicBrainzError.InvalidResponse,
                            )
                    validate(count, artists.size)
                    Response.Artists(artists)
                }
            }

            Entity.Recording -> {
                if (isLookup) {
                    Response.Recordings(listOf(json.decodeFromString<MusicBrainzRecording>(text)), 1)
                } else {
                    val root = json.parseToJsonElement(text)
                    val count = root.jsonObject["count"]?.jsonPrimitive?.int ?: throw MusicBrainzError.InvalidResponse
                    val recordings =
                        json.decodeFromJsonElement<List<MusicBrainzRecording>>(
                            root.jsonObject["recordings"] ?: throw MusicBrainzError.InvalidResponse,
                        )
                    validate(count, recordings.size)
                    Response.Recordings(recordings, count)
                }
            }
        }
    }

    private fun validate(
        count: Int,
        returned: Int,
    ) {
        if (count < returned || (count == 0) != (returned == 0)) throw MusicBrainzError.InvalidResponse
    }
}
