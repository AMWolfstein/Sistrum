package com.amwolfstein.sistrum.player
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.LruCache
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.library.listening.ListeningEffect
import com.amwolfstein.sistrum.library.listening.PlaybackListeningTracker
import com.amwolfstein.sistrum.library.metadata.MetadataRecoveryGate
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import com.amwolfstein.sistrum.library.playlists.FavoriteUpdates
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.StorageStatus
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsLibraryService
import com.amwolfstein.sistrum.lyrics.SafLocalLyricsFiles
import com.amwolfstein.sistrum.mood.MoodRadioBatchSize
import com.amwolfstein.sistrum.mood.MoodRadioCandidateLimit
import com.amwolfstein.sistrum.mood.MoodRadioRefillThreshold
import com.amwolfstein.sistrum.mood.MoodRadioTrack
import com.amwolfstein.sistrum.mood.selectMoodRadioCandidates
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionAppend
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionClearQueue
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionCycleRepeat
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionDuck
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionNext
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPause
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPauseForTransientFocusLoss
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPlay
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPlayAlbum
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPlayCollection
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPlayNext
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionPrevious
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionRefreshLyrics
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionRemove
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionReorder
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionRestoreFocus
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionResume
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSeek
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSeekBy
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSelect
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSetMuted
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSetRepeat
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSetShuffle
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionSetVolume
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionShuffle
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionShuffleLibrary
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionStartMoodRadio
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionStop
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionToggleFavorite
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionToggleMute
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionTogglePlayPause
import com.amwolfstein.sistrum.player.PlaybackService.Companion.ActionToggleShuffle
import com.amwolfstein.sistrum.player.PlaybackService.Companion.MoodRadioStoppingActions
import com.amwolfstein.sistrum.player.PlaybackService.Companion.PreloadResyncActions
import com.amwolfstein.sistrum.player.PlaybackService.Companion.PreviousRestartThresholdMs
import com.amwolfstein.sistrum.player.PlaybackService.Companion.QueueFillingActions
import com.amwolfstein.sistrum.player.PlaybackService.Companion.state
import com.amwolfstein.sistrum.player.PlaybackService.MoodRadioStart
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.widget.PlayerWidgetSnapshot
import com.amwolfstein.sistrum.widget.playerWidgetSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import android.media.session.PlaybackState as AndroidMediaPlaybackState
import com.amwolfstein.sistrum.library.listening.PlaybackEndReason as ListeningEndReason
import com.amwolfstein.sistrum.logging.SistrumLog as Log

internal fun PlaybackService.dispatch(
    action: String,
    positionMs: Long = 0L,
    trackIds: List<String> = emptyList(),
    startIndex: Int = 0,
    enabled: Boolean = false,
    repeat: RepeatMode? = null,
    volume: Float = 1f,
    collectionKind: String? = null,
    selectedTrackId: String? = null,
): Job {
    foreground.commandAdmitted()
    // Taken on the calling thread so it follows the order of the commands.
    val request =
        if (supersedesPendingSelection(action, trackIds.firstOrNull())) {
            requestGeneration.incrementAndGet()
        } else {
            requestGeneration.get()
        }
    return scope.launch {
        try {
            val storage = (application as SistrumApplication).storage.status.first { it !is StorageStatus.Loading }
            if (storage is StorageStatus.Failed) {
                handleCommandFailure(action, IllegalStateException("Storage could not open"))
                return@launch
            }
            // Desktop resolves a selection before it touches the queue, Mood
            // Radio or the pending restore, so a stale tap changes nothing and a
            // later command wins over a slow lookup.
            var selection: (() -> QueueTransition)? = null
            var moodRadioStart: MoodRadioStart? = null
            if (playbackActionReplacesRestoredQueue(action)) {
                settingsRestored.await()
                selection = resolveSelection(action, trackIds, startIndex, enabled, collectionKind, selectedTrackId)
                    ?: return@launch
                dependencies.beforeSelectionCommit()
                if (request != requestGeneration.get()) return@launch
            } else {
                restored.await()
                if (action == ActionStartMoodRadio) {
                    val seedId = trackIds.firstOrNull() ?: return@launch
                    // Ranking runs before the command lock; Pause and Next keep
                    // responding while the first search is in flight.
                    moodRadioStart = resolveMoodRadioStart(seedId, request) ?: return@launch
                }
            }
            commandMutex.withLock {
                consumeNativeTransition()
                // A command admitted while this one waited for the lock wins.
                if (selection != null) {
                    if (request != requestGeneration.get()) return@withLock
                    // Only a selection that is about to replace the queue may
                    // give up the saved one.
                    abandonRestore()
                }
                // The limit may have changed since the observer last ran, and
                // nothing is added or replaced under an older one.
                if (action in QueueFillingActions) applySavedQueueLimit()
                Log.d(PlaybackLogTag, "Handling action=$action queueSize=${queue.snapshot().activeTrackIds.size}")
                if (action in MoodRadioStoppingActions) endMoodRadio()
                when (action) {
                    ActionPlay, ActionShuffle, ActionPlayAlbum, ActionPlayCollection, ActionShuffleLibrary -> {
                        failedSkipTrackIds.clear()
                        selection?.let { handleTransition(it(), PlaybackEndReason.SKIPPED, skipOnFailure = true) }
                    }

                    ActionPause -> {
                        resumeOnFocusGain = false
                        restoreFocusGain()
                        pauseCurrent()
                    }

                    ActionTogglePlayPause -> {
                        resumeOnFocusGain = false
                        if (playsNow(state.value)) {
                            restoreFocusGain()
                            pauseCurrent()
                        } else {
                            resumeCurrent()
                        }
                    }

                    ActionPauseForTransientFocusLoss -> {
                        pauseForTransientFocusLoss()
                    }

                    ActionDuck -> {
                        duckForFocusLoss()
                    }

                    ActionRestoreFocus -> {
                        restoreAfterFocusGain()
                    }

                    ActionResume -> {
                        resumeOnFocusGain = false
                        resumeCurrent()
                    }

                    ActionRefreshLyrics -> {
                        trackIds.firstOrNull()?.let(::refreshCurrentLyrics)
                    }

                    ActionStop -> {
                        stopPlayback()
                    }

                    ActionClearQueue -> {
                        handleTransition(queue.clear())
                    }

                    ActionNext -> {
                        skipToNext()
                    }

                    ActionSeekBy -> {
                        seekBy(positionMs)
                    }

                    ActionToggleShuffle -> {
                        handleTransition(queue.setShuffle(!queue.snapshot().shuffle))
                    }

                    ActionCycleRepeat -> {
                        queue.setRepeatMode(queue.snapshot().repeatMode.next())
                    }

                    ActionToggleFavorite -> {
                        trackIds.firstOrNull()?.let(::toggleFavorite)
                    }

                    ActionPrevious -> {
                        // Desktop Previous: restart beyond three seconds, stop at
                        // the first entry with repeat off, otherwise walk the queue.
                        when {
                            (decoder?.positionMs() ?: heldPositionMs()) > PreviousRestartThresholdMs -> {
                                seekCurrent(0L)
                            }

                            queue.snapshot().repeatMode == RepeatMode.Off && queue.snapshot().currentIndex == 0 -> {
                                stopPlayback()
                            }

                            else -> {
                                failedSkipTrackIds.clear()
                                handleTransition(
                                    queue.previous(),
                                    PlaybackEndReason.SKIPPED,
                                    preservePlaybackState = true,
                                    skipOnFailure = true,
                                    skipBackwards = true,
                                )
                            }
                        }
                    }

                    ActionSeek -> {
                        seekCurrent(positionMs, trackId = trackIds.firstOrNull())
                    }

                    ActionSetShuffle -> {
                        handleTransition(queue.setShuffle(enabled))
                    }

                    ActionSetRepeat -> {
                        repeat?.let(queue::setRepeatMode)
                    }

                    ActionPlayNext -> {
                        queue.playNext(trackIds)
                    }

                    ActionAppend -> {
                        queue.append(trackIds)
                    }

                    ActionStartMoodRadio -> {
                        moodRadioStart?.let { startMoodRadio(it) }
                    }

                    ActionSelect -> {
                        failedSkipTrackIds.clear()
                        trackIds.firstOrNull()?.let { handleTransition(queue.select(it), PlaybackEndReason.SKIPPED, skipOnFailure = true) }
                    }

                    ActionRemove -> {
                        trackIds.firstOrNull()?.let { trackId ->
                            // Removing the displayed paused item loads its successor
                            // without starting audio; playing keeps playing.
                            handleTransition(
                                queue.removeFromQueue(trackId),
                                PlaybackEndReason.SKIPPED,
                                preservePlaybackState = true,
                                skipOnFailure = true,
                            )
                        }
                    }

                    ActionReorder -> {
                        queue.reorderQueue(trackIds)
                    }

                    ActionSetVolume -> {
                        setVolume(volume)
                    }

                    ActionSetMuted -> {
                        useMuted(enabled)
                    }

                    ActionToggleMute -> {
                        useMuted(!muted)
                    }
                }
                if (action in PreloadResyncActions) {
                    if (action == ActionRemove && listeningFadeOutgoing == trackIds.firstOrNull()) {
                        decoder?.snapCrossfade()
                        finishListeningCrossfade()
                        clearArtworkCrossfade()
                    }
                    preloadNext()
                }
                publishQueue()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            handleCommandFailure(action, error)
        } finally {
            settleCommand()
        }
    }
}
