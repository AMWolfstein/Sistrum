package com.amwolfstein.sistrum.player

import com.amwolfstein.sistrum.widget.playerWidgetSnapshot
import com.amwolfstein.sistrum.widget.PlayerWidgetSnapshot
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.library.playlists.FavoriteUpdates
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Notification
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState as AndroidMediaPlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.amwolfstein.sistrum.logging.SistrumLog as Log
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.listening.ListeningEffect
import com.amwolfstein.sistrum.library.metadata.MetadataRecoveryGate
import com.amwolfstein.sistrum.library.listening.PlaybackEndReason as ListeningEndReason
import com.amwolfstein.sistrum.library.listening.PlaybackListeningTracker
import com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.StorageStatus
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsLibraryService
import com.amwolfstein.sistrum.lyrics.SafLocalLyricsFiles
import com.amwolfstein.sistrum.mood.MoodRadioBatchSize
import com.amwolfstein.sistrum.mood.MoodRadioCandidateLimit
import com.amwolfstein.sistrum.mood.MoodRadioRefillThreshold
import com.amwolfstein.sistrum.mood.MoodRadioTrack
import com.amwolfstein.sistrum.mood.selectMoodRadioCandidates

/** Owns Android transport; queue semantics are delegated to sharedLogic. */
class PlaybackService : Service(), com.amwolfstein.sistrum.library.metadata.MetadataPlayback {
    private data class MetadataSession(val trackId: String)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val localLibrary by lazy {
        (application as SistrumApplication).libraryRepository
    }
    private val localAnalysis by lazy {
        LocalAnalysisRepository((application as SistrumApplication).storage.database)
    }
    private val lyricsLibrary by lazy {
        LyricsLibraryService(
            repository = localLibrary,
            files = SafLocalLyricsFiles(applicationContext),
            plugins = (application as SistrumApplication).lyricsPlugins,
        )
    }
    private val commandMutex = Mutex()
    /** Set by Refresh Lyrics so the next resolver pass bypasses its cached copy. */
    private val lyricsForceRefresh = AtomicBoolean(false)
    private val restored = CompletableDeferred<Unit>()
    /** Saved controls are applied; queue validation may still be running. */
    private val settingsRestored = CompletableDeferred<Unit>()
    /** Desktop `generation`: a selection resolved for an older value is dropped. */
    private val requestGeneration = AtomicInteger()
    private lateinit var restoreJob: Job
    private val queue = PlaybackQueue()
    private var decoder: FfmpegDecoder? = null
    private var preloadJob: Job? = null
    private var preloadTicket = -1
    private var preloadTarget: Pair<String, String?>? = null
    private var preloadedItem: PlaybackItem? = null
    @Volatile private var metadataEditTrackId: String? = null
    /**
     * The edit reservation closed or withheld the engine. The published [state] stays the user's
     * latest intent: every transport command keeps changing it, and release reloads from it.
     */
    private var metadataEditHeld = false
    private var metadataEditNewAttempt = false
    /** Direction of the command whose load is held, for skipping it if it then fails. */
    private var heldSkipBackwards = false
    /** A torn file being restored outside the command lock; held like a reserved one meanwhile. */
    private var recoveringTrackId: String? = null
    private var recoveryRefusedTrackId: String? = null
    private var recoveryWait: Job? = null
    /** Application-scoped DI and lifecycle hooks; production uses the defaults. */
    private val dependencies get() =
        (application as? SistrumApplication)?.playbackDependencies ?: PlaybackServiceDependencies()
    /** Every preload still running, including cancelled ones that may hold a file open. */
    private val preloadJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()
    private lateinit var sessionStore: PlaybackSessionStore
    private lateinit var sessionWriter: ConflatedWriter<PlaybackSession>
    @Volatile internal var destroyCleanupJob: Job? = null
    private lateinit var playbackPreferences: PlaybackPreferences
    private lateinit var equalizerPreferences: EqualizerPreferences
    private lateinit var normalizationPreferences: NormalizationPreferences
    private lateinit var playbackNormalization: PlaybackNormalization
    private lateinit var playbackDeckGains: PlaybackDeckGains
    @Volatile private var listeningTracker: PlaybackListeningTracker? = null
    private val listeningRuntime by lazy { (application as SistrumApplication).listening }
    private var fadeJob: Job? = null
    @Volatile private var pollDelayMs = PlaybackPollIntervalMs
    private var listeningFadeOutgoing: String? = null
    private var listeningFadeStartedAt = 0L
    private var listeningFadeStartedElapsed = 0L
    private var listeningFadeMaxMs = 0L
    /** A user seek to the end must not turn the next end event into a completed play. */
    private var listeningSeekedToEnd = false
    /** A Mood Radio seed that fails to load must not turn into a playback station. */
    private var moodRadioStartInFlight = false
    /** Only automatic queue advances use D-PLAY-25's skip-after-load-failure policy. */
    /** Tracks already failed during this skip pass, so a broken queue cannot loop forever. */
    private val failedSkipTrackIds = mutableSetOf<String>()
    private var normalizationSettings = NormalizationSettings()
    private var equalizerSettings = EqualizerSettings()
    private var preferencesJob: Job? = null
    private var moodRadioJob: Job? = null
    private var playbackPalette: PlaybackArtworkPalette? = null
    private var moodRadioRefillJob: Job? = null
    private var moodRadioRevision = 0
    @Volatile private var libraryRevision = 0
    private var lastMoodRadioRefill: MoodRadioRefill? = null
    private var queueMetadataJob: Job? = null
    private var queueMetadataTicket = 0
    private val queueMetadataLock = Any()

    /** Set when the queue ends: resuming the retained track is then a new play. */
    private var currentPlayEnded = false

    private data class MoodRadioStart(
        val seedId: String,
        val tracks: List<MoodRadioTrack>,
        val request: Int,
        val libraryRevision: Int,
        val analysisEpoch: Int,
    )

    private data class MoodRadioRefill(
        val seed: String,
        val order: List<String>,
        val libraryRevision: Int,
        val station: Int,
        val analysisEpoch: Int,
    )

    /** Test seam so host playback tests can delay, cancel or fail the rank query. */
    internal interface MoodRadioBackend {
        suspend fun analysisEnabled(): Boolean
        suspend fun seedExists(trackId: String): Boolean
        suspend fun similarTracks(seedId: String, excluding: List<String>): List<MoodRadioTrack>

        /** Runs under the command lock, just before a refill is committed. */
        suspend fun beforeRefillCommit() {}
    }

    private val realMoodRadioBackend: MoodRadioBackend by lazy {
        object : MoodRadioBackend {
            override suspend fun analysisEnabled(): Boolean = localAnalysis.analysisEnabled()

            override suspend fun seedExists(trackId: String): Boolean =
                localLibrary.playbackTracks(listOf(trackId)).isNotEmpty()

            override suspend fun similarTracks(seedId: String, excluding: List<String>): List<MoodRadioTrack> {
                val ids = localAnalysis.similarTrackIDs(seedId, excluding, MoodRadioCandidateLimit)
                if (ids.isEmpty()) return emptyList()
                // Hydrate only the ranked IDs. Loading the whole library here
                // made every refill scale with library size.
                val tracks = localLibrary.moodRadioTracks(ids).associateBy { it.id }
                return ids.mapNotNull(tracks::get)
            }
        }
    }

    private fun moodRadioBackend(): MoodRadioBackend =
        dependencies.moodRadioBackend ?: realMoodRadioBackend

    internal fun libraryRevisionForTest(): Int = libraryRevision
    private var resumeOnFocusGain = false
    private var isDucked = false
    private var volume = 1f
    private var muted = false
    private var preventSleep = false
    private var wakeLock: PowerManager.WakeLock? = null
    private val foreground = PlaybackForeground(
        startPlaceholder = { showStartupForeground() },
        stopForeground = { stopForeground(STOP_FOREGROUND_REMOVE) },
    )
    @Volatile private var latestStartId = 0
    private lateinit var audioManager: AudioManager
    private lateinit var mediaSession: MediaSession
    private lateinit var focusRequest: AudioFocusRequest
    private val noisyAudioReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (audioBecomingNoisyRequiresPause(intent.action)) dispatch(ActionPause)
        }
    }

    override fun onCreate() {
        super.onCreate()
        resetRuntimeStateForService()
        // The player is running, so the offer left by a refused resume is stale.
        getSystemService(NotificationManager::class.java).cancel(MediaResumptionService.ResumeNotificationId)
        (application as SistrumApplication).activeMetadataPlayback = this
        AndroidPlaybackRuntime.initialize(applicationContext, application as SistrumApplication)
        listeningTracker = listeningRuntime.tracker
        sessionStore = PlaybackSessionStore(applicationContext)
        sessionWriter = ConflatedWriter(
            scope = scope,
            save = { sessionStore.save(it) },
            onError = { Log.w(PlaybackLogTag, "Unable to save playback session", it) },
        )
        scope.launch {
            try {
                combine(state.map { it.trackIdOrNull() }, lyricsPlay, ::Pair).distinctUntilChanged()
                    .collectLatest { (trackId, _) ->
                        if (trackId == null) {
                            lyricsState.value = PlaybackLyricsState()
                            return@collectLatest
                        }
                        // Taken now so a selection made before the first value invalidates that load.
                        var generation: Int? = lyricsGeneration.get()
                        lyricsLibrary.updates(trackId).collectLatest {
                            val current = generation ?: lyricsGeneration.get()
                            generation = null
                            loadLyrics(trackId, current, force = lyricsForceRefresh.getAndSet(false))
                        }
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // A closed or failed library read must not escape this
                // fire-and-forget observer as an uncaught thread exception.
                Log.w(PlaybackLogTag, "Unable to observe library lyrics", error)
            }
        }
        playbackPreferences = dependencies.preferencesStore?.let { PlaybackPreferences(applicationContext, it) }
            ?: PlaybackPreferences(applicationContext)
        equalizerPreferences = EqualizerPreferences(applicationContext)
        normalizationPreferences = NormalizationPreferences(applicationContext)
        playbackNormalization = PlaybackNormalization(
            repository = { LocalAnalysisRepository((application as SistrumApplication).storage.database) },
            disable = { normalizationPreferences.disable() },
            resolve = { AndroidPlaybackRuntime.controller().resolve(it) },
        )
        playbackDeckGains = PlaybackDeckGains(
            scope = scope,
            decoder = { decoder },
            active = {
                when (val value = state.value) {
                    is PlaybackState.Playing -> value.item
                    is PlaybackState.Paused -> value.item
                    is PlaybackState.Preparing -> value.item
                    else -> null
                }
            },
            nextId = { queue.peekNext() },
            preloaded = { preloadedItem },
            followingId = { followingId() },
            gain = { item, next -> normalizationGain(item, next) },
            refreshLock = commandMutex,
        )
        playbackDeckGains.start()
        val analysisEnabled = (application as? LibraryRuntimeHost)?.libraryRuntime?.analysisEnabled
        if (analysisEnabled != null) {
            PlaybackAnalysisGate(scope, analysisEnabled) {
                // The SQLite analysis switch is the committed state. A DataStore
                // write can fail while that commit succeeds, so silence live
                // decks from this signal rather than waiting for a preference
                // update.
                commandMutex.withLock {
                    runCatching { normalizationPreferences.disable() }
                    refreshNormalizationGains()
                }
            }.start()
        }
        playbackPalette = (application as? LibraryRuntimeHost)?.libraryRuntime?.let { runtime ->
            PlaybackArtworkPalette(state, runtime.palettePublisher, scope)
        }
        var seenAnalysisOff = analysisOffEpoch()
        moodRadioJob = scope.launch {
            try {
                awaitStorageReady()
                val runtime = (application as? LibraryRuntimeHost)?.libraryRuntime
                // A count, not the switch: a quick off-and-on is never conflated away.
                runtime?.analysisOffCount?.collect { count ->
                    if (count != seenAnalysisOff) {
                        seenAnalysisOff = count
                        commandMutex.withLock { endMoodRadio() }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(PlaybackLogTag, "Unable to observe library analysis", error)
            }
        }
        preferencesJob = scope.launch {
            playbackPreferences.settings.distinctUntilChanged().collect {
                commandMutex.withLock {
                    applyTransitionSettings(playbackPreferences.settings.first())
                    preloadNext()
                }
            }
        }
        scope.launch {
            // An emission only signals a change; the value is read again under
            // the lock, so a late one can never trim with an older limit.
            settingsRestored.await()
            playbackPreferences.maxQueueSize.filterNotNull().distinctUntilChanged().collect {
                commandMutex.withLock { applySavedQueueLimit() }
            }
        }
        scope.launch {
            settingsRestored.await()
            playbackPreferences.preventSleep.filterNotNull().distinctUntilChanged().collect {
                commandMutex.withLock {
                    val preferred = playbackPreferences.preventSleep.first() ?: return@withLock
                    if (preferred == preventSleep) return@withLock
                    preventSleep = preferred
                    updateWakeLock()
                    // An empty queue may still be restoring; it must not overwrite the saved session.
                    if (storageReady() && restored.isCompleted) sessionWriter.submit(currentSession())
                }
            }
        }
        observeWidget()
        scope.launch {
            equalizerPreferences.settings.distinctUntilChanged().collect {
                commandMutex.withLock {
                    equalizerSettings = equalizerPreferences.settings.first()
                    if (!equalizerSettings.invalidSnapshot) {
                        decoder?.setGlobalDspConfig(equalizerDspConfig(equalizerSettings))
                    }
                }
            }
        }
        scope.launch {
            normalizationPreferences.settings.collectLatest { settings ->
                commandMutex.withLock {
                    normalizationSettings = settings
                    refreshNormalizationGains()
                }
            }
        }
        audioManager = getSystemService(AudioManager::class.java)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sistrum:Playback")
            .apply { setReferenceCounted(false) }
        registerNoisyAudioReceiver()
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { change ->
                when (audioFocusChangeAction(change)) {
                    AudioFocusChangeAction.Pause -> dispatch(ActionPause)
                    AudioFocusChangeAction.PauseAndResumeOnGain -> dispatch(ActionPauseForTransientFocusLoss)
                    AudioFocusChangeAction.Duck -> dispatch(ActionDuck)
                    AudioFocusChangeAction.Restore -> dispatch(ActionRestoreFocus)
                    AudioFocusChangeAction.Ignore -> Unit
                }
            }
            .build()
        mediaSession = MediaSession(this, "SistrumPlayback").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { dispatch(ActionResume) }
                override fun onPause() { dispatch(ActionPause) }
                override fun onSkipToNext() { dispatch(ActionNext) }
                override fun onSkipToPrevious() { dispatch(ActionPrevious) }
                override fun onSkipToQueueItem(id: Long) {
                    queue.snapshot().activeTrackIds.getOrNull(id.toInt())?.let { dispatch(ActionSelect, trackIds = listOf(it)) }
                }
                override fun onSeekTo(pos: Long) {
                    dispatch(ActionSeek, positionMs = pos, trackIds = listOfNotNull(state.value.trackIdOrNull()))
                }
                override fun onSetPlaybackSpeed(speed: Float) {
                    scope.launch {
                        commandMutex.withLock {
                            if (decoder?.supportsPlaybackRate(speed) != true) {
                                Log.d(PlaybackLogTag, "Unsupported playback rate: $speed")
                                updateNowPlayingTransportState()
                            }
                        }
                    }
                }
                override fun onStop() { dispatch(ActionStop) }
            })
            setPlaybackToLocal(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            // Register the receiver component itself (API 31). An immutable
            // PendingIntent would drop the key event the system fills in when
            // a headset resumes playback after process death.
            setMediaButtonBroadcastReceiver(ComponentName(this@PlaybackService, PlaybackMediaButtonReceiver::class.java))
            isActive = false
        }
        AndroidPlaybackSession.publish(mediaSession.sessionToken)
        // Subscribed on this thread before restore reads anything: the flow has
        // no replay, so a change committed during restore would otherwise be lost.
        val libraryChanges = Channel<PlaybackLibraryEvent>(Channel.UNLIMITED)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            PlaybackLibraryEvents.events.collect { event ->
                // A selection or radio search resolved before this deletion is
                // stale, even while the worker below still waits for the lock.
                if (event is PlaybackLibraryEvent.TracksDeleted) {
                    requestGeneration.incrementAndGet()
                    libraryRevision += 1
                }
                libraryChanges.trySend(event)
            }
        }
        restoreJob = scope.launch {
            try {
                // Waits through a failed open, so Retry restores the session.
                awaitStorageReady()
                (application as SistrumApplication).awaitPlaybackCleanup()
                dependencies.beforeSessionLoad()
                // The saved limit applies with or without a session, before
                // any selection waiting on settingsRestored builds its queue.
                commandMutex.withLock { useSavedQueueLimit() }
                sessionStore.load()?.let { session ->
                    val saved = session.queue
                    // Settings belong to the session, not to its tracks. Apply
                    // them before validation so an empty or all-deleted queue
                    // still survives restore, and so a selection that replaces
                    // the saved queue keeps them.
                    commandMutex.withLock {
                        if (!useSavedQueueLimit()) {
                            useQueueLimit(
                                session.maxQueueSize.takeIf { it in PlaybackQueueSizeChoices }
                                    ?: MaxPlaybackQueueSize,
                            )
                        }
                        queue.setRepeatMode(saved.repeatMode)
                        queue.setShuffle(saved.shuffle)
                        volume = session.volume.coerceIn(0f, 1f)
                        muted = session.muted
                        mutedState.value = muted
                        preventSleep = playbackPreferences.preventSleep.first() ?: session.preventSleep
                    }
                    settingsRestored.complete(Unit)
                    // Validate without the lock so a selection can commit
                    // meanwhile; it then cancels this restore.
                    val availableTrackIds = AndroidPlaybackRuntime.availableTrackIds(saved.originalTrackIds)
                    dependencies.beforeRestoredQueueAdopt()
                    commandMutex.withLock {
                        ensureActive()
                        // The limit can change during validation; adopt with
                        // the latest one, before anything is trimmed or saved.
                        useSavedQueueLimit()
                        val remainingIds = saved.originalTrackIds.filter(availableTrackIds::contains)
                        if (remainingIds.isEmpty()) {
                            queue.restore(
                                saved.copy(
                                    originalTrackIds = emptyList(),
                                    activeTrackIds = emptyList(),
                                    currentIndex = -1,
                                ),
                            )
                            restoreCurrent(0L)
                            return@withLock
                        }
                        // Adopt the whole saved queue, then cut it with the
                        // live rule, which never drops the current track.
                        val limit = queue.maxSize
                        queue.setMaxSize(maxOf(limit, remainingIds.size))
                        queue.restore(saved.copy(originalTrackIds = remainingIds))
                        queue.setMaxSize(limit)
                        applyOutputGain()
                        // A position is only meaningful for the track it was saved with.
                        val positionMs = if (session.trackId == null || session.trackId == queue.snapshot().currentTrackId) {
                            session.positionMs
                        } else {
                            0L
                        }
                        restoreCurrent(positionMs)
                    }
                }
            } catch (error: Throwable) {
                if (error !is kotlinx.coroutines.CancellationException) {
                    Log.w(PlaybackLogTag, "Unable to restore playback session; resetting the live queue", error)
                    commandMutex.withLock {
                        ensureActive()
                        clearRestoredSession()
                    }
                }
            } finally {
                settingsRestored.complete(Unit)
                restored.complete(Unit)
            }
        }
        // The scanner publishes exact deleted IDs and committed favorite flips.
        // Restoration filters a saved session; this keeps the live queue and
        // Now Playing in step while the service runs.
        scope.launch {
            try {
                restored.await()
                for (event in libraryChanges) {
                    commandMutex.withLock {
                        when (event) {
                            is PlaybackLibraryEvent.TracksDeleted -> reconcileWithLibrary(event.trackIds)
                            is PlaybackLibraryEvent.FavoriteChanged ->
                                syncFavorite(event.trackId, event.isFavorite)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(PlaybackLogTag, "Unable to observe local library changes", error)
            }
        }
        scope.launch {
            while (true) {
                delay(pollDelayMs)
                commandMutex.withLock {
                    try {
                        pollAudio()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        fail(state.value.trackIdOrNull(), error.message ?: "Audio output failed")
                    }
                }
            }
        }
    }

    private suspend fun pollAudio() {
        consumeNativeTransition()
        refreshPlaybackPosition()
        val playing = state.value as? PlaybackState.Playing
        if (playing != null) enqueueListening(listeningTracker?.tick(
            playing.item.trackId,
            playing.positionMs,
            !listeningSeekedToEnd,
            System.currentTimeMillis(),
            SystemClock.elapsedRealtime(),
        ))
        if (artworkCrossfade.value?.progressAt(SystemClock.elapsedRealtime()) == 1f) clearArtworkCrossfade()
        if (audioOutputDisconnectRequiresRecovery(decoder?.isOutputDisconnected() == true)) {
            recoverAfterOutputDisconnect()
        } else if (listeningSeekedToEnd && state.value is PlaybackState.Playing && decoder?.takeEnd() == true) {
            listeningSeekedToEnd = false
            val previous = state.value.trackIdOrNull()
            advanceAfterSeekedEnd()
            publishQueue()
            (state.value as? PlaybackState.Playing)?.let { notifyAdvance(previous, it.item) }
        } else if (maybeStartCrossfade()) {
            consumeNativeTransition()
        } else if (listeningFadeOutgoing == null && state.value is PlaybackState.Playing && decoder?.takeEnd() == true) {
            val current = decoder
            val incoming = preloadedItem
            if (current != null && incoming != null && incoming.trackId == queue.peekNext() &&
                current.startPreloaded(normalizationGain(incoming, followingId()))
            ) {
                acceptTransition(NativeTransition.GaplessPromoted)
            } else {
                val previous = state.value.trackIdOrNull()
                advanceAfterCompletion()
                publishQueue()
                (state.value as? PlaybackState.Playing)?.let { notifyAdvance(previous, it.item) }
            }
        }
        requestMoodRadioRefill()
        preloadNext()
        val output = decoder
        val currentPlaying = state.value as? PlaybackState.Playing
        pollDelayMs = playbackPollDelayMs(
            crossfadeSeconds = crossfadeSeconds.value,
            positionMs = output?.positionMs() ?: currentPlaying?.positionMs ?: 0L,
            durationMs = currentPlaying?.durationMs ?: 0L,
            preloadedNextReady = preloadedItem != null && output?.hasPreloaded() == true,
            fadeActive = output?.isCrossfading() == true || listeningFadeOutgoing != null,
        )
    }

    private fun applyTransitionSettings(settings: CrossfadeSettings) {
        crossfadeSeconds.value = settings.seconds
        decoder?.setGapless(settings.seconds == 0)
        blendArtworkDuringCrossfade.value = settings.blendArtworkDuringCrossfade
        if (!settings.blendArtworkDuringCrossfade) clearArtworkCrossfade()
    }

    private suspend fun configureOutput(output: FfmpegDecoder) {
        // Re-read after the slow open. The collectors can be waiting on commandMutex.
        equalizerSettings = equalizerPreferences.settings.first()
        check(!equalizerSettings.invalidSnapshot) { "Invalid saved equalizer profile" }
        output.setGlobalDspConfig(equalizerDspConfig(equalizerSettings))
        applyTransitionSettings(playbackPreferences.settings.first())
        output.setGapless(crossfadeSeconds.value == 0)
        output.setFocusGain(outputGain(volume, muted, isDucked))
        check(output.supportsPlaybackRate(1f))
    }

    private suspend fun notifyAdvance(previous: String?, item: PlaybackItem) {
        if (previous == null || !shouldNotifyTrackChange(previous, item.trackId)) return
        if (!playbackPreferences.settings.first().autoAdvanceNotifications) return
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        // Desktop asks only for an alert, so the notice never makes a sound over
        // the music. Android freezes a channel's sound once created, so an
        // install carrying the old sounding channel moves to a fresh silent one.
        val channel = trackAdvanceChannel(manager) ?: return
        val notice = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(
                item.title.ifBlank { File(item.audioPath).nameWithoutExtension }
                    .ifBlank { getString(R.string.widget_unknown_track) },
            )
            .setContentText(
                item.artist.ifBlank { getString(R.string.widget_unknown_artist) } + " • " +
                    item.album.ifBlank { getString(R.string.album_unknown_title) },
            )
            .setLargeIcon(loadNowPlayingArtwork(item.artworkPath))
            .setContentIntent(nowPlayingContentIntent())
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify("track-advance-${UUID.randomUUID()}", NotificationId, notice) }
            .onFailure { Log.w(PlaybackLogTag, "Track notification unavailable", it) }
    }

    /** Null when the user disabled the channel: that choice must not be bypassed. */
    private fun trackAdvanceChannel(manager: NotificationManager): String? {
        val current = manager.getNotificationChannel(TrackAdvanceSilentChannelId)
        if (current != null) {
            return current.takeUnless { it.importance == NotificationManager.IMPORTANCE_NONE }?.id
        }
        val legacy = manager.getNotificationChannel(LegacyTrackAdvanceChannelId)
        if (legacy != null) {
            if (legacy.importance == NotificationManager.IMPORTANCE_NONE) return null
            // An old install created this channel with sound/vibration, and
            // Android ignores attempts to change those flags in place.
            if (legacy.sound != null || legacy.shouldVibrate()) {
                val importance = legacy.importance.takeIf {
                    it != NotificationManager.IMPORTANCE_NONE && it != NotificationManager.IMPORTANCE_UNSPECIFIED
                } ?: NotificationManager.IMPORTANCE_DEFAULT
                createSilentTrackAdvanceChannel(manager, TrackAdvanceSilentChannelId, importance)
                manager.deleteNotificationChannel(LegacyTrackAdvanceChannelId)
                return TrackAdvanceSilentChannelId
            }
            return legacy.id
        }
        createSilentTrackAdvanceChannel(manager, LegacyTrackAdvanceChannelId, NotificationManager.IMPORTANCE_DEFAULT)
        return LegacyTrackAdvanceChannelId
    }

    private fun createSilentTrackAdvanceChannel(manager: NotificationManager, id: String, importance: Int) {
        manager.createNotificationChannel(
            NotificationChannel(id, getString(R.string.track_advance), importance)
                .apply {
                    setSound(null, null)
                    enableVibration(false)
                },
        )
    }

    /**
     * Whether this command must show the temporary foreground notification.
     * The decision uses the real promotion state, never a published `Paused`
     * state from a restore whose decoder has not opened yet.
     */
    private fun needsForegroundPlaceholder(action: String, intent: Intent): Boolean {
        if (action !in ForegroundCommandActions) return false
        if (foreground.isForegroundShown()) return false
        if (intent.getBooleanExtra(RemoteExtra, false)) return true
        if (!storageReady()) return true
        if (state.value !is PlaybackState.Idle) return true
        return action !in BackgroundPreferenceActions
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        // An earlier command that is finishing cannot release the placeholder
        // between its promotion and this command being counted.
        foreground.admitting {
            latestStartId = startId
            if (needsForegroundPlaceholder(action, intent)) foreground.showPlaceholder()
            when (action) {
                ActionPlay, ActionShuffle -> dispatch(
                    action = action,
                    trackIds = intent.getStringArrayExtra(TrackIdsExtra).orEmpty().toList(),
                    startIndex = intent.getIntExtra(StartIndexExtra, 0),
                )
                ActionSeek -> dispatch(
                    ActionSeek,
                    positionMs = intent.getLongExtra(PositionMsExtra, 0L),
                    trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)),
                )
                ActionSeekBy -> dispatch(ActionSeekBy, positionMs = intent.getLongExtra(PositionMsExtra, 0L))
                // Relative commands stay relative until the command lock has
                // passed restore, so pending presses cancel instead of
                // resolving to the same action twice.
                ActionTogglePlayPause -> dispatch(ActionTogglePlayPause)
                ActionToggleFavorite -> dispatch(
                    ActionToggleFavorite,
                    trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)),
                )
                ActionRefreshLyrics -> dispatch(
                    ActionRefreshLyrics,
                    trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)),
                )
                ActionSetShuffle -> dispatch(ActionSetShuffle, enabled = intent.getBooleanExtra(EnabledExtra, false))
                ActionSetRepeat -> dispatch(
                    ActionSetRepeat,
                    repeat = intent.getStringExtra(RepeatModeExtra)?.let { value -> runCatching { RepeatMode.valueOf(value) }.getOrNull() },
                )
                ActionSetCrossfade -> scope.launch {
                    playbackPreferences.setCrossfadeSeconds(
                        intent.getIntExtra(CrossfadeSecondsExtra, CrossfadeDisabledSeconds),
                    )
                }
                ActionPlayNext, ActionAppend, ActionReorder -> dispatch(
                    action = action,
                    trackIds = intent.getStringArrayExtra(TrackIdsExtra).orEmpty().toList(),
                )
                ActionStartMoodRadio -> dispatch(ActionStartMoodRadio, trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)))
                ActionSelect -> dispatch(ActionSelect, trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)))
                ActionRemove -> dispatch(ActionRemove, trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)))
                ActionSetVolume -> dispatch(
                    ActionSetVolume,
                    volume = intent.getFloatExtra(VolumeExtra, 1f),
                )
                ActionSetMuted -> dispatch(ActionSetMuted, enabled = intent.getBooleanExtra(EnabledExtra, false))
                ActionPlayAlbum -> dispatch(
                    ActionPlayAlbum,
                    trackIds = listOfNotNull(intent.getStringExtra(AlbumIdExtra)),
                    enabled = intent.getBooleanExtra(ShuffledExtra, false),
                    selectedTrackId = intent.getStringExtra(TrackIdExtra),
                )
                ActionPlayCollection -> dispatch(
                    ActionPlayCollection,
                    trackIds = listOfNotNull(intent.getStringExtra(CollectionIdExtra)),
                    collectionKind = intent.getStringExtra(CollectionKindExtra),
                    selectedTrackId = intent.getStringExtra(TrackIdExtra),
                )
                else -> dispatch(action)
            }
        }
        return START_NOT_STICKY
    }

    /** Commands arrive only as intents from this app; system resumption uses [MediaResumptionService]. */
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        val app = application as SistrumApplication
        if (app.activeMetadataPlayback === this) app.activeMetadataPlayback = null
        requestGeneration.incrementAndGet()
        preloadJob?.cancel()
        preferencesJob?.cancel()
        moodRadioJob?.cancel()
        playbackPalette?.close()
        playbackPalette = null
        // Snapshot on the calling thread without waiting for a command that may
        // hold commandMutex; cleanup and persistence run on the app-owned IO scope.
        // Only published immutable state is read, never the mutable queue or
        // the native decoder another command may be closing.
        val saved = if (storageReady() && restored.isCompleted) {
            runCatching { teardownSession() }.getOrNull()
        } else {
            null
        }
        scope.cancel()
        destroyCleanupJob = app.launchPlaybackCleanup {
            try {
                finishListeningCrossfade()
                enqueueListening(listeningTracker?.finish(ListeningEndReason.STOPPED, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(PlaybackLogTag, "Unable to finish listening on teardown", error)
            }
            sessionWriter.job.join()
            commandMutex.withLock {
                decoder?.close()
                decoder = null
            }
            if (saved != null) {
                try {
                    sessionStore.save(saved)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w(PlaybackLogTag, "Unable to save playback session on teardown", error)
                }
            }
        }
        unregisterReceiver(noisyAudioReceiver)
        state.value = PlaybackState.Idle
        PlayerWidget.publishStopped(applicationContext)
        clearLyrics()
        updateWakeLock()
        wakeLock = null
        AndroidPlaybackSession.clear()
        mediaSession.release()
        audioManager.abandonAudioFocusRequest(focusRequest)
        resetRuntimeStateForService()
        super.onDestroy()
    }

    private fun dispatch(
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
        val request = if (supersedesPendingSelection(action, trackIds.firstOrNull())) {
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
                    ActionPauseForTransientFocusLoss -> pauseForTransientFocusLoss()
                    ActionDuck -> duckForFocusLoss()
                    ActionRestoreFocus -> restoreAfterFocusGain()
                    ActionResume -> {
                        resumeOnFocusGain = false
                        resumeCurrent()
                    }
                    ActionRefreshLyrics -> trackIds.firstOrNull()?.let(::refreshCurrentLyrics)
                    ActionStop -> stopPlayback()
                    ActionClearQueue -> handleTransition(queue.clear())
                    ActionNext -> skipToNext()
                    ActionSeekBy -> seekBy(positionMs)
                    ActionToggleShuffle -> handleTransition(queue.setShuffle(!queue.snapshot().shuffle))
                    ActionCycleRepeat -> queue.setRepeatMode(queue.snapshot().repeatMode.next())
                    ActionToggleFavorite -> trackIds.firstOrNull()?.let(::toggleFavorite)
                    ActionPrevious -> {
                        // Desktop Previous: restart beyond three seconds, stop at
                        // the first entry with repeat off, otherwise walk the queue.
                        when {
                            (decoder?.positionMs() ?: heldPositionMs()) > PreviousRestartThresholdMs -> seekCurrent(0L)
                            queue.snapshot().repeatMode == RepeatMode.Off && queue.snapshot().currentIndex == 0 ->
                                stopPlayback()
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
                    ActionSeek -> seekCurrent(positionMs, trackId = trackIds.firstOrNull())
                    ActionSetShuffle -> handleTransition(queue.setShuffle(enabled))
                    ActionSetRepeat -> repeat?.let(queue::setRepeatMode)
                    ActionPlayNext -> queue.playNext(trackIds)
                    ActionAppend -> queue.append(trackIds)
                    ActionStartMoodRadio -> moodRadioStart?.let { startMoodRadio(it) }
                    ActionSelect -> {
                        failedSkipTrackIds.clear()
                        trackIds.firstOrNull()?.let { handleTransition(queue.select(it), PlaybackEndReason.SKIPPED, skipOnFailure = true) }
                    }
                    ActionRemove -> trackIds.firstOrNull()?.let { trackId ->
                        // Removing the displayed paused item loads its successor
                        // without starting audio; playing keeps playing.
                        handleTransition(
                            queue.removeFromQueue(trackId),
                            PlaybackEndReason.SKIPPED,
                            preservePlaybackState = true,
                            skipOnFailure = true,
                        )
                    }
                    ActionReorder -> queue.reorderQueue(trackIds)
                    ActionSetVolume -> setVolume(volume)
                    ActionSetMuted -> useMuted(enabled)
                    ActionToggleMute -> useMuted(!muted)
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

    private fun useMuted(value: Boolean) {
        muted = value
        mutedState.value = value
        applyOutputGain()
    }

    private suspend fun skipToNext() {
        failedSkipTrackIds.clear()
        val previous = queue.snapshot().currentTrackId
        val transition = queue.next()
        if (transition == QueueTransition.StopAtCurrent && previous != null) queue.select(previous)
        handleTransition(transition, PlaybackEndReason.SKIPPED, preservePlaybackState = true, skipOnFailure = true)
    }

    /** Desktop fast-forward and rewind: past the end skips on, before the start clamps to it. */
    private suspend fun seekBy(offsetMs: Long) {
        val durationMs = when (val current = state.value) {
            is PlaybackState.Playing -> current.durationMs
            is PlaybackState.Paused -> current.durationMs
            else -> return
        }
        val target = (decoder?.positionMs() ?: heldPositionMs()) + offsetMs
        if (durationMs > 0L && target > durationMs) skipToNext() else seekCurrent(target)
    }

    /**
     * A track-targeted favorite tap changes only the track the caller saw.
     * The library owns the flag; the change event patches the player like any
     * other favorite edit.
     */
    private fun toggleFavorite(trackId: String) {
        if (trackId.isBlank()) return
        scope.launch {
            try {
                val favorite = localLibrary.playbackTracks(listOf(trackId))
                    .firstOrNull()?.isFavorite ?: return@launch
                FavoriteUpdates(
                    localTrackIds = { ids -> AndroidPlaylistRuntime.library().availablePlaybackTrackIDs(ids) },
                    updateLocal = { id, value ->
                        val service = (application as LibraryRuntimeHost).libraryRuntime.service
                            ?: error("The local library is still starting")
                        service.updateFavorite(id, value)
                    },
                ).set(trackId, !favorite)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(PlaybackLogTag, "Unable to change the favorite flag", error)
            }
        }
    }

    private fun observeWidget() {
        scope.launch {
            // An unrestored service knows less than the saved widget does.
            restored.await()
            var last: PlayerWidgetSnapshot? = null
            combine(state, queueState) { playback, queue -> playback to queue }.collect { (playback, queue) ->
                val next = playerWidgetSnapshot(playback, queue, last) ?: return@collect
                if (last?.rendersLike(next) == true) return@collect
                last = next
                PlayerWidget.publish(applicationContext, next)
            }
        }
    }

    /** Commands after which desktop drops a selection that is still resolving. */
    private fun supersedesPendingSelection(action: String, trackId: String?): Boolean = when {
        playbackActionReplacesRestoredQueue(action) -> true
        action == ActionStop || action == ActionClearQueue || action == ActionNext ||
            action == ActionPrevious || action == ActionSelect || action == ActionStartMoodRadio -> true
        action == ActionSeek -> trackId == null || trackId == state.value.trackIdOrNull()
        action == ActionRemove -> trackId == queueState.value.currentTrackId
        // Play on an empty queue selects the library, which is a selection too.
        action == ActionResume -> restored.isCompleted && queueState.value.originalTrackIds.isEmpty()
        else -> false
    }

    private fun abandonRestore() {
        restoreJob.cancel()
        restored.complete(Unit)
    }

    private suspend fun awaitStorageReady() {
        (application as SistrumApplication).storage.status.first { it is StorageStatus.Ready }
    }

    private fun settleCommand() = foreground.commandFinished(::hasPlaybackPresentation) {
        // The open never succeeded; the saved session remains for a later retry.
        if (storageFailed()) stopSelf(latestStartId)
    }

    /**
     * A command must never crash the process, and a failed storage open must
     * not wipe the saved playback session. Real playback failures still use
     * the normal [fail] state.
     */
    private fun handleCommandFailure(action: String, error: Throwable) {
        Log.e(PlaybackLogTag, "Playback command failed action=$action", error)
        if (storageReady()) {
            fail(null, error.message ?: "Playback command failed")
        } else {
            state.value = PlaybackState.Failed(null, "Storage could not open")
            mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_ERROR, 0L))
            mediaSession.isActive = false
        }
    }

    /**
     * Removes queue entries whose track IDs left the authoritative local library.
     * The caller holds [commandMutex]; this must not take it again because the
     * event collector already owns it.
     */
    private suspend fun reconcileWithLibrary(deleted: Set<String>) {
        consumeNativeTransition()
        if (preloadTarget?.first in deleted) cancelPreload()
        if (listeningFadeOutgoing in deleted) {
            decoder?.snapCrossfade()
            finishListeningCrossfade()
            clearArtworkCrossfade()
        }
        val before = queue.snapshot()
        if (before.originalTrackIds.isEmpty()) return
        val available = AndroidPlaybackRuntime.availableTrackIds(before.originalTrackIds)
        val transition = queue.retainAvailable(available)
        if (queue.snapshot() == before) return
        Log.d(PlaybackLogTag, "queue_unavailable_removed")
        val stateBefore = state.value
        when (transition) {
            is QueueTransition.Play -> {
                when (stateBefore) {
                    is PlaybackState.Playing, is PlaybackState.Paused -> handleTransition(
                        transition,
                        PlaybackEndReason.SKIPPED,
                        preservePlaybackState = stateBefore is PlaybackState.Paused,
                        skipOnFailure = true,
                    )
                    // A stopped presentation has nothing to load; the new
                    // selection becomes visible in the queue and on Play.
                    else -> Unit
                }
            }
            QueueTransition.StopAtCurrent, QueueTransition.Stop -> {
                endMoodRadio()
                stopPlayback()
            }
            QueueTransition.Unchanged -> {
                // The preloaded successor or the incoming side of a fade may be a removed track.
                if (listeningFadeOutgoing != null && listeningFadeOutgoing !in available) {
                    finishListeningCrossfade()
                    clearArtworkCrossfade()
                    decoder?.snapCrossfade()
                }
                preloadNext()
            }
        }
        publishQueue()
    }

    /**
     * Desktop `PlaybackService.requestLyrics`: one app-owned lyric per current track, cancelled when
     * the track changes. Every lyric surface reads this flow instead of resolving on its own.
     */
    private suspend fun loadLyrics(trackId: String, generation: Int, force: Boolean = false) {
        val previous = lyricsState.value.takeIf { it.trackId == trackId }?.lyric
        if (!publishLoadedLyrics(generation, PlaybackLyricsState(trackId, previous, loading = true))) return
        try {
            val lyric = lyricsLibrary.resolve(trackId, force = force) {
                lyricsGeneration.get() == generation && state.value.trackIdOrNull() == trackId
            }
            publishLoadedLyrics(generation, PlaybackLyricsState(trackId, lyric))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (publishLoadedLyrics(generation, PlaybackLyricsState(trackId, previous, failed = true))) {
                Log.w(PlaybackLogTag, "Lyrics could not be loaded track=$trackId", failure)
            }
        }
    }

    /** Favorite flips patch the displayed item without changing queue order or transport. */
    private fun syncFavorite(trackId: String, isFavorite: Boolean) {
        val patched = state.value.withFavorite(trackId, isFavorite)
        if (patched == state.value) return
        state.value = patched
        when (val current = patched) {
            is PlaybackState.Playing -> publishNowPlaying(
                current.item,
                AndroidMediaPlaybackState.STATE_PLAYING,
                decoder?.positionMs() ?: current.positionMs,
                current.durationMs,
            )
            is PlaybackState.Paused -> publishNowPlaying(
                current.item,
                AndroidMediaPlaybackState.STATE_PAUSED,
                decoder?.positionMs() ?: current.positionMs,
                current.durationMs,
            )
            else -> Unit
        }
    }

    /** Runs before the command lock; a newer Play or Start invalidates the request. */
    private suspend fun resolveMoodRadioStart(seedId: String, request: Int): MoodRadioStart? {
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
        val ranked = runCatching { backend.similarTracks(seedId, emptyList()) }.getOrElse { error ->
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

    private suspend fun analysisEnabledOrFalse(backend: MoodRadioBackend): Boolean =
        analysisEnabledOrNull(backend) ?: false

    private suspend fun analysisEnabledOrNull(backend: MoodRadioBackend): Boolean? =
        runCatching { backend.analysisEnabled() }.getOrElse { error ->
            if (error is CancellationException) throw error
            Log.w(PlaybackLogTag, "Mood Radio could not read the analysis switch", error)
            null
        }

    private fun analysisOffEpoch(): Int =
        (application as? LibraryRuntimeHost)?.libraryRuntime?.analysisOffCount?.value ?: 0

    private fun liveAnalysisDisabled(): Boolean =
        (application as? LibraryRuntimeHost)?.libraryRuntime?.analysisEnabled?.value == false

    private suspend fun startMoodRadio(start: MoodRadioStart) {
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
        val keepsCurrent = queue.snapshot().currentTrackId == start.seedId &&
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
        Log.d(PlaybackLogTag, "Mood Radio started seed=${start.seedId} added=${selected.size} queueSize=${queue.snapshot().activeTrackIds.size}")
    }

    private fun currentMoodRadioRefill(): MoodRadioRefill? {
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
    private fun requestMoodRadioRefill() {
        val refill = currentMoodRadioRefill()
        if (refill == null) {
            lastMoodRadioRefill = null
            return
        }
        if (moodRadioRefillJob != null || refill == lastMoodRadioRefill) return
        lastMoodRadioRefill = refill
        val backend = moodRadioBackend()
        val job = scope.launch(start = CoroutineStart.LAZY) {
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
    private suspend fun commitMoodRadioRefill(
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
        Log.d(PlaybackLogTag, "Mood Radio refilled seed=${refill.seed} added=${selected.size} queueSize=${queue.snapshot().activeTrackIds.size}")
    }

    private fun endMoodRadio() {
        moodRadioRevision += 1
        moodRadioRefillJob?.cancel()
        moodRadioRefillJob = null
        lastMoodRadioRefill = null
        moodRadioActive.value = false
    }

    private suspend fun handleTransition(
        transition: QueueTransition,
        previousReason: PlaybackEndReason = PlaybackEndReason.STOPPED,
        preservePlaybackState: Boolean = false,
        skipOnFailure: Boolean = false,
        skipBackwards: Boolean = false,
    ) {
        when (transition) {
            is QueueTransition.Play -> {
                finishListeningCrossfade()
                enqueueListening(listeningTracker?.finish(listeningReason(previousReason), System.currentTimeMillis(), SystemClock.elapsedRealtime()))
                // Desktop passes the existing transport state: only a playing session
                // keeps playing; paused or stopped navigation loads the item silently.
                playCurrent(
                    startPaused = preservePlaybackState && (state.value is PlaybackState.Paused || state.value is PlaybackState.Idle),
                    skipOnFailure = skipOnFailure,
                    skipBackwards = skipBackwards,
                )
            }
            QueueTransition.StopAtCurrent -> stopAtCurrentTrack(previousReason)
            QueueTransition.Stop -> stopPlayback()
            QueueTransition.Unchanged -> Unit
        }
    }

    /**
     * Desktop end-of-queue: `advance()` parks the cursor past the end, then the
     * service reselects the finished track before stopping. Play therefore
     * replays that track instead of restarting the queue at its first item.
     */
    private suspend fun advanceAfterCompletion() {
        // Desktop loading the next track drops a selection that is still resolving.
        requestGeneration.incrementAndGet()
        val previous = queue.snapshot().currentTrackId
        val transition = queue.next()
        if (transition == QueueTransition.StopAtCurrent && previous != null) queue.select(previous)
        handleTransition(transition, PlaybackEndReason.COMPLETED, skipOnFailure = true)
    }

    /** A seek to the end is a skip even though the engine reports its normal end event. */
    private suspend fun advanceAfterSeekedEnd() {
        requestGeneration.incrementAndGet()
        val previous = queue.snapshot().currentTrackId
        val transition = queue.next()
        if (transition == QueueTransition.StopAtCurrent && previous != null) queue.select(previous)
        handleTransition(transition, PlaybackEndReason.SKIPPED, skipOnFailure = true)
    }

    private suspend fun playCurrent(
        startPositionMs: Long = 0L,
        startPaused: Boolean = false,
        startTracking: Boolean = true,
        skipOnFailure: Boolean = false,
        preserveSeekedToEnd: Boolean = false,
        skipBackwards: Boolean = false,
        newAttempt: Boolean = true,
        requestFocus: Boolean = true,
    ) {
        if (!preserveSeekedToEnd) listeningSeekedToEnd = false
        finishListeningCrossfade()
        clearArtworkCrossfade()
        val trackId = queue.snapshot().currentTrackId ?: return stopPlayback()
        if (trackId == metadataEditTrackId) {
            // The file is reserved for an edit: publish the selection and transport intent
            // without opening it. finishMetadataEdit loads it.
            val item = AndroidPlaybackRuntime.controller().resolve(trackId)
                ?: return if (skipOnFailure) skipFailedTrack(trackId, "Audio asset is not available", startPaused, skipBackwards)
                else fail(trackId, "Audio asset is not available")
            return holdCurrent(item, startPositionMs, startPaused, newAttempt, skipBackwards)
        }
        Log.d(PlaybackLogTag, "Preparing current queue track id=$trackId")
        val item = AndroidPlaybackRuntime.controller().resolve(trackId)
            ?: return if (skipOnFailure) {
                recordFailedAttempt(trackId)
                skipFailedTrack(trackId, "Audio asset is not available", startPaused, skipBackwards)
            } else {
                recordFailedAttempt(trackId)
                fail(trackId, "Audio asset is not available")
            }
        if (holdForRecovery(item)) return holdCurrent(item, startPositionMs, startPaused, newAttempt, skipBackwards)
        if (newAttempt || currentPlayEnded) lyricsPlay.value++
        currentPlayEnded = false
        state.value = PlaybackState.Preparing(item, startPaused = startPaused)
        publishNowPlaying(item, AndroidMediaPlaybackState.STATE_BUFFERING, positionMs = 0L, durationMs = 0L)
        // Promote before audio APIs so a user-started session can continue after the UI leaves.
        showForeground(item)
        if (requestFocus && audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return fail(trackId, "Audio focus was not granted")
        }
        restoreFocusGain()
        try {
            if (trackId == recoveryRefusedTrackId) error("The interrupted edit of this file could not be undone")
            cancelPreload()
            if (decoder?.isOutputDisconnected() == true) {
                decoder?.close()
                decoder = null
            }
            val preparedDecoder = decoder ?: FfmpegDecoder(applicationContext.contentResolver)
            decoder = null
            try {
                preparedDecoder.prepare(playbackSource(item), normalizationGain(item, queue.peekNext()))
                configureOutput(preparedDecoder)
                if (startPositionMs > 0L) preparedDecoder.seekTo(clampSeekPosition(startPositionMs, preparedDecoder.durationMs()))
                if (startPaused) {
                    preparedDecoder.pause()
                    state.value = PlaybackState.Paused(item, preparedDecoder.positionMs(), preparedDecoder.durationMs())
                    publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PAUSED, preparedDecoder.positionMs(), preparedDecoder.durationMs())
                } else {
                    preparedDecoder.play()
                    state.value = PlaybackState.Playing(item, preparedDecoder.positionMs(), preparedDecoder.durationMs())
                    updateWakeLock()
                    publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PLAYING, preparedDecoder.positionMs(), preparedDecoder.durationMs())
                }
                decoder = preparedDecoder
                metadataEditHeld = false
                metadataEditNewAttempt = false
                failedSkipTrackIds.clear()
                // Desktop `load` applies gain again after the deck opens, so a
                // change that landed during the open is not lost.
                refreshNormalizationGains()
                if (!startPaused && startTracking) {
                    enqueueListening(
                        listeningTracker?.start(
                            item.trackId,
                            preparedDecoder.durationMs().toInt(),
                            preparedDecoder.positionMs(),
                            System.currentTimeMillis(),
                            SystemClock.elapsedRealtime(),
                        ),
                    )
                }
                if (!startPaused && !startTracking) listeningTracker?.resumeAfterInterruption(SystemClock.elapsedRealtime())
            } catch (error: Throwable) {
                preparedDecoder.close()
                throw error
            }
            preloadNext()
            Log.d(PlaybackLogTag, "Playback started id=$trackId durationMs=${decoder?.durationMs()}")
        } catch (error: Throwable) {
            recordFailedAttempt(trackId)
            if (skipOnFailure) {
                skipFailedTrack(trackId, error.message ?: "Unable to decode audio", startPaused, skipBackwards)
            } else {
                fail(trackId, error.message ?: "Unable to decode audio")
            }
        }
    }

    /** D-PLAY-25 records one skipped attempt for a file that never opened. */
    private fun recordFailedAttempt(trackId: String) {
        val now = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        finishListeningCrossfade()
        // A reload of a track that was already playing (resume, output recovery)
        // ends the attempt it has; only a track that never opened gets a new one.
        if (listeningTracker?.openAttemptTrackId != trackId) {
            enqueueListening(listeningTracker?.finish(ListeningEndReason.SKIPPED, now, elapsed))
            enqueueListening(listeningTracker?.start(trackId, 0, 0, now, elapsed))
        }
        enqueueListening(listeningTracker?.finish(ListeningEndReason.SKIPPED, now, elapsed))
    }

    /**
     * D-PLAY-25: a failed load is one skipped attempt and the queue moves on.
     * The desktop source stops here (`PlaybackService.swift:1077-1080` at
     * e03ae81); this row deliberately asks for the skip policy.
     */
    private suspend fun skipFailedTrack(trackId: String, reason: String, startPaused: Boolean, backwards: Boolean) {
        listeningSeekedToEnd = false
        failedSkipTrackIds += trackId
        Log.e(PlaybackLogTag, "playback_load_failed")
        if (moodRadioStartInFlight) return fail(trackId, reason)
        finishListeningCrossfade()
        clearArtworkCrossfade()
        cancelPreload()
        decoder?.snapCrossfade()
        decoder?.close()
        decoder = null
        // With nothing loadable behind a Previous, turn around rather than stall.
        var direction = backwards
        var transition = queue.skipUnplayable(failedSkipTrackIds, direction)
        if (transition == QueueTransition.StopAtCurrent && direction) {
            direction = false
            transition = queue.skipUnplayable(failedSkipTrackIds, direction)
        }
        if (transition is QueueTransition.Play) {
            // The state is already Preparing, so the caller's paused intent is
            // passed on instead of being read back from it.
            playCurrent(startPaused = startPaused, skipOnFailure = true, skipBackwards = direction)
        } else {
            fail(trackId, reason)
        }
        // Output recovery and preload fallback have no command that publishes the move.
        publishQueue()
    }

    /** Restores the selected item paused, so reopening the app never starts audio by itself. */
    private suspend fun restoreCurrent(savedPositionMs: Long) {
        val trackId = queue.snapshot().currentTrackId
        if (trackId == null) {
            queueState.value = queue.snapshot()
            publishQueue()
            return
        }
        val item = AndroidPlaybackRuntime.controller().resolve(trackId)
        if (item == null) {
            state.value = PlaybackState.Idle
            publishQueue()
            return
        }
        // Publish the retained item before FFmpeg opens it, so Compose can mount the mini player.
        state.value = PlaybackState.Paused(item, savedPositionMs.coerceAtLeast(0L), durationMs = 0L)
        if (trackId == metadataEditTrackId || holdForRecovery(item)) {
            metadataEditHeld = true
            heldSkipBackwards = false
            publishHeld(item, savedPositionMs.coerceAtLeast(0L), item.durationMs, playing = false)
            showForeground(item)
            publishQueue()
            return
        }
        dependencies.beforeRestorePrepare()
        try {
            decoder?.close()
            decoder = FfmpegDecoder(applicationContext.contentResolver)
            decoder?.let {
                it.prepare(playbackSource(item), normalizationGain(item, queue.peekNext()))
                configureOutput(it)
                val positionMs = clampSeekPosition(savedPositionMs, it.durationMs())
                if (positionMs > 0L) it.seekTo(positionMs)
                it.pause()
                state.value = PlaybackState.Paused(item, positionMs, it.durationMs())
                publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PAUSED, positionMs, it.durationMs())
                refreshNormalizationGains()
            }
            preloadNext()
            showForeground(item)
            publishQueue()
            Log.d(PlaybackLogTag, "Restored paused playback id=$trackId positionMs=${decoder?.positionMs()}")
        } catch (error: Throwable) {
            Log.w(PlaybackLogTag, "Unable to restore playback id=$trackId; keeping the saved queue", error)
            decoder?.close()
            decoder = null
            state.value = PlaybackState.Idle
            foreground.remove()
            publishQueue()
        }
    }

    private fun pauseCurrent() {
        finishListeningCrossfade()
        clearArtworkCrossfade()
        decoder?.pause()
        enqueueListening(listeningTracker?.pause(System.currentTimeMillis(), SystemClock.elapsedRealtime()))
        (state.value as? PlaybackState.Playing)?.let { current ->
            val positionMs = decoder?.positionMs() ?: current.positionMs
            state.value = PlaybackState.Paused(current.item, positionMs, current.durationMs)
            publishNowPlaying(current.item, AndroidMediaPlaybackState.STATE_PAUSED, positionMs, current.durationMs)
        }
        updateWakeLock()
        updateNotification()
    }

    private fun pauseForTransientFocusLoss() {
        resumeOnFocusGain = state.value is PlaybackState.Playing
        restoreFocusGain()
        pauseCurrent()
    }

    private fun duckForFocusLoss() {
        isDucked = true
        decoder?.setFocusGain(outputGain(volume, muted, ducked = true))
    }

    private fun restoreFocusGain() {
        isDucked = false
        decoder?.setFocusGain(outputGain(volume, muted, ducked = false))
    }

    private suspend fun restoreAfterFocusGain() {
        restoreFocusGain()
        if (!resumeOnFocusGain) return
        resumeOnFocusGain = false
        resumeCurrent()
    }

    private suspend fun resumeCurrent() {
        val paused = state.value as? PlaybackState.Paused
        val selectedId = queue.snapshot().currentTrackId
        if (selectedId != null && (selectedId == metadataEditTrackId || selectedId == recoveringTrackId) && decoder == null) {
            // Play on the reserved file only records the intent.
            val current = state.value
            if (current is PlaybackState.Playing && current.item.trackId == selectedId) return
            if (paused != null && paused.item.trackId == selectedId) {
                metadataEditHeld = true
                publishHeld(paused.item, paused.positionMs, paused.durationMs, playing = true)
                return
            }
        }
        if (selectedId == null) {
            // Swift `play()` with an empty order loads the whole library. A
            // non-empty queue with no current item (Append or Play Next before
            // the first track, or a restore that dropped the saved current)
            // selects its first remaining item and loads it.
            if (queue.snapshot().originalTrackIds.isEmpty()) {
                playLibrary()
                return
            }
            if (queue.restart() !is QueueTransition.Play) {
                stopPlayback()
                return
            }
            playCurrent(0L, skipOnFailure = true)
            return
        }
        if (shouldLoadSelectedOnResume(selectedId, paused?.item?.trackId)) {
            // Restore can leave a decoder on the previously stopped item while
            // Append or Play Next changes the selection. Play opens the selection.
            decoder?.close()
            decoder = null
            playCurrent(0L, skipOnFailure = true)
            return
        }
        val currentDecoder = decoder
        if (paused == null || currentDecoder == null || currentDecoder.isOutputDisconnected()) {
            if (currentDecoder?.isOutputDisconnected() == true) {
                currentDecoder.close()
                decoder = null
            }
            val positionMs = paused?.let {
                resumePositionMs(it.positionMs, it.durationMs, hasDecoder = currentDecoder != null)
            } ?: 0L
            playCurrent(positionMs, preserveSeekedToEnd = true, skipOnFailure = true, newAttempt = false)
            return
        }
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            fail(paused.item.trackId, "Audio focus was not granted")
            return
        }
        restoreFocusGain()
        currentDecoder.play()
        val positionMs = currentDecoder.positionMs()
        if (listeningTracker?.activeTrackId == paused.item.trackId) {
            listeningTracker?.resume(
                paused.item.trackId,
                paused.durationMs.toInt(),
                positionMs,
                System.currentTimeMillis(),
                SystemClock.elapsedRealtime(),
            )
        } else {
            enqueueListening(
                listeningTracker?.start(
                    paused.item.trackId,
                    paused.durationMs.toInt(),
                    positionMs,
                    System.currentTimeMillis(),
                    SystemClock.elapsedRealtime(),
                ),
            )
        }
        state.value = PlaybackState.Playing(paused.item, positionMs, paused.durationMs)
        updateWakeLock()
        publishNowPlaying(paused.item, AndroidMediaPlaybackState.STATE_PLAYING, positionMs, paused.durationMs)
        updateNotification()
        Log.d(PlaybackLogTag, "Playback resumed id=${paused.item.trackId} positionMs=$positionMs")
    }

    /** Looks a selection up without changing anything; null rejects the request. */
    private suspend fun resolveSelection(
        action: String,
        trackIds: List<String>,
        startIndex: Int,
        shuffled: Boolean,
        collectionKind: String?,
        selectedTrackId: String?,
    ): (() -> QueueTransition)? = when (action) {
        ActionPlay -> resolveRequest(trackIds, startIndex, shuffled = false)
        ActionShuffle -> resolveRequest(trackIds, startIndex, shuffled = true)
        ActionPlayAlbum -> resolveAlbum(trackIds.firstOrNull(), shuffled, selectedTrackId)
        ActionPlayCollection -> resolveCollection(collectionKind, trackIds.firstOrNull(), selectedTrackId)
        ActionShuffleLibrary -> resolveLibraryShuffle()
        else -> null
    }

    /** Desktop album playback: requested item for an ordered run, sampled whole album for shuffle. */
    private suspend fun resolveAlbum(
        albumId: String?,
        shuffled: Boolean,
        selectedTrackId: String?,
    ): (() -> QueueTransition)? {
        if (albumId.isNullOrEmpty()) return null
        val library = AndroidPlaybackRuntime.requireLibrary()
        val items = library.albumItems(albumId)
        val candidates = items.ifEmpty { listOfNotNull(selectedTrackId?.let { library.item(it) }) }
        return playWindow(candidates, selectedTrackId, shuffled)
    }

    /**
     * The returned command runs under [commandMutex] and cuts the window there,
     * so a limit changed during the library lookup still keeps the tapped track.
     */
    private fun playWindow(
        items: List<PlaybackItem>,
        selectedTrackId: String?,
        shuffled: Boolean,
    ): (() -> QueueTransition)? {
        if (items.isEmpty()) return null
        return {
            val window = albumPlaybackWindow(items, selectedTrackId, queue.maxSize, shuffled)
            when {
                window == null -> QueueTransition.Unchanged
                shuffled -> queue.playShuffled(PlaybackRequest(window.trackIds, 0))
                else -> queue.play(PlaybackRequest(window.trackIds, window.startIndex))
            }
        }
    }

    /** Desktop Play artist/genre/composer centres the selected track in a max-size window. */
    private suspend fun resolveCollection(
        kind: String?,
        collectionId: String?,
        selectedTrackId: String?,
    ): (() -> QueueTransition)? {
        if (collectionId.isNullOrEmpty()) return null
        val library = AndroidPlaybackRuntime.requireLibrary()
        val items = when (kind) {
            PlaybackCollectionKind.Artist.raw -> library.artistItems(collectionId)
            PlaybackCollectionKind.Genre.raw -> library.genreItems(collectionId)
            PlaybackCollectionKind.Composer.raw -> library.composerItems(collectionId)
            else -> return null
        }
        return playWindow(items, selectedTrackId, shuffled = false)
    }

    /**
     * Desktop library-wide shuffle samples up to the queue capacity. The largest
     * capacity is read so the sample can be cut to the limit in force at commit.
     */
    private suspend fun resolveLibraryShuffle(): (() -> QueueTransition)? {
        val items = AndroidPlaybackRuntime.requireLibrary().sampleItems(PlaybackQueueSizeChoices.max())
        return playWindow(items, selectedTrackId = null, shuffled = true)
    }

    /**
     * Desktop `playTracks` and `shuffleTracks`: resolve the requested IDs before
     * replacing the live queue, dropping missing ones. Play keeps a max-size
     * window that contains the tapped item and rejects a tap on an unavailable
     * one; Shuffle samples the whole request.
     */
    private suspend fun resolveRequest(
        trackIds: List<String>,
        startIndex: Int,
        shuffled: Boolean,
    ): (() -> QueueTransition)? {
        val selectedId = trackIds.getOrNull(startIndex) ?: if (shuffled) null else return null
        val items = AndroidPlaybackRuntime.requireLibrary().items(trackIds).distinctBy(PlaybackItem::trackId)
        if (!shuffled && items.none { it.trackId == selectedId }) {
            // Swift playTracks throws before touching the live track, queue or restore.
            Log.w(PlaybackLogTag, "Rejected play request: selected track is no longer available id=$selectedId")
            return null
        }
        return playWindow(items, selectedId, shuffled)
    }

    /** Desktop Play on an empty queue selects the library pages in order. */
    private suspend fun playLibrary() {
        applySavedQueueLimit()
        val library = AndroidPlaybackRuntime.requireLibrary()
        val values = mutableListOf<PlaybackItem>()
        while (values.size < queue.maxSize) {
            val limit = minOf(500, queue.maxSize - values.size)
            val page = library.libraryItems(values.size, limit)
            values += page
            if (page.size < limit) break
        }
        if (values.isEmpty()) {
            stopPlayback()
            return
        }
        val shuffled = queue.snapshot().shuffle
        val transition = if (shuffled) {
            queue.playShuffled(PlaybackRequest(values.map(PlaybackItem::trackId), 0))
        } else {
            queue.play(PlaybackRequest(values.map(PlaybackItem::trackId), 0))
        }
        failedSkipTrackIds.clear()
        handleTransition(transition, PlaybackEndReason.SKIPPED, skipOnFailure = true)
    }

    /**
     * A manual route change invalidates the old AAudio stream without being a
     * user pause. Recreate it on the new route and retain its rendered position.
     * A real device removal sends ACTION_AUDIO_BECOMING_NOISY, whose queued
     * pause action wins and leaves playback paused instead.
     */
    private suspend fun recoverAfterOutputDisconnect() {
        val current = state.value as? PlaybackState.Playing ?: return
        val positionMs = decoder?.positionMs() ?: current.positionMs
        listeningTracker?.suspendForInterruption(SystemClock.elapsedRealtime())
        decoder?.close()
        decoder = null
        Log.w(PlaybackLogTag, "Audio output changed; recreating stream id=${current.item.trackId} positionMs=$positionMs")
        playCurrent(
            positionMs,
            startTracking = false,
            skipOnFailure = true,
            preserveSeekedToEnd = true,
            newAttempt = false,
        )
    }

    private fun seekCurrent(requestedPositionMs: Long, trackId: String? = null) {
        val current = state.value
        if (!shouldApplySeek(trackId, current.trackIdOrNull())) {
            Log.d(PlaybackLogTag, "Dropped seek for a replaced track requested=$trackId current=${current.trackIdOrNull()}")
            return
        }
        val item: PlaybackItem
        val durationMs: Long
        val playing: Boolean
        when (current) {
            is PlaybackState.Playing -> {
                item = current.item
                durationMs = current.durationMs
                playing = true
            }
            is PlaybackState.Paused -> {
                item = current.item
                durationMs = current.durationMs
                playing = false
            }
            else -> return
        }
        val targetPositionMs = clampSeekPosition(requestedPositionMs, durationMs)
        listeningSeekedToEnd = durationMs > 0L && targetPositionMs >= durationMs - 1L
        finishListeningCrossfade()
        clearArtworkCrossfade()
        val output = decoder
        if (output != null) {
            output.seekTo(targetPositionMs)
        } else {
            // Without an engine only an edit reservation keeps a seek.
            if (metadataEditTrackId == null && recoveringTrackId == null) return
            metadataEditHeld = true
        }
        listeningTracker?.seeked(targetPositionMs, System.currentTimeMillis())
        if (playing) {
            state.value = PlaybackState.Playing(item, targetPositionMs, durationMs)
            publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PLAYING, targetPositionMs, durationMs)
        } else {
            state.value = PlaybackState.Paused(item, targetPositionMs, durationMs)
            publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PAUSED, targetPositionMs, durationMs)
        }
        Log.d(PlaybackLogTag, "Seek requested id=${item.trackId} targetMs=$targetPositionMs playing=$playing")
    }

    private fun stopPlayback() {
        listeningSeekedToEnd = false
        finishListeningCrossfade()
        enqueueListening(listeningTracker?.finish(ListeningEndReason.STOPPED, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
        clearArtworkCrossfade()
        decoder?.snapCrossfade()
        cancelPreload()
        decoder?.close(); decoder = null
        audioManager.abandonAudioFocusRequest(focusRequest)
        state.value = PlaybackState.Idle
        updateWakeLock()
        mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_STOPPED, 0L))
        mediaSession.isActive = false
        foreground.remove()
    }

    /** Retains the final item when repeat-off playback or manual navigation exhausts the queue. */
    private fun stopAtCurrentTrack(reason: PlaybackEndReason = PlaybackEndReason.COMPLETED) {
        val current = state.value
        val item: PlaybackItem
        val durationMs: Long
        when (current) {
            is PlaybackState.Playing -> {
                item = current.item
                durationMs = current.durationMs
            }
            is PlaybackState.Paused -> {
                item = current.item
                durationMs = current.durationMs
            }
            else -> return stopPlayback()
        }
        finishListeningCrossfade()
        enqueueListening(listeningTracker?.finish(listeningReason(reason), System.currentTimeMillis(), SystemClock.elapsedRealtime()))
        currentPlayEnded = true
        clearArtworkCrossfade()
        decoder?.snapCrossfade()
        cancelPreload()
        decoder?.close(); decoder = null
        audioManager.abandonAudioFocusRequest(focusRequest)
        // Desktop exhaustion calls `stop()`: both manual and natural end reset
        // the saved position to zero and release sleep inhibition.
        val positionMs = stoppedCurrentPosition(reason, durationMs)
        state.value = PlaybackState.Paused(item, positionMs, durationMs)
        updateWakeLock()
        publishNowPlaying(item, AndroidMediaPlaybackState.STATE_PAUSED, positionMs, durationMs)
        updateNotification()
        Log.d(PlaybackLogTag, "Playback stopped at final queue track id=${item.trackId} positionMs=$positionMs")
    }

    private fun fail(trackId: String?, reason: String) {
        listeningSeekedToEnd = false
        Log.e(PlaybackLogTag, "playback_failed")
        finishListeningCrossfade()
        enqueueListening(listeningTracker?.finish(ListeningEndReason.STOPPED, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
        clearArtworkCrossfade()
        cancelPreload()
        decoder?.close(); decoder = null
        state.value = PlaybackState.Failed(trackId, reason)
        updateWakeLock()
        mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_ERROR, 0L))
        mediaSession.isActive = false
        foreground.remove()
    }

    /** The caller holds [commandMutex]. Applies the limit that is saved now. */
    private suspend fun applySavedQueueLimit() {
        val preferred = playbackPreferences.maxQueueSize.first() ?: return
        if (queue.maxSize == preferred) return
        // With nothing queued there is nothing to trim, and publishing could
        // save an empty queue over a session that is still being restored.
        if (queue.snapshot().originalTrackIds.isEmpty()) useQueueLimit(preferred) else applyMaxQueueSize(preferred)
    }

    /** The caller holds [commandMutex]. Only for a queue that is empty or about to be adopted. */
    private fun useQueueLimit(size: Int) {
        queue.setMaxSize(size)
        maxQueueSize.value = size
    }

    /** [useQueueLimit] with the saved preference; false when none is saved or readable. */
    private suspend fun useSavedQueueLimit(): Boolean {
        useQueueLimit(playbackPreferences.maxQueueSize.first() ?: return false)
        return true
    }

    /**
     * A queue-size edit keeps the prepared next deck unless it changes which
     * item follows the current one. A pending native hand-off is settled first,
     * so its identity is never dropped.
     */
    private suspend fun applyMaxQueueSize(size: Int) {
        val output = decoder
        if (output != null && size < queue.maxSize && !output.isCrossfading()) {
            dependencies.beforeQueueResizePreloadRelease()
        }
        consumeNativeTransition()
        val target = preloadTarget
        if (target != null && target.first != queue.peekNextAtMaxSize(size)) {
            // The native guard is the authority: if it refuses, a promotion
            // won after the settle above and still needs its identity.
            val deckId = decoder?.preloadedDeckId ?: 0L
            if (deckId != 0L && decoder?.clearPreloaded(deckId) == false) consumeNativeTransition()
            cancelPreload()
        }
        queue.setMaxSize(size)
        maxQueueSize.value = size
        publishQueue()
        // If trimming removed the outgoing side, a still-running fade has no
        // valid partner and must be snapped; otherwise leave it alone.
        val outgoing = listeningFadeOutgoing
        if (outgoing != null && outgoing !in queue.snapshot().activeTrackIds) {
            finishListeningCrossfade()
            clearArtworkCrossfade()
            decoder?.snapCrossfade()
        }
        // The same next item with a new neighbour keeps its deck; only the
        // neighbour-dependent gain is recalculated.
        val next = queue.peekNext()
        if (next != null && preloadedItem != null && preloadTarget?.first == next) {
            val resized = next to followingId()
            if (resized != preloadTarget) {
                preloadTarget = resized
                playbackDeckGains.refresh()
            }
        }
        preloadNext()
    }

    private fun publishQueue() {
        val snapshot = queue.snapshot()
        maxQueueSize.value = queue.maxSize
        queueState.value = snapshot
        publishSessionQueue(snapshot)
        updateNowPlayingTransportState()
        // Capture before the asynchronous DataStore write. A later command can
        // close the decoder, but cannot change this immutable session snapshot.
        // Never persist a queue while the database has not opened: an empty
        // snapshot would erase the saved session a retry could restore.
        if (storageReady()) {
            sessionWriter.submit(currentSession(snapshot))
        }
        requestMoodRadioRefill()
    }

    /**
     * Titles for the system media queue are a library read, so it runs outside
     * the command lock. Only the newest snapshot is published.
     */
    private fun publishSessionQueue(snapshot: PlaybackQueueSnapshot) {
        val ticket = synchronized(queueMetadataLock) { ++queueMetadataTicket }
        queueMetadataJob?.cancel()
        queueMetadataJob = scope.launch {
            val tracks = runCatching { AndroidPlaybackRuntime.requireLibrary().items(snapshot.activeTrackIds) }
                .getOrDefault(emptyList())
                .associateBy(PlaybackItem::trackId)
            ensureActive()
            val items = snapshot.activeTrackIds.mapIndexedNotNull { index, trackId ->
                tracks[trackId]?.let { track ->
                    MediaSession.QueueItem(
                        MediaDescription.Builder()
                            .setMediaId(track.trackId)
                            .setTitle(track.title)
                            .setSubtitle(track.artist)
                            .setDescription(track.album)
                            .build(),
                        index.toLong(),
                    )
                }
            }
            synchronized(queueMetadataLock) {
                if (ticket == queueMetadataTicket) mediaSession.setQueue(items)
            }
        }
    }

    private fun currentSession(snapshot: PlaybackQueueSnapshot = queue.snapshot()): PlaybackSession {
        val rawPositionMs = when (val current = state.value) {
            is PlaybackState.Playing -> decoder?.positionMs() ?: current.positionMs
            is PlaybackState.Paused -> decoder?.positionMs() ?: current.positionMs
            else -> 0L
        }
        return PlaybackSession(
            queue = snapshot,
            positionMs = savedPositionFor(snapshot, state.value.trackIdOrNull(), rawPositionMs),
            trackId = snapshot.currentTrackId,
            maxQueueSize = queue.maxSize,
            volume = volume,
            muted = muted,
            preventSleep = preventSleep,
        )
    }

    /**
     * Teardown snapshot built only from published immutable state. onDestroy
     * runs without commandMutex, while a command may be mutating the queue or
     * closing the native decoder; reading decoder.positionMs() or queue.snapshot()
     * there would race those operations.
     */
    private fun teardownSession(): PlaybackSession {
        val current = state.value
        val snapshot = queueState.value
        val rawPositionMs = when (current) {
            is PlaybackState.Playing -> current.positionMs
            is PlaybackState.Paused -> current.positionMs
            else -> 0L
        }
        return PlaybackSession(
            queue = snapshot,
            positionMs = savedPositionFor(snapshot, current.trackIdOrNull(), rawPositionMs),
            trackId = snapshot.currentTrackId,
            maxQueueSize = maxQueueSize.value,
            volume = volume,
            muted = muted,
            preventSleep = preventSleep,
        )
    }

    /**
     * Resets the live queue without deleting the saved controls. `queue.clear()`
     * would reset repeat and shuffle; restore an empty queue with the settings
     * that were loaded from the session instead.
     */
    private suspend fun clearRestoredSession() {
        val settings = queue.snapshot()
        cancelPreload()
        decoder?.close(); decoder = null
        queue.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = emptyList(),
                activeTrackIds = emptyList(),
                currentIndex = -1,
                shuffle = settings.shuffle,
                repeatMode = settings.repeatMode,
            ),
        )
        queueState.value = queue.snapshot()
        mediaSession.setQueue(emptyList())
        state.value = PlaybackState.Idle
        mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_NONE, 0L))
        mediaSession.isActive = false
        foreground.remove()
        updateWakeLock()
        if (storageReady()) sessionWriter.submit(currentSession())
    }

    private fun playbackSource(item: PlaybackItem): PlaybackSource =
        item.audioUri?.let(PlaybackSource::Document)
            ?: PlaybackSource.Path(resolvePlaybackFile(filesDir, item.audioPath) ?: File(item.audioPath))

    /** A finite volume change is an explicit unmute; mute never rewrites the stored volume. */
    private fun setVolume(value: Float) {
        if (!value.isFinite()) return
        volume = value.coerceIn(0f, 1f)
        muted = false
        mutedState.value = false
        applyOutputGain()
    }

    private fun applyOutputGain() {
        decoder?.setFocusGain(outputGain(volume, muted, isDucked))
    }

    private fun updateWakeLock() {
        val lock = wakeLock ?: return
        val shouldHold = shouldHoldPlaybackWakeLock(state.value, preventSleep)
        if (shouldHold && !lock.isHeld) lock.acquire() else if (!shouldHold && lock.isHeld) lock.release()
    }

    private fun cancelPreload() {
        preloadJob?.cancel()
        preloadJob = null
        preloadTarget = null
        preloadedItem = null
        // A native gapless promotion clears the queued flag under the same
        // native edit as the slot swap. Pass the id: the clear must not free a
        // deck that won that race, and the identity stays for ConsumeTransition.
        val output = decoder ?: return
        output.clearPreloaded(output.preloadedDeckId)
    }

    private fun followingId(): String? {
        val snapshot = queue.snapshot()
        return when (snapshot.repeatMode) {
            RepeatMode.One -> snapshot.currentTrackId
            RepeatMode.Off -> snapshot.activeTrackIds.getOrNull(snapshot.currentIndex + 2)
            RepeatMode.All -> snapshot.activeTrackIds.let { ids ->
                if (ids.isEmpty()) null else ids[(snapshot.currentIndex + 2) % ids.size]
            }
        }
    }

    // Resolve and prefill outside the command lock. The detached deck never
    // touches the live engine until the queue and command ticket still match.
    private fun preloadNext() {
        val output = decoder ?: return
        if (output.isCrossfading() || listeningFadeOutgoing != null) return
        val next = queue.peekNext() ?: return cancelPreload()
        if (next == metadataEditTrackId) return cancelPreload()
        val target = next to followingId()
        // A rejected preload is retried on a new request, never on every tick.
        if (preloadTarget == target && (preloadTicket == requestGeneration.get() || preloadedItem != null)) return
        cancelPreload()
        val ticket = requestGeneration.get()
        preloadTarget = target
        preloadTicket = ticket
        val job = scope.launch {
            try {
                val item = AndroidPlaybackRuntime.controller().resolve(next) ?: return@launch
                awaitFileRecovery(item)
                val gain = normalizationGain(item, target.second)
                ensureActive()
                if (ticket != requestGeneration.get()) return@launch
                output.openDeck(playbackSource(item), gain).use { deck ->
                    commandMutex.withLock {
                        ensureActive()
                        if (ticket == requestGeneration.get() && output === decoder &&
                            preloadTarget == target && queue.peekNext() == next && !output.isCrossfading()
                        ) {
                            if (playbackDeckGains.install(output, deck, item, target.second)) preloadedItem = item
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(PlaybackLogTag, "Unable to preload next id=$next", error)
            }
        }
        preloadJob = job
        preloadJobs += job
        job.invokeOnCompletion { preloadJobs -= job }
    }

    private suspend fun consumeNativeTransition() {
        val transition = decoder?.consumeTransition() ?: return
        acceptTransition(transition)
    }

    private suspend fun acceptTransition(transition: NativeTransition) {
        preloadTarget = null
        // A seek to the end may reach us as a native end event before the
        // poll's seek branch sees it; keep the user's end reason.
        val seekedToEnd = listeningSeekedToEnd
        listeningSeekedToEnd = false
        val endReason = if (seekedToEnd) ListeningEndReason.SKIPPED else ListeningEndReason.COMPLETED
        val incoming = preloadedItem
        val queueTransition = queue.next()
        if (rejectedPreloadHandoff(queueTransition, incoming?.trackId)) {
            // A missing, stale or rejected preload falls back to loading the
            // queue's selected track normally instead of failing the queue.
            // Desktop `ended()` falls back with `ending: .completed`; close the
            // outgoing attempt first so the hard load starts a new one.
            Log.w(PlaybackLogTag, "Rejected preloaded hand-off; loading the queue selection")
            finishListeningCrossfade()
            enqueueListening(
                listeningTracker?.finish(
                    endReason,
                    System.currentTimeMillis(),
                    SystemClock.elapsedRealtime(),
                ),
            )
            if (queueTransition is QueueTransition.Play) playCurrent(skipOnFailure = true) else handleTransition(
                queueTransition,
                if (seekedToEnd) PlaybackEndReason.SKIPPED else PlaybackEndReason.COMPLETED,
            )
            return
        }
        incoming ?: return
        val previousTrackId = state.value.trackIdOrNull()
        preloadedItem = null
        val currentDecoder = decoder ?: return
        val positionMs = currentDecoder.positionMs()
        val durationMs = currentDecoder.durationMs()
        if (transition == NativeTransition.CrossfadeStarted && !seekedToEnd) {
            val outgoingId = (state.value as? PlaybackState.Playing)?.item?.trackId
            val now = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtime()
            listeningFadeOutgoing = outgoingId
            listeningFadeStartedAt = now
            listeningFadeStartedElapsed = elapsed
            if (outgoingId != null) {
                enqueueListening(
                    listeningTracker?.crossfadeStarted(
                        outgoingId,
                        incoming.trackId,
                        incoming.durationMs.toInt(),
                        listeningFadeMaxMs,
                        now,
                        elapsed,
                    ),
                )
            } else {
                enqueueListening(listeningTracker?.finish(ListeningEndReason.COMPLETED, now, elapsed))
                enqueueListening(listeningTracker?.start(incoming.trackId, incoming.durationMs.toInt(), positionMs, now, elapsed))
            }
            val deadlineMs = listeningFadeMaxMs + 300L
            fadeJob = scope.launch {
                delay(deadlineMs)
                commandMutex.withLock {
                    ensureActive()
                    if (decoder !== currentDecoder) return@withLock
                    fadeJob = null
                    currentDecoder.snapCrossfade()
                    finishListeningCrossfade()
                    clearArtworkCrossfade()
                    preloadNext()
                }
            }
        } else {
            clearArtworkCrossfade()
            val now = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtime()
            enqueueListening(listeningTracker?.finish(endReason, now, elapsed))
            enqueueListening(listeningTracker?.start(incoming.trackId, incoming.durationMs.toInt(), positionMs, now, elapsed))
        }
        lyricsPlay.value++
        state.value = PlaybackState.Playing(incoming, positionMs, durationMs)
        // Repeat One promotes the same track again; it is a new attempt but
        // never a false track-change notification.
        publishNowPlaying(incoming, AndroidMediaPlaybackState.STATE_PLAYING, positionMs, durationMs)
        updateNotification()
        notifyAdvance(previousTrackId, incoming)
        // Desktop `ended()` reapplies gain right after a hand-off. The incoming
        // deck may have been preloaded before its analysis finished or before
        // the latest settings change, including a native gapless promotion.
        refreshNormalizationGains()
        // During a crossfade both native slots are live (incoming + outgoing).
        // Loading i+2 here would reuse the outgoing slot and cut i off instead
        // of letting it fade out. The ticker reloads after the fade completes.
        if (canPreloadNext(currentDecoder.isCrossfading())) preloadNext()
        publishQueue()
        Log.d(PlaybackLogTag, "Consumed native transition=$transition id=${incoming.trackId}")
    }

    /** Desktop `PlaybackService.gain(for:next:)`, see [PlaybackNormalization]. */
    private suspend fun normalizationGain(item: PlaybackItem, nextId: String?): Float =
        playbackNormalization.gain(normalizationSettings, item, nextId)

    private suspend fun refreshNormalizationGains() {
        playbackDeckGains.refresh()
    }

    private suspend fun maybeStartCrossfade(): Boolean {
        val current = state.value as? PlaybackState.Playing ?: return false
        val currentDecoder = decoder ?: return false
        val incoming = preloadedItem ?: return false
        if (listeningSeekedToEnd) return false
        if (currentDecoder.isCrossfading() || listeningFadeOutgoing != null ||
            queue.snapshot().currentTrackId != current.item.trackId || queue.peekNext() != incoming.trackId
        ) return false
        if (!shouldStartCrossfade(
                crossfadeSeconds = crossfadeSeconds.value,
                positionMs = currentDecoder.positionMs(),
                durationMs = current.durationMs,
                hasPreloadedNext = preloadedItem != null && currentDecoder.hasPreloaded(),
            )
        ) return false
        val effectiveDurationMs = fadeWindowMs(crossfadeSeconds.value, current.durationMs)
        // Desktop `maybeCrossfade` resolves the incoming gain immediately
        // before the native fade starts, not when the deck was preloaded.
        val incomingGain = normalizationGain(incoming, followingId())
        if (!currentDecoder.beginCrossfade(effectiveDurationMs, incomingGain)) {
            preloadedItem = null
            currentDecoder.clearPreloaded(currentDecoder.preloadedDeckId)
            return false
        }
        listeningFadeMaxMs = effectiveDurationMs
        if (blendArtworkDuringCrossfade.value) {
            nextArtworkCrossfadeId += 1
            artworkCrossfade.value = ArtworkCrossfadeTransition(
                id = nextArtworkCrossfadeId,
                durationMs = effectiveDurationMs,
                fromArtworkPath = current.item.artworkPath,
                toArtworkPath = incoming.artworkPath,
                startedAtElapsedMs = SystemClock.elapsedRealtime(),
            )
        }
        return true
    }

    private fun clearArtworkCrossfade() {
        artworkCrossfade.value = null
    }

    private fun showForeground(item: PlaybackItem) {
        createChannel()
        foreground.promote {
            startForeground(NotificationId, notification(item), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }
    }

    /**
     * Satisfies the foreground-service deadline before the database is open.
     * The real track notification replaces it as soon as playback starts.
     */
    private fun showStartupForeground() {
        createChannel()
        val notification = Notification.Builder(this, ChannelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.playback_notification_preparing))
            .setContentIntent(nowPlayingContentIntent())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setStyle(Notification.MediaStyle().setMediaSession(mediaSession.sessionToken))
            .build()
        startForeground(NotificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun hasPlaybackPresentation(): Boolean = when (state.value) {
        is PlaybackState.Playing, is PlaybackState.Paused, is PlaybackState.Preparing -> true
        else -> false
    }

    private fun storageReady(): Boolean =
        (application as SistrumApplication).storage.status.value is StorageStatus.Ready

    private fun storageFailed(): Boolean =
        (application as SistrumApplication).storage.status.value is StorageStatus.Failed

    private fun updateNotification() {
        val item = when (val current = state.value) {
            is PlaybackState.Playing -> current.item
            is PlaybackState.Paused -> current.item
            else -> return
        }
        getSystemService(NotificationManager::class.java).notify(NotificationId, notification(item))
    }

    private fun registerNoisyAudioReceiver() {
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(noisyAudioReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(noisyAudioReceiver, filter)
        }
    }

    /** Publishes metadata and transport state to Android System Now Playing surfaces. */
    private fun publishNowPlaying(item: PlaybackItem, state: Int, positionMs: Long, durationMs: Long) {
        mediaSession.isActive = true
        val metadata = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, item.trackId)
                .putString(MediaMetadata.METADATA_KEY_TITLE, item.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, item.artist)
                .apply { if (item.album.isNotBlank()) putString(MediaMetadata.METADATA_KEY_ALBUM, item.album) }
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
        loadNowPlayingArtwork(item.artworkPath)?.let { artwork ->
            metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
            metadata.putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
            metadata.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, artwork)
        }
        mediaSession.setMetadata(metadata.build())
        mediaSession.setPlaybackState(androidPlaybackState(state, positionMs))
        Log.d(PlaybackLogTag, "Published Android Now Playing id=${item.trackId} state=$state")
    }

    private fun updateNowPlayingTransportState() {
        when (val current = state.value) {
            is PlaybackState.Playing -> mediaSession.setPlaybackState(
                androidPlaybackState(AndroidMediaPlaybackState.STATE_PLAYING, decoder?.positionMs() ?: current.positionMs),
            )
            is PlaybackState.Paused -> mediaSession.setPlaybackState(
                androidPlaybackState(AndroidMediaPlaybackState.STATE_PAUSED, decoder?.positionMs() ?: current.positionMs),
            )
            else -> Unit
        }
    }

    private fun refreshPlaybackPosition() {
        val current = state.value as? PlaybackState.Playing ?: return
        val positionMs = decoder?.positionMs()?.let { clampSeekPosition(it, current.durationMs) } ?: return
        if (positionMs == current.positionMs) return
        state.value = current.copy(positionMs = positionMs)
        mediaSession.setPlaybackState(androidPlaybackState(AndroidMediaPlaybackState.STATE_PLAYING, positionMs))
    }

    private fun enqueueListening(effects: List<ListeningEffect>?) {
        if (effects.isNullOrEmpty()) return
        listeningRuntime.recorder.submit(effects)
    }

    private fun listeningReason(reason: PlaybackEndReason): ListeningEndReason = when (reason) {
        PlaybackEndReason.COMPLETED -> ListeningEndReason.COMPLETED
        PlaybackEndReason.SKIPPED -> ListeningEndReason.SKIPPED
        PlaybackEndReason.STOPPED -> ListeningEndReason.STOPPED
    }

    private fun finishListeningCrossfade() {
        fadeJob?.cancel()
        fadeJob = null
        listeningFadeOutgoing ?: return
        enqueueListening(listeningTracker?.crossfadeFinished(System.currentTimeMillis(), SystemClock.elapsedRealtime()))
        listeningFadeOutgoing = null
        listeningFadeStartedAt = 0
        listeningFadeStartedElapsed = 0
        listeningFadeMaxMs = 0
    }

    private fun androidPlaybackState(state: Int, positionMs: Long): AndroidMediaPlaybackState =
        AndroidMediaPlaybackState.Builder()
            .setActions(
                AndroidMediaPlaybackState.ACTION_PLAY or
                    AndroidMediaPlaybackState.ACTION_PAUSE or
                    AndroidMediaPlaybackState.ACTION_PLAY_PAUSE or
                    AndroidMediaPlaybackState.ACTION_SKIP_TO_NEXT or
                    AndroidMediaPlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    AndroidMediaPlaybackState.ACTION_SEEK_TO or
                    AndroidMediaPlaybackState.ACTION_STOP,
            )
            .setActiveQueueItemId(activeQueueItemId(queue.snapshot()))
            .setState(state, positionMs, if (state == AndroidMediaPlaybackState.STATE_PLAYING) 1f else 0f)
            .build()

    private fun loadNowPlayingArtwork(path: String?): Bitmap? {
        if (path.isNullOrBlank()) return null
        nowPlayingArtworkCache.get(path)?.let { return it }
        val artwork = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= NowPlayingArtworkSizePx &&
                bounds.outHeight / (sampleSize * 2) >= NowPlayingArtworkSizePx
            ) sampleSize *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
        }.getOrNull()
        if (artwork != null) nowPlayingArtworkCache.put(path, artwork)
        else Log.w(PlaybackLogTag, "now_playing_artwork_decode_failed")
        return artwork
    }

    private fun notification(item: PlaybackItem): Notification {
        val playing = playsNow(state.value)
        val previous = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_widget_previous),
            getString(R.string.player_previous),
            commandPendingIntent(ActionPrevious, 201),
        ).build()
        val toggle = Notification.Action.Builder(
            Icon.createWithResource(this, if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play),
            getString(if (playing) R.string.player_pause else R.string.player_play),
            commandPendingIntent(ActionTogglePlayPause, 202),
        ).build()
        val next = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_widget_next),
            getString(R.string.player_next),
            commandPendingIntent(ActionNext, 203),
        ).build()
        return Notification.Builder(this, ChannelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(item.title)
            .setContentText(item.artist)
            .setContentIntent(nowPlayingContentIntent())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            // Android 12/12L takes the notification buttons from the
            // notification itself; newer versions also mirror the session.
            .addAction(previous)
            .addAction(toggle)
            .addAction(next)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
            .build()
    }

    /** Notification actions target the same service, even after process death. */
    private fun commandPendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getForegroundService(
            this,
            requestCode,
            intent(this, action)
                .putExtra(RemoteExtra, true)
                .setData(Uri.parse("sistrum-notification:$action")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun nowPlayingContentIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(ChannelId, getString(R.string.playback_notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override suspend fun prepareMetadataEdit(trackId: String): Any {
        commandMutex.withLock {
            consumeNativeTransition()
            metadataEditTrackId = trackId
            if (preloadTarget?.first == trackId) {
                dependencies.beforePreloadRelease()
                // The render thread may promote the deck at any moment. Once cleared it
                // cannot; if it already did, the transition is visible here.
                decoder?.let { it.clearPreloaded(it.preloadedDeckId) }
                consumeNativeTransition()
                if (preloadTarget?.first == trackId) cancelPreload()
            }
            // Current, preloaded and outgoing crossfade decks share one native engine.
            val holdsFile = state.value.trackIdOrNull() == trackId || listeningFadeOutgoing == trackId
            if (holdsFile && decoder != null) {
                refreshPlaybackPosition()
                if (state.value is PlaybackState.Playing) {
                    listeningTracker?.suspendForInterruption(SystemClock.elapsedRealtime())
                }
                finishListeningCrossfade()
                clearArtworkCrossfade()
                cancelPreload()
                decoder?.close()
                decoder = null
                metadataEditHeld = true
                updateWakeLock()
                updateNotification()
            }
        }
        // A cancelled preload can still be reading the file. Wait outside the lock,
        // because the job may itself be queued for it.
        val session = MetadataSession(trackId)
        try {
            preloadJobs.toList().forEach { it.join() }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { finishMetadataEdit(trackId, session) }
            throw cancelled
        }
        return session
    }

    override suspend fun finishMetadataEdit(trackId: String, session: Any) = commandMutex.withLock {
        if ((session as? MetadataSession)?.trackId != trackId || metadataEditTrackId != trackId) return@withLock
        metadataEditTrackId = null
        releaseHeld()
    }

    /** Loads what was held back, following the transport intent the visible state carries. */
    private suspend fun releaseHeld() {
        val held = metadataEditHeld
        val newAttempt = metadataEditNewAttempt
        val skipBackwards = heldSkipBackwards
        metadataEditHeld = false
        metadataEditNewAttempt = false
        val current = state.value
        val positionMs = when (current) {
            is PlaybackState.Playing -> current.positionMs
            is PlaybackState.Paused -> current.positionMs
            else -> null
        }
        // Stopped, untouched, or already reloaded by a later command: nothing to restore.
        if (!held || positionMs == null || decoder != null) {
            preloadNext()
            return
        }
        playCurrent(
            startPositionMs = positionMs,
            startPaused = true,
            preserveSeekedToEnd = true,
            skipOnFailure = true,
            skipBackwards = skipBackwards,
            newAttempt = newAttempt,
            requestFocus = false,
        )
        if (current is PlaybackState.Playing && state.value is PlaybackState.Paused) resumeCurrent()
        reloadCurrentLyrics()
        publishQueue()
    }

    private fun holdCurrent(
        item: PlaybackItem,
        positionMs: Long,
        paused: Boolean,
        newAttempt: Boolean,
        skipBackwards: Boolean,
    ) {
        cancelPreload()
        decoder?.close()
        decoder = null
        metadataEditHeld = true
        heldSkipBackwards = skipBackwards
        if (newAttempt) metadataEditNewAttempt = true
        publishHeld(item, positionMs, maxOf(item.durationMs, positionMs), playing = !paused)
        showForeground(item)
    }

    /**
     * True when no decoder may open [item] yet. Recovery runs without the command lock, so other
     * commands and service teardown never wait for slow storage.
     */
    private fun holdForRecovery(item: PlaybackItem): Boolean {
        if (item.trackId == recoveringTrackId) return true
        val gate = application as? MetadataRecoveryGate ?: return false
        if (item.trackId == recoveryRefusedTrackId || !gate.needsRecovery(item.audioPath)) return false
        recoveringTrackId = item.trackId
        recoveryWait?.cancel()
        recoveryWait = scope.launch {
            val restored = try {
                gate.awaitRecovery(item.audioPath)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(PlaybackLogTag, "Unable to recover id=${item.trackId}", error)
                false
            }
            commandMutex.withLock {
                if (recoveringTrackId != item.trackId) return@withLock
                recoveringTrackId = null
                if (!restored) recoveryRefusedTrackId = item.trackId
                releaseHeld()
                recoveryRefusedTrackId = null
            }
        }
        return true
    }

    private fun heldPositionMs(): Long {
        if (metadataEditTrackId == null && recoveringTrackId == null) return 0L
        return when (val current = state.value) {
            is PlaybackState.Playing -> current.positionMs
            is PlaybackState.Paused -> current.positionMs
            else -> 0L
        }
    }

    private fun publishHeld(item: PlaybackItem, positionMs: Long, durationMs: Long, playing: Boolean) {
        state.value = if (playing) PlaybackState.Playing(item, positionMs, durationMs)
        else PlaybackState.Paused(item, positionMs, durationMs)
        publishNowPlaying(
            item,
            if (playing) AndroidMediaPlaybackState.STATE_PLAYING else AndroidMediaPlaybackState.STATE_PAUSED,
            positionMs,
            durationMs,
        )
        updateWakeLock()
        updateNotification()
    }

    /** A file left torn by an interrupted edit is restored before any decoder opens it. */
    private suspend fun awaitFileRecovery(item: PlaybackItem) {
        (application as? MetadataRecoveryGate)?.awaitRecovery(item.audioPath)
    }

    /** A database retry keeps the file and decoder; only the displayed item and lyrics refresh. */
    override suspend fun refreshMetadataEdit(trackId: String) = commandMutex.withLock {
        val current = state.value
        if (current.trackIdOrNull() != trackId) {
            if (preloadTarget?.first == trackId) preloadNext()
            return@withLock
        }
        val item = AndroidPlaybackRuntime.controller().resolve(trackId) ?: return@withLock
        val positionMs: Long
        val durationMs: Long
        when (current) {
            is PlaybackState.Playing -> {
                positionMs = current.positionMs
                durationMs = current.durationMs
                state.value = current.copy(item = item)
            }
            is PlaybackState.Paused -> {
                positionMs = current.positionMs
                durationMs = current.durationMs
                state.value = current.copy(item = item)
            }
            is PlaybackState.Preparing -> {
                positionMs = 0L
                durationMs = 0L
                state.value = current.copy(item = item)
            }
            else -> return@withLock
        }
        val mediaState = if (current is PlaybackState.Playing) {
            AndroidMediaPlaybackState.STATE_PLAYING
        } else {
            AndroidMediaPlaybackState.STATE_PAUSED
        }
        publishNowPlaying(item, mediaState, positionMs, durationMs)
        updateNotification()
        reloadCurrentLyrics()
    }

    /** Desktop reloads the current track's lyrics after a successful tag edit. */
    internal fun reloadCurrentLyrics(force: Boolean = false) {
        if (force) lyricsForceRefresh.set(true)
        lyricsPlay.value++
    }

    /** Desktop `PlaybackService.refreshLyrics(trackID:)`: only the current track reloads, bypassing its cache. */
    private fun refreshCurrentLyrics(trackId: String) {
        if (state.value.trackIdOrNull() != trackId) return
        synchronized(lyricsLock) { lyricsGeneration.incrementAndGet() }
        reloadCurrentLyrics(force = true)
    }

    /** Host-test seam: proves the replaced file was reopened, not just republished in state. */
    internal fun hasOpenDecoderForTest(): Boolean = decoder != null

    internal fun decoderForTest(): FfmpegDecoder? = decoder

    internal fun decoderPositionForTest(): Long? = decoder?.positionMs()

    internal fun preloadedTrackIdForTest(): String? = preloadedItem?.trackId

    internal fun isCrossfadingForTest(): Boolean =
        decoder?.isCrossfading() == true || listeningFadeOutgoing != null

    internal suspend fun awaitDestroyCleanupForTest() {
        destroyCleanupJob?.join()
        // Room reads on the cancelled service scope may still be returning;
        // tests await them before closing the database or replacing the app.
        scope.coroutineContext[Job]?.join()
    }

    companion object {
        /** Starts a recreated service with clean companion state instead of the previous instance's. */
        private fun resetRuntimeStateForService() {
            state.value = PlaybackState.Idle
            queueState.value = PlaybackQueueSnapshot()
            maxQueueSize.value = MaxPlaybackQueueSize
            mutedState.value = false
            synchronized(lyricsLock) {
                lyricsState.value = PlaybackLyricsState()
                lyricsPlay.value = 0
                lyricsGeneration.set(0)
            }
            crossfadeSeconds.value = CrossfadeDisabledSeconds
            blendArtworkDuringCrossfade.value = true
            artworkCrossfade.value = null
            moodRadioActive.value = false
            nextArtworkCrossfadeId = 0L
            nowPlayingArtworkCache.evictAll()
        }
        internal const val ActionPlay = "com.amwolfstein.sistrum.player.PLAY"
        internal const val ActionShuffle = "com.amwolfstein.sistrum.player.SHUFFLE"
        internal const val ActionPause = "com.amwolfstein.sistrum.player.PAUSE"
        private const val ActionPauseForTransientFocusLoss = "com.amwolfstein.sistrum.player.PAUSE_FOR_TRANSIENT_FOCUS_LOSS"
        private const val ActionDuck = "com.amwolfstein.sistrum.player.DUCK"
        private const val ActionRestoreFocus = "com.amwolfstein.sistrum.player.RESTORE_FOCUS"
        internal const val ActionResume = "com.amwolfstein.sistrum.player.RESUME"
        internal const val ActionStop = "com.amwolfstein.sistrum.player.STOP"
        internal const val ActionClearQueue = "com.amwolfstein.sistrum.player.CLEAR_QUEUE"
        internal const val ActionNext = "com.amwolfstein.sistrum.player.NEXT"
        internal const val ActionPrevious = "com.amwolfstein.sistrum.player.PREVIOUS"
        internal const val ActionSeek = "com.amwolfstein.sistrum.player.SEEK"
        internal const val ActionSetShuffle = "com.amwolfstein.sistrum.player.SET_SHUFFLE"
        internal const val ActionSetRepeat = "com.amwolfstein.sistrum.player.SET_REPEAT"
        internal const val ActionPlayNext = "com.amwolfstein.sistrum.player.PLAY_NEXT"
        internal const val ActionAppend = "com.amwolfstein.sistrum.player.APPEND"
        internal const val ActionSelect = "com.amwolfstein.sistrum.player.SELECT"
        internal const val ActionRemove = "com.amwolfstein.sistrum.player.REMOVE"
        internal const val ActionReorder = "com.amwolfstein.sistrum.player.REORDER"
        internal const val ActionStartMoodRadio = "com.amwolfstein.sistrum.player.START_MOOD_RADIO"
        internal const val ActionSetVolume = "com.amwolfstein.sistrum.player.SET_VOLUME"
        internal const val ActionSetMuted = "com.amwolfstein.sistrum.player.SET_MUTED"
        internal const val ActionTogglePlayPause = "com.amwolfstein.sistrum.player.TOGGLE_PLAY_PAUSE"
        internal const val ActionToggleShuffle = "com.amwolfstein.sistrum.player.TOGGLE_SHUFFLE"
        internal const val ActionCycleRepeat = "com.amwolfstein.sistrum.player.CYCLE_REPEAT"
        internal const val ActionToggleMute = "com.amwolfstein.sistrum.player.TOGGLE_MUTE"
        internal const val ActionToggleFavorite = "com.amwolfstein.sistrum.player.TOGGLE_FAVORITE"
        internal const val ActionSeekBy = "com.amwolfstein.sistrum.player.SEEK_BY"
        internal const val ActionRefreshLyrics = "com.amwolfstein.sistrum.player.REFRESH_LYRICS"
        internal const val RemoteExtra = "remote"
        internal const val ActionPlayAlbum = "com.amwolfstein.sistrum.player.PLAY_ALBUM"
        internal const val ActionPlayCollection = "com.amwolfstein.sistrum.player.PLAY_COLLECTION"
        internal const val ActionShuffleLibrary = "com.amwolfstein.sistrum.player.SHUFFLE_LIBRARY"
        internal const val VolumeExtra = "volume"
        internal const val AlbumIdExtra = "album_id"
        internal const val CollectionKindExtra = "collection_kind"
        internal const val CollectionIdExtra = "collection_id"
        internal const val ShuffledExtra = "shuffled"
        internal const val TrackIdsExtra = "track_ids"
        internal const val TrackIdExtra = "track_id"
        internal const val StartIndexExtra = "start_index"
        internal const val PositionMsExtra = "position_ms"
        internal const val EnabledExtra = "enabled"
        internal const val RepeatModeExtra = "repeat_mode"
        private const val PreviousRestartThresholdMs = 3_000L
        private const val DuckedFocusGain = 0.2f
        internal const val ChannelId = "playback"
        private const val LegacyTrackAdvanceChannelId = "track-advance"
        private const val TrackAdvanceSilentChannelId = "track-advance-silent"
        private const val NotificationId = 2002
        private const val NowPlayingArtworkSizePx = 512
        /** Commands that add to or replace the queue. */
        private val QueueFillingActions = setOf(
            ActionPlay, ActionShuffle, ActionPlayAlbum, ActionPlayCollection, ActionShuffleLibrary,
            ActionPlayNext, ActionAppend, ActionStartMoodRadio,
        )
        private val PreloadResyncActions = setOf(
            ActionSetShuffle, ActionSetRepeat, ActionPlayNext, ActionAppend, ActionRemove, ActionReorder, ActionStartMoodRadio,
            ActionToggleShuffle, ActionCycleRepeat,
        )
        private val MoodRadioStoppingActions = setOf(
            ActionPlay, ActionShuffle, ActionStop, ActionClearQueue,
            ActionPlayAlbum, ActionPlayCollection, ActionShuffleLibrary,
        )
        /**
         * UI edits that run from a foreground Activity and never open playback,
         * so they use `startService` and do not need a foreground placeholder.
         * The same actions from the widget/notification carry [RemoteExtra].
         */
        private val BackgroundPreferenceActions = setOf(
            ActionPause, ActionStop, ActionClearQueue, ActionSetShuffle, ActionSetRepeat,
            ActionSetVolume, ActionSetMuted, ActionPlayNext, ActionAppend, ActionReorder,
            ActionToggleShuffle, ActionCycleRepeat, ActionToggleMute, ActionToggleFavorite, ActionSeek,
        )
        /** Every action that may be sent to the service through `startForegroundService`. */
        private val ForegroundCommandActions = setOf(
            ActionPlay, ActionShuffle, ActionPause, ActionResume, ActionStop, ActionClearQueue,
            ActionNext, ActionPrevious, ActionSeek, ActionSetShuffle, ActionSetRepeat,
            ActionPlayNext, ActionAppend, ActionSelect, ActionRemove, ActionReorder, ActionStartMoodRadio,
            ActionSetVolume, ActionSetMuted, ActionPlayAlbum, ActionPlayCollection, ActionShuffleLibrary,
            ActionToggleMute, ActionTogglePlayPause, ActionToggleShuffle, ActionCycleRepeat, ActionToggleFavorite, ActionSeekBy,
        )
        private val nowPlayingArtworkCache = LruCache<String, Bitmap>(20)
        internal val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        internal val queueState = MutableStateFlow(PlaybackQueueSnapshot())
        internal val maxQueueSize = MutableStateFlow(MaxPlaybackQueueSize)
        internal val mutedState = MutableStateFlow(false)
        internal val lyricsState = MutableStateFlow(PlaybackLyricsState())
        /** Bumped for every new play, so a restart of the same track reads its lyrics again. */
        internal val lyricsPlay = MutableStateFlow(0)
        internal val lyricsGeneration = AtomicInteger()
        internal val crossfadeSeconds = MutableStateFlow(CrossfadeDisabledSeconds)
        internal val blendArtworkDuringCrossfade = MutableStateFlow(true)
        internal val artworkCrossfade = MutableStateFlow<ArtworkCrossfadeTransition?>(null)
        internal val moodRadioActive = MutableStateFlow(false)
        private var nextArtworkCrossfadeId = 0L
        internal const val ActionSetCrossfade = "com.amwolfstein.sistrum.player.SET_CROSSFADE"
        internal const val CrossfadeSecondsExtra = "crossfade_seconds"
        internal fun intent(context: Context, action: String) = Intent(context, PlaybackService::class.java).setAction(action)

        // Loads run on background threads while a selection comes from the UI, so checking who
        // owns the lyric state and writing it must be one step.
        private val lyricsLock = Any()

        /** A load publishes only while nothing newer has taken over the current track. */
        internal fun publishLoadedLyrics(generation: Int, loaded: PlaybackLyricsState): Boolean = synchronized(lyricsLock) {
            val owned = lyricsGeneration.get() == generation && state.value.trackIdOrNull() == loaded.trackId
            if (owned) lyricsState.value = loaded
            owned
        }

        private fun clearLyrics() = synchronized(lyricsLock) {
            lyricsGeneration.incrementAndGet()
            lyricsState.value = PlaybackLyricsState()
        }

        /** Desktop `selectLyrics` drops an older fetch: a stale generation neither saves nor publishes. */
        internal fun beginSelectedLyrics(trackId: String): Unit = synchronized(lyricsLock) {
            if (state.value.trackIdOrNull() == trackId) lyricsGeneration.incrementAndGet()
        }

        /** A failed selection must end the cancelled load instead of leaving the panel loading. */
        internal fun finishSelectedLyricsFailure(trackId: String): Unit = synchronized(lyricsLock) {
            if (state.value.trackIdOrNull() != trackId) return
            val previous = lyricsState.value.takeIf { it.trackId == trackId }?.lyric
            lyricsState.value = PlaybackLyricsState(trackId, previous, failed = true)
        }

        /** Desktop `selectLyrics` publishes the saved result immediately for the current track. */
        internal fun publishSelectedLyrics(trackId: String, lyric: Lyric): Unit = synchronized(lyricsLock) {
            if (state.value.trackIdOrNull() != trackId) return
            beginSelectedLyrics(trackId)
            lyricsState.value = PlaybackLyricsState(trackId, lyric)
        }
    }
}

internal suspend fun drainPlaybackListeningWrites(
    writes: ReceiveChannel<ListeningWrite>,
    recover: suspend () -> Unit,
    onRecoveryFailure: (Exception) -> Unit,
    record: suspend (ListeningWrite) -> Unit,
) {
    try {
        recover()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        onRecoveryFailure(error)
    }
    for (write in writes) record(write)
}
