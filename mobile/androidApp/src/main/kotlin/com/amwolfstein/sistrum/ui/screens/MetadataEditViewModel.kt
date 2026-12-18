package com.amwolfstein.sistrum.ui.screens

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.MetadataEditError
import com.amwolfstein.sistrum.domain.MetadataEditException
import com.amwolfstein.sistrum.domain.MetadataUpdate
import com.amwolfstein.sistrum.library.metadata.ExportTarget
import com.amwolfstein.sistrum.library.metadata.MetadataArtworkValidator
import com.amwolfstein.sistrum.library.metadata.MetadataEditService
import com.amwolfstein.sistrum.library.metadata.MetadataSaveFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class MetadataEditUiError {
    Load,
    InvalidDate,
    InvalidNumber,
    InvalidArtwork,
    Write,
    Refresh,
    Playback,
    Busy,
    Unsupported,
    FileChanged,
    InsufficientSpace,
    RecoveryConflict,
}

internal data class MetadataEditUiState(
    val trackId: String? = null,
    val ready: Boolean = false,
    val loadFailed: Boolean = false,
    val saving: Boolean = false,
    val saved: Boolean = false,
    val draft: MetadataUpdate = MetadataUpdate(),
    val numbers: Map<NumberField, String> = NumberField.entries.associateWith { "0" },
    val originalArtwork: ByteArray? = null,
    val preview: Bitmap? = null,
    val error: MetadataEditUiError? = null,
    val errorDetail: String? = null,
    val exportFailed: Boolean = false,
) {
    enum class NumberField { TrackNumber, TotalTracks, DiscNumber, TotalDiscs, Bpm }

    fun number(field: NumberField): String = numbers[field].orEmpty()
}

internal class MetadataEditViewModel(
    private val service: MetadataEditService,
    private val decodePreview: (ByteArray?, Int) -> Bitmap? = { data, size ->
        data?.let { decodeSampledArtwork(it, size) }
    },
) : ViewModel() {
    internal class Factory(
        private val application: SistrumApplication,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MetadataEditViewModel(application.metadataEdits) as T
    }

    private val _uiState = MutableStateFlow(MetadataEditUiState())
    val uiState: StateFlow<MetadataEditUiState> = _uiState.asStateFlow()
    private var generation = 0
    private var loadJob: Job? = null

    /** The values the user started from; only fields that differ from this are written. */
    private var baseline: MetadataUpdate? = null

    /** Owned here so a recreated Activity can deliver a picker or export result. */
    private var pendingArtworkPick: Int? = null
    private var pendingArtworkExport: ByteArray? = null
    private var pendingOriginalExport: String? = null

    /** Each new artwork choice outdates a slower, older one. */
    private var artworkRequest = 0
    private var originalName: String? = null

    fun reset() {
        generation++
        loadJob?.cancel()
        baseline = null
        pendingArtworkPick = null
        pendingArtworkExport = null
        pendingOriginalExport = null
        _uiState.value = MetadataEditUiState()
    }

    fun load(
        trackId: String,
        @Suppress("UNUSED_PARAMETER") cachedArtworkPath: String? = null,
    ) {
        generation++
        val request = generation
        loadJob?.cancel()
        baseline = null
        pendingArtworkPick = null
        pendingArtworkExport = null
        pendingOriginalExport = null
        _uiState.value = MetadataEditUiState(trackId = trackId)
        originalName = null
        loadJob =
            viewModelScope.launch {
                try {
                    originalName = service.fileName(trackId)
                    val metadata = service.metadataForEditing(trackId)
                    // Read the artwork key from the database, not the stale UI row, so a removed
                    // embedded cover cannot be resurrected from a cached path.
                    val artwork = metadata.artwork ?: service.originalArtwork(trackId)
                    val preview = withContext(Dispatchers.Default) { decodePreview(artwork, 224) }
                    if (request != generation) return@launch
                    val draft = MetadataUpdate(metadata)
                    baseline = draft
                    _uiState.value =
                        MetadataEditUiState(
                            trackId = trackId,
                            ready = true,
                            draft = draft,
                            numbers =
                                mapOf(
                                    MetadataEditUiState.NumberField.TrackNumber to metadata.track.trackNumber.toString(),
                                    MetadataEditUiState.NumberField.TotalTracks to metadata.track.totalTracks.toString(),
                                    MetadataEditUiState.NumberField.DiscNumber to metadata.track.discNumber.toString(),
                                    MetadataEditUiState.NumberField.TotalDiscs to metadata.track.totalDiscs.toString(),
                                    MetadataEditUiState.NumberField.Bpm to metadata.track.bpm.toString(),
                                ),
                            originalArtwork = artwork,
                            preview = preview,
                        )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (request == generation) {
                        _uiState.update {
                            it.copy(
                                ready = false,
                                loadFailed = true,
                                error = (error as? MetadataEditException)?.error?.toUi() ?: MetadataEditUiError.Load,
                                errorDetail = error.message,
                            )
                        }
                    }
                }
            }
    }

    fun update(block: (MetadataUpdate) -> Unit) {
        _uiState.update { state ->
            val draft = state.draft.copy()
            block(draft)
            state.copy(draft = draft, error = null, errorDetail = null)
        }
    }

    fun setNumber(
        field: MetadataEditUiState.NumberField,
        value: String,
    ) {
        _uiState.update { it.copy(numbers = it.numbers + (field to value), error = null) }
    }

    /** Captured before the picker opens so a slow provider cannot feed another editor. */
    fun beginArtworkPick(): Int {
        val token = generation
        pendingArtworkPick = token
        return token
    }

    /**
     * Delivers a picker result on a recreated Activity. The editor it belongs to is bound here,
     * before the possibly slow [read]; the read itself outlives the Activity.
     */
    fun completeArtworkPick(read: suspend () -> ByteArray?) {
        val token = pendingArtworkPick ?: return
        pendingArtworkPick = null
        if (token != generation) return
        val request = ++artworkRequest
        viewModelScope.launch {
            val data =
                try {
                    withContext(Dispatchers.IO) { read() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            if (token == generation && request == artworkRequest) applyArtwork(data ?: ByteArray(0), token, request)
        }
    }

    fun cancelArtworkPick() {
        pendingArtworkPick = null
    }

    fun chooseArtwork(
        data: ByteArray,
        token: Int = generation,
    ) {
        if (token != generation) return
        val request = ++artworkRequest
        viewModelScope.launch { applyArtwork(data, token, request) }
    }

    private suspend fun applyArtwork(
        data: ByteArray,
        token: Int,
        request: Int,
    ) {
        fun current() = token == generation && request == artworkRequest
        val bitmap =
            try {
                withContext(Dispatchers.Default) {
                    MetadataArtworkValidator.validate(data)
                    decodePreview(data, 224)
                }
            } catch (_: IllegalArgumentException) {
                if (current()) _uiState.update { it.copy(error = MetadataEditUiError.InvalidArtwork) }
                return
            }
        if (!current()) return
        _uiState.update {
            it.copy(
                draft = it.draft.copy(artwork = data, removeArtwork = false),
                preview = bitmap,
                error = null,
            )
        }
    }

    /** The export request belongs to the editor, not to an Activity that may be recreated. */
    fun beginArtworkExport(): ByteArray? {
        val data = _uiState.value.originalArtwork ?: return null
        pendingArtworkExport = data
        return data
    }

    fun cancelArtworkExport() {
        pendingArtworkExport = null
    }

    /** Writes and checks the picked document; an empty or partial one is removed. */
    fun completeArtworkExport(target: ExportTarget) {
        val data = pendingArtworkExport
        pendingArtworkExport = null
        export(target) {
            checkNotNull(data) { "The artwork to export is no longer available" }
            target.output().use { it.write(data) }
            check(target.input().use { it.readBytes() }.contentEquals(data)) { "Export was incomplete" }
        }
    }

    /** A suggested name; the user can change it in the picker. */
    fun originalFileName(): String = originalName ?: "Original"

    fun beginOriginalExport(): Boolean {
        pendingOriginalExport = _uiState.value.trackId
        return pendingOriginalExport != null
    }

    fun cancelOriginalExport() {
        pendingOriginalExport = null
    }

    /** Saves a conflicted edit's original where the user chose, then reopens the editor. */
    fun completeOriginalExport(target: ExportTarget) {
        val trackId = pendingOriginalExport
        pendingOriginalExport = null
        export(target, onSuccess = { if (_uiState.value.trackId == trackId) trackId?.let { load(it) } }) {
            checkNotNull(trackId) { "The original to export is no longer selected" }
            service.saveOriginalCopy(trackId, target)
        }
    }

    private var pendingRecoveryExport: String? = null
    private val _recoveryExportFailed = MutableStateFlow(false)
    val recoveryExportFailed: StateFlow<Boolean> = _recoveryExportFailed.asStateFlow()

    fun beginRecoveryExport(path: String) {
        pendingRecoveryExport = path
        _recoveryExportFailed.value = false
    }

    fun cancelRecoveryExport() {
        pendingRecoveryExport = null
    }

    /** Saves the backed-up original of a file the library may no longer list. */
    fun completeRecoveryExport(target: ExportTarget) {
        val path = pendingRecoveryExport
        pendingRecoveryExport = null
        viewModelScope.launch {
            _recoveryExportFailed.value =
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching {
                        checkNotNull(path) { "The original to export is no longer selected" }
                        service.saveRecoveredOriginal(path, target)
                    }.onFailure { runCatching { target.delete() } }.isFailure
                }
        }
    }

    private fun export(
        target: ExportTarget,
        onSuccess: () -> Unit = {},
        write: suspend () -> Unit,
    ) {
        val request = generation
        _uiState.update { it.copy(exportFailed = false) }
        viewModelScope.launch {
            // Closing the Activity or the app's task must not leave a half-written document behind.
            val failed =
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { write() }.onFailure { runCatching { target.delete() } }.isFailure
                }
            if (!failed) {
                onSuccess()
            } else if (request == generation) {
                _uiState.update { it.copy(exportFailed = true) }
            }
        }
    }

    fun removeArtwork() {
        artworkRequest++
        _uiState.update {
            it.copy(
                draft = it.draft.copy(artwork = null, removeArtwork = true),
                preview = null,
                error = null,
            )
        }
    }

    fun save() {
        val state = _uiState.value
        if (!state.ready || state.saving) return
        val fields = state.draft.copy()
        try {
            fields.trackNumber = number(state, MetadataEditUiState.NumberField.TrackNumber)
            fields.totalTracks = number(state, MetadataEditUiState.NumberField.TotalTracks)
            fields.discNumber = number(state, MetadataEditUiState.NumberField.DiscNumber)
            fields.totalDiscs = number(state, MetadataEditUiState.NumberField.TotalDiscs)
            fields.bpm = number(state, MetadataEditUiState.NumberField.Bpm)
            fields.releaseDate = fields.releaseDate.trim()
            fields.originalDate = fields.originalDate.trim()
            fields.validate()
        } catch (error: MetadataEditException) {
            _uiState.update { it.copy(error = error.toUi()) }
            return
        } catch (error: LibraryException) {
            _uiState.update { it.copy(error = MetadataEditUiError.Write, errorDetail = error.message) }
            return
        }
        val trackId = state.trackId ?: return
        val request = generation
        val start = baseline
        _uiState.update { it.copy(saving = true, error = null, errorDetail = null) }
        viewModelScope.launch {
            try {
                service.saveMetadata(trackId, fields, start)
                if (request == generation) _uiState.update { it.copy(saving = false, saved = true) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: MetadataSaveFailure) {
                if (request == generation) {
                    _uiState.update {
                        it.copy(
                            saving = false,
                            error =
                                failure.kind?.toUi() ?: when (failure.stage) {
                                    MetadataSaveFailure.Stage.Write -> MetadataEditUiError.Write
                                    MetadataSaveFailure.Stage.Refresh -> MetadataEditUiError.Refresh
                                    MetadataSaveFailure.Stage.Playback -> MetadataEditUiError.Playback
                                },
                            errorDetail = listOfNotNull(failure.detail, failure.recoveryDetail).joinToString("\n"),
                        )
                    }
                }
            } catch (error: MetadataEditException) {
                if (request == generation) _uiState.update { it.copy(saving = false, error = error.toUi()) }
            } catch (error: LibraryException) {
                if (request == generation) {
                    _uiState.update {
                        it.copy(
                            saving = false,
                            error = if (error.error == LibraryError.Busy) MetadataEditUiError.Busy else MetadataEditUiError.Write,
                            errorDetail = error.message,
                        )
                    }
                }
            } catch (error: Exception) {
                if (request == generation) {
                    _uiState.update { it.copy(saving = false, error = MetadataEditUiError.Write, errorDetail = error.message) }
                }
            }
        }
    }

    private fun number(
        state: MetadataEditUiState,
        field: MetadataEditUiState.NumberField,
    ): Int {
        val text = state.number(field).trim()
        if (text.isEmpty()) return 0
        if (text.any { it !in '0'..'9' }) throw MetadataEditException(MetadataEditError.InvalidNumber)
        return text.toIntOrNull() ?: throw MetadataEditException(MetadataEditError.InvalidNumber)
    }

    private fun MetadataEditException.toUi(): MetadataEditUiError = error.toUi()

    private fun MetadataEditError.toUi(): MetadataEditUiError =
        when (this) {
            MetadataEditError.InvalidDate -> MetadataEditUiError.InvalidDate
            MetadataEditError.InvalidNumber -> MetadataEditUiError.InvalidNumber
            MetadataEditError.InvalidArtwork -> MetadataEditUiError.InvalidArtwork
            MetadataEditError.UnsupportedWrite -> MetadataEditUiError.Unsupported
            MetadataEditError.FileChanged -> MetadataEditUiError.FileChanged
            MetadataEditError.InsufficientSpace -> MetadataEditUiError.InsufficientSpace
            MetadataEditError.RecoveryConflict -> MetadataEditUiError.RecoveryConflict
        }
}
