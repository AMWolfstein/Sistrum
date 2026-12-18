package com.amwolfstein.sistrum.parity.storage

import kotlinx.coroutines.CompletableDeferred
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.LibraryBootstrap
import com.amwolfstein.sistrum.library.storage.LibraryStorage

/**
 * Production application with one controllable step: the database open can be
 * held in the Loading state so activity and service entry points see the same
 * startup window a slow migration produces on a phone. The store itself is the
 * production app-scoped instance and is available immediately.
 */
internal class StartupGateApplication : SistrumApplication() {
    private val gate = CompletableDeferred<Unit>()

    override val bootstrap: LibraryBootstrap by lazy {
        LibraryBootstrap(GatedStorage(storage, gate), repository = libraryRepository)
    }

    /** Stands in for journal recovery, to hold back one file's decoder. */
    var recoveryGate: suspend (String) -> Unit = {}

    var pendingRecovery: (String) -> Boolean = { false }

    override fun needsRecovery(path: String): Boolean = pendingRecovery(path)

    override suspend fun awaitRecovery(path: String) = recoveryGate(path)

    fun releaseStartup() {
        gate.complete(Unit)
    }
}

private class GatedStorage(
    private val delegate: SistrumStorage,
    private val gate: CompletableDeferred<Unit>,
) : LibraryStorage by delegate {
    override suspend fun start() {
        gate.await()
        delegate.start()
    }
}
