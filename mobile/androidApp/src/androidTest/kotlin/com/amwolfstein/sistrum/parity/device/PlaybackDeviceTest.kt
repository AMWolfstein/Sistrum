package com.amwolfstein.sistrum.parity.device

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.parity.support.awaitDeviceCondition
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.AndroidPlaybackSession
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackPreferences
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.playbackPreferencesDataStore
import com.amwolfstein.sistrum.player.trackIdOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.media.session.PlaybackState as AndroidPlaybackState

/**
 * Real-service device checks for T008 rows that need a real transport surface.
 * Playback starts through PlaybackController and the service's foreground intent;
 * these tests observe the service's actual wake lock and MediaSession.
 */
class PlaybackDeviceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun D_PLAY_12_the_application_exposes_one_playback_state_flow() {
        val first = AndroidPlaybackRuntime.controller()
        val second = AndroidPlaybackRuntime.controller()
        assertSame(first.state, second.state)
        assertSame(first.queue, second.queue)
    }

    /** Starts real playback and verifies the service's actual wake lock while playing, paused, toggled and stopped. */
    @Test
    fun D_PLAY_34_sleep_inhibition_follows_playing_state_and_the_setting() {
        val key = booleanPreferencesKey("prevent_sleep")
        val original = runBlocking { context.playbackPreferencesDataStore.data.first()[key] }
        try {
            runBlocking { PlaybackPreferences(context).setPreventSleep(true) }
            val player = startPlayback(listOf(item("wake-a"), item("wake-b")))
            await("wake lock is held while playing") { wakeLockHeld() }
            assertTrue(PlaybackService.state.value is PlaybackState.Playing)

            player.togglePlayPause()
            await("pause") { PlaybackService.state.value is PlaybackState.Paused }
            await("pause releases the wake lock") { !wakeLockHeld() }

            player.togglePlayPause()
            await("resume") { PlaybackService.state.value is PlaybackState.Playing }
            await("resume reacquires the wake lock") { wakeLockHeld() }

            runBlocking { PlaybackPreferences(context).setPreventSleep(false) }
            await("disabling prevent-sleep releases the wake lock") { !wakeLockHeld() }
            assertTrue("playback continues while sleep inhibition is disabled", PlaybackService.state.value is PlaybackState.Playing)

            runBlocking { PlaybackPreferences(context).setPreventSleep(true) }
            await("enabling prevent-sleep reacquires the wake lock") { wakeLockHeld() }

            player.stop()
            await("stop") { PlaybackService.state.value == PlaybackState.Idle }
            await("stop releases the wake lock") { !wakeLockHeld() }
        } finally {
            cleanupService()
            runBlocking {
                context.playbackPreferencesDataStore.edit { preferences ->
                    if (original == null) preferences.remove(key) else preferences[key] = original
                }
            }
        }
    }

    /**
     * Baseline method name retained: starts real playback and checks the service's live
     * MediaSession token, Now Playing metadata (title, artist, album, artwork, duration,
     * position), available actions and transport commands.
     */
    @Test
    fun D_PLAY_35_service_publishes_a_media_session_token() {
        val artwork = File(context.cacheDir, "device-now-playing.png")
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.RED)
            artwork.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        val first =
            PlaybackItem(
                trackId = "device-a",
                title = "Device Title",
                artist = "Device Artist",
                audioPath = wavFile("device-a").absolutePath,
                artworkPath = artwork.absolutePath,
                album = "Device Album",
                durationMs = 30_000L,
            )
        val second =
            first.copy(
                trackId = "device-b",
                title = "Second Title",
                artist = "Second Artist",
                audioPath = wavFile("device-b").absolutePath,
                album = "Second Album",
            )
        val player = startPlayback(listOf(first, second))
        val token =
            checkNotNull(AndroidPlaybackSession.tokenOrNull()) {
                "The playback service did not publish a MediaSession token"
            }
        val controller = MediaController(context, token)
        try {
            await("first track is published to Now Playing") {
                controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) == first.title &&
                    controller.playbackState?.state == AndroidPlaybackState.STATE_PLAYING
            }
            val metadata = checkNotNull(controller.metadata)
            assertEquals(first.title, metadata.getString(MediaMetadata.METADATA_KEY_TITLE))
            assertEquals(first.artist, metadata.getString(MediaMetadata.METADATA_KEY_ARTIST))
            assertEquals(first.album, metadata.getString(MediaMetadata.METADATA_KEY_ALBUM))
            assertEquals(first.durationMs, metadata.getLong(MediaMetadata.METADATA_KEY_DURATION))
            assertNotNull(
                "Now Playing must carry the track artwork",
                metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART),
            )
            val sessionState = checkNotNull(controller.playbackState)
            assertEquals(AndroidPlaybackState.STATE_PLAYING, sessionState.state)
            assertTrue("position must be reported", sessionState.position in 0L..first.durationMs)

            val requiredActions =
                AndroidPlaybackState.ACTION_PLAY or
                    AndroidPlaybackState.ACTION_PAUSE or
                    AndroidPlaybackState.ACTION_PLAY_PAUSE or
                    AndroidPlaybackState.ACTION_SKIP_TO_NEXT or
                    AndroidPlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    AndroidPlaybackState.ACTION_SEEK_TO or
                    AndroidPlaybackState.ACTION_STOP
            assertEquals(requiredActions, sessionState.actions and requiredActions)

            // MediaController transport commands reach the same PlaybackService commands.
            controller.transportControls.pause()
            await("transport pause reaches the service") { PlaybackService.state.value is PlaybackState.Paused }
            await("MediaSession reports PAUSED") {
                controller.playbackState?.state == AndroidPlaybackState.STATE_PAUSED
            }
            controller.transportControls.play()
            await("transport play reaches the service") { PlaybackService.state.value is PlaybackState.Playing }
            await("MediaSession reports PLAYING") {
                controller.playbackState?.state == AndroidPlaybackState.STATE_PLAYING
            }
            controller.transportControls.seekTo(5_000L)
            await("transport seek reaches the service") {
                (PlaybackService.state.value as? PlaybackState.Playing)?.positionMs?.let { it >= 4_500L } == true
            }
            await("MediaSession reports the sought position") {
                (controller.playbackState?.position ?: 0L) >= 4_500L
            }
            controller.transportControls.skipToNext()
            await("transport next advances the queue") {
                PlaybackService.queueState.value.currentTrackId == second.trackId &&
                    PlaybackService.state.value.trackIdOrNull() == second.trackId
            }
            await("Now Playing updates to the next track") {
                controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) == second.title
            }
            val nextMetadata = checkNotNull(controller.metadata)
            assertEquals(second.artist, nextMetadata.getString(MediaMetadata.METADATA_KEY_ARTIST))
            assertEquals(second.album, nextMetadata.getString(MediaMetadata.METADATA_KEY_ALBUM))
            assertNotNull(nextMetadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))

            controller.transportControls.stop()
            await("transport stop reaches the service") { PlaybackService.state.value == PlaybackState.Idle }
        } finally {
            cleanupService()
        }
    }

    private fun startPlayback(items: List<PlaybackItem>): PlaybackController {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                "android.permission.POST_NOTIFICATIONS",
            )
        }
        AndroidPlaybackSession.clear()
        AndroidPlaybackRuntime.initialize(context, Library(items))
        val player = AndroidPlaybackRuntime.controller()
        player.play(PlaybackRequest(items.map { it.trackId }, 0))
        await("playback starts through the real service path") {
            val state = PlaybackService.state.value
            state is PlaybackState.Playing && state.trackIdOrNull() == items.first().trackId
        }
        return player
    }

    private fun cleanupService() {
        runCatching { context.stopService(Intent(context, PlaybackService::class.java)) }
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline &&
            (PlaybackService.state.value != PlaybackState.Idle || AndroidPlaybackSession.tokenOrNull() != null)
        ) {
            Thread.sleep(50L)
        }
    }

    private fun await(
        message: String,
        condition: () -> Boolean,
    ) = awaitDeviceCondition(
        timeoutMs = 10_000,
        message = "Timed out waiting for $message; ${PlaybackService.state.value}",
        condition = condition,
    )

    private fun wakeLockHeld(): Boolean = activeWakeLocks().any { it.contains("Sistrum:Playback") }

    private fun activeWakeLocks(): List<String> {
        val descriptor = instrumentation.uiAutomation.executeShellCommand("dumpsys power")
        val dump = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        val start = dump.indexOf("Wake Locks:")
        if (start < 0) return emptyList()
        val end = dump.indexOf("Proxyed Wake Locks:", start).takeIf { it > start } ?: dump.length
        return dump
            .substring(start, end)
            .lines()
            .map(String::trim)
            .filter(String::isNotEmpty)
    }

    private fun item(id: String) =
        PlaybackItem(
            trackId = id,
            title = "Title $id",
            artist = "Artist $id",
            audioPath = wavFile(id).absolutePath,
            album = "Album $id",
            durationMs = 30_000L,
        )

    private fun wavFile(id: String): File {
        val file = File(context.cacheDir, "device-$id.wav")
        val data = 30 * 8_000 * 2
        val header =
            ByteBuffer
                .allocate(44)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray())
                .putInt(36 + data)
                .put("WAVEfmt ".toByteArray())
                .putInt(16)
                .putShort(1)
                .putShort(1)
                .putInt(8_000)
                .putInt(16_000)
                .putShort(2)
                .putShort(16)
                .put("data".toByteArray())
                .putInt(data)
        file.outputStream().use { out ->
            out.write(header.array())
            out.write(ByteArray(data))
        }
        return file
    }

    private class Library(
        private val items: List<PlaybackItem>,
    ) : PlaybackLibrary {
        override suspend fun item(trackId: String) = items.firstOrNull { it.trackId == trackId }

        override suspend fun items(trackIds: List<String>) = trackIds.mapNotNull { item(it) }

        override suspend fun availableTrackIds(trackIds: Collection<String>) = trackIds.filter { item(it) != null }.toSet()

        override suspend fun libraryItems(
            offset: Int,
            limit: Int,
        ) = items.drop(offset).take(limit)

        override suspend fun albumItems(albumId: String): List<PlaybackItem> = emptyList()

        override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()

        override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()

        override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()

        override suspend fun sampleItems(limit: Int) = items.take(limit)
    }
}
