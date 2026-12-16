package com.amwolfstein.sistrum.parity.audio

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import com.amwolfstein.sistrum.player.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Uses the installed FFmpeg and AAudio output. Never run by the host gate. */
class AudioDeviceTest {
    @get:Rule val files = TemporaryFolder()

    private fun tone(frequency: Int): PlaybackSource.Path {
        val frames = 144000
        val data = ByteBuffer.allocate(44 + 2 * frames).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + 2 * frames).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(48000).putInt(96000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(frames * 2)
        repeat(frames) { data.putShort((512 * sin(2 * PI * frequency * it / 48000)).toInt().toShort()) }
        return PlaybackSource.Path(files.newFile().apply { writeBytes(data.array()) })
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (!condition()) {
            assertTrue("AAudio did not reach expected state", SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(10)
        }
    }

    @Test
    fun D_AUD_01_D_AUD_02_D_AUD_06_D_AUD_22_real_stereo_overlap_and_reuse_after_open_failure() {
        FfmpegDecoder().use { player ->
            assertThrows(IllegalStateException::class.java) {
                player.prepare(PlaybackSource.Path(File(files.root, "missing")))
            }
            player.prepare(tone(440))
            player.setGlobalDspConfig(GlobalDspConfig(-3f,1.5f,EqualizerPresets[1].gainsDb.toFloatArray()))
            player.setGapless(false)
            player.play()
            await { player.positionMs() > 0 }
            player.openDeck(tone(660),0f).use { assertTrue(player.preload(it)) }
            assertTrue(player.beginCrossfade(500, 0f))
            assertEquals(NativeTransition.CrossfadeStarted, player.consumeTransition())
            assertTrue(player.isCrossfading())
            await { !player.isCrossfading() }
            assertTrue(player.positionMs() >= 450)
            assertFalse(player.isOutputDisconnected())
            player.stop()
            assertFalse(player.hasPreloaded())
            assertFalse(player.startPreloaded(0f))
        }
    }

    @Test
    fun D_AUD_21_transient_focus_pause_preserves_render_cursor_and_resumes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FfmpegDecoder(context.contentResolver).use { player ->
            player.prepare(tone(330))
            player.play()
            await { player.positionMs() >= 100 }
            assertEquals(AudioFocusChangeAction.PauseAndResumeOnGain,
                audioFocusChangeAction(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
            player.pause()
            val paused = player.positionMs()
            Thread.sleep(200)
            assertEquals(paused,player.positionMs())
            player.play()
            await { player.positionMs() > paused }
        }
    }
}
