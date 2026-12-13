package me.misa198.airmedy.lastfm

import android.net.Uri
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.misa198.airmedy.AirmedyApplication
import me.misa198.airmedy.BuildConfig
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.sync.AndroidSyncRuntime

internal object AndroidLastFmRuntime {
    private var service: LastFmService? = null

    fun initialize(application: AirmedyApplication): LastFmService =
        service ?: synchronized(this) {
            service ?: LastFmService(
                api = LastFmHttpApi(
                    LastFmCredentials(
                        apiKey = BuildConfig.LASTFM_API_KEY,
                        apiSecret = BuildConfig.LASTFM_API_SECRET,
                    ),
                ),
                store = KeystoreLastFmSessionStore(application),
                resolveTrack = LastFmCatalog(
                    LocalLibraryRepository(application.storage.database),
                    AndroidSyncRuntime.syncStore(),
                )::resolve,
                avatarDownloader = HttpLastFmAvatarDownloader(application),
            ).also { service = it }
        }
}

/**
 * Last.fm account lifecycle and submissions. Playback thresholds arrive from
 * [reportPlayback], favorite flips from [favoriteChanged]. Both enqueue and
 * return immediately; one worker resolves and posts in FIFO order, so network
 * latency never reaches playback or listening-history writes.
 */
class LastFmService internal constructor(
    private val api: LastFmApi,
    private val store: LastFmSessionStore,
    private val resolveTrack: suspend (String) -> LastFmTrack?,
    private val avatarDownloader: LastFmAvatarDownloader? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1_000 },
) {
    private sealed interface Submission {
        val trackId: String
        val accountKey: String?
        data class NowPlaying(override val trackId: String, val durationSeconds: Int, override val accountKey: String?) : Submission
        data class Scrobble(override val trackId: String, val startedAtSeconds: Long, val durationSeconds: Int, override val accountKey: String?) : Submission
        data class Loved(override val trackId: String, val loved: Boolean, override val accountKey: String?) : Submission
    }

    private val queue = Channel<Submission>(QueueSize, BufferOverflow.DROP_LATEST)
    private val loaded = CompletableDeferred<Unit>()
    private val tracker = LastFmScrobbleTracker()
    private val _status = MutableStateFlow(LastFmStatus(working = true, configured = api.isConfigured))
    val status: StateFlow<LastFmStatus> = _status.asStateFlow()

    @Volatile private var session: LastFmSession? = null
    @Volatile private var pendingAuthorization = false
    @Volatile private var closed = false
    private var playbackStartedAtSeconds = 0L
    private var playEnded = false
    private var worker: Job? = null
    private var avatarJob: Job? = null
    private var completionJob: Job? = null
    private val lifecycleMutex = Mutex()

    init {
        scope.launch {
            try {
                val saved = store.load()
                if (saved != null) {
                    val avatar = runCatching { store.avatarPath() }.getOrNull()
                    session = saved
                    _status.value = LastFmStatus(
                        connected = true,
                        username = saved.username,
                        working = false,
                        configured = api.isConfigured,
                        avatarPath = avatar,
                    )
                    refreshAvatar(saved.username)
                } else {
                    session = null
                    _status.value = LastFmStatus(working = false, configured = api.isConfigured)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                session = null
                _status.value = LastFmStatus(working = false, configured = api.isConfigured, failed = true)
            } finally {
                loaded.complete(Unit)
            }
        }
        startWorker()
    }

    private fun startWorker() {
        if (closed || worker != null) return
        worker = scope.launch {
            loaded.await()
            for (submission in queue) {
                if (closed) break
                submit(submission)
            }
        }
    }

    /** Returns the browser URL and accepts one callback from this process. */
    fun authorizationUrl(): String? {
        if (closed || _status.value.connected || _status.value.working) return null
        if (!api.isConfigured) {
            _status.value = _status.value.copy(failed = true, configured = false)
            return null
        }
        val url = api.authorizationUrl(LastFmWire.Callback) ?: return null
        pendingAuthorization = true
        _status.value = _status.value.copy(failed = false)
        return url
    }

    /** Starts the token exchange on the service scope, never on the caller/UI thread. */
    fun completeAuthorization(uri: Uri) {
        val route = isLastFmAuthRoute(uri.scheme, uri.host, uri.path)
        if (!route) return
        val token = uri.getQueryParameter("token")
        if (completionJob?.isActive == true) return
        completionJob = scope.launch {
            try {
                lifecycleMutex.withLock { exchangeToken(uri, token) }
            } catch (cancelled: CancellationException) {
                if (!closed) {
                    session = null
                    _status.value = LastFmStatus(working = false, configured = api.isConfigured)
                }
            } catch (_: Throwable) {
                session = null
                pendingAuthorization = false
                _status.value = LastFmStatus(working = false, configured = api.isConfigured, failed = true)
            } finally {
                if (_status.value.working) _status.value = _status.value.copy(working = false)
                completionJob = null
            }
        }
    }

    private suspend fun exchangeToken(uri: Uri, token: String?) {
        loaded.await()
        if (!pendingAuthorization) return
        if (!isLastFmAuthCallback(uri.scheme, uri.host, uri.path, token)) {
            pendingAuthorization = false
            _status.value = _status.value.copy(working = false, failed = true)
            return
        }
        pendingAuthorization = false
        _status.value = _status.value.copy(working = true, failed = false)
        val value = api.session(token.orEmpty())
        store.save(value)
        session = value
        _status.value = LastFmStatus(
            connected = true,
            username = value.username,
            working = false,
            configured = api.isConfigured,
        )
        refreshAvatar(value.username)
    }

    /** Service-scoped disconnect, so leaving the settings screen cannot cancel it. */
    fun requestDisconnect() {
        scope.launch { disconnect() }
    }

    suspend fun disconnect() {
        lifecycleMutex.withLock {
            loaded.await()
            // Only a connected account can be disconnected, so a repeated press
            // never drops an authorization started after the first one.
            if (session == null) return@withLock
            _status.value = _status.value.copy(working = true, failed = false)
            pendingAuthorization = false
            completionJob?.cancel()
            completionJob = null
            avatarJob?.cancel()
            avatarJob = null
            worker?.cancel()
            worker = null
            while (queue.tryReceive().isSuccess) Unit
            var deleteFailed = false
            try {
                store.delete()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                deleteFailed = true
            }
            if (!deleteFailed) {
                try {
                    store.setAvatarPath(null)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                }
                session = null
                _status.value = LastFmStatus(working = false, configured = api.isConfigured)
            } else {
                // The stored session is still what the next launch will load.
                _status.value = _status.value.copy(working = false, failed = true)
            }
            startWorker()
        }
    }

    /**
     * As on desktop, a play counts only from a real start (under two seconds) or
     * an explicit seek; a saved position alone never does. A reload of the same
     * play (output recovery, resume) keeps its flags and start time.
     */
    fun startPlayback(
        trackId: String,
        positionMs: Long = 0L,
        confirmedStart: Boolean = positionMs < ConfirmedStartMs,
        newAttempt: Boolean = true,
    ) {
        if (!newAttempt && !playEnded && tracker.currentTrackId == trackId) return
        playEnded = false
        tracker.start(trackId, confirmedStart)
        playbackStartedAtSeconds = nowSeconds() - positionMs / 1_000
    }

    /** The play is over even if its track stays selected; playing it again is a new play. */
    fun endPlayback() {
        playEnded = true
    }

    fun seek(positionMs: Long) {
        tracker.confirmStart()
        playbackStartedAtSeconds = nowSeconds() - positionMs / 1_000
    }

    fun reportPlayback(track: LastFmTrack, positionMs: Long, durationMs: Long) {
        // A seek to the end must not be reported as a natural play.
        if (durationMs > 0L && positionMs >= durationMs - 1L) return
        val durationSeconds = (durationMs / 1_000).toInt()
        val startedAt = playbackStartedAtSeconds
        tracker.update(track.id, positionMs, durationMs, playing = true).forEach { event ->
            when (event) {
                LastFmPlaybackEvent.NowPlaying ->
                    enqueue { account -> Submission.NowPlaying(track.id, durationSeconds, account) }
                LastFmPlaybackEvent.Scrobble ->
                    enqueue { account -> Submission.Scrobble(track.id, startedAt, durationSeconds, account) }
            }
        }
    }

    /** Explicit favorite flips send love/unlove through the same FIFO. */
    fun favoriteChanged(trackId: String, loved: Boolean) {
        enqueue { account -> Submission.Loved(trackId, loved, account) }
    }

    suspend fun setLoved(trackId: String, loved: Boolean) {
        loaded.await()
        enqueue { account -> Submission.Loved(trackId, loved, account) }
    }

    fun shutdown() {
        closed = true
        completionJob?.cancel()
        queue.close()
        worker?.cancel()
        avatarJob?.cancel()
    }

    private fun enqueue(build: (String?) -> Submission) {
        if (closed) return
        // One read each: a disconnect between two reads must not untag the item.
        val loadedNow = loaded.isCompleted
        val current = session
        val account = when {
            current != null -> current.key
            !loadedNow -> null
            else -> return
        }
        queue.trySend(build(account))
    }

    private suspend fun submit(submission: Submission) {
        val current = session ?: return
        if (submission.accountKey != null && submission.accountKey != current.key) return
        val track = try {
            resolveTrack(submission.trackId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        } ?: return
        if (track.artist.isBlank() || track.title.isBlank()) return
        val detailed = when (submission) {
            is Submission.NowPlaying -> track.copy(duration = submission.durationSeconds)
            is Submission.Scrobble -> track.copy(duration = submission.durationSeconds)
            is Submission.Loved -> track
        }
        try {
            when (submission) {
                is Submission.NowPlaying -> api.updateNowPlaying(detailed, current)
                is Submission.Scrobble -> api.scrobble(detailed, submission.startedAtSeconds, current)
                is Submission.Loved -> api.setLoved(submission.loved, detailed, current)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Last.fm failures never affect playback or history.
        }
    }

    private fun refreshAvatar(username: String) {
        val downloader = avatarDownloader ?: return
        avatarJob?.cancel()
        avatarJob = scope.launch {
            // The avatar is cosmetic: a failed lookup, download or save keeps the default badge.
            try {
                val url = api.avatarUrl(username) ?: return@launch
                val path = downloader.download(url) ?: return@launch
                if (closed || session?.username != username) {
                    File(path).delete()
                    return@launch
                }
                store.setAvatarPath(path)
                _status.value = _status.value.copy(avatarPath = path)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    private companion object {
        const val QueueSize = 64
        const val ConfirmedStartMs = 2_000L
    }
}
