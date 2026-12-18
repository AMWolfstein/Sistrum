package com.amwolfstein.sistrum.library.listening

import android.content.Context
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/**
 * App-scoped listening authority: one tracker, one ordered writer and one
 * analytics service over the same local database. Recovery starts with the
 * process, so a crash during playback is repaired before the next command.
 */
internal class ListeningRuntime(
    private val context: Context,
    database: SistrumDatabase,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val libraryRepository: LocalLibraryRepository = LocalLibraryRepository(database),
) {
    private val appContext = context.applicationContext
    private val sourceReady = CompletableDeferred<String>()
    private val _sourceDeviceId = MutableStateFlow<String?>(null)
    private var startJob: Job? = null

    val tracker = PlaybackListeningTracker()
    val repository = LocalListeningRepository(database, sourceDeviceId = { sourceReady.await() })
    val recorder =
        ListeningRecorder(
            repository = repository,
            report = { _ -> Log.w(LogTag, "listening_record_failed") },
            scope = scope,
        )
    val analytics =
        AnalyticsService(
            LocalAnalyticsRepository(database, libraryRepository),
        )
    val sourceDeviceId: StateFlow<String?> = _sourceDeviceId.asStateFlow()

    fun start() {
        if (startJob != null) return
        startJob =
            scope.launch {
                val id =
                    try {
                        val preferences = appContext.getSharedPreferences(LocalIdentityPreferences, Context.MODE_PRIVATE)
                        preferences.getString(LocalDeviceIdKey, null)?.takeIf { it.isNotBlank() }
                            ?: UUID.randomUUID().toString().also { newId ->
                                preferences.edit().putString(LocalDeviceIdKey, newId).apply()
                            }
                    } catch (error: Exception) {
                        Log.w(LogTag, "listening_identity_failed", error)
                        FallbackSource
                    }.ifBlank { FallbackSource }
                _sourceDeviceId.value = id
                sourceReady.complete(id)
                recorder.start()
            }
    }

    suspend fun awaitSourceDeviceId(): String = sourceReady.await()

    private companion object {
        const val LogTag = "SistrumListening"
        const val FallbackSource = "mobile"
        const val LocalIdentityPreferences = "sistrum_local_identity"
        const val LocalDeviceIdKey = "device_id"
    }
}
