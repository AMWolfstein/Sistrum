package me.misa198.airmedy.player

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import me.misa198.airmedy.domain.ArtistReference
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.sync.LibraryTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidPlaybackRuntimeTest {
    @Test
    fun `listening writes wait for recovery and drain if recovery fails`() = runTest {
        val write = ListeningWrite.QualifiedPlay("device", "track", 0L)
        val writes = Channel<ListeningWrite>(1)
        val recoveryStarted = CompletableDeferred<Unit>()
        val releaseRecovery = CompletableDeferred<Unit>()
        val events = mutableListOf<Any>()
        val writer = launch {
            drainPlaybackListeningWrites(
                writes,
                recover = {
                    recoveryStarted.complete(Unit)
                    releaseRecovery.await()
                    error("Recovery failed")
                },
                onRecoveryFailure = { events += it.message.orEmpty() },
                record = { events += it },
            )
        }
        recoveryStarted.await()
        writes.send(write)
        writes.close()
        assertTrue(events.isEmpty())

        releaseRecovery.complete(Unit)
        writer.join()
        assertEquals(listOf("Recovery failed", write), events)
    }

    @Test
    fun `cancelling listening recovery does not write or report a storage failure`() = runTest {
        val writes = Channel<ListeningWrite>(1)
        writes.send(ListeningWrite.QualifiedPlay("device", "track", 0L))
        writes.close()
        val writer = launch {
            drainPlaybackListeningWrites(
                writes,
                recover = { throw CancellationException("Service stopped") },
                onRecoveryFailure = { error("Unexpected recovery error: $it") },
                record = { error("Unexpected listening write: $it") },
            )
        }
        writer.join()
        assertTrue(writer.isCancelled)
    }

    @Test
    fun `keeps every artist from playback metadata`() {
        val track = Track(
            id = "track",
            path = "/Music/track.flac",
            title = "Track",
            artists = mutableListOf(ArtistReference("a", "Artist A"), ArtistReference("b", "Artist B")),
        )

        val item = track.toPlaybackItem(artworkPath = null, audioUri = null)

        assertEquals("Artist A, Artist B", item.artist)
    }

    @Test
    fun `resolves synced relative audio path under app files directory`() {
        val filesDir = File("/data/user/0/me.misa198.airmedy/files")

        assertEquals(
            File(filesDir, "library-sync/assets/audio-file").path,
            resolvePlaybackFile(filesDir, "library-sync/assets/audio-file")?.path,
        )
        assertEquals(
            "/storage/emulated/0/Music/track.flac",
            resolvePlaybackFile(filesDir, "/storage/emulated/0/Music/track.flac")?.path,
        )
    }

    @Test
    fun `validates restored queue from one snapshot and existing audio files`() {
        val queue = PlaybackQueue()
        queue.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("kept"),
                activeTrackIds = listOf("deleted", "kept"),
                currentIndex = 1,
            ),
        )

        assertEquals(listOf("kept"), queue.snapshot().activeTrackIds)
        assertEquals("kept", queue.snapshot().currentTrackId)
    }

    @Test
    fun D_PLAY_33_production_sync_lookup_excludes_a_known_missing_asset_and_an_unrequested_id() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "airmedy-sync-${System.nanoTime()}").apply { mkdirs() }
        try {
            for (name in listOf("present", "extra")) {
                File(root, "assets/$name").apply {
                    parentFile?.mkdirs()
                    writeBytes(byteArrayOf(1))
                }
            }
            val tracks = listOf(
                LibraryTrack(id = "present", title = "Present", artists = "Artist", audioPath = "assets/present"),
                LibraryTrack(id = "missing", title = "Missing", artists = "Artist", audioPath = "assets/missing"),
                LibraryTrack(id = "extra", title = "Extra", artists = "Artist", audioPath = "assets/extra"),
            )
            val library = SyncMirrorPlaybackLibrary(filesDir = root, tracks = { tracks })

            assertEquals(
                setOf("present"),
                library.availableTrackIds(listOf("present", "missing", "unrequested")),
            )
            assertEquals(
                listOf("present"),
                library.items(listOf("present", "missing", "unrequested")).map(PlaybackItem::trackId),
            )
            // A known, playable row that was not requested stays out of the result.
            assertEquals(listOf("extra"), library.items(listOf("extra")).map(PlaybackItem::trackId))
            assertNull(library.item("missing"))
        } finally {
            root.deleteRecursively()
        }
    }
}
