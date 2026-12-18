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

/** Owns Android transport; queue semantics are delegated to sharedLogic. */
class PlaybackService :
    Service(),
    com.amwolfstein.sistrum.library.metadata.MetadataPlayback {
    private data class MetadataSession(
        val trackId: String,
    )

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val localLibrary by lazy {
        (application as SistrumApplication).libraryRepository
    }
    private val localAnalysis by lazy {
        LocalAnalysisRepository((application as SistrumApplication).storage.database)
    }
    internal val lyricsLibrary by lazy {
        LyricsLibraryService(
            repository = localLibrary,
            files = SafLocalLyricsFiles(applicationContext),
            plugins = (application as SistrumApplication).lyricsPlugins,
        )
    }
    internal val commandMutex = Mutex()

    /** Set by Refresh Lyrics so the next resolver pass bypasses its cached copy. */
    internal val lyricsForceRefresh = AtomicBoolean(false)
    internal val restored = CompletableDeferred<Unit>()

    /** Saved controls are applied; queue validation may still be running. */
    internal val settingsRestored = CompletableDeferred<Unit>()

    /** Desktop `generation`: a selection resolved for an older value is dropped. */
    internal val requestGeneration = AtomicInteger()
    internal lateinit var restoreJob: Job
    internal val queue = PlaybackQueue()
    internal var decoder: FfmpegDecoder? = null
    internal var preloadJob: Job? = null
    internal var preloadTicket = -1
    internal var preloadTarget: Pair<String, String?>? = null
    internal var preloadedItem: PlaybackItem? = null

    @Volatile internal var metadataEditTrackId: String? = null

    /**
     * The edit reservation closed or withheld the engine. The published [state] stays the user's
     * latest intent: every transport command keeps changing it, and release reloads from it.
     */
    internal var metadataEditHeld = false
    internal var metadataEditNewAttempt = false

    /** Direction of the command whose load is held, for skipping it if it then fails. */
    internal var heldSkipBackwards = false

    /** A torn file being restored outside the command lock; held like a reserved one meanwhile. */
    internal var recoveringTrackId: String? = null
    internal var recoveryRefusedTrackId: String? = null
    internal var recoveryWait: Job? = null

    /** Application-scoped DI and lifecycle hooks; production uses the defaults. */
    internal val dependencies get() =
        (application as? SistrumApplication)?.playbackDependencies ?: PlaybackServiceDependencies()

    /** Every preload still running, including cancelled ones that may hold a file open. */
    internal val preloadJobs =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<Job>()
    private lateinit var sessionStore: PlaybackSessionStore
    internal lateinit var sessionWriter: ConflatedWriter<PlaybackSession>

    @Volatile internal var destroyCleanupJob: Job? = null
    internal lateinit var playbackPreferences: PlaybackPreferences
    internal lateinit var equalizerPreferences: EqualizerPreferences
    private lateinit var normalizationPreferences: NormalizationPreferences
    internal lateinit var playbackNormalization: PlaybackNormalization
    internal lateinit var playbackDeckGains: PlaybackDeckGains

    @Volatile internal var listeningTracker: PlaybackListeningTracker? = null
    internal val listeningRuntime by lazy { (application as SistrumApplication).listening }
    internal var fadeJob: Job? = null

    @Volatile internal var pollDelayMs = PlaybackPollIntervalMs
    internal var listeningFadeOutgoing: String? = null
    internal var listeningFadeStartedAt = 0L
    internal var listeningFadeStartedElapsed = 0L
    internal var listeningFadeMaxMs = 0L

    /** A user seek to the end must not turn the next end event into a completed play. */
    internal var listeningSeekedToEnd = false

    /** A Mood Radio seed that fails to load must not turn into a playback station. */
    internal var moodRadioStartInFlight = false
    /** Only automatic queue advances use D-PLAY-25's skip-after-load-failure policy. */

    /** Tracks already failed during this skip pass, so a broken queue cannot loop forever. */
    internal val failedSkipTrackIds = mutableSetOf<String>()
    internal var normalizationSettings = NormalizationSettings()
    internal var equalizerSettings = EqualizerSettings()
    private var preferencesJob: Job? = null
    private var moodRadioJob: Job? = null
    private var playbackPalette: PlaybackArtworkPalette? = null
    internal var moodRadioRefillJob: Job? = null
    internal var moodRadioRevision = 0

    @Volatile internal var libraryRevision = 0
    internal var lastMoodRadioRefill: MoodRadioRefill? = null
    internal var queueMetadataJob: Job? = null
    internal var queueMetadataTicket = 0
    internal val queueMetadataLock = Any()

    /** Set when the queue ends: resuming the retained track is then a new play. */
    internal var currentPlayEnded = false

    internal data class MoodRadioStart(
        val seedId: String,
        val tracks: List<MoodRadioTrack>,
        val request: Int,
        val libraryRevision: Int,
        val analysisEpoch: Int,
    )

    internal data class MoodRadioRefill(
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

        suspend fun similarTracks(
            seedId: String,
            excluding: List<String>,
        ): List<MoodRadioTrack>

        /** Runs under the command lock, just before a refill is committed. */
        suspend fun beforeRefillCommit() {}
    }

    internal val realMoodRadioBackend: MoodRadioBackend by lazy {
        object : MoodRadioBackend {
            override suspend fun analysisEnabled(): Boolean = localAnalysis.analysisEnabled()

            override suspend fun seedExists(trackId: String): Boolean = localLibrary.playbackTracks(listOf(trackId)).isNotEmpty()

            override suspend fun similarTracks(
                seedId: String,
                excluding: List<String>,
            ): List<MoodRadioTrack> {
                val ids = localAnalysis.similarTrackIDs(seedId, excluding, MoodRadioCandidateLimit)
                if (ids.isEmpty()) return emptyList()
                // Hydrate only the ranked IDs. Loading the whole library here
                // made every refill scale with library size.
                val tracks = localLibrary.moodRadioTracks(ids).associateBy { it.id }
                return ids.mapNotNull(tracks::get)
            }
        }
    }

    internal fun libraryRevisionForTest(): Int = libraryRevision

    internal var resumeOnFocusGain = false
    internal var isDucked = false
    internal var volume = 1f
    internal var muted = false
    internal var preventSleep = false
    internal var wakeLock: PowerManager.WakeLock? = null
    internal val foreground =
        PlaybackForeground(
            startPlaceholder = { showStartupForeground() },
            stopForeground = { stopForeground(STOP_FOREGROUND_REMOVE) },
        )

    @Volatile internal var latestStartId = 0
    internal lateinit var audioManager: AudioManager
    internal lateinit var mediaSession: MediaSession
    internal lateinit var focusRequest: AudioFocusRequest
    internal val noisyAudioReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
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
        sessionWriter =
            ConflatedWriter(
                scope = scope,
                save = { sessionStore.save(it) },
                onError = { Log.w(PlaybackLogTag, "Unable to save playback session", it) },
            )
        scope.launch {
            try {
                combine(state.map { it.trackIdOrNull() }, lyricsPlay, ::Pair)
                    .distinctUntilChanged()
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
        playbackNormalization =
            PlaybackNormalization(
                repository = { LocalAnalysisRepository((application as SistrumApplication).storage.database) },
                disable = { normalizationPreferences.disable() },
                resolve = { AndroidPlaybackRuntime.controller().resolve(it) },
            )
        playbackDeckGains =
            PlaybackDeckGains(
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
        playbackPalette =
            (application as? LibraryRuntimeHost)?.libraryRuntime?.let { runtime ->
                PlaybackArtworkPalette(state, runtime.palettePublisher, scope)
            }
        var seenAnalysisOff = analysisOffEpoch()
        moodRadioJob =
            scope.launch {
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
        preferencesJob =
            scope.launch {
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
        wakeLock =
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sistrum:Playback")
                .apply { setReferenceCounted(false) }
        registerNoisyAudioReceiver()
        focusRequest =
            AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                ).setOnAudioFocusChangeListener { change ->
                    when (audioFocusChangeAction(change)) {
                        AudioFocusChangeAction.Pause -> dispatch(ActionPause)
                        AudioFocusChangeAction.PauseAndResumeOnGain -> dispatch(ActionPauseForTransientFocusLoss)
                        AudioFocusChangeAction.Duck -> dispatch(ActionDuck)
                        AudioFocusChangeAction.Restore -> dispatch(ActionRestoreFocus)
                        AudioFocusChangeAction.Ignore -> Unit
                    }
                }.build()
        mediaSession =
            MediaSession(this, "SistrumPlayback").apply {
                setCallback(
                    object : MediaSession.Callback() {
                        override fun onPlay() {
                            dispatch(ActionResume)
                        }

                        override fun onPause() {
                            dispatch(ActionPause)
                        }

                        override fun onSkipToNext() {
                            dispatch(ActionNext)
                        }

                        override fun onSkipToPrevious() {
                            dispatch(ActionPrevious)
                        }

                        override fun onSkipToQueueItem(id: Long) {
                            queue
                                .snapshot()
                                .activeTrackIds
                                .getOrNull(id.toInt())
                                ?.let { dispatch(ActionSelect, trackIds = listOf(it)) }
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

                        override fun onStop() {
                            dispatch(ActionStop)
                        }
                    },
                )
                setPlaybackToLocal(
                    AudioAttributes
                        .Builder()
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
        restoreJob =
            scope.launch {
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
                            val positionMs =
                                if (session.trackId == null || session.trackId == queue.snapshot().currentTrackId) {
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
                            is PlaybackLibraryEvent.TracksDeleted -> {
                                reconcileWithLibrary(event.trackIds)
                            }

                            is PlaybackLibraryEvent.FavoriteChanged -> {
                                syncFavorite(event.trackId, event.isFavorite)
                            }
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

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        // An earlier command that is finishing cannot release the placeholder
        // between its promotion and this command being counted.
        foreground.admitting {
            latestStartId = startId
            if (needsForegroundPlaceholder(action, intent)) foreground.showPlaceholder()
            when (action) {
                ActionPlay, ActionShuffle -> {
                    dispatch(
                        action = action,
                        trackIds = intent.getStringArrayExtra(TrackIdsExtra).orEmpty().toList(),
                        startIndex = intent.getIntExtra(StartIndexExtra, 0),
                    )
                }

                ActionSeek -> {
                    dispatch(
                        ActionSeek,
                        positionMs = intent.getLongExtra(PositionMsExtra, 0L),
                        trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)),
                    )
                }

                ActionSeekBy -> {
                    dispatch(ActionSeekBy, positionMs = intent.getLongExtra(PositionMsExtra, 0L))
                }

                // Relative commands stay relative until the command lock has
                // passed restore, so pending presses cancel instead of
                // resolving to the same action twice.
                ActionTogglePlayPause -> {
                    dispatch(ActionTogglePlayPause)
                }

                ActionToggleFavorite -> {
                    dispatch(
                        ActionToggleFavorite,
                        trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)),
                    )
                }

                ActionRefreshLyrics -> {
                    dispatch(
                        ActionRefreshLyrics,
                        trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)),
                    )
                }

                ActionSetShuffle -> {
                    dispatch(ActionSetShuffle, enabled = intent.getBooleanExtra(EnabledExtra, false))
                }

                ActionSetRepeat -> {
                    dispatch(
                        ActionSetRepeat,
                        repeat =
                            intent.getStringExtra(RepeatModeExtra)?.let { value ->
                                runCatching { RepeatMode.valueOf(value) }.getOrNull()
                            },
                    )
                }

                ActionSetCrossfade -> {
                    scope.launch {
                        playbackPreferences.setCrossfadeSeconds(
                            intent.getIntExtra(CrossfadeSecondsExtra, CrossfadeDisabledSeconds),
                        )
                    }
                }

                ActionPlayNext, ActionAppend, ActionReorder -> {
                    dispatch(
                        action = action,
                        trackIds = intent.getStringArrayExtra(TrackIdsExtra).orEmpty().toList(),
                    )
                }

                ActionStartMoodRadio -> {
                    dispatch(ActionStartMoodRadio, trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)))
                }

                ActionSelect -> {
                    dispatch(ActionSelect, trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)))
                }

                ActionRemove -> {
                    dispatch(ActionRemove, trackIds = listOfNotNull(intent.getStringExtra(TrackIdExtra)))
                }

                ActionSetVolume -> {
                    dispatch(
                        ActionSetVolume,
                        volume = intent.getFloatExtra(VolumeExtra, 1f),
                    )
                }

                ActionSetMuted -> {
                    dispatch(ActionSetMuted, enabled = intent.getBooleanExtra(EnabledExtra, false))
                }

                ActionPlayAlbum -> {
                    dispatch(
                        ActionPlayAlbum,
                        trackIds = listOfNotNull(intent.getStringExtra(AlbumIdExtra)),
                        enabled = intent.getBooleanExtra(ShuffledExtra, false),
                        selectedTrackId = intent.getStringExtra(TrackIdExtra),
                    )
                }

                ActionPlayCollection -> {
                    dispatch(
                        ActionPlayCollection,
                        trackIds = listOfNotNull(intent.getStringExtra(CollectionIdExtra)),
                        collectionKind = intent.getStringExtra(CollectionKindExtra),
                        selectedTrackId = intent.getStringExtra(TrackIdExtra),
                    )
                }

                else -> {
                    dispatch(action)
                }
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
        val saved =
            if (storageReady() && restored.isCompleted) {
                runCatching { teardownSession() }.getOrNull()
            } else {
                null
            }
        scope.cancel()
        destroyCleanupJob =
            app.launchPlaybackCleanup {
                try {
                    finishListeningCrossfade()
                    enqueueListening(
                        listeningTracker?.finish(ListeningEndReason.STOPPED, System.currentTimeMillis(), SystemClock.elapsedRealtime()),
                    )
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

    private suspend fun pollAudio() {
        consumeNativeTransition()
        refreshPlaybackPosition()
        val playing = state.value as? PlaybackState.Playing
        if (playing != null) {
            enqueueListening(
                listeningTracker?.tick(
                    playing.item.trackId,
                    playing.positionMs,
                    !listeningSeekedToEnd,
                    System.currentTimeMillis(),
                    SystemClock.elapsedRealtime(),
                ),
            )
        }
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
        pollDelayMs =
            playbackPollDelayMs(
                crossfadeSeconds = crossfadeSeconds.value,
                positionMs = output?.positionMs() ?: currentPlaying?.positionMs ?: 0L,
                durationMs = currentPlaying?.durationMs ?: 0L,
                preloadedNextReady = preloadedItem != null && output?.hasPreloaded() == true,
                fadeActive = output?.isCrossfading() == true || listeningFadeOutgoing != null,
            )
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

    override suspend fun finishMetadataEdit(
        trackId: String,
        session: Any,
    ) = commandMutex.withLock {
        if ((session as? MetadataSession)?.trackId != trackId || metadataEditTrackId != trackId) return@withLock
        metadataEditTrackId = null
        releaseHeld()
    }

    /** A database retry keeps the file and decoder; only the displayed item and lyrics refresh. */
    override suspend fun refreshMetadataEdit(trackId: String) =
        commandMutex.withLock {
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

                else -> {
                    return@withLock
                }
            }
            val mediaState =
                if (current is PlaybackState.Playing) {
                    AndroidMediaPlaybackState.STATE_PLAYING
                } else {
                    AndroidMediaPlaybackState.STATE_PAUSED
                }
            publishNowPlaying(item, mediaState, positionMs, durationMs)
            updateNotification()
            reloadCurrentLyrics()
        }

    /** Host-test seam: proves the replaced file was reopened, not just republished in state. */

    /** Desktop reloads the current track's lyrics after a successful tag edit. */
    internal fun reloadCurrentLyrics(force: Boolean = false) {
        if (force) lyricsForceRefresh.set(true)
        lyricsPlay.value++
    }

    internal fun hasOpenDecoderForTest(): Boolean = decoder != null

    internal fun decoderForTest(): FfmpegDecoder? = decoder

    internal fun decoderPositionForTest(): Long? = decoder?.positionMs()

    internal fun preloadedTrackIdForTest(): String? = preloadedItem?.trackId

    internal fun isCrossfadingForTest(): Boolean = decoder?.isCrossfading() == true || listeningFadeOutgoing != null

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
        internal const val ActionPauseForTransientFocusLoss = "com.amwolfstein.sistrum.player.PAUSE_FOR_TRANSIENT_FOCUS_LOSS"
        internal const val ActionDuck = "com.amwolfstein.sistrum.player.DUCK"
        internal const val ActionRestoreFocus = "com.amwolfstein.sistrum.player.RESTORE_FOCUS"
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
        internal const val PreviousRestartThresholdMs = 3_000L
        internal const val ChannelId = "playback"
        internal const val LegacyTrackAdvanceChannelId = "track-advance"
        internal const val TrackAdvanceSilentChannelId = "track-advance-silent"
        internal const val NotificationId = 2002
        internal const val NowPlayingArtworkSizePx = 512

        /** Commands that add to or replace the queue. */
        internal val QueueFillingActions =
            setOf(
                ActionPlay,
                ActionShuffle,
                ActionPlayAlbum,
                ActionPlayCollection,
                ActionShuffleLibrary,
                ActionPlayNext,
                ActionAppend,
                ActionStartMoodRadio,
            )
        internal val PreloadResyncActions =
            setOf(
                ActionSetShuffle,
                ActionSetRepeat,
                ActionPlayNext,
                ActionAppend,
                ActionRemove,
                ActionReorder,
                ActionStartMoodRadio,
                ActionToggleShuffle,
                ActionCycleRepeat,
            )
        internal val MoodRadioStoppingActions =
            setOf(
                ActionPlay,
                ActionShuffle,
                ActionStop,
                ActionClearQueue,
                ActionPlayAlbum,
                ActionPlayCollection,
                ActionShuffleLibrary,
            )

        /**
         * UI edits that run from a foreground Activity and never open playback,
         * so they use `startService` and do not need a foreground placeholder.
         * The same actions from the widget/notification carry [RemoteExtra].
         */
        internal val BackgroundPreferenceActions =
            setOf(
                ActionPause,
                ActionStop,
                ActionClearQueue,
                ActionSetShuffle,
                ActionSetRepeat,
                ActionSetVolume,
                ActionSetMuted,
                ActionPlayNext,
                ActionAppend,
                ActionReorder,
                ActionToggleShuffle,
                ActionCycleRepeat,
                ActionToggleMute,
                ActionToggleFavorite,
                ActionSeek,
            )

        /** Every action that may be sent to the service through `startForegroundService`. */
        internal val ForegroundCommandActions =
            setOf(
                ActionPlay,
                ActionShuffle,
                ActionPause,
                ActionResume,
                ActionStop,
                ActionClearQueue,
                ActionNext,
                ActionPrevious,
                ActionSeek,
                ActionSetShuffle,
                ActionSetRepeat,
                ActionPlayNext,
                ActionAppend,
                ActionSelect,
                ActionRemove,
                ActionReorder,
                ActionStartMoodRadio,
                ActionSetVolume,
                ActionSetMuted,
                ActionPlayAlbum,
                ActionPlayCollection,
                ActionShuffleLibrary,
                ActionToggleMute,
                ActionTogglePlayPause,
                ActionToggleShuffle,
                ActionCycleRepeat,
                ActionToggleFavorite,
                ActionSeekBy,
            )
        internal val nowPlayingArtworkCache = LruCache<String, Bitmap>(20)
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
        internal var nextArtworkCrossfadeId = 0L
        internal const val ActionSetCrossfade = "com.amwolfstein.sistrum.player.SET_CROSSFADE"
        internal const val CrossfadeSecondsExtra = "crossfade_seconds"

        internal fun intent(
            context: Context,
            action: String,
        ) = Intent(context, PlaybackService::class.java).setAction(action)

        // Loads run on background threads while a selection comes from the UI, so checking who
        // owns the lyric state and writing it must be one step.
        internal val lyricsLock = Any()

        /** A load publishes only while nothing newer has taken over the current track. */
        internal fun publishLoadedLyrics(
            generation: Int,
            loaded: PlaybackLyricsState,
        ): Boolean =
            synchronized(lyricsLock) {
                val owned = lyricsGeneration.get() == generation && state.value.trackIdOrNull() == loaded.trackId
                if (owned) lyricsState.value = loaded
                owned
            }

        private fun clearLyrics() =
            synchronized(lyricsLock) {
                lyricsGeneration.incrementAndGet()
                lyricsState.value = PlaybackLyricsState()
            }

        /** Desktop `selectLyrics` drops an older fetch: a stale generation neither saves nor publishes. */
        internal fun beginSelectedLyrics(trackId: String): Unit =
            synchronized(lyricsLock) {
                if (state.value.trackIdOrNull() == trackId) lyricsGeneration.incrementAndGet()
            }

        /** A failed selection must end the cancelled load instead of leaving the panel loading. */
        internal fun finishSelectedLyricsFailure(trackId: String): Unit =
            synchronized(lyricsLock) {
                if (state.value.trackIdOrNull() != trackId) return
                val previous = lyricsState.value.takeIf { it.trackId == trackId }?.lyric
                lyricsState.value = PlaybackLyricsState(trackId, previous, failed = true)
            }

        /** Desktop `selectLyrics` publishes the saved result immediately for the current track. */
        internal fun publishSelectedLyrics(
            trackId: String,
            lyric: Lyric,
        ): Unit =
            synchronized(lyricsLock) {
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
