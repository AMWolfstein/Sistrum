package com.amwolfstein.sistrum.parity.edit

import android.os.Looper
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.parity.audio.render
import com.amwolfstein.sistrum.parity.audio.wav
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitCondition
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.trackIdOrNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/** D-LIB-28/29: a real service closes the replaced decoder and reopens the file afterwards. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class MetadataPlaybackParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private val app get() = RuntimeEnvironment.getApplication() as StartupGateApplication
    private var service: ServiceController<PlaybackService>? = null
    private val items = mutableMapOf<String, PlaybackItem>()

    @Before
    fun setup() {
        // The session store outlives a test; a restored queue would pass through the gates below.
        runBlocking {
            com.amwolfstein.sistrum.player
                .PlaybackSessionStore(app)
                .clear()
        }
        // So does the crossfade setting; gapless promotion needs it off.
        runBlocking {
            com.amwolfstein.sistrum.player
                .PlaybackPreferences(app)
                .setCrossfadeSeconds(0)
        }
        app.releaseStartup()
        await { app.bootstrap.status.value is BootstrapStatus.Ready }
        val file = File(app.filesDir, "metadata.wav")
        wav(file, 30 * 48_000, 4096)
        items["track"] = PlaybackItem("track", "Track", "Artist", file.absolutePath)
        val next = File(app.filesDir, "metadata-next.wav")
        wav(next, 30 * 48_000, 4096)
        items["next"] = PlaybackItem("next", "Next", "Artist", next.absolutePath)
        AndroidPlaybackRuntime.initialize(
            app,
            object : PlaybackLibrary {
                override suspend fun item(trackId: String) = items[trackId]

                override suspend fun items(trackIds: List<String>) = trackIds.mapNotNull(items::get)

                override suspend fun availableTrackIds(trackIds: Collection<String>) = trackIds.filter(items::containsKey).toSet()

                override suspend fun libraryItems(
                    offset: Int,
                    limit: Int,
                ) = items.values.toList()

                override suspend fun albumItems(albumId: String) = emptyList<PlaybackItem>()

                override suspend fun artistItems(artistId: String) = emptyList<PlaybackItem>()

                override suspend fun genreItems(genreId: String) = emptyList<PlaybackItem>()

                override suspend fun composerItems(composerId: String) = emptyList<PlaybackItem>()

                override suspend fun sampleItems(limit: Int) = emptyList<PlaybackItem>()
            },
        )
    }

    @After
    fun teardown() {
        gate?.complete(Unit)
        val stopped = service?.get()
        service?.destroy()
        service = null
        if (stopped != null) {
            runBlocking { withTimeout(5_000) { stopped.awaitDestroyCleanupForTest() } }
        }
        app.storage.close()
    }

    @Test
    fun D_LIB_28_D_LIB_29_metadata_edit_keeps_the_track_and_reopens_its_decoder() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService.intent(app, PlaybackService.ActionPlay).apply {
                putExtra(PlaybackService.TrackIdsExtra, arrayOf("track"))
            },
            0,
            1,
        )
        await { PlaybackService.state.value is PlaybackState.Playing && PlaybackService.state.value.trackIdOrNull() == "track" }
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionSeek)
                .putExtra(PlaybackService.PositionMsExtra, 10_000L)
                .putExtra(PlaybackService.TrackIdExtra, "track"),
            0,
            2,
        )
        await { (PlaybackService.state.value as? PlaybackState.Playing)?.positionMs?.let { it >= 9_000L } == true }
        val before = PlaybackService.state.value
        val positionBefore = (before as PlaybackState.Playing).positionMs
        runBlocking {
            val session = service!!.get().prepareMetadataEdit("track")
            assertNotNull(session)
            // Preparing closes the decoder but the selected track remains published.
            assertEquals("track", PlaybackService.state.value.trackIdOrNull())
            service!!.get().finishMetadataEdit("track", session)
        }
        await {
            val value = PlaybackService.state.value
            value is PlaybackState.Playing && value.trackIdOrNull() == "track" && value.positionMs >= 9_000L
        }
        val after = PlaybackService.state.value as PlaybackState.Playing
        assertEquals("track", after.trackIdOrNull())
        assertTrue("the replacement decoder resumes near the edit position", after.positionMs >= 9_000L)
        assertTrue(positionBefore >= 9_000L)
    }

    @Test
    fun D_LIB_25_D_LIB_28_pause_and_seek_after_prepare_are_the_latest_intent() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService.intent(app, PlaybackService.ActionPlay).apply {
                putExtra(PlaybackService.TrackIdsExtra, arrayOf("track"))
            },
            0,
            1,
        )
        await { PlaybackService.state.value is PlaybackState.Playing }
        val session = runBlocking { service!!.get().prepareMetadataEdit("track") }
        service!!.get().onStartCommand(PlaybackService.intent(app, PlaybackService.ActionPause), 0, 2)
        await { PlaybackService.state.value is PlaybackState.Paused }
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionSeek)
                .putExtra(PlaybackService.PositionMsExtra, 20_000L)
                .putExtra(PlaybackService.TrackIdExtra, "track"),
            0,
            3,
        )
        await { (PlaybackService.state.value as? PlaybackState.Paused)?.positionMs?.let { it >= 19_000L } == true }
        runBlocking { service!!.get().finishMetadataEdit("track", session) }
        await {
            val value = PlaybackService.state.value
            value is PlaybackState.Paused && value.trackIdOrNull() == "track" && value.positionMs >= 19_000L
        }
        assertTrue((PlaybackService.state.value as PlaybackState.Paused).positionMs >= 19_000L)
    }

    @Test
    fun D_LIB_25_D_LIB_28_seek_during_reservation_reopens_audio_at_the_new_position() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService.intent(app, PlaybackService.ActionPlay).apply {
                putExtra(PlaybackService.TrackIdsExtra, arrayOf("track"))
            },
            0,
            1,
        )
        await { PlaybackService.state.value is PlaybackState.Playing }
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionSeek)
                .putExtra(PlaybackService.PositionMsExtra, 10_000L)
                .putExtra(PlaybackService.TrackIdExtra, "track"),
            0,
            2,
        )
        await { (PlaybackService.state.value as? PlaybackState.Playing)?.positionMs?.let { it >= 9_000L } == true }
        val session = runBlocking { service!!.get().prepareMetadataEdit("track") }
        service!!.get().onStartCommand(
            PlaybackService
                .intent(app, PlaybackService.ActionSeek)
                .putExtra(PlaybackService.PositionMsExtra, 20_000L)
                .putExtra(PlaybackService.TrackIdExtra, "track"),
            0,
            3,
        )
        await {
            val value = PlaybackService.state.value
            val position =
                when (value) {
                    is PlaybackState.Playing -> value.positionMs
                    is PlaybackState.Paused -> value.positionMs
                    else -> 0L
                }
            value.trackIdOrNull() == "track" && position >= 19_000L
        }
        runBlocking { service!!.get().finishMetadataEdit("track", session) }
        await {
            val value = PlaybackService.state.value
            value is PlaybackState.Playing && value.trackIdOrNull() == "track" &&
                service!!.get().hasOpenDecoderForTest() &&
                (service!!.get().decoderPositionForTest() ?: -1L) >= 19_000L
        }
    }

    @Test
    fun D_LIB_25_D_LIB_28_next_to_a_reserved_track_plays_it_after_release() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService.intent(app, PlaybackService.ActionPlay).apply {
                putExtra(PlaybackService.TrackIdsExtra, arrayOf("track", "next"))
            },
            0,
            1,
        )
        await { PlaybackService.state.value is PlaybackState.Playing && PlaybackService.state.value.trackIdOrNull() == "track" }
        val session = runBlocking { service!!.get().prepareMetadataEdit("next") }
        service!!.get().onStartCommand(PlaybackService.intent(app, PlaybackService.ActionNext), 0, 2)
        await { PlaybackService.state.value.trackIdOrNull() == "next" }
        runBlocking { service!!.get().finishMetadataEdit("next", session) }
        await {
            val value = PlaybackService.state.value
            value is PlaybackState.Playing && value.trackIdOrNull() == "next" &&
                service!!.get().hasOpenDecoderForTest()
        }
        assertEquals("next", PlaybackService.state.value.trackIdOrNull())
    }

    @Test
    fun D_LIB_27_a_database_retry_refreshes_the_playing_item_and_lyrics() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        service!!.get().onStartCommand(
            PlaybackService.intent(app, PlaybackService.ActionPlay).apply {
                putExtra(PlaybackService.TrackIdsExtra, arrayOf("track"))
            },
            0,
            1,
        )
        await { PlaybackService.state.value is PlaybackState.Playing }
        val before = (PlaybackService.state.value as PlaybackState.Playing)
        val lyricsBefore = PlaybackService.lyricsPlay.value
        items["track"] = before.item.copy(title = "Retitled", artist = "New Artist")
        runBlocking { service!!.get().refreshMetadataEdit("track") }
        val after = PlaybackService.state.value as PlaybackState.Playing
        assertEquals("Retitled", after.item.title)
        assertEquals("New Artist", after.item.artist)
        assertTrue("lyrics reload without reopening the decoder", PlaybackService.lyricsPlay.value > lyricsBefore)
        assertTrue("the decoder keeps its position", after.positionMs >= before.positionMs)
    }

    private var gate: CompletableDeferred<Unit>? = null

    private fun command(
        action: String,
        vararg trackIds: String,
    ) {
        val intent = PlaybackService.intent(app, action)
        if (trackIds.isNotEmpty()) intent.putExtra(PlaybackService.TrackIdsExtra, arrayOf(*trackIds))
        if (action == PlaybackService.ActionSelect) intent.putExtra(PlaybackService.TrackIdExtra, trackIds.single())
        service!!.get().onStartCommand(intent, 0, 9)
    }

    private fun playing(vararg trackIds: String) {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay, *trackIds)
        await { isPlaying(trackIds.first()) && service!!.get().hasOpenDecoderForTest() }
    }

    private fun isPlaying(trackId: String) =
        PlaybackService.state.value.let {
            it is PlaybackState.Playing && it.trackIdOrNull() == trackId
        }

    private fun isPaused(trackId: String) =
        PlaybackService.state.value.let {
            it is PlaybackState.Paused && it.trackIdOrNull() == trackId
        }

    @Test
    fun D_LIB_28_next_from_the_reserved_playing_track_keeps_playing() {
        playing("track", "next")
        val session = runBlocking { service!!.get().prepareMetadataEdit("track") }
        command(PlaybackService.ActionNext)
        await { isPlaying("next") }
        runBlocking { service!!.get().finishMetadataEdit("track", session) }
        await { isPlaying("next") && service!!.get().hasOpenDecoderForTest() }
    }

    @Test
    fun D_LIB_28_next_at_the_end_of_the_queue_during_an_edit_stays_stopped_there() {
        playing("track")
        val session = runBlocking { service!!.get().prepareMetadataEdit("track") }
        command(PlaybackService.ActionNext)
        await { isPaused("track") }
        runBlocking { service!!.get().finishMetadataEdit("track", session) }
        await { service!!.get().hasOpenDecoderForTest() }
        assertTrue(isPaused("track"))
        assertEquals(0L, (PlaybackService.state.value as PlaybackState.Paused).positionMs)
    }

    @Test
    fun D_LIB_28_selecting_the_reserved_track_after_stop_plays_it_after_release() {
        playing("track", "next")
        val session = runBlocking { service!!.get().prepareMetadataEdit("next") }
        command(PlaybackService.ActionStop)
        await { PlaybackService.state.value == PlaybackState.Idle }
        command(PlaybackService.ActionSelect, "next")
        await { isPlaying("next") }
        assertTrue("the reserved file stays closed", !service!!.get().hasOpenDecoderForTest())
        runBlocking { service!!.get().finishMetadataEdit("next", session) }
        await { isPlaying("next") && service!!.get().hasOpenDecoderForTest() }
    }

    @Test
    fun D_LIB_28_pause_then_resume_during_an_edit_ends_playing() {
        playing("track")
        val session = runBlocking { service!!.get().prepareMetadataEdit("track") }
        command(PlaybackService.ActionPause)
        await { isPaused("track") }
        command(PlaybackService.ActionResume)
        await { isPlaying("track") }
        assertTrue(!service!!.get().hasOpenDecoderForTest())
        runBlocking { service!!.get().finishMetadataEdit("track", session) }
        await { isPlaying("track") && service!!.get().hasOpenDecoderForTest() }
    }

    @Test
    fun D_LIB_25_an_edit_waits_for_a_cancelled_preload_to_let_go_of_the_file() {
        val release = CompletableDeferred<Unit>()
        val reading = CompletableDeferred<Unit>()
        gate = release
        app.recoveryGate = { path ->
            // A native open that cancellation cannot interrupt.
            if (path == items.getValue("next").audioPath) {
                reading.complete(Unit)
                withContext(NonCancellable) { release.await() }
            }
        }
        playing("track", "next")
        await { reading.isCompleted }
        val prepared = CompletableDeferred<Any>()
        val editor = Thread { runBlocking { prepared.complete(service!!.get().prepareMetadataEdit("next")) } }
        editor.start()
        editor.join(500)
        assertTrue("the write must not start while the file is being read", !prepared.isCompleted)
        release.complete(Unit)
        await { prepared.isCompleted }
        runBlocking { service!!.get().finishMetadataEdit("next", prepared.await()) }
    }

    @Test
    fun D_LIB_24_a_torn_file_is_recovered_before_the_player_opens_it() {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        gate = release
        tear("track", release, entered)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay, "track")
        await { isPlaying("track") }
        runBlocking { withTimeout(5_000) { entered.await() } }
        assertTrue(!service!!.get().hasOpenDecoderForTest())
        release.complete(Unit)
        await { isPlaying("track") && service!!.get().hasOpenDecoderForTest() }
    }

    private fun tear(
        trackId: String,
        release: CompletableDeferred<Unit>,
        entered: CompletableDeferred<Unit>? = null,
    ) {
        val torn = items.getValue(trackId).audioPath
        gate = release
        app.pendingRecovery = { it == torn && !release.isCompleted }
        // Recovery that cancellation cannot interrupt, like a slow provider write.
        app.recoveryGate = { path ->
            if (path == torn) {
                entered?.complete(Unit)
                withContext(NonCancellable) { release.await() }
            }
        }
    }

    @Test
    fun D_LIB_24_pause_during_recovery_is_honoured_when_the_file_is_ready() {
        val release = CompletableDeferred<Unit>()
        tear("track", release)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay, "track")
        await { isPlaying("track") }
        command(PlaybackService.ActionPause)
        await { isPaused("track") }
        assertTrue(!service!!.get().hasOpenDecoderForTest())
        release.complete(Unit)
        await { isPaused("track") && service!!.get().hasOpenDecoderForTest() }
    }

    @Test
    fun D_LIB_24_D_PLAY_25_a_file_that_cannot_be_recovered_is_skipped() {
        val torn = items.getValue("track").audioPath
        app.pendingRecovery = { it == torn }
        app.recoveryGate = { path -> if (path == torn) error("conflict") }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay, "track", "next")
        await { isPlaying("next") && service!!.get().hasOpenDecoderForTest() }
    }

    @Test
    fun D_LIB_24_service_teardown_never_waits_for_recovery() {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        tear("track", release, entered)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay, "track")
        await { isPlaying("track") }
        runBlocking { withTimeout(5_000) { entered.await() } }
        // Ends a regression that would otherwise hang the test.
        val watchdog =
            Thread {
                runCatching {
                    Thread.sleep(8_000)
                    release.complete(Unit)
                }
            }.apply { start() }
        service!!.destroy()
        service = null
        // Teardown returned while recovery is still blocked on its gate.
        assertTrue("teardown must not wait for recovery", !release.isCompleted)
        release.complete(Unit)
        watchdog.interrupt()
        watchdog.join(2_000)
    }

    @Test
    fun D_LIB_24_a_restored_session_waits_for_recovery_before_opening_the_file() {
        playing("track")
        command(PlaybackService.ActionPause)
        await { isPaused("track") }
        service!!.destroy()
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        tear("track", release, entered)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPause)
        await { isPaused("track") }
        // The restored track is held for recovery before the gate opens; wait for the
        // recovery wait to be entered so the closed-decoder assertion is meaningful.
        runBlocking { withTimeout(5_000) { entered.await() } }
        assertTrue(!service!!.get().hasOpenDecoderForTest())
        release.complete(Unit)
        await { isPaused("track") && service!!.get().hasOpenDecoderForTest() }
    }

    @Test
    fun D_LIB_25_D_LIB_28_a_gapless_promotion_during_prepare_leaves_the_file_closed() {
        for (id in listOf("short", "incoming")) {
            val file = File(app.filesDir, "metadata-$id.wav")
            wav(file, 4800, 4096)
            items[id] = PlaybackItem(id, id, "Artist", file.absolutePath)
        }
        playing("short", "incoming")
        await { service!!.get().decoderForTest()?.hasPreloaded() == true }
        var promoted = false
        app.playbackDependencies.beforePreloadRelease = {
            // Drain the outgoing deck until the render side promotes the incoming one.
            val open = service!!.get().decoderForTest()!!
            val deadline = System.nanoTime() + 10_000_000_000L
            while (open.hasPreloaded() && System.nanoTime() < deadline) {
                open.render(1024)
                Thread.sleep(5)
            }
            promoted = !open.hasPreloaded()
        }
        val session = runBlocking { service!!.get().prepareMetadataEdit("incoming") }
        assertTrue(promoted)
        assertTrue("the promoted file is closed", !service!!.get().hasOpenDecoderForTest())
        assertEquals("incoming", PlaybackService.state.value.trackIdOrNull())
        runBlocking { service!!.get().finishMetadataEdit("incoming", session) }
        await { isPlaying("incoming") && service!!.get().hasOpenDecoderForTest() }
    }

    private fun recoveryOverlapsAnotherEdit(recoveryFinishesFirst: Boolean) {
        val release = CompletableDeferred<Unit>()
        tear("track", release)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        command(PlaybackService.ActionPlay, "track", "next")
        await { isPlaying("track") }
        val session = runBlocking { service!!.get().prepareMetadataEdit("next") }
        if (recoveryFinishesFirst) {
            release.complete(Unit)
            await { isPlaying("track") && service!!.get().hasOpenDecoderForTest() }
            runBlocking { service!!.get().finishMetadataEdit("next", session) }
        } else {
            runBlocking { service!!.get().finishMetadataEdit("next", session) }
            assertTrue(!service!!.get().hasOpenDecoderForTest())
            release.complete(Unit)
        }
        await { isPlaying("track") && service!!.get().hasOpenDecoderForTest() }
    }

    @Test
    fun D_LIB_25_D_LIB_28_an_edit_of_another_track_during_recovery_keeps_the_pending_play() =
        recoveryOverlapsAnotherEdit(recoveryFinishesFirst = false)

    @Test
    fun D_LIB_25_D_LIB_28_recovery_finishing_during_another_edit_still_plays() = recoveryOverlapsAnotherEdit(recoveryFinishesFirst = true)

    @Test
    fun D_PLAY_25_previous_onto_an_unrecoverable_file_keeps_going_backwards() {
        val file = File(app.filesDir, "metadata-third.wav")
        wav(file, 30 * 48_000, 4096)
        items["third"] = PlaybackItem("third", "Third", "Artist", file.absolutePath)
        playing("track", "next", "third")
        command(PlaybackService.ActionNext)
        await { isPlaying("next") }
        command(PlaybackService.ActionNext)
        await { isPlaying("third") && service!!.get().hasOpenDecoderForTest() }
        val torn = items.getValue("next").audioPath
        app.pendingRecovery = { it == torn }
        app.recoveryGate = { path -> if (path == torn) error("conflict") }
        command(PlaybackService.ActionPrevious)
        await { isPlaying("track") && service!!.get().hasOpenDecoderForTest() }
    }

    private fun await(condition: () -> Boolean) =
        awaitCondition(timeoutMs = 10_000, message = "Timed out with ${PlaybackService.state.value}", condition = condition)
}
