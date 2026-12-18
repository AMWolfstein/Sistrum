package com.amwolfstein.sistrum.parity.tags

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.amwolfstein.sistrum.domain.ArtworkCache
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.library.metadata.ArtworkDecoder
import com.amwolfstein.sistrum.library.metadata.ArtworkDimensions
import com.amwolfstein.sistrum.library.metadata.ArtworkResolution
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.ExifOrientation
import com.amwolfstein.sistrum.library.metadata.ImageCompleteness
import com.amwolfstein.sistrum.library.metadata.MetadataArtworkValidator
import com.amwolfstein.sistrum.library.metadata.MetadataExtractor
import com.amwolfstein.sistrum.library.metadata.MetadataImporter
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.parity.support.sha256
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.CRC32
import javax.imageio.ImageIO
import android.graphics.Color as AndroidColor

/** T004 artwork limits, content-addressed cache, atomic writes and resolution order. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkParityTest {
    private val root: File = File(System.getProperty("java.io.tmpdir"), "sistrum-tags-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun D_LIB_16_embedded_artwork_limits_are_enforced_before_use() {
        val png = pngBytes(100, 50)
        assertEquals("image/png", MetadataArtworkValidator.validate(png))
        val jpeg = jpegBytes(100, 50, Color(20, 40, 60), Color(20, 40, 60))
        assertEquals("image/jpeg", MetadataArtworkValidator.validate(jpeg))

        assertThrows("a WebP picture is not an accepted embedded type", IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(webpHeader())
        }
        assertThrows("a GIF picture is not an accepted embedded type", IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(gifBytes(70))
        }
        assertThrows("more than 32 MiB is rejected before decode", IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(ByteArray(32 * 1024 * 1024 + 1))
        }
        assertThrows("a side above 16384 px is rejected", IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(forgedPng(width = 16_385, height = 1))
        }
        assertThrows("more than 40 megapixels is rejected", IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(forgedPng(width = 8_000, height = 5_001))
        }
        assertThrows("a complete header with no image data is not artwork", IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(forgedPng(width = 100, height = 50))
        }
        assertThrows("truncation after the size header is not artwork", IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(png.copyOf(33))
        }

        // Legal 0xFF marker fill bytes must not make a valid JPEG unreadable.
        assertEquals(
            "JPEG marker fill bytes are legal",
            "image/jpeg",
            MetadataArtworkValidator.validate(jpegWithFillBytes(jpeg)),
        )

        // The limits are checked from the bounds before the bounded decode runs.
        var decoded = false
        val spy =
            object : ArtworkDecoder {
                override fun bounds(data: ByteArray) = ArtworkDimensions(16_385, 1)

                override fun decodes(
                    data: ByteArray,
                    dimensions: ArtworkDimensions,
                ): Boolean {
                    decoded = true
                    return true
                }
            }
        assertThrows(IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(png, spy)
        }
        assertFalse("no decode after the bounds already exceed the limit", decoded)

        // A source that cannot produce a variant never becomes a cache entry.
        val directory = File(root, "undecodable")
        val cache = DiskArtworkCache(directory)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { cache.save(forgedPng(width = 100, height = 50)) }
        }
        assertTrue("no original or variant was written", directory.listFiles().isNullOrEmpty())
    }

    @Test
    fun D_LIB_16_partial_jpeg_and_png_are_rejected_on_every_artwork_path(): Unit =
        runBlocking {
            val png = pngBytes(200, 100)
            val jpeg = jpegBytes(200, 100, Color.RED, Color.BLUE)
            val partialPng = cropInsidePng(png)
            val partialJpeg = cropInsideJpeg(jpeg)
            assertTrue("the sources start complete", ImageCompleteness.isComplete(png))
            assertTrue("the sources start complete", ImageCompleteness.isComplete(jpeg))
            assertFalse("a crop inside PNG image data is incomplete", ImageCompleteness.isComplete(partialPng))
            assertFalse("a crop inside JPEG scan data is incomplete", ImageCompleteness.isComplete(partialJpeg))

            // Even a platform decoder that returns a bitmap for partial input must
            // not make the validator accept it.
            var decoded = false
            val lyingDecoder =
                object : ArtworkDecoder {
                    override fun bounds(data: ByteArray) = ArtworkDimensions(200, 100)

                    override fun decodes(
                        data: ByteArray,
                        dimensions: ArtworkDimensions,
                    ): Boolean {
                        decoded = true
                        return true
                    }
                }
            assertThrows(IllegalArgumentException::class.java) {
                MetadataArtworkValidator.validate(partialPng, lyingDecoder)
            }
            assertFalse("the completeness check runs before the platform decode", decoded)
            assertThrows(IllegalArgumentException::class.java) {
                MetadataArtworkValidator.validate(partialJpeg, lyingDecoder)
            }
            assertFalse(decoded)

            val directory = File(root, "partial")
            val cache = DiskArtworkCache(directory)
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { cache.save(partialPng) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { cache.save(partialJpeg) }
            }
            assertTrue("no partial generic entry was written", directory.listFiles().isNullOrEmpty())

            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { cache.importCover(partialPng) }
            }
            assertFalse("a fetched artist image cannot be partial", cache.registerArtistArtwork(partialJpeg))
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { cache.validateArtistArtwork(partialPng) }
            }

            // Backfill must not encode an original that was already partial.
            directory.mkdirs()
            for ((partial, suffix) in listOf(partialJpeg to "jpg", partialPng to "png")) {
                val key = sha256(partial) + "." + suffix
                File(directory, key).writeBytes(partial)
                for (size in ArtworkSize.values()) {
                    assertNull("$suffix backfill rejects a partial original", cache.artwork(key, size))
                }
            }
        }

    /**
     * The original checks type, header limits and a deferred ImageIO decode; it
     * never inspects compressed data. Damage inside a complete container is
     * therefore left to the platform decoder, on both of its answers.
     */
    @Test
    fun D_ART_02_damaged_data_in_a_complete_container_follows_the_platform_decoder() {
        val jpeg = jpegBytes(200, 100, Color.RED, Color.BLUE)
        val damaged = cropInsideJpeg(jpeg) + byteArrayOf(0xff.toByte(), 0xd9.toByte())
        assertTrue("the container is complete", ImageCompleteness.isComplete(damaged))

        fun decoder(result: Boolean) =
            object : ArtworkDecoder {
                override fun bounds(data: ByteArray) = ArtworkDimensions(200, 100)

                override fun decodes(
                    data: ByteArray,
                    dimensions: ArtworkDimensions,
                ) = result
            }
        assertEquals("image/jpeg", MetadataArtworkValidator.validate(damaged, decoder(true)))
        assertThrows(IllegalArgumentException::class.java) {
            MetadataArtworkValidator.validate(damaged, decoder(false))
        }
    }

    @Test
    fun D_LIB_17_artwork_is_cached_at_64_and_640_pixels_and_backfilled(): Unit =
        runBlocking {
            val cache = DiskArtworkCache(File(root, "cache"))
            val source = pngBytes(1000, 500)
            val key = cache.save(source)
            assertEquals(sha256(source) + ".png", key)
            assertEquals(source.toList(), cache.original(key)!!.toList())

            val small = cache.artwork(key, ArtworkSize.Small)!!
            val medium = cache.artwork(key, ArtworkSize.Medium)!!
            assertEquals("sm is bounded by 64 px", 64, maxSide(small))
            assertEquals("md is bounded by 640 px", 640, maxSide(medium))
            assertEquals("sm keeps the source width", 64, widthOf(small))
            assertTrue("sm keeps the 2:1 aspect ratio", heightOf(small) in 31..32)
            assertEquals("md keeps the source width", 640, widthOf(medium))
            assertEquals("md keeps the source aspect ratio", 320, heightOf(medium))
            assertTrue("the 64 px variant is smaller than the 640 px variant", small.size < medium.size)

            // Missing variants are regenerated on demand from the original bytes.
            for (size in ArtworkSize.values()) {
                val expected = if (size == ArtworkSize.Small) small else medium
                val variantFile = File(File(root, "cache"), "${sha256(source)}_${size.rawValue}.jpg")
                assertTrue(variantFile.isFile)
                assertTrue(variantFile.delete())
                val regenerated = cache.artwork(key, size)!!
                assertArrayEquals(expected, regenerated)
                assertTrue(variantFile.isFile)
            }
        }

    @Test
    fun D_LIB_17_exif_orientation_is_applied_to_both_variants_on_save_and_backfill(): Unit =
        runBlocking {
            val sources =
                listOf(
                    "jpeg" to withExifOrientation(jpegBytes(120, 60, Color.RED, Color.BLUE), 6),
                    "png" to withPngExifOrientation(pngBytes(120, 60), 6),
                    "webp" to withWebpExifOrientation(webpBytes(120, 60), 6),
                )
            for ((name, rotated) in sources) {
                val directory = File(root, "orientation-$name")
                val cache = DiskArtworkCache(directory)
                val key = cache.save(rotated)
                for (size in ArtworkSize.values()) {
                    val variant = decode(cache.artwork(key, size)!!)
                    val expectedWidth = if (size == ArtworkSize.Small) 32 else 60
                    val expectedHeight = if (size == ArtworkSize.Small) 64 else 120
                    assertEquals("$name $size is upright after orientation 6", expectedWidth, variant.width)
                    assertEquals("$name $size is upright after orientation 6", expectedHeight, variant.height)
                    variant.recycle()
                }
                // Backfill goes through the same transform.
                val mediumFile = File(directory, "${sha256(rotated)}_md.jpg")
                assertTrue(mediumFile.delete())
                val backfilled = decode(cache.artwork(key, ArtworkSize.Medium)!!)
                assertEquals("$name backfill is upright", 60, backfilled.width)
                assertEquals("$name backfill is upright", 120, backfilled.height)
                backfilled.recycle()
            }

            val mirrored = withExifOrientation(jpegBytes(120, 60, Color.RED, Color.BLUE), 2)
            val mirroredCache = DiskArtworkCache(File(root, "orientation-mirror"))
            val mirroredKey = mirroredCache.save(mirrored)
            for (size in ArtworkSize.values()) {
                val variant = decode(mirroredCache.artwork(mirroredKey, size)!!)
                assertTrue("$size is mirrored horizontally", blueDominates(variant.getPixel(1, variant.height / 2)))
                assertTrue("$size is mirrored horizontally", redDominates(variant.getPixel(variant.width - 2, variant.height / 2)))
                variant.recycle()
            }
        }

    @Test
    fun D_LIB_17_exif_orientation_covers_every_mirrored_transform() {
        for (orientation in 1..8) {
            val source = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
            source.setPixel(0, 0, AndroidColor.RED)
            source.setPixel(1, 0, AndroidColor.BLUE)
            val upright = ExifOrientation.apply(source, orientation)
            val expected =
                when (orientation) {
                    1, 4 -> listOf(AndroidColor.RED, AndroidColor.BLUE)
                    2, 3 -> listOf(AndroidColor.BLUE, AndroidColor.RED)
                    5, 6 -> listOf(AndroidColor.RED, AndroidColor.BLUE)
                    7, 8 -> listOf(AndroidColor.BLUE, AndroidColor.RED)
                    else -> error("unreachable")
                }
            if (orientation <= 4) {
                assertEquals(2, upright.width)
                assertEquals(1, upright.height)
                assertEquals("orientation $orientation left", expected[0], upright.getPixel(0, 0))
                assertEquals("orientation $orientation right", expected[1], upright.getPixel(1, 0))
            } else {
                assertEquals(1, upright.width)
                assertEquals(2, upright.height)
                assertEquals("orientation $orientation top", expected[0], upright.getPixel(0, 0))
                assertEquals("orientation $orientation bottom", expected[1], upright.getPixel(0, 1))
            }
            upright.recycle()
        }
    }

    @Test
    fun D_ART_03_content_addressed_variants_never_duplicate_the_same_bytes(): Unit =
        runBlocking {
            val directory = File(root, "content-addressed")
            val cache = DiskArtworkCache(directory)
            val source = pngBytes(80, 40)
            val first = cache.save(source)
            val second = cache.save(source.copyOf())
            assertEquals(first, second)
            assertEquals("only original plus two variants", 3, directory.listFiles().orEmpty().count { it.isFile })
            assertTrue(File(directory, "${sha256(source)}.png").isFile)
            assertTrue(File(directory, "${sha256(source)}_sm.jpg").isFile)
            assertTrue(File(directory, "${sha256(source)}_md.jpg").isFile)
            assertEquals("no other duplicate", 3, directory.walkTopDown().count { it.isFile })
        }

    @Test
    fun D_ART_04_cache_writes_are_atomic_and_partial_files_are_never_readable(): Unit =
        runBlocking {
            val directory = File(root, "atomic")
            val cache = DiskArtworkCache(directory, beforeRename = { throw IOException("simulated crash before rename") })
            val source = pngBytes(20, 20)
            assertThrows(IOException::class.java) { runBlocking { cache.save(source) } }
            assertTrue("no final cache entry after a failed write", directory.listFiles().orEmpty().isEmpty())
            val key = sha256(source) + ".png"
            assertNull(cache.original(key))

            // A temp file left by the process is not a cache entry and is swept.
            val safe = DiskArtworkCache(directory)
            File(directory, ".${sha256(source)}.png.tmp").writeBytes(source)
            assertNull(safe.original(key))
            safe.cleanup { setOf(key) }
            assertFalse(File(directory, ".${sha256(source)}.png.tmp").exists())
        }

    @Test
    fun D_ART_01_artwork_resolution_prefers_track_then_album_then_placeholder(): Unit =
        runBlocking {
            val trackKey = "a".repeat(64) + ".png"
            val albumKey = "b".repeat(64) + ".png"
            assertEquals("the track key wins", trackKey, ArtworkResolution.key(trackKey, albumKey))
            assertEquals("the album key is used when the track has none", albumKey, ArtworkResolution.key("", albumKey))
            assertNull("the UI draws its generated placeholder when both are empty", ArtworkResolution.key("", ""))

            val cache = DiskArtworkCache(File(root, "resolution"))
            val picture = pngBytes(30, 30)
            val importer =
                MetadataImporter(
                    artwork = cache,
                    extractor =
                        object : MetadataExtractor {
                            override suspend fun extract(file: ScanFile) =
                                MetadataRead(
                                    track =
                                        com.amwolfstein.sistrum.domain
                                            .Track(path = file.path, title = "Song"),
                                    album =
                                        com.amwolfstein.sistrum.domain
                                            .Album(title = "Album"),
                                    artwork = picture,
                                )
                        },
                )
            val imported = importer.read(ScanFile("/music/song.flac", 1, 1))
            val key = imported.track.artworkKey
            assertTrue("embedded artwork is cached", key.isNotEmpty())
            assertEquals("the album shares the track key", key, imported.album.artworkKey)
            assertNotNull(cache.original(key))
        }

    @Test
    fun D_LIB_19_artwork_cache_failure_keeps_metadata_and_cancellation_propagates(): Unit =
        runBlocking {
            val extractor =
                object : MetadataExtractor {
                    override suspend fun extract(file: ScanFile) =
                        MetadataRead(
                            track =
                                com.amwolfstein.sistrum.domain
                                    .Track(path = file.path, title = "Song"),
                            album =
                                com.amwolfstein.sistrum.domain
                                    .Album(title = "Album"),
                            artwork = pngBytes(10, 10),
                        )
                }
            val failing =
                object : ArtworkCache {
                    override suspend fun original(key: String): ByteArray? = null

                    override suspend fun save(data: ByteArray): String = throw IOException("cache is full")

                    override suspend fun artwork(
                        key: String,
                        size: ArtworkSize,
                    ): ByteArray? = null

                    override suspend fun cleanup(activeKeys: suspend () -> Set<String>) = Unit
                }
            var reported: Throwable? = null
            val importer = MetadataImporter(failing, extractor) { _, error -> reported = error }
            val imported = importer.read(ScanFile("/music/song.flac", 1, 1))
            assertEquals("the imported title survives", "Song", imported.track.title)
            assertEquals("the imported album survives", "Album", imported.album.title)
            assertNull("the failed picture is not returned as artwork", imported.artwork)
            assertEquals("", imported.track.artworkKey)
            assertEquals("", imported.album.artworkKey)
            assertNull("the UI falls back to album artwork or its placeholder", ArtworkResolution.key("", ""))
            assertEquals("the cache save error reaches the scanner reporter", "cache is full", reported?.message)

            val cancelled =
                object : ArtworkCache {
                    override suspend fun original(key: String): ByteArray? = null

                    override suspend fun save(data: ByteArray): String = throw CancellationException("import stopped")

                    override suspend fun artwork(
                        key: String,
                        size: ArtworkSize,
                    ): ByteArray? = null

                    override suspend fun cleanup(activeKeys: suspend () -> Set<String>) = Unit
                }
            assertThrows(CancellationException::class.java) {
                runBlocking { MetadataImporter(cancelled, extractor).read(ScanFile("/music/song.flac", 1, 1)) }
            }
        }

    @Test
    fun D_LIB_18_artist_images_are_capped_at_32_mib_before_decode(): Unit =
        runBlocking {
            val cache = DiskArtworkCache(File(root, "artist"))
            assertTrue(cache.registerArtistArtwork(pngBytes(10, 10)))
            assertFalse("oversize artist image is refused before decode", cache.registerArtistArtwork(ByteArray(32 * 1024 * 1024 + 1)))
            assertFalse("invalid artist image is refused", cache.registerArtistArtwork("GIF89a".toByteArray()))
        }

    @Test
    fun D_ART_02_fetched_artist_images_follow_the_desktop_generic_cache(): Unit =
        runBlocking {
            val cache = DiskArtworkCache(File(root, "artist-boundary"))
            val wide = pngBytes(16_385, 1)
            assertTrue("the desktop cache accepts a 16385 px artist source", cache.registerArtistArtwork(wide))
            val webp = webpBytes(120, 60)
            assertTrue("the desktop cache accepts a decodable WebP artist source", cache.registerArtistArtwork(webp))
            cache.validateArtistArtwork(wide)
            cache.validateArtistArtwork(webp)
            assertFalse("the desktop cache caps a side at 32768 px", cache.registerArtistArtwork(pngBytes(32_769, 1)))
            assertFalse("the desktop cache caps the source at 32 MiB", cache.registerArtistArtwork(ByteArray(32 * 1024 * 1024 + 1)))
            assertFalse(
                "a partial artist image is refused",
                cache.registerArtistArtwork(cropInsideJpeg(jpegBytes(200, 100, Color.RED, Color.BLUE))),
            )
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { cache.validateArtistArtwork(cropInsidePng(pngBytes(200, 100))) }
            }
        }

    @Test
    fun D_ART_02_imported_cover_files_keep_the_desktop_jpeg_png_rules(): Unit =
        runBlocking {
            val cache = DiskArtworkCache(File(root, "import-cover"))
            assertTrue(cache.importCover(pngBytes(100, 50)).isNotEmpty())
            assertTrue("readCover has no 16384 px limit; save allows 32768", cache.importCover(pngBytes(16_385, 1)).isNotEmpty())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { cache.importCover(webpBytes(120, 60)) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { cache.importCover(pngBytes(32_769, 1)) } }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { cache.importCover(cropInsidePng(pngBytes(200, 100))) }
            }
        }

    private fun decode(bytes: ByteArray): Bitmap =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("variant is not a decodable JPEG")

    private fun maxSide(bytes: ByteArray): Int = maxOf(widthOf(bytes), heightOf(bytes))

    private fun widthOf(bytes: ByteArray): Int {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return bounds.outWidth
    }

    private fun heightOf(bytes: ByteArray): Int {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return bounds.outHeight
    }

    private fun redDominates(pixel: Int): Boolean = AndroidColor.red(pixel) > AndroidColor.blue(pixel) + 60

    private fun blueDominates(pixel: Int): Boolean = AndroidColor.blue(pixel) > AndroidColor.red(pixel) + 60

    private fun pngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.color = Color(20, 40, 60)
        graphics.fillRect(0, 0, width, height)
        graphics.dispose()
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "png", out)
            out.toByteArray()
        }
    }

    private fun jpegBytes(
        width: Int,
        height: Int,
        left: Color,
        right: Color,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.color = left
        graphics.fillRect(0, 0, width / 2, height)
        graphics.color = right
        graphics.fillRect(width / 2, 0, width - width / 2, height)
        graphics.dispose()
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "jpg", out)
            out.toByteArray()
        }
    }

    /** Inserts a legal 0xFF fill byte after SOI, before the first APP marker. */
    private fun jpegWithFillBytes(jpeg: ByteArray): ByteArray =
        jpeg.copyOfRange(0, 2) + byteArrayOf(0xff.toByte()) + jpeg.copyOfRange(2, jpeg.size)

    private fun tiffBytes(orientation: Int): ByteArray {
        require(orientation in 1..8)
        val tiff = ByteArray(26)
        tiff[0] = 'I'.code.toByte()
        tiff[1] = 'I'.code.toByte()
        tiff[2] = 42
        tiff[3] = 0
        tiff[4] = 8 // IFD0 offset
        tiff[8] = 1 // one entry
        tiff[9] = 0
        tiff[10] = 0x12 // tag 0x0112, little endian
        tiff[11] = 0x01
        tiff[12] = 3 // SHORT
        tiff[14] = 1 // count
        tiff[18] = orientation.toByte()
        // next IFD offset is already zero
        return tiff
    }

    private fun withExifOrientation(
        jpeg: ByteArray,
        orientation: Int,
    ): ByteArray {
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiffBytes(orientation)
        val segment = ByteArray(4 + payload.size)
        segment[0] = 0xff.toByte()
        segment[1] = 0xe1.toByte()
        val length = payload.size + 2
        segment[2] = (length ushr 8).toByte()
        segment[3] = length.toByte()
        payload.copyInto(segment, 4)
        return jpeg.copyOfRange(0, 2) + segment + jpeg.copyOfRange(2, jpeg.size)
    }

    private fun withPngExifOrientation(
        png: ByteArray,
        orientation: Int,
    ): ByteArray {
        val exif = pngChunk("eXIf", tiffBytes(orientation))
        val ihdrLength = readIntBe(png, 8)
        val afterIhdr = 8 + 12 + ihdrLength
        return png.copyOfRange(0, afterIhdr) + exif + png.copyOfRange(afterIhdr, png.size)
    }

    private fun withWebpExifOrientation(
        webp: ByteArray,
        orientation: Int,
    ): ByteArray {
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiffBytes(orientation)
        val chunk = ByteArray(8 + payload.size)
        "EXIF".toByteArray(Charsets.US_ASCII).copyInto(chunk, 0)
        writeIntLe(chunk, 4, payload.size)
        payload.copyInto(chunk, 8)
        val out = webp + chunk
        writeIntLe(out, 4, readIntLe(webp, 4) + chunk.size)
        return out
    }

    private fun pngChunk(
        type: String,
        payload: ByteArray,
    ): ByteArray {
        val chunk = ByteArray(12 + payload.size)
        writeIntBe(chunk, 0, payload.size)
        type.toByteArray(Charsets.US_ASCII).copyInto(chunk, 4)
        payload.copyInto(chunk, 8)
        val crc = CRC32()
        crc.update(chunk, 4, 4 + payload.size)
        writeIntBe(chunk, 8 + payload.size, crc.value.toInt())
        return chunk
    }

    private fun cropInsidePng(png: ByteArray): ByteArray {
        var index = 8
        while (index + 12 <= png.size) {
            val length = readIntBe(png, index)
            val type = String(png, index + 4, 4, Charsets.US_ASCII)
            if (type == "IDAT") {
                return png.copyOfRange(0, index + 8 + maxOf(1, length / 2))
            }
            index += 12 + length
        }
        error("PNG has no IDAT chunk")
    }

    private fun cropInsideJpeg(jpeg: ByteArray): ByteArray {
        val sos = jpeg.indexOfSubarray(byteArrayOf(0xff.toByte(), 0xda.toByte()))
        check(sos > 0) { "JPEG has no SOS marker" }
        val length = ((jpeg[sos + 2].toInt() and 0xff) shl 8) or (jpeg[sos + 3].toInt() and 0xff)
        val entropy = sos + 2 + length
        return jpeg.copyOfRange(0, entropy + (jpeg.size - entropy) / 2)
    }

    private fun webpBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(AndroidColor.rgb(20, 40, 60))
        return try {
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 100, out)) {
                    "the host cannot encode WebP"
                }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun readIntBe(
        bytes: ByteArray,
        offset: Int,
    ): Int =
        ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)

    private fun writeIntBe(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun readIntLe(
        bytes: ByteArray,
        offset: Int,
    ): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    private fun writeIntLe(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
        bytes[offset + 2] = (value ushr 16).toByte()
        bytes[offset + 3] = (value ushr 24).toByte()
    }

    /** Signature + IHDR only: the validator must inspect the declared size first. */
    private fun forgedPng(
        width: Int,
        height: Int,
    ): ByteArray {
        val header = ByteArray(33)
        byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a).copyInto(header)
        header[8] = 0
        header[9] = 0
        header[10] = 0
        header[11] = 13
        "IHDR".toByteArray().copyInto(header, 12)
        header[16] = (width ushr 24).toByte()
        header[17] = (width ushr 16).toByte()
        header[18] = (width ushr 8).toByte()
        header[19] = width.toByte()
        header[20] = (height ushr 24).toByte()
        header[21] = (height ushr 16).toByte()
        header[22] = (height ushr 8).toByte()
        header[23] = height.toByte()
        header[24] = 8
        header[25] = 2
        return header
    }

    private fun webpHeader(): ByteArray {
        val bytes = ByteArray(44)
        "RIFF".toByteArray().copyInto(bytes, 0)
        byteArrayOf(0x24, 0, 0, 0).copyInto(bytes, 4)
        "WEBPVP8 ".toByteArray().copyInto(bytes, 8)
        return bytes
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
}
