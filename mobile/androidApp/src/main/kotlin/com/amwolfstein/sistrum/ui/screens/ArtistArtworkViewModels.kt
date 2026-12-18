package com.amwolfstein.sistrum.ui.screens

import android.app.Application
import android.graphics.BitmapFactory
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPlugin
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginService
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkSearchResult
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit

internal data class ArtistArtworkUiState(
    val plugins: List<ArtistArtworkPlugin> = emptyList(),
    val automaticFetch: Boolean? = null,
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
)

internal enum class ArtistArtworkEditorError {
    Query,
    Search,
    Download,
    Save,
    File,
    TooLarge,
}

internal data class ArtistArtworkDraft(
    val data: ByteArray,
    val result: ArtistArtworkSearchResult?,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is ArtistArtworkDraft && data.contentEquals(other.data) && result == other.result)

    override fun hashCode(): Int = 31 * data.contentHashCode() + (result?.hashCode() ?: 0)
}

internal data class ArtistArtworkEditorUiState(
    val query: String = "",
    val searching: Boolean = false,
    val results: List<ArtistArtworkSearchResult> = emptyList(),
    val hasSearched: Boolean = false,
    val noProviders: Boolean = false,
    val partialFailure: Boolean = false,
    val selected: ArtistArtworkSearchResult? = null,
    val draft: ArtistArtworkDraft? = null,
    val loadingDraft: Boolean = false,
    val thumbnails: Map<String, android.graphics.Bitmap> = emptyMap(),
    val loadingThumbnails: Set<String> = emptySet(),
    val thumbnailFailures: Set<String> = emptySet(),
    val saving: Boolean = false,
    val saved: Boolean = false,
    val error: ArtistArtworkEditorError? = null,
)

internal class ArtistArtworkSettingsViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val app = application as SistrumApplication
    val service by lazy { app.artistArtworkPlugins }
    private val repository by lazy { app.libraryRepository }
    private val cache by lazy { app.libraryRuntime.artworkCache }
    private val autoFetcher by lazy {
        com.amwolfstein.sistrum.artistartwork
            .ArtistArtworkAutoFetcher(repository, service, cache)
    }
    private val _uiState = MutableStateFlow(ArtistArtworkUiState())
    val uiState: StateFlow<ArtistArtworkUiState> = _uiState.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        viewModelScope.launch { load() }
    }

    /** Runs for the artist whose details page is actually open, not an empty aggregate state. */
    fun ensureAutomaticArtwork(
        artistID: String,
        name: String,
    ) {
        viewModelScope.launch {
            try {
                autoFetcher.ensure(artistID, name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Automatic artwork is best-effort; the manual editor remains available.
            }
        }
    }

    fun setAutomaticFetch(enabled: Boolean) =
        viewModelScope.launch {
            runCatching { service.setAutomaticFetchEnabled(enabled) }
                .onFailure { setError(it) }
            load()
        }

    fun setEnabled(
        id: String,
        enabled: Boolean,
    ) = viewModelScope.launch {
        runCatching { service.setEnabled(id, enabled) }.onFailure { setError(it) }
        load(clearError = false)
    }

    fun move(
        id: String,
        destination: Int,
    ) = viewModelScope.launch {
        runCatching { service.move(id, destination) }.onFailure { setError(it) }
        load(clearError = false)
    }

    fun remove(id: String) =
        viewModelScope.launch {
            runCatching { service.remove(id) }.onFailure { setError(it) }
            load(clearError = false)
        }

    fun install(archive: ByteArray) =
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, error = null) }
            try {
                service.install(archive)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setError(error)
            }
            load(clearError = false)
        }

    fun installFailed(error: Throwable) {
        setError(error)
    }

    private suspend fun load(clearError: Boolean = true) {
        _uiState.update { it.copy(busy = true) }
        try {
            val plugins = service.list()
            val automatic = service.automaticFetchEnabled()
            _uiState.update { current ->
                current.copy(
                    plugins = plugins,
                    automaticFetch = automatic,
                    loaded = true,
                    busy = false,
                    error = if (clearError) null else current.error,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _uiState.update { it.copy(busy = false, loaded = true, error = error.message) }
        }
    }

    private fun setError(error: Throwable) {
        _uiState.update { it.copy(busy = false, error = error.message ?: "Artist artwork plugin error") }
    }
}

internal class ArtistArtworkEditorViewModel(
    private val service: ArtistArtworkPluginService,
    private val repository: LocalLibraryRepository,
    private val cache: DiskArtworkCache,
) : ViewModel() {
    internal class Factory(
        private val application: SistrumApplication,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ArtistArtworkEditorViewModel(
                application.artistArtworkPlugins,
                application.libraryRepository,
                application.libraryRuntime.artworkCache,
            ) as T
    }

    private val _uiState = MutableStateFlow(ArtistArtworkEditorUiState())
    val uiState: StateFlow<ArtistArtworkEditorUiState> = _uiState.asStateFlow()

    /** Every open/close starts a new editor; late results from the previous one are ignored. */
    private var generation = 0
    private var searchJob: Job? = null
    private var draftJob: Job? = null
    private val thumbnailJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val thumbnailGate = kotlinx.coroutines.sync.Semaphore(3)

    fun setQuery(value: String) = _uiState.update { it.copy(query = value, error = null) }

    fun open(name: String) {
        generation++
        searchJob?.cancel()
        draftJob?.cancel()
        thumbnailJobs.values.forEach { it.cancel() }
        thumbnailJobs.clear()
        _uiState.value = ArtistArtworkEditorUiState(query = name)
    }

    fun reset() {
        generation++
        searchJob?.cancel()
        draftJob?.cancel()
        thumbnailJobs.values.forEach { it.cancel() }
        thumbnailJobs.clear()
        _uiState.value = ArtistArtworkEditorUiState()
    }

    fun search() {
        val query = _uiState.value.query.trim()
        if (query.isEmpty() || _uiState.value.searching) return
        val request = generation
        searchJob?.cancel()
        searchJob =
            viewModelScope.launch {
                _uiState.update {
                    it.copy(searching = true, hasSearched = true, error = null, selected = null, draft = null)
                }
                try {
                    val result = service.searchArtwork(query)
                    if (request != generation) return@launch
                    _uiState.update {
                        it.copy(
                            searching = false,
                            results = result.results,
                            noProviders = !result.hasEnabledProviders,
                            partialFailure = result.failedProviders,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (request == generation) {
                        _uiState.update {
                            it.copy(searching = false, results = emptyList(), error = ArtistArtworkEditorError.Search)
                        }
                    }
                }
            }
    }

    /** Downloads a candidate into the draft only; saving stays an explicit user action. */
    fun select(result: ArtistArtworkSearchResult) {
        val request = generation
        draftJob?.cancel()
        draftJob =
            viewModelScope.launch {
                _uiState.update {
                    it.copy(selected = result, loadingDraft = true, error = null, draft = null)
                }
                try {
                    val data = service.download(result.candidate, result.imageHosts)
                    require(validImage(data)) { "Invalid image" }
                    if (request != generation) return@launch
                    _uiState.update {
                        it.copy(
                            loadingDraft = false,
                            draft = ArtistArtworkDraft(data, result),
                            error = null,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (request == generation) {
                        _uiState.update {
                            it.copy(loadingDraft = false, draft = null, error = ArtistArtworkEditorError.Download)
                        }
                    }
                }
            }
    }

    /** Captured before the document picker opens so a late read belongs to that editor only. */
    fun beginLocalPick(): Int = generation

    /** Candidate thumbnails load lazily for the current editor only. */
    fun loadThumbnail(result: ArtistArtworkSearchResult) {
        val key = result.candidate.imageURL
        val request = generation
        if (_uiState.value.thumbnails.containsKey(key) ||
            key in _uiState.value.loadingThumbnails ||
            key in _uiState.value.thumbnailFailures
        ) {
            return
        }
        _uiState.update { it.copy(loadingThumbnails = it.loadingThumbnails + key) }
        val job =
            viewModelScope.launch {
                try {
                    thumbnailGate.withPermit {
                        if (request == generation) {
                            val data = service.download(result.candidate, result.imageHosts)
                            val bitmap =
                                kotlinx.coroutines.withContext(Dispatchers.Default) {
                                    decodeSampledArtwork(data, 132)
                                } ?: throw IllegalArgumentException("Invalid thumbnail")
                            _uiState.update {
                                it.copy(
                                    thumbnails = it.thumbnails + (key to bitmap),
                                    loadingThumbnails = it.loadingThumbnails - key,
                                )
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (request == generation) {
                        _uiState.update {
                            it.copy(
                                loadingThumbnails = it.loadingThumbnails - key,
                                thumbnailFailures = it.thumbnailFailures + key,
                            )
                        }
                    }
                }
            }
        thumbnailJobs[key] = job
        job.invokeOnCompletion { thumbnailJobs.remove(key, job) }
    }

    fun setLocalDraft(
        data: ByteArray,
        token: Int = generation,
    ) {
        val request = token
        if (request != generation) return
        draftJob?.cancel()
        if (!validImage(data)) {
            _uiState.update {
                it.copy(
                    draft = null,
                    error = if (data.size > (32 shl 20)) ArtistArtworkEditorError.TooLarge else ArtistArtworkEditorError.File,
                )
            }
            return
        }
        if (request != generation) return
        _uiState.update {
            it.copy(
                selected = null,
                draft = ArtistArtworkDraft(data, null),
                loadingDraft = false,
                saving = false,
                error = null,
            )
        }
    }

    fun reportFileError(
        tooLarge: Boolean = false,
        token: Int = generation,
    ) {
        if (token != generation) return
        _uiState.update {
            it.copy(
                loadingDraft = false,
                draft = null,
                error = if (tooLarge) ArtistArtworkEditorError.TooLarge else ArtistArtworkEditorError.File,
            )
        }
    }

    fun save(artistID: String) {
        val draft = _uiState.value.draft ?: return
        if (_uiState.value.saving) return
        val request = generation
        _uiState.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                // Keep the cache entry registered until the key is committed so a concurrent
                // library cleanup cannot delete the picture first.
                val publication = cache.publish(draft.data)
                try {
                    repository.saveManualArtistArtwork(artistID, publication.key)
                } finally {
                    publication.release()
                }
                if (request != generation) return@launch
                _uiState.update { it.copy(saving = false, saved = true) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == generation) {
                    _uiState.update { it.copy(saving = false, error = ArtistArtworkEditorError.Save) }
                }
            }
        }
    }

    private fun validImage(data: ByteArray): Boolean {
        if (data.isEmpty() || data.size > (32 shl 20)) return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        return options.outWidth > 0 && options.outHeight > 0
    }
}

/**
 * Decodes a preview near [targetPx] instead of the full source. A 12000x9000 image would
 * otherwise allocate about 103 MiB for a 96dp circle.
 */
internal fun decodeSampledArtwork(
    data: ByteArray,
    targetPx: Int,
): android.graphics.Bitmap? {
    if (data.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val target = targetPx.coerceAtLeast(1)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= target || bounds.outHeight / (sample * 2) >= target) {
        sample *= 2
    }
    return BitmapFactory.decodeByteArray(
        data,
        0,
        data.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )
}
