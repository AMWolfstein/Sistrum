package com.amwolfstein.sistrum.ui.screens

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.library.analysis.AnalysisFailure
import com.amwolfstein.sistrum.library.analysis.AnalysisProgress
import com.amwolfstein.sistrum.library.analysis.AnalysisService
import com.amwolfstein.sistrum.library.analysis.AnalysisSettings
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Desktop `AnalysisSettingsModel` state (pinned e03ae81). */
internal data class AnalysisSettingsUiState(
    val progress: AnalysisProgress = AnalysisProgress(),
    val settings: AnalysisSettings =
        AnalysisSettings(enabled = false, workers = 2, moodVersion = 0, formulaVersion = 0, generation = 0, percentileGeneration = -1),
    val failures: List<AnalysisFailure> = emptyList(),
    val maxWorkers: Int = 1,
    val isLoaded: Boolean = false,
    val workerChoice: Int = 2,
    val error: String? = null,
    val busy: Boolean = false,
    /** Android platform form: the notification Cancel paused the current run. */
    val paused: Boolean = false,
    /** Android D-16 form: battery saver or thermal status holds the pass. */
    val throttled: Boolean = false,
) {
    /** Desktop `done * 100 / total` (integer), 0 when the library is empty. */
    val percent: Int get() = if (progress.libraryTotal > 0) progress.libraryDone * 100 / progress.libraryTotal else 0
}

/**
 * Port of desktop `AnalysisSettingsModel`: [observe] loads max workers,
 * settings, worker choice and failures, then follows progress updates; every
 * command is ignored while another one runs and reloads settings and failures
 * afterwards.
 */
internal class AnalysisSettingsModel(
    private val service: AnalysisService,
    private val scope: CoroutineScope,
    private val errorMessage: (Throwable) -> String = { it.message ?: it::class.java.simpleName },
) {
    private val _state = MutableStateFlow(AnalysisSettingsUiState())
    val state: StateFlow<AnalysisSettingsUiState> = _state.asStateFlow()

    suspend fun observe() {
        val maxWorkers = service.maxWorkers
        val settings = service.currentSettings()
        _state.update {
            it.copy(
                maxWorkers = maxWorkers,
                settings = settings,
                workerChoice = minOf(maxOf(settings.workers, 1), maxWorkers),
                paused = service.isPaused(),
                throttled = service.isThrottled(),
            )
        }
        loadFailures()
        _state.update { it.copy(isLoaded = true) }
        service.updates().collect { update ->
            _state.update { state ->
                state.copy(progress = update, error = update.error ?: state.error)
            }
            _state.update { it.copy(paused = service.isPaused(), throttled = service.isThrottled()) }
            loadFailures()
        }
    }

    fun setEnabled(enabled: Boolean) = command { it.setEnabled(enabled) }

    /** Desktop slider binding; saved by [saveWorkerChoice] on release. */
    fun chooseWorkers(value: Int) {
        _state.update { it.copy(workerChoice = value.coerceIn(1, maxOf(1, it.maxWorkers))) }
    }

    fun saveWorkerChoice() = command { it.setWorkerCount(_state.value.workerChoice) }

    fun retry() = command { it.retryFailures() }

    /** Android platform form for the foreground-service Cancel: resume the paused run. */
    fun resume() = command { it.resume() }

    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    private suspend fun loadFailures() {
        try {
            val failures = service.failures()
            _state.update { it.copy(failures = failures) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _state.update { it.copy(error = errorMessage(error)) }
        }
    }

    private fun command(operation: suspend (AnalysisService) -> Unit): Boolean {
        if (_state.value.busy) return false
        _state.update { it.copy(busy = true) }
        scope.launch {
            try {
                operation(service)
                val settings = service.currentSettings()
                val failures = service.failures()
                _state.update { it.copy(settings = settings, failures = failures, paused = service.isPaused()) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(error = errorMessage(error)) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
        return true
    }
}

internal class AnalysisSettingsViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(AnalysisSettingsUiState())
    val uiState: StateFlow<AnalysisSettingsUiState> = _uiState.asStateFlow()
    private var model: AnalysisSettingsModel? = null

    init {
        viewModelScope.launch {
            val runtime = (application as? LibraryRuntimeHost)?.libraryRuntime
            val service = runtime?.awaitAnalysis() ?: return@launch
            val loaded =
                AnalysisSettingsModel(service, viewModelScope) { error ->
                    if (error is LibraryException) {
                        application.getString(error.error.messageRes())
                    } else {
                        error.message ?: error::class.java.simpleName
                    }
                }
            model = loaded
            launch { loaded.state.collect { _uiState.value = it } }
            loaded.observe()
        }
    }

    fun setEnabled(enabled: Boolean) {
        model?.setEnabled(enabled)
    }

    fun chooseWorkers(value: Int) {
        model?.chooseWorkers(value)
    }

    fun saveWorkerChoice() {
        model?.saveWorkerChoice()
    }

    fun retry() {
        model?.retry()
    }

    fun resume() {
        model?.resume()
    }

    fun dismissError() {
        model?.dismissError()
    }
}
