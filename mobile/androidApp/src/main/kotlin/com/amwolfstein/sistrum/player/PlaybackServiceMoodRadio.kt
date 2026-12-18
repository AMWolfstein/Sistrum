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
import com.amwolfstein.sistrum.player.PlaybackService.Companion.moodRadioActive
import com.amwolfstein.sistrum.player.PlaybackService.Companion.state
import com.amwolfstein.sistrum.player.PlaybackService.MoodRadioBackend
import com.amwolfstein.sistrum.player.PlaybackService.MoodRadioRefill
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

internal fun PlaybackService.moodRadioBackend(): MoodRadioBackend = dependencies.moodRadioBackend ?: realMoodRadioBackend

/** Runs before the command lock; a newer Play or Start invalidates the request. */
internal suspend fun PlaybackService.resolveMoodRadioStart(
    seedId: String,
    request: Int,
): MoodRadioStart? {
    val backend = moodRadioBackend()
    // Taken before any wait, so a change during a slow read is noticed.
    val library = libraryRevision
    val analysisEpoch = analysisOffEpoch()
    if (!analysisEnabledOrFalse(backend)) {
        Log.d(PlaybackLogTag, "Mood Radio ignored: library analysis is disabled")
        return null
    }
    if (!runCatching { backend.seedExists(seedId) }.getOrDefault(false)) {
        Log.d(PlaybackLogTag, "Mood Radio ignored: seed is not in the local library id=$seedId")
        return null
    }
    // A search failure is not "no candidates": the queue must stay intact.
    val ranked =
        runCatching { backend.similarTracks(seedId, emptyList()) }.getOrElse { error ->
            if (error is CancellationException) throw error
            Log.w(PlaybackLogTag, "Mood Radio search failed seed=$seedId", error)
            return null
        }
    if (request != requestGeneration.get()) return null
    if (!analysisEnabledOrFalse(backend)) {
        Log.d(PlaybackLogTag, "Mood Radio dropped: analysis was disabled during the search")
        return null
    }
    if (library != libraryRevision) {
        Log.d(PlaybackLogTag, "Mood Radio dropped: the library changed during the search")
        return null
    }
    return MoodRadioStart(seedId, ranked, request, library, analysisEpoch)
}

internal suspend fun PlaybackService.analysisEnabledOrFalse(backend: MoodRadioBackend): Boolean = analysisEnabledOrNull(backend) ?: false

internal suspend fun PlaybackService.analysisEnabledOrNull(backend: MoodRadioBackend): Boolean? =
    runCatching { backend.analysisEnabled() }.getOrElse { error ->
        if (error is CancellationException) throw error
        Log.w(PlaybackLogTag, "Mood Radio could not read the analysis switch", error)
        null
    }

internal fun PlaybackService.analysisOffEpoch(): Int = (application as? LibraryRuntimeHost)?.libraryRuntime?.analysisOffCount?.value ?: 0

internal fun PlaybackService.liveAnalysisDisabled(): Boolean =
    (application as? LibraryRuntimeHost)?.libraryRuntime?.analysisEnabled?.value == false

internal suspend fun PlaybackService.startMoodRadio(start: MoodRadioStart) {
    // A newer Play, Start or queue edit owns the service by the time the
    // search returns.
    if (start.request != requestGeneration.get()) return
    // Desktop cancels a pending start when analysis is turned off.
    if (start.analysisEpoch != analysisOffEpoch()) return
    if (liveAnalysisDisabled()) {
        endMoodRadio()
        return
    }
    if (start.libraryRevision != libraryRevision) {
        endMoodRadio()
        return
    }
    endMoodRadio()
    val station = moodRadioRevision
    // Desktop starts the station with the seed alone when no candidates exist.
    val selected = selectMoodRadioCandidates(start.tracks, MoodRadioBatchSize).map(MoodRadioTrack::id)
    val batch = listOf(start.seedId) + selected
    lastMoodRadioRefill = null
    val loaded = state.value.trackIdOrNull()
    // A finished queue keeps the track's state but has released its file.
    val output = decoder
    val keepsCurrent =
        queue.snapshot().currentTrackId == start.seedId &&
            loaded == start.seedId &&
            output != null && !output.isCrossfading() &&
            listeningFadeOutgoing == null
    if (keepsCurrent) {
        queue.replaceKeepingCurrent(batch)
    } else {
        moodRadioStartInFlight = true
        try {
            handleTransition(queue.play(PlaybackRequest(batch)), PlaybackEndReason.SKIPPED)
        } finally {
            moodRadioStartInFlight = false
        }
    }
    // Desktop's load throws on failure, so a seed that did not load never
    // becomes a station.
    if (station != moodRadioRevision || state.value is PlaybackState.Failed) return
    if (start.analysisEpoch != analysisOffEpoch()) return
    moodRadioActive.value = true
    publishQueue()
    Log
        .d(
            PlaybackLogTag,
            "Mood Radio started seed=${start.seedId} added=${selected.size} queueSize=${queue.snapshot().activeTrackIds.size}",
        )
}

internal fun PlaybackService.currentMoodRadioRefill(): MoodRadioRefill? {
    if (!moodRadioActive.value) return null
    val snapshot = queue.snapshot()
    val seed = snapshot.currentTrackId ?: return null
    if (snapshot.activeTrackIds.size - snapshot.currentIndex - 1 >= MoodRadioRefillThreshold) return null
    return MoodRadioRefill(seed, snapshot.activeTrackIds, libraryRevision, moodRadioRevision, analysisOffEpoch())
}

/**
 * Desktop schedules refill from a published state, not from inside the
 * transport command. The query runs without [commandMutex]; only the final
 * guarded append takes it again.
 */
internal fun PlaybackService.requestMoodRadioRefill() {
    val refill = currentMoodRadioRefill()
    if (refill == null) {
        lastMoodRadioRefill = null
        return
    }
    if (moodRadioRefillJob != null || refill == lastMoodRadioRefill) return
    lastMoodRadioRefill = refill
    val backend = moodRadioBackend()
    val job =
        scope.launch(start = CoroutineStart.LAZY) {
            val candidates = runCatching { backend.similarTracks(refill.seed, refill.order) }.getOrNull()
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) return@launch
            // The analysis switch is another database read. Do it here, never
            // inside the command lock that transport shares.
            val enabled = analysisEnabledOrNull(backend)
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) return@launch
            commandMutex.withLock {
                moodRadioRefillJob = null
                if (!moodRadioActive.value || refill.station != moodRadioRevision) return@withLock
                try {
                    commitMoodRadioRefill(backend, refill, candidates, enabled)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // Same handling as the audio ticker: never an uncaught crash.
                    fail(state.value.trackIdOrNull(), error.message ?: "Audio output failed")
                }
            }
        }
    moodRadioRefillJob = job
    job.start()
}

/** The caller holds [commandMutex]. Every gate is read here, at commit time. */
internal suspend fun PlaybackService.commitMoodRadioRefill(
    backend: MoodRadioBackend,
    refill: MoodRadioRefill,
    candidates: List<MoodRadioTrack>?,
    enabled: Boolean?,
) {
    backend.beforeRefillCommit()
    if (enabled == false || liveAnalysisDisabled() || refill.analysisEpoch != analysisOffEpoch()) {
        endMoodRadio()
        return
    }
    // A native promotion may have moved the queue while the query ran. The
    // ticker consumes it (library and database reads), not this append; the
    // state it publishes asks for a refill again.
    if (decoder?.hasPendingTransition() == true) {
        lastMoodRadioRefill = null
        return
    }
    val current = currentMoodRadioRefill()
    if (current != refill) {
        lastMoodRadioRefill = null
        if (current != null) requestMoodRadioRefill()
        return
    }
    // Desktop keeps the attempt after a failed query: the same queue state
    // is not retried on every tick.
    if (enabled == null || candidates == null) return
    val selected = selectMoodRadioCandidates(candidates, MoodRadioBatchSize).map(MoodRadioTrack::id)
    if (selected.isEmpty()) return
    queue.append(selected)
    publishQueue()
    // Desktop schedules preload as soon as `next` changes.
    preloadNext()
    Log
        .d(
            PlaybackLogTag,
            "Mood Radio refilled seed=${refill.seed} added=${selected.size} queueSize=${queue.snapshot().activeTrackIds.size}",
        )
}

internal fun PlaybackService.endMoodRadio() {
    moodRadioRevision += 1
    moodRadioRefillJob?.cancel()
    moodRadioRefillJob = null
    lastMoodRadioRefill = null
    moodRadioActive.value = false
}
