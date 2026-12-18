package com.amwolfstein.sistrum.ui.screens

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.library.scan.SafPaths
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.StorageStatus
import com.amwolfstein.sistrum.lyrics.LocalLyricsSettings
import com.amwolfstein.sistrum.lyrics.LyricsFolder
import com.amwolfstein.sistrum.lyrics.LyricsLibraryService
import com.amwolfstein.sistrum.lyrics.SafLocalLyricsFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class LyricsSettingsUiState(
    val settings: LocalLyricsSettings = LocalLyricsSettings(),
    val failed: Boolean = false,
    val invalidSubfolder: Boolean = false,
    val folderFailed: Boolean = false,
)

/** Desktop `LocalLyricsSettingsSection` state over the local database. */
internal class LyricsLibraryViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val app = application as SistrumApplication
    private val repository by lazy { app.libraryRepository }
    val service: LyricsLibraryService by lazy {
        LyricsLibraryService(
            repository = repository,
            files = SafLocalLyricsFiles(app),
            plugins = app.lyricsPlugins,
        )
    }

    private val _uiState = MutableStateFlow(LyricsSettingsUiState())
    val uiState: StateFlow<LyricsSettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                // The settings row exists only after the native schema opens. UI tests may
                // instantiate this model earlier; waiting here avoids invalidating a missing table.
                app.storage.status.first { it is StorageStatus.Ready }
                repository
                    .localLyricsSettingsFlow()
                    .catch { _uiState.update { it.copy(failed = true) } }
                    .collect { settings -> _uiState.update { it.copy(settings = settings) } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(failed = true) }
            }
        }
    }

    fun setPreferLocal(value: Boolean) = update { it.copy(preferLocal = value) }

    fun setSubfolderEnabled(value: Boolean) = update { it.copy(subfolderEnabled = value) }

    fun setFolderEnabled(value: Boolean) = update { it.copy(folderEnabled = value) }

    fun clearFolder() = update { it.copy(folder = null) }

    fun dismissError() = _uiState.update { it.copy(failed = false, invalidSubfolder = false, folderFailed = false) }

    fun saveSubfolderName(name: String) {
        val trimmed = name.trim()
        if (!LocalLyricsSettings.validSubfolder(trimmed)) {
            _uiState.update { it.copy(invalidSubfolder = true) }
            return
        }
        update { it.copy(subfolderName = trimmed) }
    }

    fun saveFolder(uri: String) {
        val tree = runCatching { Uri.parse(uri) }.getOrNull()
        if (tree == null) {
            _uiState.update { it.copy(folderFailed = true) }
            return
        }
        val persisted =
            runCatching {
                app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.isSuccess
        if (!persisted) {
            _uiState.update { it.copy(folderFailed = true) }
            return
        }
        val path = runCatching { SafPaths.canonicalPath(tree) }.getOrDefault(uri)
        update { it.copy(folder = LyricsFolder(path, uri)) }
    }

    private fun update(transform: (LocalLyricsSettings) -> LocalLyricsSettings) {
        viewModelScope.launch {
            try {
                service.updateSettings(transform)
                _uiState.update { it.copy(failed = false, invalidSubfolder = false, folderFailed = false) }
            } catch (_: IllegalArgumentException) {
                _uiState.update { it.copy(invalidSubfolder = true) }
            } catch (_: Exception) {
                _uiState.update { it.copy(failed = true) }
            }
        }
    }
}
