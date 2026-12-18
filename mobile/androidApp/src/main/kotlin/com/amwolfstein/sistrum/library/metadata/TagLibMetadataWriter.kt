package com.amwolfstein.sistrum.library.metadata

import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.MetadataEditError
import com.amwolfstein.sistrum.domain.MetadataEditException
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.MetadataUpdate
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.LibraryFiles

internal interface MetadataWriter {
    suspend fun read(
        folder: AccessibleFolder,
        path: String,
    ): MetadataRead

    suspend fun write(
        folder: AccessibleFolder,
        path: String,
        fields: MetadataUpdate,
        baseline: MetadataUpdate? = null,
    ): MetadataWriteStamp

    /** Saves the original of a conflicted edit where the user chose. */
    suspend fun saveOriginalCopy(
        path: String,
        target: ExportTarget,
    ): Unit = throw UnsupportedOperationException()
}

/**
 * Port of the pinned desktop `TagLibMetadataWriter`, upgraded for Android file safety:
 * only fields whose displayed value changed are written, so raw multi-value tags of untouched
 * fields are preserved. The temporary copy, durable backup, journal and streaming replace live in
 * [MetadataEditTransaction].
 */
internal class TagLibMetadataWriter(
    private val files: LibraryFiles,
    private val transaction: MetadataEditTransaction,
    private val extractor: TagLibMetadataExtractor = TagLibMetadataExtractor(),
    private val writeNative: (
        path: ByteArray,
        type: Int,
        keys: Array<ByteArray>,
        values: Array<ByteArray>,
        artwork: ByteArray?,
        mime: String?,
        removeArtwork: Boolean,
    ) -> Boolean = NativeTagLib::nativeWrite,
    private val prepareNative: () -> Unit = NativeTagLib::ensureLoaded,
) : MetadataWriter {
    override suspend fun read(
        folder: AccessibleFolder,
        path: String,
    ): MetadataRead {
        transaction.requireAvailable(path)
        val file = files.audioFile(folder, path) ?: throw LibraryException(LibraryError.MissingTrack)
        return files.open(file) { extractor.extract(it) }
    }

    override suspend fun saveOriginalCopy(
        path: String,
        target: ExportTarget,
    ) = transaction.exportOriginal(path, target)

    override suspend fun write(
        folder: AccessibleFolder,
        path: String,
        fields: MetadataUpdate,
        baseline: MetadataUpdate?,
    ): MetadataWriteStamp {
        fields.validate()
        val mime =
            fields.artwork?.let {
                try {
                    MetadataArtworkValidator.validate(it)
                } catch (_: IllegalArgumentException) {
                    throw MetadataEditException(MetadataEditError.InvalidArtwork)
                }
            }
        transaction.requireAvailable(path)
        val prepared = transaction.prepare(folder, path)
        try {
            val before = readNative(prepared.temporary.path)
            val base = baseline ?: MetadataUpdate(before)
            val merged = merge(before, fields, base)
            return prepared.commit(
                writeTags = { temporary -> writeTags(temporary, merged, fields, base, mime) },
                verifyWritten = { temporary -> verify(before, readNative(temporary), fields, merged) },
            )
        } catch (error: MetadataRestoreFailure) {
            // The transaction kept the journal and durable backup for startup recovery.
            throw error
        } catch (error: Throwable) {
            prepared.abort()
            throw error
        }
    }

    private fun readNative(path: String): MetadataRead {
        prepareNative()
        val payload =
            try {
                NativeTagLib.nativeReadTyped(path.toByteArray(Charsets.UTF_8), NativeTagLib.fileType(path))
            } catch (failure: java.io.IOException) {
                throw MetadataReadException("Unable to read tags for $path", failure)
            } ?: throw MetadataReadException("Unable to read tags for $path")
        val file = java.io.File(path)
        return extractor.decode(
            payload,
            ScanFile(path = path, size = file.length(), mtime = file.lastModified() / 1_000),
        )
    }

    /**
     * The newest tags with only the user's changed fields on top. Paired values share one tag, so
     * each half is merged on its own: a number another app changed survives an edit of its total.
     */
    private fun merge(
        before: MetadataRead,
        fields: MetadataUpdate,
        base: MetadataUpdate,
    ): MetadataUpdate =
        MetadataUpdate(before).apply {
            if (fields.title != base.title) title = fields.title
            if (fields.albumTitle != base.albumTitle) albumTitle = fields.albumTitle
            if (fields.artist != base.artist) artist = fields.artist
            if (fields.albumArtist != base.albumArtist) albumArtist = fields.albumArtist
            if (fields.genre != base.genre) genre = fields.genre
            if (fields.composer != base.composer) composer = fields.composer
            if (fields.releaseDate != base.releaseDate) releaseDate = fields.releaseDate
            if (fields.originalDate != base.originalDate) originalDate = fields.originalDate
            if (fields.trackNumber != base.trackNumber) trackNumber = fields.trackNumber
            if (fields.totalTracks != base.totalTracks) totalTracks = fields.totalTracks
            if (fields.discNumber != base.discNumber) discNumber = fields.discNumber
            if (fields.totalDiscs != base.totalDiscs) totalDiscs = fields.totalDiscs
            if (fields.bpm != base.bpm) bpm = fields.bpm
            if (fields.label != base.label) label = fields.label
            if (fields.isrc != base.isrc) isrc = fields.isrc
            if (fields.lyrics != base.lyrics) lyrics = fields.lyrics
        }

    private fun writeTags(
        path: String,
        merged: MetadataUpdate,
        fields: MetadataUpdate,
        base: MetadataUpdate,
        mime: String?,
    ) {
        val titleChanged = fields.title != base.title
        val albumChanged = fields.albumTitle != base.albumTitle
        val artistChanged = fields.artist != base.artist
        val albumArtistChanged = fields.albumArtist != base.albumArtist
        val genreChanged = fields.genre != base.genre
        val composerChanged = fields.composer != base.composer
        val dateChanged =
            fields.releaseDate != base.releaseDate ||
                fields.originalDate != base.originalDate
        val trackChanged =
            fields.trackNumber != base.trackNumber ||
                fields.totalTracks != base.totalTracks
        val discChanged =
            fields.discNumber != base.discNumber ||
                fields.totalDiscs != base.totalDiscs
        val bpmChanged = fields.bpm != base.bpm
        val labelChanged = fields.label != base.label
        val isrcChanged = fields.isrc != base.isrc
        val lyricsChanged = fields.lyrics != base.lyrics
        val remove = linkedSetOf<String>()
        val keys = mutableListOf<String>()
        val values = mutableListOf<String>()

        fun set(
            key: String,
            value: String,
        ) {
            keys += key
            values += value
        }
        if (titleChanged) set("TITLE", fields.title)
        if (albumChanged) set("ALBUM", fields.albumTitle)
        if (artistChanged) {
            remove += listOf("TPE1", "©ART")
            set("ARTIST", fields.artist)
        }
        if (albumArtistChanged) {
            remove += listOf("ALBUM ARTIST", "TPE2", "aART", "BAND")
            set("ALBUMARTIST", fields.albumArtist)
        }
        if (genreChanged) {
            remove += listOf("TCON", "©gen")
            set("GENRE", fields.genre)
        }
        if (composerChanged) {
            remove += listOf("TCOM", "©wrt")
            set("COMPOSER", fields.composer)
        }
        if (dateChanged) {
            remove += listOf("TDRL", "TDRC", "TYER", "YEAR", "TDOR", "TORY", "DATE", "RELEASEDATE", "ORIGINALDATE")
            set("DATE", merged.releaseDate)
            set("RELEASEDATE", merged.releaseDate)
            set("ORIGINALDATE", merged.originalDate)
        }
        if (trackChanged) {
            remove += listOf("TRACK", "TRACKTOTAL", "TOTALTRACKS", "TRACKNUMBER")
            set("TRACKNUMBER", "${merged.trackNumber}/${merged.totalTracks}")
        }
        if (discChanged) {
            remove += listOf("DISC", "DISCTOTAL", "TOTALDISCS", "DISCNUMBER")
            set("DISCNUMBER", "${merged.discNumber}/${merged.totalDiscs}")
        }
        if (bpmChanged) {
            remove += listOf("TBPM", "tmpo")
            set("BPM", fields.bpm.toString())
        }
        if (labelChanged) {
            remove += listOf("PUBLISHER", "TPUB", "pub ")
            set("LABEL", fields.label)
        }
        if (isrcChanged) {
            remove += listOf("TSRC")
            set("ISRC", fields.isrc)
        }
        if (lyricsChanged) set("LYRICS", fields.lyrics)
        val artworkChange = fields.artwork != null || fields.removeArtwork
        if (remove.isEmpty() && keys.isEmpty() && !artworkChange) return
        prepareNative()
        val saved =
            writeNative(
                path.toByteArray(Charsets.UTF_8),
                NativeTagLib.fileType(path),
                (remove.toList() + keys).map { it.encodeToByteArray() }.toTypedArray(),
                (remove.map { "" } + values).map { it.encodeToByteArray() }.toTypedArray(),
                fields.artwork,
                mime,
                fields.removeArtwork,
            )
        if (!saved) throw MetadataEditException(MetadataEditError.UnsupportedWrite)
    }

    private fun verify(
        before: MetadataRead,
        after: MetadataRead,
        fields: MetadataUpdate,
        merged: MetadataUpdate,
    ) {
        val expected = merged.copy(artwork = null, removeArtwork = false)
        val actual = MetadataUpdate(after).copy(artwork = null, removeArtwork = false)
        if (expected.originalDate.isEmpty()) expected.originalDate = expected.releaseDate
        if (actual != expected ||
            before.track.duration != after.track.duration ||
            before.track.sampleRate != after.track.sampleRate ||
            before.track.copyright != after.track.copyright
        ) {
            throw MetadataEditException(MetadataEditError.UnsupportedWrite)
        }
        when {
            fields.removeArtwork -> {
                if (after.artwork != null) {
                    throw MetadataEditException(MetadataEditError.UnsupportedWrite)
                }
            }

            fields.artwork != null -> {
                if (after.artwork == null || !after.artwork!!.contentEquals(fields.artwork)) {
                    throw MetadataEditException(MetadataEditError.UnsupportedWrite)
                }
            }

            else -> {
                if (!before.artwork.contentEqualsNullable(after.artwork)) {
                    throw MetadataEditException(MetadataEditError.UnsupportedWrite)
                }
            }
        }
    }

    private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean =
        when {
            this == null && other == null -> true
            this != null && other != null -> contentEquals(other)
            else -> false
        }
}
