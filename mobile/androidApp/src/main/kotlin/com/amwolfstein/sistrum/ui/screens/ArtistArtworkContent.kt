package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPlugin
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginStatus
import com.amwolfstein.sistrum.ui.components.ActionList
import com.amwolfstein.sistrum.ui.components.ActionListContainerStyle
import com.amwolfstein.sistrum.ui.components.ActionListDividerStyle
import com.amwolfstein.sistrum.ui.components.ActionListItem
import com.amwolfstein.sistrum.ui.components.LabeledCard
import com.amwolfstein.sistrum.ui.components.SistrumDialog
import com.amwolfstein.sistrum.ui.components.SistrumPillButton
import com.amwolfstein.sistrum.ui.components.SistrumPillButtonVariant
import com.amwolfstein.sistrum.ui.components.SistrumTextField
import com.amwolfstein.sistrum.ui.components.SistrumTextFieldSize
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors

@Composable
internal fun ArtistArtworkContent(
    state: ArtistArtworkUiState,
    onAutomaticFetchChanged: (Boolean) -> Unit = {},
    onEnabledChanged: (String, Boolean) -> Unit = { _, _ -> },
    onMove: (String, Int) -> Unit = { _, _ -> },
    onRemove: (String) -> Unit = {},
    onInstall: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LocalSistrumColors.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing)) {
        LabeledCard(label = stringResource(R.string.artist_artwork_title)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        stringResource(R.string.artist_artwork_automatic_fetch),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMain,
                    )
                    Text(
                        stringResource(R.string.artist_artwork_automatic_fetch_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
                Switch(
                    checked = state.automaticFetch == true,
                    onCheckedChange = onAutomaticFetchChanged,
                    enabled = state.automaticFetch != null && !state.busy,
                    modifier = Modifier.testTag("settings.artistArtworkPlugins.automaticFetch"),
                )
            }
        }
        LabeledCard(label = stringResource(R.string.artist_artwork_providers)) {
            Column(Modifier.fillMaxWidth()) {
                if (state.plugins.isEmpty()) {
                    Text(
                        stringResource(R.string.artist_artwork_empty),
                        Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                } else {
                    state.plugins.forEachIndexed { index, plugin ->
                        ArtistArtworkPluginRow(
                            plugin = plugin,
                            index = index,
                            count = state.plugins.size,
                            busy = state.busy,
                            onEnabledChanged = onEnabledChanged,
                            onMove = onMove,
                            onRemove = onRemove,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    SistrumPillButton(
                        label = stringResource(R.string.artist_artwork_install),
                        onClick = onInstall,
                        variant = SistrumPillButtonVariant.Secondary,
                        enabled = !state.busy,
                        modifier = Modifier.testTag("settings.artistArtworkPlugins.install"),
                    )
                }
                state.error?.let {
                    Text(
                        "${stringResource(R.string.artist_artwork_error)}: $it",
                        Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtistArtworkPluginRow(
    plugin: ArtistArtworkPlugin,
    index: Int,
    count: Int,
    busy: Boolean,
    onEnabledChanged: (String, Boolean) -> Unit,
    onMove: (String, Int) -> Unit,
    onRemove: (String) -> Unit,
) {
    val colors = LocalSistrumColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(plugin.name, style = MaterialTheme.typography.bodyMedium, color = colors.textMain, maxLines = 1)
            val kind = stringResource(if (plugin.bundled) R.string.artist_artwork_bundled else R.string.artist_artwork_installed)
            val detail = listOfNotNull(kind, plugin.version, plugin.status.label()).joinToString(" · ")
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.textMuted, maxLines = 1)
        }
        if (index > 0) {
            SistrumPillButton(
                label = "↑",
                onClick = { onMove(plugin.id, index - 1) },
                fullWidth = false,
                variant = SistrumPillButtonVariant.Secondary,
                enabled = !busy,
            )
        }
        if (index < count - 1) {
            SistrumPillButton(
                label = "↓",
                onClick = { onMove(plugin.id, index + 1) },
                fullWidth = false,
                variant = SistrumPillButtonVariant.Secondary,
                enabled = !busy,
            )
        }
        if (!plugin.bundled) {
            SistrumPillButton(
                label = stringResource(R.string.artist_artwork_remove),
                onClick = { onRemove(plugin.id) },
                fullWidth = false,
                variant = SistrumPillButtonVariant.Secondary,
                enabled = !busy,
            )
        }
        Switch(
            checked = plugin.enabled,
            onCheckedChange = { onEnabledChanged(plugin.id, it) },
            enabled = !busy,
            modifier = Modifier.testTag("settings.artistArtworkPlugins.enabled.${plugin.id}"),
        )
    }
}

private fun ArtistArtworkPluginStatus.label(): String =
    when (this) {
        ArtistArtworkPluginStatus.Ready -> ""
        ArtistArtworkPluginStatus.Missing -> "missing"
        ArtistArtworkPluginStatus.Invalid -> "invalid"
    }

@Composable
internal fun ArtistArtworkEditor(
    artistID: String,
    artistName: String,
    currentArtworkPath: String?,
    state: ArtistArtworkEditorUiState,
    onQueryChanged: (String) -> Unit,
    onSearch: () -> Unit,
    onSelect: (com.amwolfstein.sistrum.artistartwork.ArtistArtworkSearchResult) -> Unit,
    onLoadThumbnail: (com.amwolfstein.sistrum.artistartwork.ArtistArtworkSearchResult) -> Unit = {},
    onSave: () -> Unit,
    onChooseFile: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = LocalSistrumColors.current
    val uriHandler = LocalUriHandler.current
    SistrumDialog(
        title = stringResource(R.string.artist_artwork_edit),
        description = artistName,
        dismissLabel = stringResource(R.string.cancel),
        onDismiss = onDismiss,
        content = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val currentArtwork by androidx.compose.runtime.produceState<ByteArray?>(null, currentArtworkPath) {
                    value =
                        currentArtworkPath?.let { path ->
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching { java.io.File(path).readBytes() }.getOrNull()
                            }
                        }
                }
                ArtistArtworkPreview(
                    label = stringResource(R.string.artist_artwork_current),
                    data = currentArtwork,
                )
                state.draft?.let { draft ->
                    ArtistArtworkPreview(stringResource(R.string.artist_artwork_preview), draft.data)
                }
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SistrumPillButton(
                        label = stringResource(R.string.artist_artwork_choose_file),
                        onClick = onChooseFile,
                        variant = SistrumPillButtonVariant.Secondary,
                        enabled = !state.loadingDraft && !state.saving,
                        modifier = Modifier.testTag("artistArtwork.chooseFile"),
                    )
                    if (state.loadingDraft) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.testTag("artistArtwork.draftLoading"),
                        )
                    }
                    state.draft?.let { draft ->
                        draft.result?.candidate?.sourceURL?.let { source ->
                            Text(
                                stringResource(R.string.artist_artwork_source),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textMain,
                                modifier =
                                    Modifier
                                        .clickable { uriHandler.openUri(source) }
                                        .testTag("artistArtwork.source"),
                            )
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SistrumTextField(
                    value = state.query,
                    onValueChange = onQueryChanged,
                    placeholder = stringResource(R.string.artist_artwork_query),
                    size = SistrumTextFieldSize.Medium,
                    onDone = onSearch,
                    modifier = Modifier.weight(1f).testTag("artistArtwork.query"),
                )
                SistrumPillButton(
                    label = stringResource(if (state.searching) R.string.artist_artwork_searching else R.string.artist_artwork_search),
                    onClick = onSearch,
                    fullWidth = false,
                    variant = SistrumPillButtonVariant.Primary,
                    enabled = !state.searching,
                    modifier = Modifier.testTag("artistArtwork.search"),
                )
            }
            // A failed download keeps the candidate list selectable; only the error is added.
            state.error?.let {
                Text(
                    stringResource(
                        when (state.error) {
                            ArtistArtworkEditorError.Query -> R.string.artist_artwork_search_error
                            ArtistArtworkEditorError.Search -> R.string.artist_artwork_search_error
                            ArtistArtworkEditorError.Download -> R.string.artist_artwork_image_error
                            ArtistArtworkEditorError.Save -> R.string.artist_artwork_save_error
                            ArtistArtworkEditorError.TooLarge -> R.string.artist_artwork_too_large
                            ArtistArtworkEditorError.File -> R.string.artist_artwork_file_error
                        },
                    ),
                    color = colors.textMuted,
                    modifier = Modifier.testTag("artistArtwork.error"),
                )
            }
            when {
                state.noProviders -> {
                    Text(stringResource(R.string.artist_artwork_no_providers), color = colors.textMuted)
                }

                state.hasSearched && !state.searching && state.results.isEmpty() -> {
                    Text(stringResource(R.string.artist_artwork_no_results), color = colors.textMuted)
                }

                else -> {
                    if (state.partialFailure) {
                        Text(
                            stringResource(R.string.artist_artwork_partial_error),
                            color = colors.textMuted,
                            modifier = Modifier.testTag("artistArtwork.partialFailure"),
                        )
                    }
                    state.results.forEach { result ->
                        val selected = state.selected == result
                        androidx.compose.runtime.LaunchedEffect(result.candidate.imageURL) {
                            onLoadThumbnail(result)
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !state.loadingDraft && !state.saving) { onSelect(result) }
                                .padding(vertical = 8.dp)
                                .testTag("artistArtwork.result"),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ArtistArtworkThumbnail(state.thumbnails[result.candidate.imageURL])
                            Column(Modifier.weight(1f)) {
                                Text(
                                    result.candidate.artistName +
                                        if (result.candidate.disambiguation.isNullOrEmpty()) "" else " (${result.candidate.disambiguation})",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selected) colors.textMain else colors.textMuted,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(result.providerName, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                                    Text(
                                        result.candidate.sourceURL,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.clickable { uriHandler.openUri(result.candidate.sourceURL) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            SistrumPillButton(
                label = stringResource(if (state.saving) R.string.artist_artwork_saving else R.string.artist_artwork_save),
                onClick = onSave,
                variant = SistrumPillButtonVariant.Primary,
                enabled = state.draft != null && !state.saving,
                modifier = Modifier.testTag("artistArtwork.save"),
            )
        },
    )
}

@Composable
private fun ArtistArtworkThumbnail(image: android.graphics.Bitmap?) {
    if (image != null) {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = null,
            modifier =
                Modifier.size(44.dp).clip(
                    androidx.compose.foundation.shape
                        .RoundedCornerShape(6.dp),
                ),
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(
            Modifier
                .size(44.dp)
                .clip(
                    androidx.compose.foundation.shape
                        .RoundedCornerShape(6.dp),
                ).background(LocalSistrumColors.current.card),
        )
    }
}

@Composable
private fun ArtistArtworkPreview(
    label: String,
    data: ByteArray?,
) {
    val colors = LocalSistrumColors.current
    val targetPx = with(androidx.compose.ui.platform.LocalDensity.current) { 96.dp.roundToPx() }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
        val bitmap by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, data, targetPx) {
            value =
                data?.let { bytes ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        decodeSampledArtwork(bytes, targetPx)
                    }
                }
        }
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = label,
                modifier = Modifier.size(96.dp).clip(CircleShape),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.size(96.dp).clip(CircleShape).background(colors.card))
        }
    }
}
