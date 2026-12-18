package com.amwolfstein.sistrum.library.metadata

import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.PartialMetadataDate
import com.amwolfstein.sistrum.domain.Track
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

internal interface MetadataExtractor {
    suspend fun extract(file: ScanFile): MetadataRead
}

/**
 * Port of `Airmedy/Infrastructure/Library/TagLibMetadataExtractor.swift`.
 *
 * TagLib supplies the raw property map, audio properties and embedded picture.
 * The fallbacks that live in the Swift extractor are applied here, in the same
 * order, so the T001 golden output is reproduced field for field.
 */
internal class TagLibMetadataExtractor(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val readNative: (ByteArray, Int) -> Array<Any?>? = NativeTagLib::nativeReadTyped,
    private val prepareNative: () -> Unit = NativeTagLib::ensureLoaded,
) : MetadataExtractor {
    override suspend fun extract(file: ScanFile): MetadataRead =
        withContext(ioDispatcher) {
            require(!file.path.contains('\u0000')) { "A file path must not contain NUL" }
            prepareNative()
            val payload =
                try {
                    readNative(
                        file.accessPath.toByteArray(Charsets.UTF_8),
                        NativeTagLib.fileType(file.path),
                    )
                } catch (failure: java.io.IOException) {
                    throw MetadataReadException("Unable to read tags for ${file.path}", failure)
                } ?: throw MetadataReadException("Unable to read tags for ${file.path}")
            decode(payload, file)
        }

    /** Decodes a native `[json, artwork?, mime?]` payload for [file]. */
    internal fun decode(
        payload: Array<Any?>,
        file: ScanFile,
    ): MetadataRead {
        val json = Json.parseToJsonElement((payload[0] as ByteArray).decodeToString()).jsonObject
        val tags: Map<String, List<String>> =
            json.getValue("properties").jsonObject.mapValues { (_, value) ->
                value.jsonArray.map { it.jsonPrimitive.content }
            }
        val audio = json.getValue("audio").jsonObject

        fun first(vararg keys: String): String {
            for (key in keys) {
                val value = tags[key]?.firstOrNull()
                if (!value.isNullOrEmpty()) return value
            }
            return ""
        }

        fun all(vararg keys: String): String {
            val seen = mutableSetOf<String>()
            return keys
                .flatMap { tags[it].orEmpty() }
                .filter { it.isNotEmpty() && seen.add(it) }
                .joinToString("; ")
        }

        fun number(value: String): Int = value.toIntOrNull() ?: 0

        val title = first("TITLE")
        val albumTitle = first("ALBUM")
        val (releaseDate, originalDate) = dates(tags)
        val trackParts = first("TRACKNUMBER", "TRACK").split("/")
        val discParts = first("DISCNUMBER", "DISC").split("/")
        val totalTracks = first("TRACKTOTAL", "TOTALTRACKS")
        val totalDiscs = first("DISCTOTAL", "TOTALDISCS")
        val duration = audio.getValue("duration").jsonPrimitive.int
        val bitrate = audio.getValue("bitrate").jsonPrimitive.int
        val sampleRate = audio.getValue("sampleRate").jsonPrimitive.int
        if (sampleRate <= 0) throw MetadataReadException("${file.path} has no usable audio properties")

        val track =
            Track(
                path = file.path,
                title = title,
                sortTitle = first("TITLESORT", "TSOT", "sonm").ifEmpty { LibraryPolicy.sort(title) },
                fileSize = file.size,
                mtime = file.mtime,
                format = file.path.substringAfterLast('.', ""),
                rawArtistNames = all("ARTIST", "TPE1", "©ART"),
                rawAlbumArtistNames = all("ALBUMARTIST", "ALBUM ARTIST", "TPE2", "aART", "BAND"),
                rawGenreNames = all("GENRE", "TCON", "©gen"),
                rawComposerNames = all("COMPOSER", "TCOM", "©wrt"),
                copyright = first("COPYRIGHT", "TCOP", "cprt", "©cpr"),
                bpm = number(first("BPM", "TBPM", "tmpo")),
                label = first("LABEL", "PUBLISHER", "TPUB", "pub "),
                isrc = first("ISRC", "TSRC"),
                releaseDate = releaseDate,
                originalDate = originalDate,
                trackNumber = number(trackParts[0]),
                discNumber = number(discParts[0]),
                totalTracks = number(if (totalTracks.isEmpty() && trackParts.size == 2) trackParts[1] else totalTracks),
                totalDiscs = number(if (totalDiscs.isEmpty() && discParts.size == 2) discParts[1] else totalDiscs),
                duration = duration,
                bitrate = bitrate,
                sampleRate = sampleRate,
                bitDepth = audio.getValue("bitDepth").jsonPrimitive.int,
                codec = audio.getValue("codec").jsonPrimitive.content,
                otherMetadata = encodeProperties(tags),
            )
        val album =
            Album(
                title = albumTitle,
                sortTitle = first("ALBUMSORT", "TSOA", "soal").ifEmpty { LibraryPolicy.sort(albumTitle) },
                releaseDate = releaseDate,
                originalDate = originalDate,
                copyright = track.copyright,
            )

        // The original extractor refuses a file whose bytes changed while it was
        // being read: a persisted stamp must describe the bytes actually stored.
        val current = File(file.accessPath)
        if (current.length() != file.size || current.lastModified() / 1_000 != file.mtime) {
            throw MetadataReadException("${file.path} changed while its tags were read")
        }

        val artwork = (payload.getOrNull(1) as? ByteArray)?.takeIf { MetadataArtworkValidator.isAccepted(it) }
        return MetadataRead(track = track, album = album, artwork = artwork, lyrics = first("LYRICS"))
    }

    private fun encodeProperties(tags: Map<String, List<String>>): String =
        Json.encodeToString(
            JsonObject(
                tags.toSortedMap().mapValues { (_, values) ->
                    JsonArray(values.map(::JsonPrimitive))
                },
            ),
        )

    private fun dates(tags: Map<String, List<String>>): Pair<String, String> {
        fun date(vararg keys: String): String? {
            for (key in keys) {
                for (value in tags[key].orEmpty()) {
                    PartialMetadataDate.parse(value)?.let { return it }
                }
            }
            return null
        }
        val release = date("TDRL", "RELEASEDATE", "TDRC", "DATE", "TYER", "YEAR") ?: ""
        val original = date("TDOR", "ORIGINALDATE", "TORY") ?: release
        return release to original
    }
}
