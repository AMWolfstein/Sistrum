package me.misa198.airmedy.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.misa198.airmedy.R
import me.misa198.airmedy.domain.LibraryError
import me.misa198.airmedy.domain.LibraryPolicy
import me.misa198.airmedy.domain.LibrarySettings
import me.misa198.airmedy.domain.WatchedFolder
import me.misa198.airmedy.library.scan.LibraryPhase
import me.misa198.airmedy.ui.components.AirmedyDialog
import me.misa198.airmedy.ui.components.AirmedyDialogDismissPolicy
import me.misa198.airmedy.ui.components.AirmedyPillButton
import me.misa198.airmedy.ui.components.AirmedyPillButtonVariant
import me.misa198.airmedy.ui.components.AirmedyTextField
import me.misa198.airmedy.ui.components.Card
import me.misa198.airmedy.ui.components.LabeledCard
import me.misa198.airmedy.ui.components.RadioList
import me.misa198.airmedy.ui.components.SelectionOption
import me.misa198.airmedy.ui.components.TextHelper
import me.misa198.airmedy.ui.theme.LocalAirmedyColors

internal val LibraryScanIntervals = listOf("15m", "30m", "1h", "launch", "manual")

/**
 * The progress modal is non-dismissable, matching `LibrarySettingsView.swift`:
 * only its Cancel button may cancel the scan. Back and an outside tap do
 * nothing, including while a removal has no Cancel button.
 */
internal val LibraryScanProgressDismissPolicy = AirmedyDialogDismissPolicy.NonDismissable

internal fun delimiterValidationError(value: String, existing: List<String>): Int? {
    if (value.isEmpty()) return R.string.library_delimiter_error_empty
    if (value.codePointCount(0, value.length) > 5) return R.string.library_delimiter_error_too_long
    if (existing.any { LibraryPolicy.delimiterEquals(it, value) }) {
        return R.string.library_delimiter_error_duplicate
    }
    return null
}

@Composable
internal fun LibrarySettingsContent(
    state: LibrarySettingsUiState,
    onAddFolder: () -> Unit = {},
    onRemoveFolder: (WatchedFolder) -> Unit = {},
    onRelinkFolder: (WatchedFolder) -> Unit = {},
    onSync: () -> Unit = {},
    onOptimizeSearch: () -> Unit = {},
    onCancel: () -> Unit = {},
    onSettingsChanged: (LibrarySettings) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (!state.isLoaded) {
        Text(
            text = stringResource(R.string.library_settings_loading),
            modifier = modifier.testTag("library.loading"),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalAirmedyColors.current.textMuted,
        )
        return
    }
    var folderToRemove by remember { mutableStateOf<WatchedFolder?>(null) }
    Column(
        modifier = modifier.testTag("library.settings"),
        verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing),
    ) {
        LibraryFoldersCard(
            state = state,
            onAddFolder = onAddFolder,
            onRemoveFolder = { folderToRemove = it },
            onRelinkFolder = onRelinkFolder,
        )
        LibraryActionsCard(
            state = state,
            onSync = onSync,
            onOptimizeSearch = onOptimizeSearch,
        )
        if (state.failed > 0 || state.phase == LibraryPhase.Failed || state.phase == LibraryPhase.Cancelled) {
            LibraryFailureCard(state)
        }
        LabeledCard(label = stringResource(R.string.library_scan_interval)) {
            RadioList(
                options = LibraryScanIntervals.map { SelectionOption(it, intervalLabel(it)) },
                selectedValue = state.settings.interval,
                onValueSelected = { interval ->
                    onSettingsChanged(state.settings.copy(interval = interval))
                },
                enabled = !state.controlsLocked,
            )
        }
        LabeledCard(label = stringResource(R.string.library_delimiters_title)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.library_delimiters_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalAirmedyColors.current.textMuted,
                )
                if (state.pendingResync) {
                    Text(
                        text = stringResource(R.string.library_pending_resync),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                LocalAirmedyColors.current.buttonSecondary,
                                RoundedCornerShape(12.dp),
                            )
                            .padding(12.dp)
                            .testTag("library.pendingResync"),
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalAirmedyColors.current.textMain,
                    )
                }
                DelimiterEditor(
                    title = stringResource(R.string.library_delimiters_artists),
                    identifier = "artists",
                    values = state.settings.artists,
                    enabled = !state.controlsLocked,
                    onChanged = { onSettingsChanged(state.settings.copy(artists = it)) },
                )
                DelimiterEditor(
                    title = stringResource(R.string.library_delimiters_album_artists),
                    identifier = "albumArtists",
                    values = state.settings.albumArtists,
                    enabled = !state.controlsLocked,
                    onChanged = { onSettingsChanged(state.settings.copy(albumArtists = it)) },
                )
                DelimiterEditor(
                    title = stringResource(R.string.library_delimiters_genres),
                    identifier = "genres",
                    values = state.settings.genres,
                    enabled = !state.controlsLocked,
                    onChanged = { onSettingsChanged(state.settings.copy(genres = it)) },
                )
                DelimiterEditor(
                    title = stringResource(R.string.library_delimiters_composers),
                    identifier = "composers",
                    values = state.settings.composers,
                    enabled = !state.controlsLocked,
                    onChanged = { onSettingsChanged(state.settings.copy(composers = it)) },
                )
            }
        }
        TextHelper(text = stringResource(R.string.library_settings_local_description))
        state.error?.let { error ->
            Text(
                text = error,
                modifier = Modifier.testTag("library.error"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }

    folderToRemove?.let { folder ->
        AirmedyDialog(
            title = stringResource(R.string.library_remove_folder_title),
            description = stringResource(R.string.library_remove_folder_description, folder.path),
            dismissLabel = stringResource(R.string.cancel),
            onDismiss = { folderToRemove = null },
            confirmLabel = stringResource(R.string.library_remove_folder),
            onConfirm = {
                folderToRemove = null
                onRemoveFolder(folder)
            },
            confirmVariant = AirmedyPillButtonVariant.Destructive,
        )
    }
    if (state.showsProgress) {
        LibraryProgressDialog(state = state, onCancel = onCancel)
    }
}

@Composable
private fun LibraryFoldersCard(
    state: LibrarySettingsUiState,
    onAddFolder: () -> Unit,
    onRemoveFolder: (WatchedFolder) -> Unit,
    onRelinkFolder: (WatchedFolder) -> Unit,
) {
    val colors = LocalAirmedyColors.current
    Card {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.library_folders_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textMain,
            )
            Text(
                text = stringResource(R.string.library_folders_description),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
            AirmedyPillButton(
                label = stringResource(R.string.library_add_folder),
                onClick = onAddFolder,
                variant = AirmedyPillButtonVariant.Secondary,
                enabled = !state.controlsLocked,
                modifier = Modifier.testTag("library.addFolder"),
            )
            if (state.folders.isEmpty()) {
                Text(
                    text = stringResource(R.string.library_no_folders),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.background, RoundedCornerShape(12.dp))
                        .padding(16.dp)
                        .testTag("library.empty"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                )
            } else {
                state.folders.forEach { folder ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.background, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = folder.path,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMain,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.library_relink_folder),
                            modifier = Modifier
                                .clickable(enabled = !state.controlsLocked) { onRelinkFolder(folder) }
                                .testTag("library.relinkFolder.${folder.id}")
                                .padding(8.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.controlsLocked) colors.textMuted else colors.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.library_remove_folder),
                            modifier = Modifier
                                .clickable(enabled = !state.controlsLocked) { onRemoveFolder(folder) }
                                .testTag("library.removeFolder.${folder.id}")
                                .padding(8.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.controlsLocked) colors.textMuted else colors.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryActionsCard(
    state: LibrarySettingsUiState,
    onSync: () -> Unit,
    onOptimizeSearch: () -> Unit,
) {
    Card {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AirmedyPillButton(
                label = stringResource(R.string.library_sync_library),
                onClick = onSync,
                variant = AirmedyPillButtonVariant.Primary,
                enabled = !state.controlsLocked && state.folders.isNotEmpty(),
                modifier = Modifier.testTag("library.sync"),
            )
            AirmedyPillButton(
                label = stringResource(R.string.library_optimize_search),
                onClick = onOptimizeSearch,
                variant = AirmedyPillButtonVariant.Secondary,
                enabled = state.optimizeSearchAvailable,
                modifier = Modifier.testTag("library.optimize"),
            )
            TextHelper(text = stringResource(R.string.library_optimize_search_followup))
        }
    }
}

@Composable
private fun LibraryFailureCard(state: LibrarySettingsUiState) {
    val colors = LocalAirmedyColors.current
    Card {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .testTag("library.failures"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.phase == LibraryPhase.Failed || state.phase == LibraryPhase.Cancelled) {
                Text(
                    text = stringResource(phaseLabel(state.phase)),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textMain,
                )
            }
            if (state.failed > 0) {
                Text(
                    text = stringResource(R.string.library_failed_count, state.failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                state.issues.forEach { issue ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = issue.path,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMain,
                        )
                        Text(
                            text = issue.reason?.let { stringResource(it.messageRes()) } ?: issue.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryProgressDialog(state: LibrarySettingsUiState, onCancel: () -> Unit) {
    val description = if (state.total > 0) {
        stringResource(R.string.library_progress_count, state.current, state.total)
    } else {
        stringResource(R.string.library_phase_scanning)
    }
    AirmedyDialog(
        title = stringResource(phaseLabel(state.phase)),
        description = description,
        dismissLabel = stringResource(R.string.cancel),
        onDismiss = { if (state.phase != LibraryPhase.Removing) onCancel() },
        showDismissButton = state.phase != LibraryPhase.Removing,
        dismissPolicy = LibraryScanProgressDismissPolicy,
    ) {
        if (state.path.isNotEmpty()) {
            Text(
                text = state.path,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("library.progress.path"),
                style = MaterialTheme.typography.bodySmall,
                color = LocalAirmedyColors.current.textMuted,
            )
        }
    }
}

@Composable
private fun DelimiterEditor(
    title: String,
    identifier: String,
    values: List<String>,
    enabled: Boolean,
    onChanged: (List<String>) -> Unit,
) {
    val colors = LocalAirmedyColors.current
    var draft by remember { mutableStateOf("") }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    fun add() {
        val value = draft.trim()
        val error = delimiterValidationError(value, values)
        errorRes = error
        if (error != null) return
        onChanged(values + value)
        draft = ""
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textMuted,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background, RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            values.forEach { value ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = value,
                        modifier = Modifier
                            .background(colors.buttonSecondary, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMain,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.library_delimiter_remove),
                        modifier = Modifier
                            .clickable(enabled = enabled) {
                                errorRes = null
                                onChanged(values - value)
                            }
                            .testTag("library.delimiters.$identifier.remove.$value")
                            .padding(4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (enabled) colors.primary else colors.textMuted,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                AirmedyTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        errorRes = null
                    },
                    placeholder = stringResource(R.string.library_delimiter_add_placeholder),
                    enabled = enabled,
                    showClearButton = false,
                    onDone = ::add,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("library.delimiters.$identifier.input"),
                )
                Spacer(Modifier.width(8.dp))
                AirmedyPillButton(
                    label = stringResource(R.string.library_delimiter_add),
                    onClick = ::add,
                    variant = AirmedyPillButtonVariant.Secondary,
                    enabled = enabled,
                    modifier = Modifier
                        .width(96.dp)
                        .testTag("library.delimiters.$identifier.add"),
                )
            }
            errorRes?.let { error ->
                Text(
                    text = stringResource(error),
                    modifier = Modifier.testTag("library.delimiters.$identifier.error"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

internal fun LibraryError.messageRes(): Int = when (this) {
    LibraryError.Busy -> R.string.library_error_busy
    LibraryError.DuplicateFolder -> R.string.library_error_duplicate_folder
    LibraryError.CoveredFolder -> R.string.library_error_covered_folder
    LibraryError.InvalidSettings -> R.string.library_error_invalid_settings
    LibraryError.InvalidMetadata -> R.string.library_error_invalid_metadata
    LibraryError.UnavailableFolder -> R.string.library_error_unavailable_folder
    LibraryError.StorageClosed -> R.string.library_error_storage_closed
    LibraryError.MissingTrack -> R.string.library_error_missing_track
}

private fun intervalLabel(interval: String): Int = when (interval) {
    "15m" -> R.string.library_interval_15m
    "30m" -> R.string.library_interval_30m
    "1h" -> R.string.library_interval_1h
    "launch" -> R.string.library_interval_launch
    "manual" -> R.string.library_interval_manual
    else -> R.string.library_interval_manual
}

private fun phaseLabel(phase: LibraryPhase): Int = when (phase) {
    LibraryPhase.Idle -> R.string.library_phase_idle
    LibraryPhase.Scanning -> R.string.library_phase_scanning
    LibraryPhase.Importing -> R.string.library_phase_importing
    LibraryPhase.Splitting -> R.string.library_phase_splitting
    LibraryPhase.Removing -> R.string.library_phase_removing
    LibraryPhase.Indexing -> R.string.library_phase_indexing
    LibraryPhase.Complete -> R.string.library_phase_complete
    LibraryPhase.Cancelled -> R.string.library_phase_cancelled
    LibraryPhase.Failed -> R.string.library_phase_failed
}
