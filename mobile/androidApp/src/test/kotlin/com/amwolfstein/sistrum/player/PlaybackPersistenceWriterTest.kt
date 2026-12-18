package com.amwolfstein.sistrum.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class PlaybackPersistenceWriterTest {
    @Test
    fun overlapping_session_publishes_persist_the_newest_snapshot_last() =
        runBlocking {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val saved = Collections.synchronizedList(mutableListOf<String>())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val writer =
                ConflatedWriter<PlaybackSession>(
                    scope = scope,
                    save = { session ->
                        saved += session.trackId.orEmpty()
                        if (session.trackId == "first") {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                        }
                    },
                )
            try {
                writer.submit(PlaybackSession(trackId = "first"))
                withTimeout(5_000) { firstStarted.await() }
                writer.submit(PlaybackSession(trackId = "second"))
                writer.submit(PlaybackSession(trackId = "third"))
                releaseFirst.complete(Unit)
                withTimeout(5_000) {
                    while (synchronized(saved) { saved.lastOrNull() } != "third") delay(5)
                }
                assertEquals(listOf("first", "third"), synchronized(saved) { saved.toList() })
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun preference_writes_are_serialized_and_conflated_per_setting() =
        runBlocking {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val crossfade = Collections.synchronizedList(mutableListOf<Int>())
            val blend = Collections.synchronizedList(mutableListOf<Boolean>())
            val maxQueue = Collections.synchronizedList(mutableListOf<Int>())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val writer =
                PlaybackPreferenceWriter(
                    scope = scope,
                    saveCrossfade = { value ->
                        crossfade += value
                        if (value == 1) {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                        }
                    },
                    saveBlendArtwork = { blend += it },
                    saveMaxQueueSize = { maxQueue += it },
                )
            try {
                writer.setCrossfadeSeconds(1)
                withTimeout(5_000) { firstStarted.await() }
                writer.setCrossfadeSeconds(2)
                writer.setCrossfadeSeconds(3)
                writer.setBlendArtworkDuringCrossfade(false)
                writer.setMaxQueueSize(100)
                writer.setMaxQueueSize(200)
                releaseFirst.complete(Unit)
                withTimeout(5_000) {
                    while (synchronized(crossfade) { crossfade.lastOrNull() } != 3) delay(5)
                }
                withTimeout(5_000) {
                    while (synchronized(maxQueue) { maxQueue.lastOrNull() } != 200) delay(5)
                }
                assertEquals(listOf(1, 3), synchronized(crossfade) { crossfade.toList() })
                assertEquals(listOf(false), synchronized(blend) { blend.toList() })
                assertEquals(200, synchronized(maxQueue) { maxQueue.lastOrNull() })
                assertTrue(synchronized(crossfade) { crossfade.size } <= 2)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun two_controllers_share_one_writer_and_serialize_newest_writes() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val maxQueue = Collections.synchronizedList(mutableListOf<Int>())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val writer =
                PlaybackPreferenceWriter(
                    scope = scope,
                    saveCrossfade = {},
                    saveBlendArtwork = {},
                    saveMaxQueueSize = { value ->
                        maxQueue += value
                        if (value == 100) {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                        }
                    },
                )
            val first = PlaybackController(app, PlaybackItemResolver { null }, writer)
            val second = PlaybackController(app, PlaybackItemResolver { null }, writer)
            try {
                first.setMaxQueueSize(100)
                withTimeout(5_000) { firstStarted.await() }
                second.setMaxQueueSize(500)
                first.setMaxQueueSize(1_000)
                releaseFirst.complete(Unit)
                withTimeout(5_000) {
                    while (synchronized(maxQueue) { maxQueue.lastOrNull() } != 1_000) delay(5)
                }
                assertEquals(listOf(100, 1_000), synchronized(maxQueue) { maxQueue.toList() })
                assertSame(first.preferenceWriter, second.preferenceWriter)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun runtime_controllers_share_one_writer_without_adding_coroutines() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            AndroidPlaybackRuntime.initialize(
                app,
                object : PlaybackLibrary {
                    override suspend fun item(trackId: String): PlaybackItem? = null

                    override suspend fun items(trackIds: List<String>): List<PlaybackItem> = emptyList()

                    override suspend fun availableTrackIds(trackIds: Collection<String>): Set<String> = emptySet()

                    override suspend fun libraryItems(
                        offset: Int,
                        limit: Int,
                    ): List<PlaybackItem> = emptyList()

                    override suspend fun albumItems(albumId: String): List<PlaybackItem> = emptyList()

                    override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()

                    override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()

                    override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()

                    override suspend fun sampleItems(limit: Int): List<PlaybackItem> = emptyList()
                },
            )
            val scopeJob = AndroidPlaybackRuntime.preferenceScope.coroutineContext[Job]!!
            val baseline = scopeJob.children.count()
            val first = AndroidPlaybackRuntime.controller()
            val firstWriter = first.preferenceWriter
            // Let any writer from an earlier test application finish cancelling.
            withTimeout(5_000) {
                var stable = scopeJob.children.count()
                while (true) {
                    delay(10)
                    val now = scopeJob.children.count()
                    if (now == stable && now <= baseline + 3) break
                    stable = now
                }
            }
            val afterFirst = scopeJob.children.count()
            assertTrue(afterFirst <= baseline + 3)
            val second = AndroidPlaybackRuntime.controller()
            assertSame(firstWriter, second.preferenceWriter)
            val preferences = PlaybackPreferences(app)
            first.setMaxQueueSize(100)
            withTimeout(5_000) { preferences.maxQueueSize.first { it == 100 } }
            second.setMaxQueueSize(500)
            withTimeout(5_000) { preferences.maxQueueSize.first { it == 500 } }
            // Two controllers must reuse the three writer jobs, not create six.
            assertEquals(afterFirst, scopeJob.children.count())
        }
}
