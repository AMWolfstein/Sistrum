package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsAction
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsState
import com.amwolfstein.sistrum.lyrics.sidecarExtension
import com.amwolfstein.sistrum.ui.components.ActionList
import com.amwolfstein.sistrum.ui.components.ActionListContainerStyle
import com.amwolfstein.sistrum.ui.components.ActionListDividerStyle
import com.amwolfstein.sistrum.ui.components.ActionListItem
import com.amwolfstein.sistrum.ui.components.LabeledCard
import com.amwolfstein.sistrum.ui.components.Selection
import com.amwolfstein.sistrum.ui.components.SelectionOption
import com.amwolfstein.sistrum.ui.components.SistrumPillButton
import com.amwolfstein.sistrum.ui.components.SistrumPillButtonVariant
import com.amwolfstein.sistrum.ui.components.SistrumTextField
import com.amwolfstein.sistrum.ui.components.SistrumTextFieldSize
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors

@Composable
internal fun IntegrationContent(
    onLyricsSelected: () -> Unit,
    onArtistArtworkSelected: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        ActionList(
            items =
                listOf(
                    ActionListItem(R.string.lyrics_title, onClick = onLyricsSelected),
                    ActionListItem(R.string.artist_artwork_title, onClick = onArtistArtworkSelected),
                ),
            containerStyle = ActionListContainerStyle.Card,
            dividerStyle = ActionListDividerStyle.FullWidth,
        )
    }
}

@Composable
internal fun LyricsContent(
    localLyrics: LyricsSettingsUiState = LyricsSettingsUiState(),
    onPreferLocalChanged: (Boolean) -> Unit = {},
    onSubfolderEnabledChanged: (Boolean) -> Unit = {},
    onSubfolderNameSaved: (String) -> Unit = {},
    onFolderEnabledChanged: (Boolean) -> Unit = {},
    onChooseFolder: () -> Unit = {},
    onClearFolder: () -> Unit = {},
    onDismissError: () -> Unit = {},
    modifier: Modifier = Modifier,
    plugins: LyricsPluginSettingsState = LyricsPluginSettingsState(),
    onPluginAction: (LyricsPluginSettingsAction) -> Unit = {},
    onInstallPlugin: () -> Unit = {},
    onReorderDragStateChange: (Boolean) -> Unit = {},
) {
    val colors = LocalSistrumColors.current
    val settings = localLyrics.settings
    val extensions = LyricsFormat.entries.joinToString(", ") { "." + it.sidecarExtension }
    var subfolderName by remember(settings.subfolderName) { mutableStateOf(settings.subfolderName) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing)) {
        LabeledCard(label = stringResource(R.string.lyrics_local_title)) {
            Column(Modifier.fillMaxWidth()) {
                LyricsToggleRow(
                    label = stringResource(R.string.lyrics_prefer_local),
                    description = stringResource(R.string.lyrics_prefer_local_desc),
                    checked = settings.preferLocal,
                    onCheckedChange = onPreferLocalChanged,
                    tag = "settings.lyrics.preferLocal",
                )
                LyricsToggleRow(
                    label = stringResource(R.string.lyrics_subfolder_enabled),
                    description = stringResource(R.string.lyrics_subfolder_desc),
                    checked = settings.subfolderEnabled,
                    onCheckedChange = onSubfolderEnabledChanged,
                    tag = "settings.lyrics.subfolderEnabled",
                )
                LyricsToggleRow(
                    label = stringResource(R.string.lyrics_folder_enabled),
                    description = stringResource(R.string.lyrics_folder_desc),
                    checked = settings.folderEnabled,
                    onCheckedChange = onFolderEnabledChanged,
                    tag = "settings.lyrics.folderEnabled",
                )
            }
            if (settings.subfolderEnabled) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SistrumTextField(
                        value = subfolderName,
                        onValueChange = {
                            subfolderName = it
                            onDismissError()
                        },
                        placeholder = stringResource(R.string.lyrics_subfolder_name),
                        size = SistrumTextFieldSize.Medium,
                        onDone = {
                            onSubfolderNameSaved(subfolderName)
                        },
                        trailingContent = {
                            SistrumPillButton(
                                label = stringResource(R.string.lyrics_subfolder_save),
                                onClick = { onSubfolderNameSaved(subfolderName) },
                                fullWidth = false,
                                variant = SistrumPillButtonVariant.Secondary,
                            )
                        },
                        modifier = Modifier.testTag("settings.lyrics.subfolderName"),
                    )
                    Text(
                        stringResource(R.string.lyrics_subfolder_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
            }
            if (settings.folderEnabled) {
                // The path has its own line, so long paths never squeeze the buttons away.
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text =
                            settings.folder?.path?.takeIf(String::isNotEmpty)
                                ?: stringResource(R.string.lyrics_selected_folder),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SistrumPillButton(
                            label = stringResource(R.string.lyrics_choose_folder),
                            onClick = onChooseFolder,
                            fullWidth = false,
                            variant = SistrumPillButtonVariant.Secondary,
                            modifier = Modifier.testTag("settings.lyrics.chooseFolder"),
                        )
                        if (settings.folder != null) {
                            SistrumPillButton(
                                label = stringResource(R.string.lyrics_clear_folder),
                                onClick = onClearFolder,
                                fullWidth = false,
                                variant = SistrumPillButtonVariant.Secondary,
                            )
                        }
                    }
                }
            }
            if (localLyrics.invalidSubfolder) {
                Text(
                    stringResource(R.string.lyrics_invalid_subfolder),
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    color = colors.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (localLyrics.failed || localLyrics.folderFailed) {
                Text(
                    stringResource(
                        if (localLyrics.folderFailed) R.string.lyrics_folder_failed else R.string.lyrics_settings_failed,
                    ),
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    color = colors.textMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                stringResource(R.string.lyrics_supported_extensions, extensions),
                Modifier.padding(horizontal = 20.dp, vertical = 12.dp).testTag("settings.lyrics.supportedExtensions"),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
        }
        LyricsPluginCards(plugins, onPluginAction, onInstallPlugin, onReorderDragStateChange)
    }
}

@Composable
private fun LyricsToggleRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String,
) {
    val colors = LocalSistrumColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.textMain)
            Text(description, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.testTag(tag))
    }
}
