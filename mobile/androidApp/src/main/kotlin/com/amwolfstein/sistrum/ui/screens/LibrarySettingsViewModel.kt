package com.amwolfstein.sistrum.ui.screens

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.scan.AndroidLibraryRuntime
import com.amwolfstein.sistrum.library.scan.LibraryIssue
import com.amwolfstein.sistrum.library.scan.LibraryPhase
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Desktop Optimize Search rebuilds the local folded index. The settings entry
 * unlocks once folders exist; [LibrarySettingsViewModel.optimizeSearch] calls
 * the same LibraryService path the desktop button uses.
 */
internal const val LibrarySearchIndexingAvailable = true

/** A confirmed picker result that has not reached `LibraryService.restoreAccess` yet. */
private data class PendingRelink(
    val folder: WatchedFolder,
    val locator: String,
)

private const val PendingRelinkFolderID = "pending_relink_folder_id"
private const val PendingRelinkFolderPath = "pending_relink_folder_path"
private const val PendingRelinkLocator = "pending_relink_locator"

/**
 * State for the library settings page. [pending] covers the brief gap between a
 * user command and the service's own busy snapshot, so controls cannot submit
 * the same mutation twice.
 */
internal data class LibrarySettingsUiState(
    val isLoaded: Boolean = false,
    val folders: List<WatchedFolder> = emptyList(),
    val settings: LibrarySettings = LibrarySettings(),
    val pendingResync: Boolean = false,
    val pending: Boolean = false,
    val pendingSettingsSave: Boolean = false,
    val snapshotBusy: Boolean = false,
    val background: Boolean = false,
    val phase: LibraryPhase = LibraryPhase.Idle,
    val current: Int = 0,
    val total: Int = 0,
    val path: String = "",
    val failed: Int = 0,
    val issues: List<LibraryIssue> = emptyList(),
    val error: String? = null,
) {
    val busy: Boolean get() = pending || snapshotBusy

    /** Every mutating control locks while any command or scan is running. */
    val controlsLocked: Boolean get() = busy

    /** T013 owns the local search index; without folders there is nothing to rebuild. */
    val optimizeSearchAvailable: Boolean get() = LibrarySearchIndexingAvailable && folders.isNotEmpty()

    private val settingsReservation: Boolean
        get() = snapshotBusy && !background && phase == LibraryPhase.Idle

    private val savingSettings: Boolean
        get() =
            if (pending) {
                pendingSettingsSave && (settingsReservation || !snapshotBusy)
            } else {
                settingsReservation
            }

    /** Library work that visibly blocks the page. A settings save only locks input briefly. */
    val locked: Boolean get() = busy && !savingSettings

    val showsProgress: Boolean get() = busy && !savingSettings && !background && phase != LibraryPhase.Idle
}

internal class LibrarySettingsViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {
    private val runtime: AndroidLibraryRuntime? = (application as? LibraryRuntimeHost)?.libraryRuntime
    private val _uiState = MutableStateFlow(LibrarySettingsUiState())
    val uiState: StateFlow<LibrarySettingsUiState> = _uiState.asStateFlow()

    private val commandRunning = AtomicBoolean(false)
    private var command: Job? = null
    private var service: LibraryService? = null
    private var pendingRelink: PendingRelink? = savedStateHandle.restoredPendingRelink()
    private var relinkRetry: Job? = null

    init {
        viewModelScope.launch {
            val loaded =
                runtime?.awaitService() ?: run {
                    _uiState.update { it.copy(isLoaded = true, error = "The library is still starting") }
                    return@launch
                }
            service = loaded
            flushPendingRelink()
            loaded.updates().collect { snapshot -> publish(snapshot) }
        }
    }

    fun addFolder(locator: String) = perform { it.addFolder(locator) }

    fun removeFolder(folder: WatchedFolder) = perform { it.removeFolder(folder) }

    /**
     * A confirmed picker result is never dropped. The target and URI stay in
     * [SavedStateHandle] until the service can take `restoreAccess`; a scan that
     * becomes busy in the meantime only delays it. The same saved values let a
     * recreated process finish the relink after process death.
     */
    fun restoreAccess(
        folder: WatchedFolder,
        locator: String,
    ) {
        pendingRelink = PendingRelink(folder, locator)
        savedStateHandle[PendingRelinkFolderID] = folder.id
        savedStateHandle[PendingRelinkFolderPath] = folder.path
        savedStateHandle[PendingRelinkLocator] = locator
        flushPendingRelink()
    }

    fun sync() = perform { it.sync() }

    /**
     * Desktop action: rebuild the local search index with foreground progress.
     * The service ignores the request while another library run owns the lock.
     */
    fun optimizeSearch() {
        if (!_uiState.value.optimizeSearchAvailable) return
        perform { it.optimizeSearch() }
    }

    fun cancel() {
        service?.cancel()
    }

    fun saveSettings(settings: LibrarySettings) = perform(settingsSave = true) { it.saveSettings(settings) }

    fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    private fun perform(
        settingsSave: Boolean = false,
        operation: suspend (LibraryService) -> Unit,
    ): Boolean {
        val loaded =
            service ?: run {
                _uiState.update { it.copy(error = "The library is still starting") }
                return false
            }
        if (_uiState.value.busy || !commandRunning.compareAndSet(false, true)) return false
        _uiState.update { it.copy(pending = true, pendingSettingsSave = settingsSave, error = null) }
        command =
            viewModelScope.launch {
                try {
                    operation(loaded)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    _uiState.update { it.copy(error = errorMessage(error)) }
                } finally {
                    commandRunning.set(false)
                    _uiState.update { it.copy(pending = false, pendingSettingsSave = false) }
                    flushPendingRelink()
                }
            }
        return true
    }

    /**
     * Runs as soon as a service and a free command slot exist. A busy scan or
     * another command only postpones it; a genuine failure (for example a
     * folder that no longer matches) clears it and shows the reason.
     */
    private fun flushPendingRelink() {
        val pending = pendingRelink ?: return
        val loaded = service ?: return
        if (_uiState.value.busy || !commandRunning.compareAndSet(false, true)) {
            scheduleRelinkRetry()
            return
        }
        _uiState.update { it.copy(pending = true, pendingSettingsSave = false, error = null) }
        command =
            viewModelScope.launch {
                try {
                    loaded.restoreAccess(pending.folder, pending.locator)
                    clearPendingRelink()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    if (error is LibraryException && error.error == LibraryError.Busy) {
                        // The service became busy after the snapshot we saw. Keep
                        // the selection and try again when that run finishes.
                        scheduleRelinkRetry()
                    } else {
                        clearPendingRelink()
                        _uiState.update { it.copy(error = errorMessage(error)) }
                    }
                } finally {
                    commandRunning.set(false)
                    _uiState.update { it.copy(pending = false, pendingSettingsSave = false) }
                }
            }
    }

    /**
     * A fallback wake-up for the case where Busy came from a run whose snapshot
     * we already saw as idle. The normal path is [publish] seeing busy=false.
     */
    private fun scheduleRelinkRetry() {
        if (pendingRelink == null || relinkRetry?.isActive == true) return
        relinkRetry =
            viewModelScope.launch {
                delay(500)
                flushPendingRelink()
            }
    }

    private fun clearPendingRelink() {
        pendingRelink = null
        savedStateHandle.remove<String>(PendingRelinkFolderID)
        savedStateHandle.remove<String>(PendingRelinkFolderPath)
        savedStateHandle.remove<String>(PendingRelinkLocator)
        relinkRetry?.cancel()
        relinkRetry = null
    }

    private fun errorMessage(error: Throwable): String =
        if (error is LibraryException) {
            getApplication<Application>().getString(error.error.messageRes())
        } else {
            error.message ?: error::class.java.simpleName
        }

    private fun SavedStateHandle.restoredPendingRelink(): PendingRelink? {
        val id = get<String>(PendingRelinkFolderID) ?: return null
        val path = get<String>(PendingRelinkFolderPath) ?: return null
        val locator = get<String>(PendingRelinkLocator) ?: return null
        return PendingRelink(WatchedFolder(id, path), locator)
    }

    private fun publish(snapshot: LibrarySnapshot) {
        _uiState.update {
            it.copy(
                isLoaded = true,
                folders = snapshot.folders,
                settings = snapshot.settings,
                pendingResync = snapshot.pendingResync,
                snapshotBusy = snapshot.busy,
                background = snapshot.background,
                phase = snapshot.phase,
                current = snapshot.current,
                total = snapshot.total,
                path = snapshot.path,
                failed = snapshot.failed,
                issues = snapshot.issues,
            )
        }
        if (!snapshot.busy) flushPendingRelink()
    }

    override fun onCleared() {
        relinkRetry?.cancel()
        command?.cancel()
        super.onCleared()
    }
}
