package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.settings.AccentColor
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.ActionList
import com.amwolfstein.sistrum.ui.components.ActionListContainerStyle
import com.amwolfstein.sistrum.ui.components.ActionListDivider
import com.amwolfstein.sistrum.ui.components.ActionListDividerStyle
import com.amwolfstein.sistrum.ui.components.ActionListItem
import com.amwolfstein.sistrum.ui.components.Card
import com.amwolfstein.sistrum.ui.components.LabeledCard
import com.amwolfstein.sistrum.ui.components.Selection
import com.amwolfstein.sistrum.ui.components.SelectionOption
import com.amwolfstein.sistrum.ui.components.SistrumTextField
import com.amwolfstein.sistrum.ui.components.TextHelper
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import dev.chrisbanes.haze.HazeState

@Composable
internal fun AppearanceContent(
    themeMode: ThemeMode,
    onThemeModeSelected: (ThemeMode) -> Unit,
    reduceTransparency: Boolean,
    onReduceTransparencyChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    language: AppLanguage = SettingsDefaults.Language,
    onLanguageSelected: (AppLanguage) -> Unit = {},
    accentColor: String = SettingsDefaults.AccentHex,
    onAccentColorSelected: (String) -> Unit = {},
) {
    val colors = LocalSistrumColors.current
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing),
    ) {
        Card {
            Selection(
                labelRes = R.string.appearance_language_title,
                options =
                    AppLanguage.entries.map { value ->
                        SelectionOption(value, label = value.title)
                    },
                selectedValue = language,
                onValueSelected = onLanguageSelected,
                hazeState = hazeState,
                modifier = Modifier.testTag("appearance.language"),
            )
            ActionListDivider(style = ActionListDividerStyle.FullWidth)
            Selection(
                labelRes = R.string.appearance_theme_title,
                options =
                    ThemeMode.entries.map { mode ->
                        SelectionOption(value = mode, labelRes = mode.labelRes)
                    },
                selectedValue = themeMode,
                onValueSelected = onThemeModeSelected,
                hazeState = hazeState,
                modifier = Modifier.testTag("appearance.theme"),
            )
            ActionListDivider(style = ActionListDividerStyle.FullWidth)
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.appearance_reduce_transparency,
                            trailingContent = {
                                Switch(
                                    checked = reduceTransparency,
                                    onCheckedChange = onReduceTransparencyChanged,
                                )
                            },
                            onClick = { onReduceTransparencyChanged(!reduceTransparency) },
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
            )
        }
        AccentColorCard(
            accentColor = accentColor,
            onAccentColorSelected = onAccentColorSelected,
        )
    }
}

@Composable
private fun AccentColorCard(
    accentColor: String,
    onAccentColorSelected: (String) -> Unit,
) {
    val colors = LocalSistrumColors.current
    val selected = AccentColor.parse(accentColor)
    var custom by remember(accentColor) { mutableStateOf(selected?.hex ?: SettingsDefaults.AccentHex) }
    val parsedCustom = AccentColor.parse(custom)
    LabeledCard(label = stringResource(R.string.appearance_accent_title)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.appearance_accent_desc),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (preset in AccentColor.Presets) {
                    val isSelected = preset.hex == selected?.hex
                    Box(
                        modifier =
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(preset.color)
                                .then(
                                    if (isSelected) {
                                        Modifier.border(2.dp, colors.textMain, CircleShape)
                                    } else {
                                        Modifier.border(1.dp, colors.borderGlass, CircleShape)
                                    },
                                ).testTag("appearance.accent.${preset.hex}")
                                .clickable { onAccentColorSelected(preset.hex) },
                    )
                }
            }
            SistrumTextField(
                value = custom,
                onValueChange = { custom = it.take(7).uppercase() },
                placeholder = stringResource(R.string.appearance_accent_custom),
                leadingSymbol = null,
                showClearButton = false,
                size = com.amwolfstein.sistrum.ui.components.SistrumTextFieldSize.Small,
                onDone = { parsedCustom?.let { onAccentColorSelected(it.hex) } },
                trailingContent = {
                    Box(
                        modifier =
                            Modifier
                                .size(40.dp)
                                .testTag("appearance.accent.apply")
                                .clickable { parsedCustom?.let { onAccentColorSelected(it.hex) } }
                                .background(
                                    if (parsedCustom != null) colors.primary else colors.buttonSecondary,
                                    RoundedCornerShape(20.dp),
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.appearance_accent_apply),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (parsedCustom != null) colors.onPrimary else colors.textMuted,
                        )
                    }
                },
                modifier = Modifier.testTag("appearance.accent.custom"),
            )
            if (parsedCustom == null) {
                TextHelper(text = stringResource(R.string.appearance_accent_invalid))
            }
        }
    }
}
