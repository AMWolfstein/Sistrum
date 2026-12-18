package com.amwolfstein.sistrum.player

import android.content.Context
import android.content.Intent
import com.amwolfstein.sistrum.logging.SistrumLog as Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Android-only command boundary for the future UI. It deliberately does not
 * expose a platform decoder or a MediaCodec fallback.
 */
internal class PlaybackController(
    private val context: Context,
    private val resolver: PlaybackItemResolver,
    internal val preferenceWriter: PlaybackPreferenceWriter,
) {
    constructor(context: Context, resolver: PlaybackItemResolver) : this(
        context,
        resolver,
        AndroidPlaybackRuntime.sharedPreferenceWriter(context),
    )

    val state: StateFlow<PlaybackState> get() = PlaybackService.state
    val queue: StateFlow<PlaybackQueueSnapshot> get() = PlaybackService.queueState
    val lyrics: Flow<PlaybackLyricsState> =
        combine(PlaybackService.state, PlaybackService.lyricsState, ::visiblePlaybackLyrics).distinctUntilChanged()
    val artworkCrossfade: StateFlow<ArtworkCrossfadeTransition?> get() = PlaybackService.artworkCrossfade
    val moodRadioActive: StateFlow<Boolean> get() = PlaybackService.moodRadioActive
    val muted: StateFlow<Boolean> get() = PlaybackService.mutedState
    val crossfadeSeconds: Flow<Int> get() = PlaybackService.crossfadeSeconds
    val maxQueueSize: StateFlow<Int> get() = PlaybackService.maxQueueSize

    fun play(request: PlaybackRequest) {
        val bounded = boundedPlayRequest(request, shuffled = false)
        Log.d(PlaybackLogTag, "Queue play requested size=${bounded.trackIds.size} startIndex=${bounded.startIndex} startId=${bounded.trackIds[bounded.startIndex]}")
        context.startForegroundService(
            PlaybackService.intent(context, PlaybackService.ActionPlay)
            .putExtra(PlaybackService.TrackIdsExtra, bounded.trackIds.toTypedArray())
            .putExtra(PlaybackService.StartIndexExtra, bounded.startIndex),
        )
    }

    // Commands that can start or open playback go through startForegroundService;
    // the service shows a placeholder until its real notification is promoted.
    fun pause() = backgroundCommand(PlaybackService.ActionPause)
    fun resume() = command(PlaybackService.ActionResume)
    fun stop() = backgroundCommand(PlaybackService.ActionStop)
    fun clearQueue() = backgroundCommand(PlaybackService.ActionClearQueue)
    fun next() = command(PlaybackService.ActionNext)
    fun previous() = command(PlaybackService.ActionPrevious)
    fun shuffle(request: PlaybackRequest) {
        val bounded = boundedPlayRequest(request, shuffled = true)
        context.startForegroundService(
            PlaybackService.intent(context, PlaybackService.ActionShuffle)
                .putExtra(PlaybackService.TrackIdsExtra, bounded.trackIds.toTypedArray())
                .putExtra(PlaybackService.StartIndexExtra, bounded.startIndex),
        )
    }
    // Commands that can reach an idle service and start playback: it has to meet
    // the foreground deadline itself.
    fun togglePlayPause() = remote(PlaybackService.ActionTogglePlayPause)
    fun toggleShuffle() = backgroundCommand(PlaybackService.ActionToggleShuffle)
    fun cycleRepeat() = backgroundCommand(PlaybackService.ActionCycleRepeat)
    fun toggleMute() = backgroundCommand(PlaybackService.ActionToggleMute)
    fun seekBy(offsetMs: Long) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionSeekBy)
            .putExtra(PlaybackService.RemoteExtra, true)
            .putExtra(PlaybackService.PositionMsExtra, offsetMs),
    )
    fun setShuffle(enabled: Boolean) = backgroundIntent(
        PlaybackService.intent(context, PlaybackService.ActionSetShuffle).putExtra(PlaybackService.EnabledExtra, enabled),
    )
    fun setRepeatMode(mode: RepeatMode) = backgroundIntent(
        PlaybackService.intent(context, PlaybackService.ActionSetRepeat).putExtra(PlaybackService.RepeatModeExtra, mode.name),
    )
    fun playNext(trackId: String) = playNext(listOf(trackId))
    fun playNext(trackIds: List<String>) = backgroundTracksCommand(PlaybackService.ActionPlayNext, trackIds)
    fun append(trackIds: List<String>) = backgroundTracksCommand(PlaybackService.ActionAppend, trackIds)
    fun startMoodRadio(seedTrackId: String) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionStartMoodRadio).putExtra(PlaybackService.TrackIdExtra, seedTrackId),
    )
    fun selectQueueTrack(trackId: String) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionSelect).putExtra(PlaybackService.TrackIdExtra, trackId),
    )
    fun removeFromQueue(trackId: String) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionRemove).putExtra(PlaybackService.TrackIdExtra, trackId),
    )
    fun setVolume(volume: Float) = backgroundIntent(
        PlaybackService.intent(context, PlaybackService.ActionSetVolume)
            .putExtra(PlaybackService.VolumeExtra, volume.coerceIn(0f, 1f)),
    )
    fun setMuted(muted: Boolean) = backgroundIntent(
        PlaybackService.intent(context, PlaybackService.ActionSetMuted).putExtra(PlaybackService.EnabledExtra, muted),
    )
    fun playAlbum(albumId: String, shuffled: Boolean, selectedTrackId: String? = null) {
        val intent = PlaybackService.intent(context, PlaybackService.ActionPlayAlbum)
            .putExtra(PlaybackService.AlbumIdExtra, albumId)
            .putExtra(PlaybackService.ShuffledExtra, shuffled)
        selectedTrackId?.let { intent.putExtra(PlaybackService.TrackIdExtra, it) }
        context.startForegroundService(intent)
    }
    fun playArtist(artistId: String, selectedTrackId: String? = null) =
        playCollection(PlaybackCollectionKind.Artist, artistId, selectedTrackId)
    fun playGenre(genreId: String, selectedTrackId: String? = null) =
        playCollection(PlaybackCollectionKind.Genre, genreId, selectedTrackId)
    fun playComposer(composerId: String, selectedTrackId: String? = null) =
        playCollection(PlaybackCollectionKind.Composer, composerId, selectedTrackId)
    fun shuffleLibrary() = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionShuffleLibrary),
    )
    private fun playCollection(kind: PlaybackCollectionKind, id: String, selectedTrackId: String?) {
        val intent = PlaybackService.intent(context, PlaybackService.ActionPlayCollection)
            .putExtra(PlaybackService.CollectionKindExtra, kind.raw)
            .putExtra(PlaybackService.CollectionIdExtra, id)
        selectedTrackId?.let { intent.putExtra(PlaybackService.TrackIdExtra, it) }
        context.startForegroundService(intent)
    }
    fun reorderQueue(trackIds: List<String>) = backgroundTracksCommand(PlaybackService.ActionReorder, trackIds)
    fun seekTo(positionMs: Long) {
        val intent = PlaybackService.intent(context, PlaybackService.ActionSeek)
            .putExtra(PlaybackService.PositionMsExtra, positionMs)
        state.value.trackIdOrNull()?.let { intent.putExtra(PlaybackService.TrackIdExtra, it) }
        backgroundIntent(intent)
    }
    /** Reloads the current track's lyrics even when a cached copy exists. */
    fun refreshLyrics(trackId: String) = backgroundIntent(
        PlaybackService.intent(context, PlaybackService.ActionRefreshLyrics)
            .putExtra(PlaybackService.TrackIdExtra, trackId),
    )
    /**
     * A preference edit must not start the media foreground service: when no
     * track is playing it has no notification to promote within Android's
     * foreground-service deadline. A running service observes this DataStore
     * value and resyncs its preload itself.
     */
    fun setCrossfadeSeconds(seconds: Int) {
        preferenceWriter.setCrossfadeSeconds(clampCrossfadeSeconds(seconds))
    }

    fun setBlendArtworkDuringCrossfade(enabled: Boolean) {
        preferenceWriter.setBlendArtworkDuringCrossfade(enabled)
    }

    /** Persisted like the desktop session; a running service applies it without a foreground start. */
    fun setMaxQueueSize(size: Int) {
        preferenceWriter.setMaxQueueSize(size)
    }

    internal suspend fun resolve(trackId: String): PlaybackItem? = resolver.resolve(trackId)

    private fun remote(action: String) = context.startForegroundService(
        PlaybackService.intent(context, action).putExtra(PlaybackService.RemoteExtra, true),
    )
    private fun command(action: String) = context.startForegroundService(PlaybackService.intent(context, action))
    private fun backgroundCommand(action: String) = backgroundIntent(PlaybackService.intent(context, action))
    // UI-initiated edits that never open playback while the app is in the
    // foreground; widget/notification commands use their own foreground
    // PendingIntents and still get a placeholder from the service.
    private fun backgroundIntent(intent: Intent) = context.startService(intent)
    private fun backgroundTracksCommand(action: String, trackIds: List<String>) = backgroundIntent(
        PlaybackService.intent(context, action)
            .putExtra(PlaybackService.TrackIdsExtra, trackIds.take(MaxCommandTracks).toTypedArray()),
    )
}

/** Serializes and conflates preference writes on the application-owned scope. */
internal class PlaybackPreferenceWriter(
    scope: CoroutineScope,
    private val saveCrossfade: suspend (Int) -> Unit,
    private val saveBlendArtwork: suspend (Boolean) -> Unit,
    private val saveMaxQueueSize: suspend (Int) -> Unit,
) {
    constructor(scope: CoroutineScope, preferences: PlaybackPreferences) : this(
        scope,
        preferences::setCrossfadeSeconds,
        preferences::setBlendArtworkDuringCrossfade,
        preferences::setMaxQueueSize,
    )

    private val crossfade = ConflatedWriter(scope, saveCrossfade)
    private val blendArtwork = ConflatedWriter(scope, saveBlendArtwork)
    private val maxQueueSize = ConflatedWriter(scope, saveMaxQueueSize)

    fun setCrossfadeSeconds(seconds: Int) = crossfade.submit(seconds)

    fun setBlendArtworkDuringCrossfade(enabled: Boolean) = blendArtwork.submit(enabled)

    fun setMaxQueueSize(size: Int) = maxQueueSize.submit(size)

    /** Stops the three writer coroutines; used when a test application is replaced. */
    internal fun cancel() {
        crossfade.job.cancel()
        blendArtwork.job.cancel()
        maxQueueSize.job.cancel()
    }
}
