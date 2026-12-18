package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.domain.MetadataUpdate
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.SistrumDialog
import com.amwolfstein.sistrum.ui.components.SistrumPillButton
import com.amwolfstein.sistrum.ui.components.SistrumPillButtonVariant
import com.amwolfstein.sistrum.ui.components.SistrumTextField
import com.amwolfstein.sistrum.ui.components.SistrumTextFieldSize
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors

@Composable
internal fun MetadataEditContent(
    state: MetadataEditUiState,
    onUpdate: ((MetadataUpdate) -> Unit) -> Unit,
    onNumber: (MetadataEditUiState.NumberField, String) -> Unit,
    onChooseArtwork: () -> Unit,
    onRemoveArtwork: () -> Unit,
    onExportArtwork: () -> Unit,
    onSaveOriginal: () -> Unit,
    onSave: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalSistrumColors.current
    var tab by rememberSaveable { mutableStateOf(0) }
    SistrumDialog(
        title = stringResource(R.string.metadata_edit_title),
        description = state.draft.title,
        dismissLabel = stringResource(R.string.cancel),
        onDismiss = onDismiss,
        showDismissButton = !state.saving,
        dismissPolicy =
            if (state.saving) {
                com.amwolfstein.sistrum.ui.components.SistrumDialogDismissPolicy.NonDismissable
            } else {
                com.amwolfstein.sistrum.ui.components.SistrumDialogDismissPolicy.Default
            },
        content = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SistrumPillButton(
                    label = stringResource(R.string.metadata_tab_info),
                    onClick = { tab = 0 },
                    variant = if (tab == 0) SistrumPillButtonVariant.Primary else SistrumPillButtonVariant.Secondary,
                    enabled = !state.saving,
                    modifier = Modifier.weight(1f).testTag("metadata.tab.info"),
                )
                SistrumPillButton(
                    label = stringResource(R.string.metadata_tab_lyrics),
                    onClick = { tab = 1 },
                    variant = if (tab == 1) SistrumPillButtonVariant.Primary else SistrumPillButtonVariant.Secondary,
                    enabled = !state.saving,
                    modifier = Modifier.weight(1f).testTag("metadata.tab.lyrics"),
                )
            }
            when {
                state.loadFailed -> {
                    Text(
                        stringResource(R.string.metadata_load_failed) + (state.errorDetail?.let { ": $it" } ?: ""),
                        color = colors.textMuted,
                        modifier = Modifier.testTag("metadata.loadFailed"),
                    )
                    SistrumPillButton(
                        label = stringResource(R.string.metadata_retry),
                        onClick = onRetry,
                        variant = SistrumPillButtonVariant.Secondary,
                        enabled = !state.saving,
                        modifier = Modifier.testTag("metadata.retry"),
                    )
                }

                !state.ready -> {
                    Text(stringResource(R.string.metadata_loading), color = colors.textMuted)
                }

                tab == 0 -> {
                    MetadataInformationForm(state, onUpdate, onNumber, onChooseArtwork, onRemoveArtwork, onExportArtwork)
                }

                else -> {
                    androidx.compose.material3.OutlinedTextField(
                        value = state.draft.lyrics,
                        onValueChange = { value -> onUpdate { it.lyrics = value } },
                        placeholder = { Text(stringResource(R.string.metadata_lyrics)) },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 260.dp).testTag("metadata.lyrics"),
                    )
                }
            }
            state.error?.let {
                Text(
                    stringResource(it.messageRes()) + (state.errorDetail?.takeIf(String::isNotBlank)?.let { detail -> ": $detail" } ?: ""),
                    color = colors.textMuted,
                    modifier = Modifier.testTag("metadata.error"),
                )
            }
            if (state.error == MetadataEditUiError.RecoveryConflict) {
                SistrumPillButton(
                    label = stringResource(R.string.metadata_save_original),
                    onClick = onSaveOriginal,
                    variant = SistrumPillButtonVariant.Secondary,
                    enabled = !state.saving,
                    modifier = Modifier.testTag("metadata.saveOriginal"),
                )
            }
            if (state.exportFailed) {
                Text(
                    stringResource(R.string.metadata_export_failed),
                    color = colors.textMuted,
                    modifier = Modifier.testTag("metadata.exportFailed"),
                )
            }
            SistrumPillButton(
                label = stringResource(if (state.saving) R.string.metadata_saving else R.string.metadata_save),
                onClick = onSave,
                variant = SistrumPillButtonVariant.Primary,
                enabled = state.ready && !state.saving,
                modifier = Modifier.testTag("metadata.save"),
            )
        },
    )
}

@Composable
private fun MetadataInformationForm(
    state: MetadataEditUiState,
    onUpdate: ((MetadataUpdate) -> Unit) -> Unit,
    onNumber: (MetadataEditUiState.NumberField, String) -> Unit,
    onChooseArtwork: () -> Unit,
    onRemoveArtwork: () -> Unit,
    onExportArtwork: () -> Unit,
) {
    val colors = LocalSistrumColors.current
    Column(
        Modifier.fillMaxWidth().heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(96.dp).clip(RoundedCornerShape(10.dp)).background(colors.card),
                contentAlignment = Alignment.Center,
            ) {
                state.preview?.let {
                    Image(it.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                } ?: Text("♪", color = colors.textMuted)
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SistrumPillButton(
                    label = stringResource(R.string.metadata_change_artwork),
                    onClick = onChooseArtwork,
                    variant = SistrumPillButtonVariant.Secondary,
                    modifier = Modifier.testTag("metadata.changeArtwork"),
                )
                SistrumPillButton(
                    label = stringResource(R.string.metadata_remove_artwork),
                    onClick = onRemoveArtwork,
                    variant = SistrumPillButtonVariant.Secondary,
                    enabled = state.preview != null,
                    modifier = Modifier.testTag("metadata.removeArtwork"),
                )
                if (state.originalArtwork != null) {
                    SistrumPillButton(
                        label = stringResource(R.string.metadata_export_artwork),
                        onClick = onExportArtwork,
                        variant = SistrumPillButtonVariant.Secondary,
                        modifier = Modifier.testTag("metadata.exportArtwork"),
                    )
                }
            }
        }
        SistrumTextField(
            state.draft.title,
            { value -> onUpdate { it.title = value } },
            stringResource(R.string.metadata_title),
            size = SistrumTextFieldSize.Medium,
            modifier = Modifier.testTag("metadata.title"),
        )
        SistrumTextField(
            state.draft.artist,
            { value -> onUpdate { it.artist = value } },
            stringResource(R.string.metadata_artist),
            size = SistrumTextFieldSize.Medium,
            modifier = Modifier.testTag("metadata.artist"),
        )
        SistrumTextField(
            state.draft.albumTitle,
            { value -> onUpdate { it.albumTitle = value } },
            stringResource(R.string.metadata_album),
            size = SistrumTextFieldSize.Medium,
            modifier = Modifier.testTag("metadata.album"),
        )
        SistrumTextField(
            state.draft.albumArtist,
            { value -> onUpdate { it.albumArtist = value } },
            stringResource(R.string.metadata_album_artist),
            size = SistrumTextFieldSize.Medium,
            modifier = Modifier.testTag("metadata.albumArtist"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SistrumTextField(
                state.draft.genre,
                { value -> onUpdate { it.genre = value } },
                stringResource(R.string.metadata_genre),
                size = SistrumTextFieldSize.Medium,
                modifier = Modifier.weight(1f).testTag("metadata.genre"),
            )
            SistrumTextField(
                state.draft.composer,
                { value -> onUpdate { it.composer = value } },
                stringResource(R.string.metadata_composer),
                size = SistrumTextFieldSize.Medium,
                modifier = Modifier.weight(1f).testTag("metadata.composer"),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SistrumTextField(
                state.draft.releaseDate,
                { value -> onUpdate { it.releaseDate = value } },
                stringResource(R.string.metadata_release_date),
                size = SistrumTextFieldSize.Medium,
                modifier = Modifier.weight(1f).testTag("metadata.releaseDate"),
            )
            SistrumTextField(
                state.draft.originalDate,
                { value -> onUpdate { it.originalDate = value } },
                stringResource(R.string.metadata_original_date),
                size = SistrumTextFieldSize.Medium,
                modifier = Modifier.weight(1f).testTag("metadata.originalDate"),
            )
        }
        Text(stringResource(R.string.metadata_date_hint), style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(
                state.number(MetadataEditUiState.NumberField.TrackNumber),
                { onNumber(MetadataEditUiState.NumberField.TrackNumber, it) },
                stringResource(R.string.metadata_track_number),
                "metadata.trackNumber",
                Modifier.weight(1f),
            )
            NumberField(
                state.number(MetadataEditUiState.NumberField.TotalTracks),
                { onNumber(MetadataEditUiState.NumberField.TotalTracks, it) },
                stringResource(R.string.metadata_total_tracks),
                "metadata.totalTracks",
                Modifier.weight(1f),
            )
            NumberField(
                state.number(MetadataEditUiState.NumberField.Bpm),
                { onNumber(MetadataEditUiState.NumberField.Bpm, it) },
                stringResource(R.string.metadata_bpm),
                "metadata.bpm",
                Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(
                state.number(MetadataEditUiState.NumberField.DiscNumber),
                { onNumber(MetadataEditUiState.NumberField.DiscNumber, it) },
                stringResource(R.string.metadata_disc_number),
                "metadata.discNumber",
                Modifier.weight(1f),
            )
            NumberField(
                state.number(MetadataEditUiState.NumberField.TotalDiscs),
                { onNumber(MetadataEditUiState.NumberField.TotalDiscs, it) },
                stringResource(R.string.metadata_total_discs),
                "metadata.totalDiscs",
                Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SistrumTextField(
                state.draft.label,
                { value -> onUpdate { it.label = value } },
                stringResource(R.string.metadata_label),
                size = SistrumTextFieldSize.Medium,
                modifier = Modifier.weight(1f).testTag("metadata.label"),
            )
            SistrumTextField(
                state.draft.isrc,
                { value -> onUpdate { it.isrc = value } },
                stringResource(R.string.metadata_isrc),
                size = SistrumTextFieldSize.Medium,
                modifier = Modifier.weight(1f).testTag("metadata.isrc"),
            )
        }
    }
}

@Composable
private fun NumberField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    tag: String,
    modifier: Modifier,
) {
    SistrumTextField(value, onChange, label, size = SistrumTextFieldSize.Medium, modifier = modifier.testTag(tag))
}

private fun MetadataEditUiError.messageRes(): Int =
    when (this) {
        MetadataEditUiError.Load -> R.string.metadata_load_failed
        MetadataEditUiError.InvalidDate -> R.string.metadata_invalid_date
        MetadataEditUiError.InvalidNumber -> R.string.metadata_invalid_number
        MetadataEditUiError.InvalidArtwork -> R.string.metadata_invalid_artwork
        MetadataEditUiError.Write -> R.string.metadata_write_failed
        MetadataEditUiError.Refresh -> R.string.metadata_refresh_failed
        MetadataEditUiError.Playback -> R.string.metadata_playback_failed
        MetadataEditUiError.Busy -> R.string.library_error_busy
        MetadataEditUiError.Unsupported -> R.string.metadata_write_failed
        MetadataEditUiError.FileChanged -> R.string.metadata_file_changed
        MetadataEditUiError.InsufficientSpace -> R.string.metadata_insufficient_space
        MetadataEditUiError.RecoveryConflict -> R.string.metadata_recovery_conflict
    }

/** Every file whose interrupted edit still needs a decision, straight from the recovery journals. */
@Composable
internal fun MetadataRecoveryDialog(
    paths: List<String>,
    exportFailed: Boolean,
    onSaveOriginal: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalSistrumColors.current
    SistrumDialog(
        title = stringResource(R.string.metadata_recovery_title),
        description = stringResource(R.string.metadata_recovery_conflict_notice),
        dismissLabel = stringResource(R.string.close),
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            paths.forEach { path ->
                Text(path.substringAfterLast('/'), color = colors.textMuted)
                SistrumPillButton(
                    label = stringResource(R.string.metadata_save_original),
                    onClick = { onSaveOriginal(path) },
                    variant = SistrumPillButtonVariant.Secondary,
                    modifier = Modifier.testTag("metadata.recovery.save"),
                )
            }
            if (exportFailed) {
                Text(stringResource(R.string.metadata_export_failed), color = colors.textMuted)
            }
        }
    }
}
