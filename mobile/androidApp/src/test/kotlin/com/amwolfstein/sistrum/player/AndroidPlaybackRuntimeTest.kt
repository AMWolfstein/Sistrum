package com.amwolfstein.sistrum.player

import com.amwolfstein.sistrum.domain.ArtistReference
import com.amwolfstein.sistrum.domain.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AndroidPlaybackRuntimeTest {
    @Test
    fun `listening writes wait for recovery and drain if recovery fails`() =
        runTest {
            val write = ListeningWrite.QualifiedPlay("device", "track", 0L)
            val writes = Channel<ListeningWrite>(1)
            val recoveryStarted = CompletableDeferred<Unit>()
            val releaseRecovery = CompletableDeferred<Unit>()
            val events = mutableListOf<Any>()
            val writer =
                launch {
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
    fun `cancelling listening recovery does not write or report a storage failure`() =
        runTest {
            val writes = Channel<ListeningWrite>(1)
            writes.send(ListeningWrite.QualifiedPlay("device", "track", 0L))
            writes.close()
            val writer =
                launch {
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
        val track =
            Track(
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
        val filesDir = File("/data/user/0/com.amwolfstein.sistrum/files")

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
}
