package com.amwolfstein.sistrum.parity.audio

import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.player.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal object AudioHost {
    external fun ring(): Int

    external fun timeline(): Int

    external fun ramp(): Int

    external fun render(
        handle: Long,
        frames: Int,
    ): FloatArray

    external fun disconnect(handle: Long)

    external fun rejectStart(handle: Long)
}

internal fun FfmpegDecoder.handle() = javaClass.getDeclaredField("handle").apply { isAccessible = true }.getLong(this)

internal fun FfmpegDecoder.render(frames: Int) = AudioHost.render(handle(), frames)

internal fun wav(
    file: File,
    frames: Int,
    left: Int,
    right: Int = left,
    rate: Int = 48000,
): PlaybackSource.Path {
    val bytes = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
    bytes
        .put("RIFF".toByteArray())
        .putInt(36 + frames * 4)
        .put("WAVEfmt ".toByteArray())
        .putInt(16)
        .putShort(1)
        .putShort(2)
        .putInt(rate)
        .putInt(rate * 4)
        .putShort(4)
        .putShort(16)
        .put("data".toByteArray())
        .putInt(frames * 4)
    repeat(frames) { bytes.putShort(left.toShort()).putShort(right.toShort()) }
    file.writeBytes(bytes.array())
    return PlaybackSource.Path(file)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class AudioEngineTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun D_AUD_03_D_AUD_04_D_AUD_05_D_TST_21_ring_wrap_and_discard() {
        FfmpegDecoder().use { assertEquals(0, AudioHost.ring()) }
    }

    @Test
    fun D_AUD_07_D_AUD_08_D_TST_21_timeline_and_failed_ends() {
        FfmpegDecoder().use { assertEquals(0, AudioHost.timeline()) }
    }

    @Test
    fun D_AUD_11_D_NTV_06_D_NTV_07_D_DEP_04_gapless_FFmpeg_mixed_rates_and_single_end() {
        FfmpegDecoder().use { player ->
            player.prepare(wav(files.newFile(), 4800, 8192))
            player.openDeck(wav(files.newFile(), 2400, 16384, rate = 24000), 0f).use { assertTrue(player.preload(it)) }
            player.play()
            val pcm = player.render(9800)
            assertTrue(pcm.take(9600).all { it == .25f })
            assertTrue(pcm.slice(9600 until 19200).all { abs(it - .5f) < .001f })
            assertEquals(NativeTransition.GaplessPromoted, player.consumeTransition())
            assertNull(player.consumeTransition())
            assertEquals(100L, player.positionMs())
            assertTrue(player.takeEnd())
            assertFalse(player.takeEnd())
        }
    }

    @Test
    fun D_PLAY_29_D_PLAY_30_G_16_deck_gain_survives_crossfade_and_gapless_promotion() {
        // A preloaded deck can finish analysis or see a settings change before
        // it becomes active. The incoming gain is applied with the promotion,
        // and a stale write for the outgoing deck must stay on that deck.
        FfmpegDecoder().use { player ->
            val outgoing = player.prepare(wav(files.newFile(), 4800, 8192), 0f)
            player.openDeck(wav(files.newFile(), 4800, 16384), 0f).use { incoming ->
                assertTrue(player.preload(incoming))
                // Preset and hand-off gains differ: crossfade must apply the
                // argument it was given, not leave the preload's old value.
                player.setDeckNormalizationGain(player.preloadedDeckId, -6f)
                player.play()
                assertTrue(player.beginCrossfade(10, 6f))
                val pcm = player.render(1000)
                assertEquals(1f, pcm[999 * 2], 0.01f)
                // The service still sees the outgoing track as current while
                // the native fade has already promoted the incoming deck.
                player.setDeckNormalizationGain(outgoing, -6f)
                assertEquals(1f, player.render(1)[0], 0.01f)
            }
        }
        FfmpegDecoder().use { player ->
            val outgoing = player.prepare(wav(files.newFile(), 4800, 8192), 0f)
            player.openDeck(wav(files.newFile(), 2400, 16384), 0f).use { incoming ->
                assertTrue(player.preload(incoming))
                assertEquals(incoming.id, player.preloadedDeckId)
                player.setDeckNormalizationGain(player.preloadedDeckId, 6f)
                player.play()
                val pcm = player.render(4900)
                val boosted = 0.5f * 10f.pow(6f / 20f)
                assertEquals(boosted, pcm[4800 * 2], 1e-3f)
                // Native gapless promotion swaps slots before ConsumeTransition
                // reaches the service. A positional active write used to land
                // the outgoing gain on the incoming deck.
                assertEquals(NativeTransition.GaplessPromoted, player.consumeTransition())
                assertEquals(incoming.id, player.activeDeckId)
                assertEquals(0L, player.preloadedDeckId)
                player.setDeckNormalizationGain(outgoing, -6f)
                assertEquals(boosted, player.render(100).take(200).max(), 1e-3f)
            }
        }
    }

    @Test
    fun D_PLAY_29_D_PLAY_30_G_16_gapless_promotion_wins_a_clear_race_and_keeps_its_deck_id() {
        FfmpegDecoder().use { player ->
            val outgoing = player.prepare(wav(files.newFile(), 4800, 8192), 0f)
            player.openDeck(wav(files.newFile(), 2400, 16384), 0f).use { incoming ->
                assertTrue(player.preload(incoming))
                player.play()
                // Move one frame past the drain boundary so the render thread
                // promotes before the service's clear attempt.
                player.render(4801)
                assertFalse(player.clearPreloaded(player.preloadedDeckId))
                assertEquals(NativeTransition.GaplessPromoted, player.consumeTransition())
                assertEquals(incoming.id, player.activeDeckId)
                assertEquals(0L, player.preloadedDeckId)
                // A stale write for the outgoing serial must not reach the
                // promoted deck after the slots swapped.
                player.setDeckNormalizationGain(outgoing, -6f)
                assertEquals(0.5f, player.render(1)[0], 1e-3f)
            }
        }
    }

    @Test
    fun D_PLAY_29_G_16_analysis_result_after_preload_reaches_first_promoted_frames() =
        runBlocking {
            FfmpegDecoder().use { player ->
                player.prepare(wav(files.newFile(), 4800, 8192), 0f)
                val incoming = player.openDeck(wav(files.newFile(), 2400, 16384), 0f)
                assertTrue(player.preload(incoming))
                val outgoingItem = PlaybackItem("outgoing", "Outgoing", "", "/outgoing")
                val incomingItem = PlaybackItem("incoming", "Incoming", "", "/incoming")
                var incomingGain = 0f
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val gains =
                        PlaybackDeckGains(
                            scope = scope,
                            decoder = { player },
                            active = { outgoingItem },
                            nextId = { null },
                            preloaded = { incomingItem },
                            followingId = { null },
                            gain = { item, _ -> if (item.trackId == "incoming") incomingGain else 0f },
                        )
                    gains.start()
                    withTimeout(5_000) { while (gains.subscriberCount == 0) delay(1) }
                    player.play()
                    // Analysis finishes after the deck was installed. The queued
                    // deck must carry the new gain before native promotion, so the
                    // first promoted frames are not rendered at the old level.
                    incomingGain = 6f
                    PlaybackAnalysisEvents.resultsChanged()
                    withTimeout(5_000) { while (gains.refreshCount == 0) delay(5) }
                    val pcm = player.render(4900)
                    assertEquals(0.5f * 10f.pow(6f / 20f), pcm[4800 * 2], 1e-3f)
                } finally {
                    scope.cancel()
                }
            }
        }

    @Test
    fun D_PLAY_29_G_16_gain_changed_while_the_next_deck_opened_lands_with_the_install() =
        runBlocking {
            FfmpegDecoder().use { player ->
                player.prepare(wav(files.newFile(), 4800, 8192), 0f)
                val item = PlaybackItem("incoming", "Incoming", "", "/incoming")
                var current = -6f
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val gains =
                        PlaybackDeckGains(
                            scope = scope,
                            decoder = { player },
                            active = { null },
                            nextId = { null },
                            preloaded = { null },
                            followingId = { null },
                            gain = { _, _ -> current },
                        )
                    player.openDeck(wav(files.newFile(), 2400, 16384), current).use { deck ->
                        current = 6f
                        assertTrue(gains.install(player, deck, item, null))
                    }
                    player.play()
                    val pcm = player.render(4900)
                    assertEquals(0.5f * 10f.pow(6f / 20f), pcm[4800 * 2], 1e-3f)
                } finally {
                    scope.cancel()
                }
            }
        }

    @Test
    fun D_AUD_09_D_AUD_10_D_AUD_12_D_PLAY_17_equal_power_shorter_than_callback() {
        FfmpegDecoder().use { player ->
            assertEquals(0, AudioHost.ramp())
            player.prepare(wav(files.newFile(), 4800, 16384, 0))
            player.openDeck(wav(files.newFile(), 7200, 0, 16384), 0f).use { assertTrue(player.preload(it)) }
            player.play()
            assertFalse(player.beginCrossfade(0, 0f))
            assertTrue(player.beginCrossfade(12000, 0f))
            assertFalse(player.beginCrossfade(1, 0f))
            assertEquals(NativeTransition.CrossfadeStarted, player.consumeTransition())
            val pcm = player.render(4096)
            for (i in 0..2400) {
                assertEquals(.5 * cos(i * PI / 4800), pcm[i * 2].toDouble(), 1e-5)
                assertEquals(.5 * sin(i * PI / 4800), pcm[i * 2 + 1].toDouble(), 1e-5)
            }
            assertFalse(player.isCrossfading())
            assertFalse(player.takeEnd())
            player.render(4000)
            assertTrue(player.takeEnd())
            assertFalse(player.takeEnd())
        }
    }

    @Test
    fun D_AUD_13_D_AUD_17_D_PLAY_31_rate_and_width_endpoints() {
        FfmpegDecoder().use { player ->
            assertTrue(player.supportsPlaybackRate(1f))
            assertFalse(player.supportsPlaybackRate(1.5f))
            assertFalse(player.supportsPlaybackRate(Float.NaN))
            player.prepare(wav(files.newFile(), 4800, 8192, -4096))
            player.play()
            for (w in listOf(0f, 1f, 2f)) {
                player.setGlobalDspConfig(GlobalDspConfig(stereoWidth = w))
                assertArrayEquals(floatArrayOf(.0625f + .1875f * w, .0625f - .1875f * w), player.render(1), 0f)
            }
        }
    }

    @Test
    fun D_AUD_14_D_AUD_15_D_AUD_16_shared_octave_EQ_and_bypass() {
        FfmpegDecoder().use { player ->
            val a = wav(files.newFile(), 4800, 8192, 0)
            val b = wav(files.newFile(), 4800, 0, 16384)
            for ((index, hz) in listOf(32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000).withIndex()) {
                player.prepare(a)
                player.openDeck(b, 0f).use { assertTrue(player.preload(it)) }
                player.setGlobalDspConfig(GlobalDspConfig(6f, 0f, FloatArray(10).apply { this[index] = 6f }))
                player.play()
                assertTrue(player.beginCrossfade(10, 0f))
                val w = 2 * PI * hz / 48000
                val alpha = sin(w) * sinh(ln(2.0) * .5 * w / sin(w))
                val gain = 10.0.pow(6.0 / 40)
                val b0 = (1 + alpha * gain) / (1 + alpha / gain)
                val b1 = -2 * cos(w) / (1 + alpha / gain)
                val pcm = player.render(2)
                val scale = 10.0.pow(6.0 / 20)
                assertEquals(.125 * b0 * scale, pcm[0].toDouble(), 1e-6)
                val mix = .125 * cos(PI / 960) + .25 * sin(PI / 960)
                assertEquals((mix * b0 + .125 * b1 * (1 - b0)) * scale, pcm[2].toDouble(), 1e-6)
                assertEquals(pcm[2], pcm[3], 0f)
                player.setGlobalDspConfig(GlobalDspConfig())
                player.snapCrossfade()
                assertArrayEquals(floatArrayOf(0f, .5f), player.render(1), 0f)
            }
        }
    }

    @Test
    fun D_AUD_09_D_AUD_10_D_AUD_12_late_crossfade_keeps_incoming_ramp_after_outgoing_ends() {
        FfmpegDecoder().use { player ->
            // Outgoing right channel is silent and incoming left channel is
            // silent, so the right channel reports only the incoming ramp.
            player.prepare(wav(files.newFile(), 96000, 8192, 0))
            player.openDeck(wav(files.newFile(), 96000, 0, 16384), 0f).use { assertTrue(player.preload(it)) }
            player.play()
            player.render(91000)
            assertTrue(player.beginCrossfade(200, 0f))
            assertEquals(NativeTransition.CrossfadeStarted, player.consumeTransition())
            val pcm = player.render(6000)
            // The outgoing deck has 5000 frames left, less than the 200 ms
            // (9600 frame) ramp. Once it drains, the incoming deck must keep
            // fading on its ramp instead of jumping straight to full gain.
            val expected = 0.5f * sin(5000.0 / 9600.0 * PI / 2.0).toFloat()
            assertEquals(expected, pcm[5000 * 2 + 1], 1e-4f)
            assertTrue(player.isCrossfading())
            player.render(3600)
            assertFalse(player.isCrossfading())
        }
    }

    @Test
    fun D_AUD_07_D_AUD_08_D_AUD_11_seek_pause_clear_and_exact_boundary() {
        FfmpegDecoder().use { player ->
            val source = wav(files.newFile(), 96000, 8192)
            player.prepare(source)
            player.openDeck(source, 0f).use { assertTrue(player.preload(it)) }
            player.seekTo(1000)
            assertEquals(1000L, player.positionMs())
            player.play()
            assertEquals(.25f, player.render(480)[0], 0f)
            player.pause()
            assertArrayEquals(FloatArray(64), player.render(32), 0f)
            assertEquals(1010L, player.positionMs())
            player.clearPreloaded(player.preloadedDeckId)
            player.play()
            player.render(47520)
            assertNull(player.consumeTransition())
            assertTrue(player.takeEnd())
            assertFalse(player.takeEnd())
            player.stop()
            assertEquals(0L, player.positionMs())
            assertFalse(player.startPreloaded(0f))
            assertThrows(IllegalStateException::class.java) { player.prepare(PlaybackSource.Path(files.newFile())) }
        }
    }
}
