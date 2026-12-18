package com.amwolfstein.sistrum.parity.tags

import com.amwolfstein.sistrum.domain.PartialMetadataDate
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.MetadataArtworkValidator
import com.amwolfstein.sistrum.library.metadata.MetadataFallbacks
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.metadata.TagLibMetadataExtractor
import com.amwolfstein.sistrum.parity.support.repoRoot
import com.amwolfstein.sistrum.parity.support.sha256
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.security.MessageDigest

/**
 * T004 tag parity. Every fixture's mapped fields must equal the T001 golden
 * produced by the unmodified TagLib 2.3.2 shim and the original Swift
 * extractor fallbacks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TagLibParityTest {
    private val extractor = TagLibMetadataExtractor()

    @Test
    fun D_LIB_15_tag_fields_match_the_desktop_extractor() =
        forEachFixture { name, golden, metadata ->
            assertEquals("$name title", golden.text("title"), metadata.track.title)
            assertEquals("$name sort title", golden.text("sortTitle"), metadata.track.sortTitle)
            assertEquals("$name artists", golden.text("rawArtistNames"), metadata.track.rawArtistNames)
            assertEquals("$name album artists", golden.text("rawAlbumArtistNames"), metadata.track.rawAlbumArtistNames)
            assertEquals("$name genres", golden.text("rawGenreNames"), metadata.track.rawGenreNames)
            assertEquals("$name composers", golden.text("rawComposerNames"), metadata.track.rawComposerNames)
            assertEquals("$name copyright", golden.text("copyright"), metadata.track.copyright)
            assertEquals("$name bpm", golden.text("bpm").toInt(), metadata.track.bpm)
            assertEquals("$name label", golden.text("label"), metadata.track.label)
            assertEquals("$name isrc", golden.text("isrc"), metadata.track.isrc)
            assertEquals("$name release date", golden.text("releaseDate"), metadata.track.releaseDate)
            assertEquals("$name original date", golden.text("originalDate"), metadata.track.originalDate)
            assertEquals("$name track number", golden.text("trackNumber").toInt(), metadata.track.trackNumber)
            assertEquals("$name disc number", golden.text("discNumber").toInt(), metadata.track.discNumber)
            assertEquals("$name total tracks", golden.text("totalTracks").toInt(), metadata.track.totalTracks)
            assertEquals("$name total discs", golden.text("totalDiscs").toInt(), metadata.track.totalDiscs)
            assertEquals("$name bitrate", golden.text("bitrate").toInt(), metadata.track.bitrate)
            assertEquals("$name sample rate", golden.text("sampleRate").toInt(), metadata.track.sampleRate)
            assertEquals("$name bit depth", golden.text("bitDepth").toInt(), metadata.track.bitDepth)
            assertEquals("$name codec", golden.text("codec"), metadata.track.codec)
            assertEquals("$name album", golden.text("albumTitle"), metadata.album.title)
            assertEquals("$name album sort", golden.text("albumSortTitle"), metadata.album.sortTitle)
            assertEquals("$name album release", metadata.track.releaseDate, metadata.album.releaseDate)
            assertEquals("$name album original", metadata.track.originalDate, metadata.album.originalDate)
            assertEquals("$name album copyright", metadata.track.copyright, metadata.album.copyright)
            assertEquals("$name lyrics", golden.text("lyrics"), metadata.lyrics)
            assertEquals("$name artwork size", golden.artworkSize(), metadata.artwork?.size)
            if (golden.artworkSize() != null) {
                assertEquals("$name artwork mime", golden.artworkMime(), MetadataArtworkValidator.mime(metadata.artwork!!))
                assertEquals("$name artwork hash", golden.artworkHash(), sha256(metadata.artwork!!))
            }
        }

    @Test
    fun D_LIB_04_extensionless_descriptor_opens_every_supported_format() {
        val directory = File(System.getProperty("java.io.tmpdir"), "sistrum-fd-${System.nanoTime()}").apply { mkdirs() }
        try {
            // SAF exposes a descriptor as /proc/self/fd/N, which has no file
            // extension. TagLib must identify every supported format from the
            // bytes while the persisted track path keeps the canonical path.
            val goldenDirectory = File(repoRoot(), "mobile/androidApp/src/test/resources/parity/tags")
            val goldens =
                goldenDirectory
                    .listFiles()
                    .orEmpty()
                    .filter { it.extension == "json" }
                    .sortedBy { it.name }
            assertEquals(15, goldens.size)
            for (goldenFile in goldens) {
                val golden = Json.parseToJsonElement(goldenFile.readText()).jsonObject
                val name = golden.getValue("file").jsonPrimitive.content
                val source = fixtureFile(name)
                val descriptor = File(directory, "fd")
                descriptor.delete()
                source.copyTo(descriptor)
                descriptor.setLastModified(source.lastModified() / 1_000 * 1_000)
                val metadata =
                    runBlocking {
                        extractor.extract(
                            ScanFile(
                                path = "/Music/$name",
                                size = descriptor.length(),
                                mtime = descriptor.lastModified() / 1_000,
                                accessPath = descriptor.absolutePath,
                            ),
                        )
                    }
                val expectedDuration =
                    golden
                        .getValue("duration")
                        .jsonPrimitive.content
                        .toInt()
                if (expectedDuration > 0) {
                    assertTrue("$name reads through an extensionless descriptor", metadata.track.duration > 0)
                }
                assertEquals("/Music/$name", metadata.track.path)
                assertEquals("$name title through descriptor", golden.text("title"), metadata.track.title)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun D_LIB_20_duration_comes_from_taglib_audio_properties() =
        forEachFixture { name, golden, metadata ->
            val expected =
                golden
                    .getValue("duration")
                    .jsonPrimitive.content
                    .toInt()
            assertEquals("$name duration", expected, metadata.track.duration)
            // The mapping has no file-size input at all: the only duration source in
            // the extractor is the native TagLib audio-properties length.
            val source =
                File(
                    repoRoot(),
                    "mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/metadata/TagLibMetadataExtractor.kt",
                ).readText()
            assertTrue(source.contains("getValue(\"duration\")"))
            assertTrue(!source.contains("file.size /"))
        }

    @Test
    fun D_LIB_19_missing_tags_fall_back_to_the_file_name_without_dropping_the_file() {
        val file = fixtureFile("sample.aiff")
        val metadata = runBlocking { extractor.extract(scanFile(file)) }
        assertEquals("untagged fixture must keep its audio metadata", 1, metadata.track.duration)
        assertEquals("the desktop stores the empty tag, not a substituted title", "", metadata.track.title)
        assertEquals("", metadata.track.sortTitle)

        // The desktop substitutes the full file name only in presentation code.
        val display = MetadataFallbacks.displayTitle(metadata.track)
        assertEquals("sample.aiff", display)
        assertEquals(
            "sample.aiff",
            MetadataFallbacks.displayTitle(
                com.amwolfstein.sistrum.domain
                    .Track(path = file.path, title = ""),
            ),
        )

        // An import keeps the stored values unchanged, so consumers can still
        // tell that the title tag is absent.
        val importer =
            com.amwolfstein.sistrum.library.metadata.MetadataImporter(
                artwork =
                    object : com.amwolfstein.sistrum.domain.ArtworkCache {
                        override suspend fun original(key: String): ByteArray? = null

                        override suspend fun save(data: ByteArray): String = error("no picture")

                        override suspend fun artwork(
                            key: String,
                            size: com.amwolfstein.sistrum.domain.ArtworkSize,
                        ): ByteArray? = null

                        override suspend fun cleanup(activeKeys: suspend () -> Set<String>) = Unit
                    },
                extractor =
                    object : com.amwolfstein.sistrum.library.metadata.MetadataExtractor {
                        override suspend fun extract(file: ScanFile) = metadata
                    },
            )
        val imported =
            runBlocking {
                importer.read(ScanFile(file.absolutePath, file.length(), file.lastModified() / 1_000))
            }
        assertEquals("", imported.track.title)
        assertEquals("", imported.track.sortTitle)

        // Every valid fixture extracts; a missing or empty tag set is not fatal.
        forEachFixture { _, _, _ -> }
    }

    @Test
    fun G_06_native_fixture_embedded_artwork_is_cached_with_its_golden_hash() {
        val folder = File(System.getProperty("java.io.tmpdir"), "sistrum-g06-tags-${System.nanoTime()}").apply { mkdirs() }
        try {
            val cache = DiskArtworkCache(folder)
            forEachFixture { name, golden, metadata ->
                val artwork = metadata.artwork ?: return@forEachFixture
                val key = runBlocking { cache.save(artwork) }
                assertEquals("$name artwork key hash", golden.artworkHash(), key.substringBefore('.'))
                assertArrayEquals("$name cached artwork bytes", artwork, runBlocking { cache.original(key) })
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun G_03_full_tag_output_matches_every_golden_fixture() =
        forEachFixture { name, golden, metadata ->
            val properties =
                golden
                    .getValue("properties")
                    .jsonObject
                    .mapValues { (_, values) -> values.jsonArray.map { it.jsonPrimitive.content } }
            val actualProperties =
                Json
                    .parseToJsonElement(metadata.track.otherMetadata)
                    .jsonObject
                    .mapValues { (_, values) -> values.jsonArray.map { it.jsonPrimitive.content } }
            assertEquals("$name raw property map", properties, actualProperties)
            assertEquals(
                "$name file size",
                golden
                    .getValue("fileSize")
                    .jsonPrimitive.content
                    .toLong(),
                metadata.track.fileSize,
            )
            assertEquals("$name format", golden.getValue("format").jsonPrimitive.content, metadata.track.format)
            // Re-splitting the dates uses the same partial-date parser as the writer.
            assertEquals(
                "$name release date parser",
                metadata.track.releaseDate.isEmpty() || PartialMetadataDate.parse(metadata.track.releaseDate) == metadata.track.releaseDate,
                true,
            )
        }

    @Test
    fun D_ART_02_invalid_embedded_picture_is_ignored_and_falls_back() {
        val folder = File(System.getProperty("java.io.tmpdir"), "sistrum-artwork-${System.nanoTime()}").apply { mkdirs() }
        try {
            val cover = fixtureFile("cover.mp3")
            val broken = File(folder, "broken-artwork.mp3")
            val bytes = cover.readBytes()
            val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
            val start = bytes.indexOfSubarray(png)
            assertTrue("cover fixture contains a PNG picture", start >= 0)
            gifBytes(70).copyInto(bytes, start, 0, 70)
            broken.writeBytes(bytes)
            broken.setLastModified(cover.lastModified() / 1_000 * 1_000)

            val metadata =
                runBlocking {
                    extractor.extract(ScanFile(broken.absolutePath, broken.length(), broken.lastModified() / 1_000))
                }
            assertNull("the invalid picture is ignored", metadata.artwork)
            assertTrue("the audio file still extracts", metadata.track.duration > 0)
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun gifBytes(size: Int): ByteArray = ByteArray(size).also { bytes -> "GIF89a".toByteArray().copyInto(bytes) }

    private fun ByteArray.indexOfSubarray(needle: ByteArray): Int {
        if (needle.isEmpty()) return 0
        for (index in 0..size - needle.size) {
            var matches = true
            for (offset in needle.indices) {
                if (this[index + offset] != needle[offset]) {
                    matches = false
                    break
                }
            }
            if (matches) return index
        }
        return -1
    }

    private fun forEachFixture(block: (String, JsonObject, com.amwolfstein.sistrum.domain.MetadataRead) -> Unit) {
        val directory = File(repoRoot(), "SistrumTests/LibraryFixtures.bundle")
        val goldenDirectory = File(repoRoot(), "mobile/androidApp/src/test/resources/parity/tags")
        val fixtures =
            goldenDirectory
                .listFiles()
                .orEmpty()
                .filter { it.extension == "json" }
                .sortedBy { it.name }
        assertEquals("all 15 tag goldens are present", 15, fixtures.size)
        for (goldenFile in fixtures) {
            val golden = Json.parseToJsonElement(goldenFile.readText()).jsonObject
            val name = golden.getValue("file").jsonPrimitive.content
            val source = File(directory, name)
            assertTrue("$name fixture is missing", source.isFile)
            val metadata = runBlocking { extractor.extract(scanFile(source)) }
            block(name, golden, metadata)
        }
    }

    private fun scanFile(file: File) =
        ScanFile(
            path = file.absolutePath,
            size = file.length(),
            mtime = file.lastModified() / 1_000,
        )

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.artworkSize(): Int? =
        (this["artwork"] as? JsonObject)
            ?.getValue("size")
            ?.jsonPrimitive
            ?.content
            ?.toInt()

    private fun JsonObject.artworkMime(): String? = (this["artwork"] as? JsonObject)?.getValue("mime")?.jsonPrimitive?.content

    private fun JsonObject.artworkHash(): String? = (this["artwork"] as? JsonObject)?.getValue("sha256")?.jsonPrimitive?.content

    private fun fixtureFile(name: String): File = File(repoRoot(), "SistrumTests/LibraryFixtures.bundle/$name")
}
