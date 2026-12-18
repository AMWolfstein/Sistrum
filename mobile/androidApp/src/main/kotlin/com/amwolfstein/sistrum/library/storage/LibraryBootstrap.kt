package com.amwolfstein.sistrum.library.storage

import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal sealed interface BootstrapStatus {
    data object Loading : BootstrapStatus

    data object Ready : BootstrapStatus

    data class Failed(
        val message: String,
    ) : BootstrapStatus
}

/**
 * One object graph rooted at the database. Later services are added to this
 * graph by their owning tasks; nothing here is constructed per screen.
 */
internal data class LibraryGraph(
    val storage: LibraryStorage,
    val database: SistrumDatabase,
    val library: LocalLibraryRepository,
)

/**
 * Constructed synchronously; [start] and [retry] open the one storage instance
 * on an application-owned scope and publish Ready only when the database is
 * usable. A cancelled attempt still publishes a terminal failure state before
 * it returns. [retry] runs on the same owner and reopens the same instance.
 */
internal class LibraryBootstrap(
    private val storage: LibraryStorage,
    private val onReady: suspend (LibraryGraph) -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val repository: LocalLibraryRepository? = null,
) {
    private val _status = MutableStateFlow<BootstrapStatus>(BootstrapStatus.Loading)
    private val startMutex = Mutex()

    val status: StateFlow<BootstrapStatus> = _status.asStateFlow()

    var graph: LibraryGraph? = null
        private set

    fun start(): Job = launchStart(force = false)

    fun retry(): Job = launchStart(force = true)

    private fun launchStart(force: Boolean): Job =
        scope.launch {
            startMutex.withLock {
                if (!force && _status.value is BootstrapStatus.Ready) return@withLock
                if (force) graph = null
                _status.value = BootstrapStatus.Loading
                try {
                    storage.start()
                    when (val storageStatus = storage.status.value) {
                        is StorageStatus.Failed -> {
                            graph = null
                            _status.value = BootstrapStatus.Failed(storageStatus.message)
                        }

                        StorageStatus.Loading, StorageStatus.Ready -> {
                            val database = storage.database
                            graph =
                                LibraryGraph(
                                    storage = storage,
                                    database = database,
                                    library = repository ?: LocalLibraryRepository(database),
                                )
                            // Runtimes that need the database are constructed before
                            // Ready is published, so no UI or service can observe a
                            // half-built graph.
                            onReady(graph!!)
                            _status.value = BootstrapStatus.Ready
                        }
                    }
                } catch (cancelled: CancellationException) {
                    graph = null
                    _status.value = BootstrapStatus.Failed("Storage startup was cancelled")
                    throw cancelled
                } catch (failure: Throwable) {
                    graph = null
                    _status.value =
                        BootstrapStatus.Failed(
                            failure.message?.takeIf { it.isNotBlank() } ?: "Storage could not start",
                        )
                }
            }
        }

    fun close() {
        scope.cancel()
    }
}
