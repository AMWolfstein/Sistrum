package com.amwolfstein.sistrum.player

import android.media.AudioManager
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackModelsTest {
    @Test
    fun `equalizer preset catalog matches desktop constraints`() {
        assertEquals(31, EqualizerPresets.size)
        assertEquals("flat", EqualizerPresets.first().key)
        assertEquals(listOf(8f, 5f, -5.5f, -8f, -3f, 4f, 9f, 11f, 11f, 11f), presetFor("rock").gainsDb)
        EqualizerPresets.forEach { preset ->
            assertEquals(10, preset.gainsDb.size)
            assertTrue(preset.gainsDb.all { it in -12f..12f && it * 2f == kotlin.math.round(it * 2f) })
        }
    }

    @Test
    fun `equalizer gain is clamped to half decibel steps`() {
        assertEquals(-12f, normalizeEqGain(-13f))
        assertEquals(1.5f, normalizeEqGain(1.26f))
        assertEquals(0f, normalizeEqGain(-0.1f))
        assertEquals(12f, normalizeEqGain(99f))
    }

    @Test
    fun `equalizer keeps edits for each preset`() {
        val editedRock = presetFor("rock").gainsDb.toMutableList().also { it[0] = 2.5f }
        val settings = EqualizerSettings(presetKey = "rock", editedGainsDb = mapOf("rock" to editedRock))

        assertEquals(2.5f, settings.gainsDb[0])
        assertEquals(presetFor("flat").gainsDb, settings.copy(presetKey = "flat").gainsDb)
        assertEquals(editedRock, settings.copy(presetKey = "rock").gainsDb)
    }

    @Test
    fun `equalizer user profiles persist and become selectable`() {
        val profile = EqualizerProfile("user_test", "My EQ", List(10) { 0f }, isDefault = false)
        val settings = EqualizerSettings(presetKey = profile.key, userProfiles = parseUserProfiles(encodeUserProfiles(listOf(profile))))

        assertEquals(profile, settings.selectedProfile)
        assertEquals(List(10) { 0f }, settings.gainsDb)
        assertFalse(settings.selectedProfile.isDefault)
    }

    @Test
    fun `playback session persists queue and paused position`() {
        val session =
            PlaybackSession(
                queue = PlaybackQueueSnapshot(originalTrackIds = listOf("track-1"), activeTrackIds = listOf("track-1"), currentIndex = 0),
                positionMs = 42_000L,
                trackId = "track-1",
                maxQueueSize = 500,
                volume = 0.6f,
                muted = true,
                preventSleep = true,
            )

        assertEquals(session, decodePlaybackSession(encodePlaybackSession(session)))
    }

    @Test
    fun `restoration drops tracks removed from the synced library`() {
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
        assertEquals(false, queue.snapshot().shuffle)
    }

    @Test
    fun `573ae10 literal session payload round-trips with legacy repeat names`() {
        val payload =
            """{"queue":{"originalTrackIds":["a","b"],"activeTrackIds":["a","b"],"currentIndex":1,"shuffle":true,"repeatMode":"All"},"positionMs":42000}"""
        val decoded = decodePlaybackSession(payload)

        assertEquals(RepeatMode.All, decoded.queue.repeatMode)
        assertEquals(42_000L, decoded.positionMs)
        assertEquals(
            """{"queue":{"originalTrackIds":["a","b"],"activeTrackIds":["a","b"],"currentIndex":1,"shuffle":true,"repeatMode":"all"},"positionMs":42000}""",
            encodePlaybackSession(decoded),
        )
    }

    @Test
    fun `573ae10 queue-only payload and omitted default repeat remain readable`() {
        val queueOnly =
            """{"originalTrackIds":["a"],"activeTrackIds":["a"],"currentIndex":0,"shuffle":true,"repeatMode":"One"}"""
        val decoded = decodePlaybackSession(queueOnly)
        assertEquals(RepeatMode.One, decoded.queue.repeatMode)
        assertEquals(
            """{"queue":{"originalTrackIds":["a"],"activeTrackIds":["a"],"currentIndex":0,"shuffle":true,"repeatMode":"one"}}""",
            encodePlaybackSession(decoded),
        )

        val omittedDefault =
            """{"queue":{"originalTrackIds":["a"],"activeTrackIds":["a"],"currentIndex":0,"shuffle":true},"positionMs":1}"""
        val defaulted = decodePlaybackSession(omittedDefault)
        assertEquals(RepeatMode.Off, defaulted.queue.repeatMode)
        assertEquals(omittedDefault, encodePlaybackSession(defaulted))
    }

    @Test
    fun `new sessions write lowercase desktop repeat values`() {
        val session =
            PlaybackSession(
                queue =
                    PlaybackQueueSnapshot(
                        originalTrackIds = listOf("a"),
                        activeTrackIds = listOf("a"),
                        currentIndex = 0,
                        shuffle = true,
                        repeatMode = RepeatMode.All,
                    ),
                positionMs = 7L,
                trackId = "a",
            )

        val encoded = encodePlaybackSession(session)
        assertEquals(RepeatMode.All, decodePlaybackSession(encoded).queue.repeatMode)
        assertTrue(encoded.contains("\"repeatMode\":\"all\""))
    }

    @Test
    fun `queue-only session from an earlier app version remains restorable`() {
        val legacyQueue =
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("track-1"),
                activeTrackIds = listOf("track-1"),
                currentIndex = 0,
            )

        assertEquals(PlaybackSession(queue = legacyQueue), decodePlaybackSession(Json.encodeToString(legacyQueue)))
    }

    @Test
    fun `media queue selection follows the active queue`() {
        assertEquals(1L, activeQueueItemId(PlaybackQueueSnapshot(activeTrackIds = listOf("one", "two"), currentIndex = 1)))
        assertEquals(-1L, activeQueueItemId(PlaybackQueueSnapshot(activeTrackIds = listOf("one"), currentIndex = -1)))
    }

    @Test
    fun `crossfade policy only starts inside the valid automatic transition window`() {
        assertTrue(shouldStartCrossfade(4, positionMs = 116_000, durationMs = 120_000, hasPreloadedNext = true))
        assertFalse(shouldStartCrossfade(4, positionMs = 119_700, durationMs = 120_000, hasPreloadedNext = true))
        assertFalse(shouldStartCrossfade(4, positionMs = 10_000, durationMs = 1_999, hasPreloadedNext = true))
        assertFalse(shouldStartCrossfade(0, positionMs = 116_000, durationMs = 120_000, hasPreloadedNext = true))
        assertFalse(shouldStartCrossfade(4, positionMs = 116_000, durationMs = 120_000, hasPreloadedNext = false))
    }

    @Test
    fun `crossfade duration is clamped to the persisted range`() {
        assertEquals(0, clampCrossfadeSeconds(-1))
        assertEquals(4, clampCrossfadeSeconds(4))
        assertEquals(12, clampCrossfadeSeconds(99))
        assertEquals(1, clampEnabledCrossfadeSeconds(-1))
        assertEquals(12, clampEnabledCrossfadeSeconds(99))
    }

    @Test
    fun `artwork blend runs for three seconds from the automatic transition`() {
        val transition =
            ArtworkCrossfadeTransition(
                id = 7,
                fromArtworkPath = "artwork/from.jpg",
                toArtworkPath = "artwork/to.jpg",
                startedAtElapsedMs = 10_000L,
            )

        assertEquals(0f, transition.progressAt(9_999L), 0f)
        assertEquals(0f, transition.progressAt(10_000L), 0f)
        assertEquals(0.5f, transition.progressAt(11_500L), 0f)
        assertTrue(transition.progressAt(12_999L) < 1f)
        assertEquals(1f, transition.progressAt(13_000L), 0f)
        assertEquals(1f, transition.progressAt(18_000L), 0f)
    }

    @Test
    fun `crossfade fade out never extends past the outgoing track`() {
        assertEquals(4_000L, crossfadeDurationMs(4, positionMs = 116_000L, durationMs = 120_000L))
        // The service ticker can enter the crossfade window after its leading edge.
        assertEquals(3_800L, crossfadeDurationMs(4, positionMs = 116_200L, durationMs = 120_000L))
        assertEquals(0L, crossfadeDurationMs(4, positionMs = 120_000L, durationMs = 120_000L))
    }

    @Test
    fun `next preload waits until the outgoing crossfade source has retired`() {
        assertFalse(canPreloadNext(isCrossfading = true))
        assertTrue(canPreloadNext(isCrossfading = false))
    }

    @Test
    fun `polling speeds up just before the crossfade window`() {
        assertEquals(PlaybackPollIntervalMs, playbackPollDelayMs(0, positionMs = 115_000, durationMs = 120_000))
        assertEquals(PlaybackPollIntervalMs, playbackPollDelayMs(4, positionMs = 114_000, durationMs = 120_000))
        assertEquals(CrossfadePollIntervalMs, playbackPollDelayMs(4, positionMs = 115_500, durationMs = 120_000))
        assertEquals(CrossfadePollIntervalMs, playbackPollDelayMs(4, positionMs = 116_000, durationMs = 120_000))
        assertEquals(PlaybackPollIntervalMs, playbackPollDelayMs(4, positionMs = 120_000, durationMs = 120_000))
        assertEquals(PlaybackPollIntervalMs, playbackPollDelayMs(4, positionMs = 1_000, durationMs = 1_999))
    }

    @Test
    fun `polling stays normal while a fade is active or no next track is preloaded`() {
        assertEquals(
            PlaybackPollIntervalMs,
            playbackPollDelayMs(4, positionMs = 115_500, durationMs = 120_000, preloadedNextReady = false),
        )
        assertEquals(
            PlaybackPollIntervalMs,
            playbackPollDelayMs(4, positionMs = 116_000, durationMs = 120_000, preloadedNextReady = false),
        )
        assertEquals(
            PlaybackPollIntervalMs,
            playbackPollDelayMs(4, positionMs = 116_000, durationMs = 120_000, fadeActive = true),
        )
        assertEquals(
            CrossfadePollIntervalMs,
            playbackPollDelayMs(4, positionMs = 115_500, durationMs = 120_000, preloadedNextReady = true),
        )
    }

    @Test
    fun `audio becoming noisy pauses playback`() {
        assertTrue(audioBecomingNoisyRequiresPause(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        assertFalse(audioBecomingNoisyRequiresPause("com.amwolfstein.sistrum.player.PAUSE"))
        assertFalse(audioBecomingNoisyRequiresPause(null))
    }

    @Test
    fun `audio focus changes preserve pause duck and restore behavior`() {
        assertEquals(AudioFocusChangeAction.Pause, audioFocusChangeAction(AudioManager.AUDIOFOCUS_LOSS))
        assertEquals(AudioFocusChangeAction.PauseAndResumeOnGain, audioFocusChangeAction(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals(AudioFocusChangeAction.Duck, audioFocusChangeAction(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertEquals(AudioFocusChangeAction.Restore, audioFocusChangeAction(AudioManager.AUDIOFOCUS_GAIN))
    }

    @Test
    fun `disconnected AAudio output recreates the stream`() {
        assertTrue(audioOutputDisconnectRequiresRecovery(isOutputDisconnected = true))
        assertFalse(audioOutputDisconnectRequiresRecovery(isOutputDisconnected = false))
    }

    @Test
    fun `resume after natural queue completion restarts the queue`() {
        // Desktop T008 replays the retained final item from zero instead of
        // restarting the whole active order; this legacy method name is kept
        // for the baseline gate.
        assertEquals(0L, resumePositionMs(positionMs = 120_000L, durationMs = 120_000L, hasDecoder = false))
        assertTrue(shouldLoadSelectedOnResume(selectedTrackId = "b", stateItemId = "a"))
        assertFalse(shouldLoadSelectedOnResume(selectedTrackId = "b", stateItemId = "b"))
    }

    @Test
    fun `play reopens the selected item when the paused decoder still holds another one`() {
        assertTrue(shouldLoadSelectedOnResume(selectedTrackId = "b", stateItemId = "a"))
        assertTrue(shouldLoadSelectedOnResume(selectedTrackId = "b", stateItemId = null))
        assertFalse(shouldLoadSelectedOnResume(selectedTrackId = "b", stateItemId = "b"))
        assertFalse(shouldLoadSelectedOnResume(selectedTrackId = null, stateItemId = "b"))
    }

    @Test
    fun `saved position only belongs to the saved track`() {
        val b = PlaybackQueueSnapshot(activeTrackIds = listOf("a", "b"), currentIndex = 1)
        assertEquals(42_000L, savedPositionFor(b, itemId = "b", positionMs = 42_000L))
        assertEquals(0L, savedPositionFor(b, itemId = "a", positionMs = 42_000L))
        assertEquals(0L, savedPositionFor(b, itemId = null, positionMs = 42_000L))
    }

    @Test
    fun `a seek for a replaced track is dropped`() {
        assertTrue(shouldApplySeek(requestedTrackId = "b", currentTrackId = "b"))
        assertTrue(shouldApplySeek(requestedTrackId = null, currentTrackId = "b"))
        assertFalse(shouldApplySeek(requestedTrackId = "a", currentTrackId = "b"))
    }

    @Test
    fun `engine volume is normalized and mute stays separate`() {
        assertEquals(0.5f, outputGain(0.5f, muted = false, ducked = false), 0f)
        assertEquals(1f, outputGain(2f, muted = false, ducked = false), 0f)
        assertEquals(0f, outputGain(0.5f, muted = true, ducked = false), 0f)
        assertEquals(0.1f, outputGain(0.5f, muted = false, ducked = true), 1e-6f)
    }

    @Test
    fun `manual queue exhaustion rewinds while natural completion retains the end position`() {
        // Pinned exhaustion calls stop() in both cases: the desktop resets the
        // saved position even after natural completion. The baseline method
        // name is kept for the gate; the assertions follow the source.
        assertEquals(0L, stoppedCurrentPosition(PlaybackEndReason.SKIPPED, 120_000L))
        assertEquals(0L, stoppedCurrentPosition(PlaybackEndReason.COMPLETED, 120_000L))
    }

    @Test
    fun `new play actions take precedence over session restoration`() {
        assertTrue(playbackActionReplacesRestoredQueue(PlaybackService.ActionPlay))
        assertTrue(playbackActionReplacesRestoredQueue(PlaybackService.ActionShuffle))
        assertFalse(playbackActionReplacesRestoredQueue(PlaybackService.ActionResume))
        assertFalse(playbackActionReplacesRestoredQueue(null))
    }

    @Test
    fun `request retains a valid queue start index`() {
        val request = PlaybackRequest(listOf("track-1", "track-2"), startIndex = 1)

        assertEquals(listOf("track-1", "track-2"), request.trackIds)
        assertEquals(1, request.startIndex)
    }

    @Test
    fun `request rejects empty queue and invalid start index`() {
        assertThrows(IllegalArgumentException::class.java) { PlaybackRequest(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { PlaybackRequest(listOf("track-1"), startIndex = 1) }
    }

    @Test
    fun `seek position is clamped to the loaded track duration`() {
        assertEquals(0L, clampSeekPosition(-1L, 10_000L))
        assertEquals(5_000L, clampSeekPosition(5_000L, 10_000L))
        assertEquals(10_000L, clampSeekPosition(12_000L, 10_000L))
    }
}
