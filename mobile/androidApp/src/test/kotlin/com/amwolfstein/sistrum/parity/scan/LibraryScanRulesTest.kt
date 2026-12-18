package com.amwolfstein.sistrum.parity.scan

import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.LibraryWalk
import com.amwolfstein.sistrum.library.scan.PartialFolderScanException
import com.amwolfstein.sistrum.library.scan.TreeEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LibraryScanRulesTest {
    @Test
    fun D_LIB_02_extensions_are_the_exact_desktop_set() {
        assertEquals(
            setOf("mp3", "flac", "m4a", "wav", "ogg", "opus", "aiff", "aif", "ape", "wv", "dsf", "dff"),
            LibraryWalk.extensions,
        )
        assertTrue(LibraryWalk.isAudio("/Music/SONG.MP3"))
        assertTrue(LibraryWalk.isAudio("/Music/disc.aif"))
        assertTrue(!LibraryWalk.isAudio("/Music/cover.jpg"))
        assertTrue(!LibraryWalk.isAudio("/Music/notes.txt"))
        assertTrue(!LibraryWalk.isAudio("/Music/no-extension"))
    }

    @Test
    fun D_LIB_04_identity_is_the_pinned_path_hash() {
        val first = Md5LibraryIdentity.id("/Music/one.mp3")
        assertEquals("b90a1f99-e148-345b-99be-1e675afcc4d6", first)
        assertEquals(first, Md5LibraryIdentity.id("/Music/one.mp3"))
        assertEquals("c7d49046-8baa-31c4-83a7-889681f76f3b", Md5LibraryIdentity.id("/Music/A/one.mp3"))
        assertTrue(first != Md5LibraryIdentity.id("/music/one.mp3"))
    }

    @Test
    fun D_LIB_04_scan_access_path_does_not_change_the_canonical_track_path() =
        runBlocking {
            val readable =
                java.io.File
                    .createTempFile("sistrum-access-", ".bin")
                    .apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            try {
                var readPath = ""
                val json =
                    """
                {"properties":{"TITLE":["Song"],"ARTIST":["A"]},
                 "audio":{"duration":1,"bitrate":2,"sampleRate":44100,"bitDepth":16,"codec":"FLAC"}}
            """.trimIndent()
                val extractor =
                    com.amwolfstein.sistrum.library.metadata.TagLibMetadataExtractor(
                        readNative = { bytes, _ ->
                            readPath = bytes.decodeToString()
                            arrayOf(json.toByteArray(), null, null)
                        },
                        prepareNative = {},
                    )
                val file =
                    com.amwolfstein.sistrum.library.metadata.ScanFile(
                        path = "/Music/one.flac",
                        size = readable.length(),
                        mtime = readable.lastModified() / 1_000,
                        accessPath = readable.absolutePath,
                    )
                val metadata = extractor.extract(file)
                assertEquals(readable.absolutePath, readPath)
                assertEquals("/Music/one.flac", metadata.track.path)
                assertEquals("flac", metadata.track.format)
            } finally {
                readable.delete()
            }
        }

    @Test
    fun D_LIB_03_G_02_walk_descends_hidden_dirs_and_skips_hidden_files_and_symlinks() =
        runBlocking {
            val root = AccessibleFolder("id", "/root", byteArrayOf())
            val tree =
                MapFolderTree(
                    mapOf(
                        "/root" to
                            listOf(
                                TreeEntry("Album", "/root/Album", "/root/Album", directory = true),
                                TreeEntry("song.MP3", "/root/song.MP3", "content://song", directory = false, size = 10, mtime = 20),
                                TreeEntry("notes.txt", "/root/notes.txt", "content://notes", directory = false, size = 1, mtime = 1),
                                TreeEntry(".hidden.flac", "/root/.hidden.flac", "content://hidden", directory = false, size = 1, mtime = 1),
                                TreeEntry(
                                    "escape.flac",
                                    "/root/escape.flac",
                                    "content://escape",
                                    directory = false,
                                    symbolicLink = true,
                                    size = 1,
                                    mtime = 1,
                                ),
                                TreeEntry("artist.JPG", "/root/artist.JPG", "content://artist", directory = false, size = 1, mtime = 1),
                                TreeEntry(".cache", "/root/.cache", "/root/.cache", directory = true),
                            ),
                        "/root/Album" to
                            listOf(
                                TreeEntry("disc.flac", "/root/Album/disc.flac", "content://disc", directory = false, size = 30, mtime = 40),
                            ),
                        "/root/.cache" to
                            listOf(
                                TreeEntry("kept.opus", "/root/.cache/kept.opus", "content://kept", directory = false, size = 50, mtime = 60),
                            ),
                    ),
                )
            val scan = LibraryWalk.scan(root, tree)
            assertEquals(listOf("/root/Album/disc.flac", "/root/song.MP3", "/root/.cache/kept.opus").sorted(), scan.files.map { it.path })
            assertEquals(listOf("/root"), scan.imageDirectories)
            assertEquals(10L, scan.files.first { it.path == "/root/song.MP3" }.size)
            assertEquals("content://song", scan.files.first { it.path == "/root/song.MP3" }.locator)
        }

    @Test
    fun D_LIB_03_entry_outside_the_selected_root_discards_the_folder() =
        runBlocking {
            val root = AccessibleFolder("id", "/root", byteArrayOf())
            val tree =
                MapFolderTree(
                    mapOf(
                        "/root" to
                            listOf(
                                TreeEntry("inside.flac", "/root/inside.flac", "content://inside", directory = false, size = 1, mtime = 1),
                                TreeEntry("escape.flac", "/root2/escape.flac", "content://escape", directory = false, size = 1, mtime = 1),
                            ),
                    ),
                )
            try {
                LibraryWalk.scan(root, tree)
                fail("An entry outside the root must never be imported or reconciled")
            } catch (expected: PartialFolderScanException) {
                assertEquals("/root", expected.directory)
            }
        }

    @Test
    fun D_LIB_03_empty_cursor_is_never_a_complete_listing() =
        runBlocking {
            val root = AccessibleFolder("id", "/root", byteArrayOf())
            val tree =
                MapFolderTree(
                    mapOf(
                        "/root" to
                            listOf(
                                TreeEntry("Album", "/root/Album", "/root/Album", directory = true),
                                TreeEntry("song.flac", "/root/song.flac", "content://song", directory = false, size = 1, mtime = 1),
                            ),
                        // The stock SAF provider converts a failed listFiles() into an
                        // empty cursor. The walker cannot tell it from a real empty
                        // directory, so it must report the ambiguity.
                        "/root/Album" to emptyList(),
                        "/root/Empty" to emptyList(),
                    ),
                    unverifiedEmpty = setOf("/root/Album"),
                )
            val scan = LibraryWalk.scan(root, tree)
            assertEquals(setOf("/root/Album"), scan.unverifiedDirectories)
            assertEquals(listOf("/root/song.flac"), scan.files.map { it.path })
        }

    @Test
    fun D_LIB_03_unreadable_subdirectory_discards_the_partial_folder() =
        runBlocking {
            val root = AccessibleFolder("id", "/root", byteArrayOf())
            val tree =
                MapFolderTree(
                    mapOf(
                        "/root" to
                            listOf(
                                TreeEntry("good.flac", "/root/good.flac", "content://good", directory = false, size = 1, mtime = 1),
                                TreeEntry("Denied", "/root/Denied", "/root/Denied", directory = true),
                            ),
                    ),
                )
            try {
                LibraryWalk.scan(root, tree)
                fail("A partially listable folder must not produce a reconcilable scan")
            } catch (expected: PartialFolderScanException) {
                assertEquals("/root", expected.directory)
            }
        }
}
