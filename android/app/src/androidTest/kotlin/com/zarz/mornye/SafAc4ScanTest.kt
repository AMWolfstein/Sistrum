package com.zarz.mornye

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The folder scan of a document tree with AC-4 in it, and with other audio
 * that is only named .ac4. */
@RunWith(AndroidJUnit4::class)
class SafAc4ScanTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val authority = "com.mornye.test.documents.lookup"
    private val controlUri = Uri.parse("content://$authority.control")
    private val treeUri = DocumentsContract.buildTreeDocumentUri(authority, "root")
    private val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun uri(name: String) =
        DocumentsContract.buildDocumentUriUsingTree(treeUri, name).toString()

    private fun control(method: String, arg: String?, extras: Bundle) {
        context.contentResolver.call(controlUri, method, arg, extras)
    }

    @Test
    fun folderScanLeavesAc4OutAndReadsOtherAudioNamedAc4ByContent() {
        val work = File(context.cacheDir, "ac4-scan-${System.nanoTime()}").apply { mkdirs() }
        val covers = File(work, "covers").apply { mkdirs() }
        val backend = createCoreBackend(context)
        var activity: MainActivity? = null
        try {
            // Before the app starts, so the test owns the backend's storage.
            backend.invokeApplication("initExtensionSystem", mapOf(
                "extensions_dir" to File(work, "sources").apply { mkdirs() }.path,
                "data_dir" to File(work, "data").apply { mkdirs() }.path,
                "master_key" to "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            ))
            backend.setLibraryCoverCacheDirectory(covers.path)

            fun encode(name: String, picture: Int?, format: String): ByteArray {
                val arguments = mutableListOf(
                    "-v", "error", "-f", "lavfi", "-i", "sine=frequency=997:sample_rate=48000",
                )
                if (picture != null) {
                    val image = File(work, "$name.png")
                    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(picture)
                    image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                    arguments += listOf(
                        "-i", image.path, "-map", "0:a", "-map", "1:v",
                        "-c:v", "copy", "-disposition:v", "attached_pic",
                    )
                }
                val output = File(work, name)
                arguments += listOf("-t", "0.5", "-c:a", "aac", "-f", format, output.path)
                val result = NativeDownloadFinalizer.runFFmpegArguments(arguments.toTypedArray())
                assertTrue(result.second, result.first)
                return output.readBytes()
            }

            // No encoder writes AC-4, so an AAC movie gets the AC-4 sample entry.
            val ac4Movie = encode("movie.bin", Color.RED, "mp4").also { movie ->
                val text = String(movie, Charsets.ISO_8859_1)
                val entry = text.indexOf("mp4a", text.lastIndexOf("moov"))
                assertTrue(entry > 0)
                "ac-4".toByteArray().copyInto(movie, entry)
            }
            // One raw AC-4 frame that ends where the file ends.
            val rawAc4 = byteArrayOf(0xac.toByte(), 0x40, 0, 4, 0, 0, 0, 0)
            fun sheet(audio: String) =
                "FILE \"$audio\" WAVE\n  TRACK 01 AUDIO\n    INDEX 01 00:00:00\n".toByteArray()

            val excluded = mapOf(
                "raw.ac4" to rawAc4,
                "movie.m4a" to ac4Movie,
                "old sheet.m4a" to ac4Movie,
            )
            val files = excluded + mapOf(
                "song mp4.ac4" to encode("song.mp4", Color.BLUE, "mp4"),
                "song adts.ac4" to encode("song.aac", null, "adts"),
                "album mp4.ac4" to encode("album.mp4", null, "mp4"),
                "album adts.ac4" to encode("album.aac", null, "adts"),
                "mp4.cue" to sheet("album mp4.ac4"),
                "adts.cue" to sheet("album adts.ac4"),
                "ac4.cue" to sheet("old sheet.m4a"),
            )

            control("lookup.reset", null, Bundle().apply {
                putString("mode", "bare")
                putBoolean("persistable", true)
                putString("targetPackage", context.packageName)
            })
            context.contentResolver.takePersistableUriPermission(treeUri, grantFlags)
            for ((name, data) in files) {
                control("lookup.put", name, Bundle().apply { putByteArray("data", data) })
            }

            val started = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            activity = started

            val output = File(work, "scan.ndjson")
            val full = started.scanSafTree(treeUri.toString(), output.path) as Map<*, *>
            assertEquals(0, full["error_count"])
            val rows = output.readLines().filter { it.isNotBlank() }.map(::JSONObject)
                .associateBy { it.getString("filePath") }
            val mp4Track = "${uri("mp4.cue")}#track01"
            val adtsTrack = "${uri("adts.cue")}#track01"
            assertEquals(
                mapOf(
                    uri("song mp4.ac4") to "m4a",
                    uri("song adts.ac4") to "aac",
                    mp4Track to "cue+m4a",
                    adtsTrack to "cue+aac",
                ),
                rows.mapValues { it.value.getString("format") },
            )
            // Only the supported song with a picture has one in the cache.
            val thumbnails = covers.listFiles().orEmpty()
                .filter { it.extension == "jpg" || it.extension == "png" }
            assertEquals(
                listOf(File(rows.getValue(uri("song mp4.ac4")).getString("coverPath")).canonicalPath),
                thumbnails.map { it.canonicalPath },
            )

            fun incremental(marks: Map<String, Long>): Pair<List<String>, Set<String>> {
                val known = JSONObject()
                rows.keys.forEach { known.put(it, 1234L) }
                marks.forEach { (path, modified) -> known.put(path, modified) }
                val result = JSONObject(
                    started.scanSafTreeIncremental(treeUri.toString(), known.toString()) as String,
                )
                assertEquals(0, JSONObject(started.safProgressToJson()).getInt("error_count"))
                val changed = result.getJSONArray("files")
                val removed = result.getJSONArray("removedUris")
                return List(changed.length()) { changed.getJSONObject(it).getString("filePath") } to
                    List(removed.length()) { removed.getString(it) }.toSet()
            }

            val nothing = emptyList<String>() to emptySet<String>()
            assertEquals(nothing, incremental(emptyMap()))

            // Rows an older build made for AC-4 carry the changed-once mark.
            val oldTrack = "${uri("ac4.cue")}#track01"
            val old = mapOf(uri("raw.ac4") to -1L, uri("movie.m4a") to -1L, oldTrack to -1L)
            assertEquals(emptyList<String>() to old.keys, incremental(old))

            // An unchanged sheet gives up audio whose own row is marked.
            assertEquals(
                emptyList<String>() to setOf(oldTrack, uri("old sheet.m4a")),
                incremental(mapOf(oldTrack to 1234L, uri("old sheet.m4a") to -1L)),
            )
            assertEquals(nothing, incremental(mapOf(uri("album mp4.ac4") to -1L)))

            // The info screen reads the same document and still has its picture.
            val info = context.readAudioMetadataFromUri(
                backend, Uri.parse(uri("movie.m4a")), coverCacheKey = "info",
            )!!
            assertTrue(info.getBoolean("isAc4"))
            assertTrue(info.toString(), info.has("coverPath"))

            // A scan's staged copy, as a provider without seekable files gives,
            // caches no picture either; a read for the info screen does.
            val staged = File(File(work, "staged").apply { mkdirs() }, "staged.m4a")
                .apply { writeBytes(ac4Movie) }
            val scanned = backend.readAudioMetadataObject(staged.path, staged.name, "staged", true)
            assertTrue(scanned.getBoolean("isAc4"))
            assertTrue(scanned.toString(), !scanned.has("coverPath"))
            val shown = backend.readAudioMetadataObject(staged.path, staged.name, "staged")
            assertTrue(shown.toString(), shown.has("coverPath"))

            for ((name, data) in excluded) {
                val after = context.contentResolver.openInputStream(Uri.parse(uri(name)))!!
                    .use { it.readBytes() }
                assertArrayEquals(name, data, after)
            }
        } finally {
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            if (context.contentResolver.persistedUriPermissions.any { it.uri == treeUri }) {
                context.contentResolver.releasePersistableUriPermission(treeUri, grantFlags)
            }
            backend.invokeApplication("cleanupExtensions", emptyMap<String, Any>())
            work.deleteRecursively()
        }
    }
}
