package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.ui.components.ActionList
import com.amwolfstein.sistrum.ui.components.ActionListContainerStyle
import com.amwolfstein.sistrum.ui.components.ActionListItem
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.theme.SettingsIconTint

internal val SettingsSectionSpacing = 20.dp

@Composable
internal fun SettingsContent(
    onGeneralSelected: () -> Unit,
    onAppearanceSelected: () -> Unit,
    onLibrarySelected: () -> Unit,
    onPlaybackSelected: () -> Unit,
    onIntegrationSelected: () -> Unit,
    onAboutSelected: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        ActionList(
            items =
                listOf(
                    ActionListItem(
                        R.string.settings_general,
                        leadingSymbol = MaterialSymbols.Settings,
                        leadingIconBackground = SettingsIconTint.General,
                        onClick = onGeneralSelected,
                    ),
                    ActionListItem(
                        R.string.settings_appearance,
                        leadingSymbol = MaterialSymbols.Palette,
                        leadingIconBackground = SettingsIconTint.Appearance,
                        onClick = onAppearanceSelected,
                    ),
                    ActionListItem(
                        R.string.settings_library,
                        leadingSymbol = MaterialSymbols.Library,
                        leadingIconBackground = SettingsIconTint.Library,
                        onClick = onLibrarySelected,
                    ),
                    ActionListItem(
                        R.string.settings_playback,
                        leadingSymbol = MaterialSymbols.Subwoofer,
                        leadingIconBackground = SettingsIconTint.Playback,
                        onClick = onPlaybackSelected,
                    ),
                    ActionListItem(
                        R.string.settings_integration,
                        leadingSymbol = MaterialSymbols.Extension,
                        leadingIconBackground = SettingsIconTint.Integration,
                        onClick = onIntegrationSelected,
                    ),
                    ActionListItem(
                        R.string.settings_about,
                        leadingSymbol = MaterialSymbols.Info,
                        leadingIconBackground = SettingsIconTint.About,
                        onClick = onAboutSelected,
                    ),
                ),
            containerStyle = ActionListContainerStyle.Card,
        )
    }
}
