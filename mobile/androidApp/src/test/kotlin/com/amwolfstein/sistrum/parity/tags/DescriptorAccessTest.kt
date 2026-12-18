package com.amwolfstein.sistrum.parity.tags

import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.NativeAudioAnalyzer
import com.amwolfstein.sistrum.library.metadata.NativeTagLib
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.metadata.TagLibMetadataExtractor
import com.amwolfstein.sistrum.parity.audio.render
import com.amwolfstein.sistrum.parity.audio.wav
import com.amwolfstein.sistrum.parity.support.repoRoot
import com.amwolfstein.sistrum.player.FfmpegDecoder
import com.amwolfstein.sistrum.player.PlaybackSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files

/**
 * On a phone, a SAF descriptor is usable but its `/proc/self/fd/N` path cannot
 * be opened again: the app holds no storage permission for the file behind it.
 * Removing every mode bit after the open reproduces that on the host, so these
 * tests fail if any native reader reopens the path instead of using the
 * descriptor.
 */
// Same sandbox configuration as TagLibParityTest: the host tag library binds to one class loader.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DescriptorAccessTest {
    @get:Rule val files = TemporaryFolder()

    private fun copy(name: String): File =
        files.newFile("copy-$name").also {
            File(repoRoot(), "SistrumTests/LibraryFixtures.bundle/$name").copyTo(it, overwrite = true)
        }

    /** Opens [file], revokes path access, and hands over only the descriptor path. */
    private fun <T> withRevokedPath(
        file: File,
        mode: String,
        block: (String) -> T,
    ): T =
        RandomAccessFile(file, mode).use {
            val target = file.canonicalPath
            val link =
                File("/proc/self/fd").listFiles()!!.first { entry ->
                    runCatching { Files.readSymbolicLink(entry.toPath()).toString() == target }.getOrDefault(false)
                }
            try {
                assertTrue(file.setReadable(false, false))
                assertTrue(file.setWritable(false, false))
                assertThrows("the path must not be reopenable", IOException::class.java) {
                    File(link.path).inputStream().close()
                }
                block(link.path)
            } finally {
                file.setReadable(true)
                file.setWritable(true)
            }
        }

    private fun extract(
        file: File,
        access: String,
    ) = runBlocking {
        TagLibMetadataExtractor().extract(
            ScanFile("/Music/${file.name}", file.length(), file.lastModified() / 1_000, accessPath = access),
        )
    }

    @Test
    fun D_LIB_04_tags_are_read_through_the_descriptor_when_the_path_is_denied() {
        for (name in listOf("sample.flac", "sample.mp3", "sample.m4a", "sample.ogg", "sample.opus", "sample.wav")) {
            val file = copy(name)
            val expected = extract(file, file.path)
            val actual = withRevokedPath(file, "r") { extract(file, it) }
            assertEquals(name, expected.track.title, actual.track.title)
            assertEquals(name, expected.track.duration, actual.track.duration)
            assertEquals(name, expected.track.otherMetadata, actual.track.otherMetadata)
        }
    }

    @Test
    fun D_LIB_04_tags_are_written_through_the_descriptor_when_the_path_is_denied() {
        val file = copy("sample.flac")
        NativeTagLib.ensureLoaded()
        withRevokedPath(file, "rw") {
            assertTrue(
                NativeTagLib.nativeWrite(
                    it.toByteArray(),
                    NativeTagLib.fileType(file.path),
                    arrayOf("TITLE".toByteArray()),
                    arrayOf("Written through fd".toByteArray()),
                    null,
                    null,
                    false,
                ),
            )
        }
        assertEquals("Written through fd", extract(file, file.path).track.title)
    }

    @Test
    fun D_AUD_11_playback_decodes_through_the_descriptor_when_the_path_is_denied() {
        val file = files.newFile("tone.wav")
        wav(file, 4800, 8192)
        FfmpegDecoder().use { player ->
            withRevokedPath(file, "r") { player.prepare(PlaybackSource.Path(File(it))) }
            // The deck outlives the descriptor the caller closes after opening.
            player.seekTo(50)
            player.play()
            val pcm = player.render(1000)
            assertTrue(pcm.all { it == .25f })
        }
    }

    @Test
    fun D_ANL_04_analysis_reads_through_the_descriptor_when_the_path_is_denied() {
        val file = copy("sample.flac")
        val expected = runBlocking { NativeAudioAnalyzer().analyze(file.path, AnalysisComponents.All) }
        val actual =
            withRevokedPath(file, "r") {
                runBlocking { NativeAudioAnalyzer().analyze(it, AnalysisComponents.All) }
            }
        assertEquals(expected, actual)
    }
}
