package com.amwolfstein.sistrum.parity.analysis

import android.app.Application
import com.amwolfstein.sistrum.library.analysis.AnalysisComponents
import com.amwolfstein.sistrum.library.analysis.GainMetrics
import com.amwolfstein.sistrum.library.analysis.NormalizationPolicy
import com.amwolfstein.sistrum.library.analysis.TrackFeatures
import com.amwolfstein.sistrum.parity.audio.render
import com.amwolfstein.sistrum.parity.audio.wav
import com.amwolfstein.sistrum.player.FfmpegDecoder
import com.amwolfstein.sistrum.player.NormalizationAnalysisRequiredException
import com.amwolfstein.sistrum.player.NormalizationMode
import com.amwolfstein.sistrum.player.NormalizationPreferences
import com.amwolfstein.sistrum.player.NormalizationSettings
import com.amwolfstein.sistrum.player.PlaybackAnalysisGate
import com.amwolfstein.sistrum.player.PlaybackDeckGains
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackNormalization
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.pow

/**
 * Desktop normalization (pinned e03ae81): `NormalizationPolicy.gain`
 * (PlaybackPolicyTests vectors), `SQLitePlayback.gainMetrics` on the local
 * analysis tables, the playback service gain path ([PlaybackNormalization])
 * and the `setNormalizationEnabled` / `setNormalizationTarget` rules.
 * REFERENCE corrects D-PLAY-29/30: gain comes from analyzed loudness and
 * true peak, not ReplayGain tags.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class NormalizationParityTest {
    private lateinit var h: AnalysisHarness
    private val metrics = GainMetrics(loudnessLUFS = -20.0, truePeak = -3.0, albumAverageLUFS = -16.0)

    @Before
    fun setUp() {
        h = AnalysisHarness()
    }

    @After
    fun tearDown() {
        h.close()
    }

    private fun preferences() = NormalizationPreferences(RuntimeEnvironment.getApplication()) { h.repository.analysisEnabled() }

    private suspend fun resetPreferences() {
        h.repository.saveAnalysisSettings(enabled = true, workers = null)
        preferences().update { NormalizationSettings() }
    }

    @Test
    fun D_PLAY_29_G_16_album_gain_needs_a_continuous_album_run_and_clamps_peak() {
        // Desktop PlaybackPolicyTests.testAlbumGainNeedsContinuousAlbumRunAndClampsPeak.
        assertEquals(2.0, NormalizationPolicy.gain("album", "album", metrics, NormalizationMode.Album, -14.0, preventClip = false), 1e-9)
        assertEquals(3.0, NormalizationPolicy.gain("album", null, metrics, NormalizationMode.Album, -14.0, preventClip = true), 1e-9)
        assertEquals(6.0, NormalizationPolicy.gain(null, null, metrics, NormalizationMode.Album, -14.0, preventClip = false), 1e-9)
        // Another album next, or track mode, uses the track loudness.
        assertEquals(6.0, NormalizationPolicy.gain("album", "other", metrics, NormalizationMode.Album, -14.0, preventClip = false), 1e-9)
        assertEquals(6.0, NormalizationPolicy.gain("album", "album", metrics, NormalizationMode.Track, -14.0, preventClip = false), 1e-9)
        // No album average falls back to the track loudness.
        assertEquals(
            6.0,
            NormalizationPolicy.gain("album", "album", metrics.copy(albumAverageLUFS = null), NormalizationMode.Album, -14.0, false),
            1e-9,
        )
    }

    @Test
    fun D_PLAY_30_G_16_gain_comes_from_analyzed_loudness_and_true_peak() {
        assertEquals(0.0, NormalizationPolicy.gain("a", "a", null, NormalizationMode.Track, -14.0, true), 0.0)
        assertEquals(6.0, NormalizationPolicy.gain(null, null, metrics.copy(truePeak = null), NormalizationMode.Track, -14.0, true), 1e-9)
        assertEquals(-4.5, NormalizationPolicy.gain(null, null, GainMetrics(-9.5, 1.0, null), NormalizationMode.Track, -14.0, true), 1e-9)
        assertEquals(-1.0, NormalizationPolicy.gain(null, null, GainMetrics(-20.0, 1.0, null), NormalizationMode.Track, -14.0, true), 1e-9)
        // Non-finite results give zero (silence: loudness -inf).
        assertEquals(
            0.0,
            NormalizationPolicy.gain(null, null, GainMetrics(Double.NEGATIVE_INFINITY, null, null), NormalizationMode.Track, -14.0, false),
            0.0,
        )
        assertEquals(
            0.0,
            NormalizationPolicy.gain(null, null, GainMetrics(Double.NaN, -1.0, null), NormalizationMode.Track, -14.0, true),
            0.0,
        )
    }

    @Test
    fun D_PLAY_29_D_PLAY_30_G_16_gain_metrics_come_from_the_local_analysis_tables() =
        runBlocking {
            h.folder("/Music")
            val a = h.import("/Music/a.wav", album = "Record")
            val b = h.import("/Music/b.wav", album = "Record")
            val loose = h.import("/Music/loose.wav")
            val unanalyzed = h.import("/Music/new.wav", album = "Record")
            listOf(a, b, loose, unanalyzed).forEach { h.library.persist(it) }
            val album = a.track.albumID!!
            assertEquals(album, b.track.albumID)
            assertTrue(
                h.repository
                    .saveFeatures(a.track.id, 100L to 1L, TrackFeatures(loudnessLUFS = -20.0, truePeak = -3.0), AnalysisComponents.All),
            )
            assertTrue(
                h.repository
                    .saveFeatures(b.track.id, 100L to 1L, TrackFeatures(loudnessLUFS = -12.0, truePeak = -1.0), AnalysisComponents.Ffmpeg),
            )
            assertTrue(
                h.repository
                    .saveFeatures(loose.track.id, 100L to 1L, TrackFeatures(loudnessLUFS = -8.0, truePeak = 0.5), AnalysisComponents.All),
            )
            assertEquals(GainMetrics(-20.0, -3.0, -16.0), h.repository.gainMetrics(a.track.id, album))
            assertEquals(GainMetrics(-8.0, 0.5, null), h.repository.gainMetrics(loose.track.id, null))
            assertEquals(GainMetrics(-8.0, 0.5, null), h.repository.gainMetrics(loose.track.id, ""))
            assertNull(h.repository.gainMetrics(unanalyzed.track.id, album))
            // An aubio-only row has no loudness and gives no metrics (desktop `case .real`).
            assertTrue(h.repository.saveFeatures(unanalyzed.track.id, 100L to 1L, TrackFeatures(tempo = 120.0), AnalysisComponents.Aubio))
            assertNull(h.repository.gainMetrics(unanalyzed.track.id, album))
        }

    @Test
    fun D_PLAY_29_D_PLAY_30_G_16_playback_gain_path_uses_the_real_store_and_next_track() =
        runBlocking {
            h.folder("/Music")
            val a = h.import("/Music/a.wav", album = "Record")
            val b = h.import("/Music/b.wav", album = "Record")
            val other = h.import("/Music/c.wav", album = "Other")
            listOf(a, b, other).forEach { h.library.persist(it) }
            h.repository.saveFeatures(a.track.id, 100L to 1L, TrackFeatures(loudnessLUFS = -20.0, truePeak = -3.0), AnalysisComponents.All)
            h.repository.saveFeatures(b.track.id, 100L to 1L, TrackFeatures(loudnessLUFS = -12.0, truePeak = -1.0), AnalysisComponents.All)

            fun item(value: com.amwolfstein.sistrum.domain.TrackImport) =
                PlaybackItem(
                    trackId = value.track.id,
                    title = value.track.title,
                    artist = "",
                    audioPath = value.track.path,
                    albumId = value.track.albumID ?: "",
                )
            val items = listOf(a, b, other).associate { it.track.id to item(it) }
            resetPreferences()
            val preferences = preferences()
            val gain =
                PlaybackNormalization(
                    repository = { h.repository },
                    disable = { preferences.disable() },
                    resolve = { items[it] },
                )
            val album = NormalizationSettings(enabled = true, mode = NormalizationMode.Album, targetLufs = -14f, preventClip = false)
            assertEquals(0f, gain.gain(album.copy(enabled = false), item(a), b.track.id), 0f)
            assertEquals(2f, gain.gain(album, item(a), b.track.id), 1e-6f)
            assertEquals(6f, gain.gain(album, item(a), other.track.id), 1e-6f)
            assertEquals(3f, gain.gain(album.copy(preventClip = true), item(a), null), 1e-6f)
            assertEquals(0f, gain.gain(album, item(other), null), 0f)
            // Analysis off: no gain, and the saved "on" is turned off (desktop restore rule).
            preferences.update { it.copy(enabled = true) }
            h.repository.saveAnalysisSettings(enabled = false, workers = null)
            assertEquals(0f, gain.gain(album, item(a), b.track.id), 0f)
            assertFalse(preferences.settings.first().enabled)
        }

    @Test
    fun G_16_enabling_needs_analysis_and_the_target_is_validated() =
        runBlocking {
            resetPreferences()
            val preferences = preferences()
            h.repository.saveAnalysisSettings(enabled = false, workers = null)
            try {
                preferences.update { it.copy(enabled = true) }
                fail("Enabling normalization without analysis must fail")
            } catch (_: NormalizationAnalysisRequiredException) {
            }
            assertFalse(preferences.settings.first().enabled)
            // Other settings still save while analysis is off.
            preferences.update { it.copy(mode = NormalizationMode.Album) }
            assertEquals(NormalizationMode.Album, preferences.settings.first().mode)
            h.repository.saveAnalysisSettings(enabled = true, workers = null)
            preferences.update { it.copy(enabled = true) }
            assertTrue(preferences.settings.first().enabled)
            for (target in listOf(-40f, -5f, -23.5f)) {
                preferences.update { it.copy(targetLufs = target) }
                assertEquals(target, preferences.settings.first().targetLufs, 0f)
            }
            for (target in listOf(-41f, -4.9f, Float.NaN, Float.NEGATIVE_INFINITY)) {
                try {
                    preferences.update { it.copy(targetLufs = target) }
                    fail("Target $target must be rejected")
                } catch (_: IllegalArgumentException) {
                }
                assertEquals(-23.5f, preferences.settings.first().targetLufs, 0f)
            }
        }

    @Test
    fun G_16_each_normalization_control_edits_only_its_own_field() =
        runBlocking {
            resetPreferences()
            val preferences = preferences()
            // A target gesture captured before another control changed the stored
            // settings. The second drag must not replay the old mode or clip flag.
            val staleTargetEdit =
                com.amwolfstein.sistrum.player.NormalizationEdits
                    .targetLufs(-10f)
            preferences.update { it.copy(mode = NormalizationMode.Album) }
            preferences.update { current -> current.staleTargetEdit() }
            var settings = preferences.settings.first()
            assertEquals(NormalizationMode.Album, settings.mode)
            assertEquals(-10f, settings.targetLufs, 0f)
            assertTrue(settings.preventClip)
            val stalePreventClipEdit =
                com.amwolfstein.sistrum.player.NormalizationEdits
                    .preventClip(false)
            preferences.update { it.copy(mode = NormalizationMode.Track) }
            preferences.update { current -> current.stalePreventClipEdit() }
            settings = preferences.settings.first()
            assertEquals(NormalizationMode.Track, settings.mode)
            assertEquals(-10f, settings.targetLufs, 0f)
            assertFalse(settings.preventClip)
        }

    @Test
    fun G_16_disabling_analysis_turns_normalization_off() =
        runBlocking {
            resetPreferences()
            val preferences = preferences()
            preferences.update { it.copy(enabled = true) }
            val repository =
                com.amwolfstein.sistrum.library.storage
                    .LocalAnalysisRepository(h.storage.database) { preferences.disable() }
            repository.saveAnalysisSettings(enabled = false, workers = null)
            assertFalse(preferences.settings.first().enabled)
            assertFalse(h.repository.analysisEnabled())
        }

    @Test
    fun D_PLAY_29_G_16_a_failed_disable_write_never_fails_gain_and_retries_at_the_next_handoff() =
        runBlocking {
            h.folder("/Music")
            val track = h.import("/Music/a.wav")
            h.library.persist(track)
            h.repository.saveAnalysisSettings(enabled = false, workers = null)
            val item =
                PlaybackItem(
                    trackId = track.track.id,
                    title = track.track.title,
                    artist = "",
                    audioPath = track.track.path,
                )
            val attempts = AtomicInteger()
            val gain =
                PlaybackNormalization(
                    repository = { h.repository },
                    disable = {
                        attempts.incrementAndGet()
                        throw IllegalStateException("data store unavailable")
                    },
                    resolve = { null },
                )
            val settings = NormalizationSettings(enabled = true)
            // A preference write that fails is not a playback failure: the
            // committed analysis switch still resolves zero, and the write is
            // retried on the next handoff.
            assertEquals(0f, gain.gain(settings, item, null), 0f)
            assertEquals(0f, gain.gain(settings, item, null), 0f)
            assertEquals(2, attempts.get())
        }

    @Test
    fun D_PLAY_29_G_16_committed_analysis_off_zeroes_a_live_deck_with_a_failing_preference_write() =
        runBlocking {
            h.folder("/Music")
            val track = h.import("/Music/live.wav")
            h.library.persist(track)
            h.repository.saveAnalysisSettings(enabled = true, workers = null)
            val item =
                PlaybackItem(
                    trackId = track.track.id,
                    title = track.track.title,
                    artist = "",
                    audioPath = track.track.path,
                )
            val source = wav(java.io.File(h.root, "live.wav"), 4800, 16384)
            FfmpegDecoder().use { player ->
                player.prepare(source, 6f)
                player.play()
                val boosted = 0.5f * 10f.pow(6f / 20f)
                assertEquals(boosted, player.render(1)[0], 1e-3f)

                val attempts = AtomicInteger()
                val normalization =
                    PlaybackNormalization(
                        repository = { h.repository },
                        disable = {
                            attempts.incrementAndGet()
                            throw IllegalStateException("data store unavailable")
                        },
                        resolve = { null },
                    )
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val gains =
                        PlaybackDeckGains(
                            scope = scope,
                            decoder = { player },
                            active = { item },
                            nextId = { null },
                            preloaded = { null },
                            followingId = { null },
                            gain = { value, _ -> normalization.gain(NormalizationSettings(enabled = true), value, null) },
                        )
                    val enabled = MutableStateFlow<Boolean?>(true)
                    PlaybackAnalysisGate(scope, enabled) { gains.refresh() }.start()
                    // The SQLite switch is committed; the DataStore write fails.
                    h.repository.saveAnalysisSettings(enabled = false, workers = null)
                    enabled.value = false
                    withTimeout(5_000) { while (gains.refreshCount == 0) delay(5) }
                    assertEquals(0.5f, player.render(1)[0], 1e-3f)
                    assertTrue(attempts.get() >= 1)
                } finally {
                    scope.cancel()
                }
            }
        }
}
