package com.amwolfstein.sistrum.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.player.EqualizerFrequenciesHz
import com.amwolfstein.sistrum.player.EqualizerSettings
import com.amwolfstein.sistrum.player.LivingArtworkStyle
import com.amwolfstein.sistrum.player.normalizeEqGain
import com.amwolfstein.sistrum.ui.components.ActionList
import com.amwolfstein.sistrum.ui.components.ActionListContainerStyle
import com.amwolfstein.sistrum.ui.components.ActionListDivider
import com.amwolfstein.sistrum.ui.components.ActionListDividerStyle
import com.amwolfstein.sistrum.ui.components.ActionListItem
import com.amwolfstein.sistrum.ui.components.LabeledCard
import com.amwolfstein.sistrum.ui.components.RadioList
import com.amwolfstein.sistrum.ui.components.Selection
import com.amwolfstein.sistrum.ui.components.SelectionOption
import com.amwolfstein.sistrum.ui.components.SistrumTrackSlider
import com.amwolfstein.sistrum.ui.components.TextHelper
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import com.amwolfstein.sistrum.widget.PlayerWidgetSettings
import com.amwolfstein.sistrum.widget.PlayerWidgetTheme
import kotlin.math.roundToInt

@Composable
internal fun PlaybackSettingsContent(
    showFullscreenQualityBadge: Boolean,
    onShowFullscreenQualityBadgeChanged: (Boolean) -> Unit,
    keepScreenOnForLyrics: Boolean,
    onKeepScreenOnForLyricsChanged: (Boolean) -> Unit,
    lyricsGlowEnabled: Boolean,
    onLyricsGlowChanged: (Boolean) -> Unit,
    onSongTransitionSelected: () -> Unit,
    onVolumeNormalizationSelected: () -> Unit,
    onEqualizerSelected: () -> Unit,
    autoAdvanceNotifications: Boolean = true,
    onAutoAdvanceNotifications: (Boolean) -> Unit = {},
    livingArtworkBackground: Boolean = true,
    onLivingArtworkBackgroundChanged: (Boolean) -> Unit = {},
    livingArtworkStyle: LivingArtworkStyle = LivingArtworkStyle.Mesh,
    onLivingArtworkStyleChanged: (LivingArtworkStyle) -> Unit = {},
    preventSleep: Boolean = false,
    onPreventSleep: (Boolean) -> Unit = {},
    vinylArtwork: Boolean = false,
    onVinylArtwork: (Boolean) -> Unit = {},
    livingLyricsBackground: Boolean = false,
    onLivingLyricsBackground: (Boolean) -> Unit = {},
    widget: PlayerWidgetSettings = PlayerWidgetSettings(),
    onWidgetEnabled: (Boolean) -> Unit = {},
    onWidgetTheme: (PlayerWidgetTheme) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing)) {
        com.amwolfstein.sistrum.ui.components.Card {
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.song_transition_title,
                            onClick = onSongTransitionSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.playback_volume_normalization,
                            onClick = onVolumeNormalizationSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.equalizer_title,
                            onClick = onEqualizerSelected,
                        ),
                        ActionListItem(
                            labelRes = R.string.track_advance,
                            trailingContent = { Switch(checked = autoAdvanceNotifications, onCheckedChange = onAutoAdvanceNotifications) },
                            onClick = { onAutoAdvanceNotifications(!autoAdvanceNotifications) },
                        ),
                        ActionListItem(
                            labelRes = R.string.playback_show_quality_badge,
                            trailingContent = {
                                Switch(
                                    checked = showFullscreenQualityBadge,
                                    onCheckedChange = onShowFullscreenQualityBadgeChanged,
                                )
                            },
                            onClick = { onShowFullscreenQualityBadgeChanged(!showFullscreenQualityBadge) },
                        ),
                        ActionListItem(
                            labelRes = R.string.playback_keep_screen_on_for_lyrics,
                            trailingContent = {
                                Switch(checked = keepScreenOnForLyrics, onCheckedChange = onKeepScreenOnForLyricsChanged)
                            },
                            onClick = { onKeepScreenOnForLyricsChanged(!keepScreenOnForLyrics) },
                        ),
                        ActionListItem(
                            labelRes = R.string.lyrics_glow,
                            trailingContent = {
                                Switch(checked = lyricsGlowEnabled, onCheckedChange = onLyricsGlowChanged)
                            },
                            onClick = { onLyricsGlowChanged(!lyricsGlowEnabled) },
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
                dividerStyle = ActionListDividerStyle.FullWidth,
            )
        }
        LabeledCard(
            label = stringResource(R.string.playback_fullscreen_background),
        ) {
            RadioList(
                options =
                    listOf(
                        SelectionOption(false, R.string.playback_background_solid),
                        SelectionOption(true, R.string.playback_background_living),
                    ),
                selectedValue = livingArtworkBackground,
                onValueSelected = onLivingArtworkBackgroundChanged,
            )
        }
        TextHelper(
            text =
                stringResource(
                    R.string.playback_background_helper,
                    stringResource(R.string.playback_background_living),
                    stringResource(R.string.playback_background_solid),
                ),
        )
        if (livingArtworkBackground || livingLyricsBackground) {
            LabeledCard(label = stringResource(R.string.playback_living_style)) {
                RadioList(
                    options =
                        listOf(
                            SelectionOption(LivingArtworkStyle.Mesh, R.string.playback_living_style_mesh),
                            SelectionOption(LivingArtworkStyle.Blurred, R.string.playback_living_style_blurred),
                        ),
                    selectedValue = livingArtworkStyle,
                    onValueSelected = onLivingArtworkStyleChanged,
                )
            }
            TextHelper(text = stringResource(R.string.playback_living_style_helper))
        }
        // Added after the existing sections so their order and position stay as before.
        LabeledCard(label = stringResource(R.string.settings_fullscreen_artwork)) {
            RadioList(
                options =
                    listOf(
                        SelectionOption(false, R.string.settings_artwork_square),
                        SelectionOption(true, R.string.settings_artwork_vinyl),
                    ),
                selectedValue = vinylArtwork,
                onValueSelected = onVinylArtwork,
            )
        }
        com.amwolfstein.sistrum.ui.components.Card {
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.settings_living_lyrics_background,
                            trailingContent = {
                                Switch(
                                    checked = livingLyricsBackground,
                                    onCheckedChange = onLivingLyricsBackground,
                                    modifier = Modifier.testTag("playback.livingLyrics"),
                                )
                            },
                            onClick = { onLivingLyricsBackground(!livingLyricsBackground) },
                        ),
                        ActionListItem(
                            labelRes = R.string.settings_prevent_sleep,
                            trailingContent = {
                                Switch(
                                    checked = preventSleep,
                                    onCheckedChange = onPreventSleep,
                                    modifier = Modifier.testTag("playback.preventSleep"),
                                )
                            },
                            onClick = { onPreventSleep(!preventSleep) },
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
                dividerStyle = ActionListDividerStyle.FullWidth,
            )
        }
        LabeledCard(label = stringResource(R.string.settings_widget)) {
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.settings_widget_enabled,
                            trailingContent = {
                                Switch(
                                    checked = widget.enabled,
                                    onCheckedChange = onWidgetEnabled,
                                    modifier = Modifier.testTag("playback.widget"),
                                )
                            },
                            onClick = { onWidgetEnabled(!widget.enabled) },
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
            )
            ActionListDivider(style = ActionListDividerStyle.FullWidth)
            Selection(
                labelRes = R.string.settings_widget_theme,
                options =
                    listOf(
                        SelectionOption(PlayerWidgetTheme.System, R.string.widget_theme_system),
                        SelectionOption(PlayerWidgetTheme.Light, R.string.widget_theme_light),
                        SelectionOption(PlayerWidgetTheme.Dark, R.string.widget_theme_dark),
                        SelectionOption(PlayerWidgetTheme.Black, R.string.widget_theme_black),
                    ),
                selectedValue = widget.theme,
                onValueSelected = onWidgetTheme,
                enabled = widget.enabled,
                modifier = Modifier.testTag("playback.widgetTheme"),
            )
        }
    }
}

@Composable
internal fun EqualizerContent(
    settings: EqualizerSettings,
    onEnabledChanged: (Boolean) -> Unit,
    onPresetSelected: (String) -> Unit,
    onBandChanged: (Int, Float) -> Unit,
    onPreamp: (Float) -> Unit,
    onWidth: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSistrumColors.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing)) {
        com.amwolfstein.sistrum.ui.components.Card {
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.equalizer_enable,
                            trailingContent = { Switch(checked = settings.enabled, onCheckedChange = onEnabledChanged) },
                            onClick = { onEnabledChanged(!settings.enabled) },
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
            )
            ActionListDivider(style = ActionListDividerStyle.FullWidth)
            Selection(
                labelRes = R.string.equalizer_preset,
                options = settings.profiles.map { SelectionOption(it.key, label = it.name) },
                selectedValue = settings.presetKey,
                onValueSelected = onPresetSelected,
            )
        }
        LabeledCard(label = stringResource(R.string.equalizer_bands)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)) {
                for (index in -1..9) {
                    val frequency = EqualizerFrequenciesHz.getOrNull(index)
                    val label =
                        when {
                            frequency == null -> stringResource(R.string.equalizer_preamp)
                            frequency < 1000 -> stringResource(R.string.equalizer_frequency_hz, frequency)
                            else -> stringResource(R.string.equalizer_frequency_khz, frequency / 1000)
                        }
                    val gain = settings.gainsDb.getOrNull(index) ?: settings.preampDb
                    Column(Modifier.width(68.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.equalizer_gain_value, gain), style = MaterialTheme.typography.labelSmall)
                        SistrumTrackSlider(
                            value = gain,
                            enabled = settings.enabled,
                            valueRange = -12f..12f,
                            onValueChange = {
                                if (index == -1) onPreamp(normalizeEqGain(it)) else onBandChanged(index, normalizeEqGain(it))
                            },
                            modifier =
                                Modifier
                                    .layout { measurable, _ ->
                                        val length = 190.dp.roundToPx()
                                        val child = measurable.measure(Constraints.fixed(length, 48.dp.roundToPx()))
                                        val shift = (child.width - child.height) / 2
                                        layout(child.height, child.width) { child.place(-shift, shift) }
                                    }.rotate(-90f)
                                    .semantics { contentDescription = label },
                            trackHeight = 6.dp,
                            activeTrackColor = colors.primary,
                            inactiveTrackColor = colors.buttonSecondary,
                        )
                        Text(label, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        val widthLabel = stringResource(R.string.equalizer_width)
        var width by remember(settings.widthPercent) { mutableFloatStateOf(settings.widthPercent) }
        var dragging by remember { mutableStateOf(false) }
        LabeledCard(label = widthLabel) {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${width.roundToInt()}%")
                Canvas(Modifier.size(160.dp, 90.dp)) {
                    val diameter = size.width
                    val bounds = Size(diameter, diameter)
                    val top = Offset(0f, size.height - diameter / 2)
                    drawArc(colors.buttonSecondary, 180f, 180f, true, top, bounds)
                    val angle = width * .45f
                    drawArc(colors.primary.copy(alpha = .5f), 270f - angle, 2 * angle, true, top, bounds)
                    drawCircle(colors.primary, 3.dp.toPx(), Offset(center.x, size.height))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("0")
                    SistrumTrackSlider(
                        value = width,
                        onInteractionChange = { dragging = it },
                        onValueChange = {
                            width = it
                            if (!dragging) onWidth(it.roundToInt().toFloat())
                        },
                        onValueChangeFinished = { onWidth(width.roundToInt().toFloat()) },
                        enabled = settings.widthAvailable,
                        valueRange = 0f..200f,
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp).semantics { contentDescription = widthLabel },
                        trackHeight = 6.dp,
                    )
                    Text("200")
                }
            }
        }
    }
}

/**
 * Port of desktop `PlaybackNormalizationSection` (pinned e03ae81): a note when
 * library analysis is off, the enable switch disabled without analysis, and
 * mode, target (-24...-6 LUFS with marks) and prevent clipping disabled unless
 * normalization and analysis are both on.
 */
@Composable
internal fun VolumeNormalizationContent(
    normalizationAvailable: Boolean,
    normalization: com.amwolfstein.sistrum.player.NormalizationSettings,
    onNormalizationChanged: (com.amwolfstein.sistrum.player.NormalizationEdit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSistrumColors.current
    val controlsEnabled = normalization.enabled && normalizationAvailable
    // Each control submits its own field edit, applied to the latest stored
    // settings. A lambda captured by an earlier gesture therefore cannot
    // replay an old mode or prevent-clip value.
    val edits = com.amwolfstein.sistrum.player.NormalizationEdits
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing)) {
        com.amwolfstein.sistrum.ui.components.Card {
            if (!normalizationAvailable) {
                Text(
                    text = stringResource(R.string.library_analysis_requires_enable),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .testTag("normalization.requiresAnalysis"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                ActionListDivider(style = ActionListDividerStyle.FullWidth)
            }
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.normalization_enable,
                            trailingContent = {
                                Switch(
                                    checked = normalization.enabled,
                                    enabled = normalizationAvailable,
                                    onCheckedChange = { onNormalizationChanged(edits.enabled(it)) },
                                    modifier = Modifier.testTag("playback.normalization"),
                                )
                            },
                            onClick = { if (normalizationAvailable) onNormalizationChanged(edits.enabled(!normalization.enabled)) },
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
            )
            TextHelper(text = stringResource(R.string.normalization_enable_desc), modifier = Modifier.padding(bottom = 12.dp))
            ActionListDivider(style = ActionListDividerStyle.FullWidth)
            Selection(
                labelRes = R.string.normalization_mode,
                options =
                    listOf(
                        SelectionOption(com.amwolfstein.sistrum.player.NormalizationMode.Track, R.string.normalization_track_mode),
                        SelectionOption(com.amwolfstein.sistrum.player.NormalizationMode.Album, R.string.normalization_album_mode),
                    ),
                selectedValue = normalization.mode,
                onValueSelected = { if (controlsEnabled) onNormalizationChanged(edits.mode(it)) },
                enabled = controlsEnabled,
                modifier = Modifier.testTag("normalization.mode"),
            )
            TextHelper(text = stringResource(R.string.normalization_mode_desc), modifier = Modifier.padding(bottom = 12.dp))
            ActionListDivider(style = ActionListDividerStyle.FullWidth)
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.normalization_target_lufs),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (controlsEnabled) colors.textMain else colors.textMuted,
                    )
                    Text(
                        stringResource(R.string.normalization_target_value, normalization.targetLufs.toInt()),
                        modifier = Modifier.testTag("normalization.targetValue"),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (controlsEnabled) colors.textMain else colors.textMuted,
                    )
                }
                LufsTargetSlider(
                    targetLufs = normalization.targetLufs,
                    enabled = controlsEnabled,
                    onTargetChanged = { onNormalizationChanged(edits.targetLufs(it)) },
                )
            }
            ActionListDivider(style = ActionListDividerStyle.FullWidth)
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.normalization_prevent_clip,
                            trailingContent = {
                                Switch(
                                    checked = normalization.preventClip,
                                    enabled = controlsEnabled,
                                    onCheckedChange = { onNormalizationChanged(edits.preventClip(it)) },
                                    modifier = Modifier.testTag("normalization.preventClip"),
                                )
                            },
                            onClick = { if (controlsEnabled) onNormalizationChanged(edits.preventClip(!normalization.preventClip)) },
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
            )
            TextHelper(text = stringResource(R.string.normalization_prevent_clip_desc), modifier = Modifier.padding(bottom = 12.dp))
        }
    }
}

@Composable
internal fun SongTransitionContent(
    crossfadeSeconds: Int,
    lastEnabledCrossfadeSeconds: Int,
    onCrossfadeSecondsChanged: (Int) -> Unit,
    blendArtworkDuringCrossfade: Boolean,
    onBlendArtworkDuringCrossfadeChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled = crossfadeSeconds > 0
    val displayedSeconds = if (enabled) crossfadeSeconds else lastEnabledCrossfadeSeconds
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing),
    ) {
        com.amwolfstein.sistrum.ui.components.Card {
            ActionList(
                items =
                    listOf(
                        ActionListItem(
                            labelRes = R.string.playback_crossfade,
                            trailingContent = {
                                Switch(
                                    checked = enabled,
                                    onCheckedChange = { checked ->
                                        onCrossfadeSecondsChanged(if (checked) lastEnabledCrossfadeSeconds else 0)
                                    },
                                )
                            },
                            onClick = {
                                onCrossfadeSecondsChanged(if (enabled) 0 else lastEnabledCrossfadeSeconds)
                            },
                        ),
                    ),
                containerStyle = ActionListContainerStyle.Plain,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing)) {
            val duration = stringResource(R.string.playback_crossfade_duration)
            val seconds = stringResource(R.string.playback_crossfade_duration_value, displayedSeconds)
            LabeledCard(label = if (enabled) duration else "$duration · $seconds") {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (enabled) {
                        Text(
                            text = seconds,
                            style = MaterialTheme.typography.labelMedium,
                            color = com.amwolfstein.sistrum.ui.theme.LocalSistrumColors.current.textMuted,
                        )
                    }
                    CrossfadeDurationSlider(
                        seconds = displayedSeconds,
                        onSecondsChanged = onCrossfadeSecondsChanged,
                        enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = duration },
                    )
                }
            }
            com.amwolfstein.sistrum.ui.components.Card {
                ActionList(
                    items =
                        listOf(
                            ActionListItem(
                                labelRes = R.string.playback_blend_artwork_during_crossfade,
                                trailingContent = {
                                    Switch(
                                        checked = blendArtworkDuringCrossfade,
                                        onCheckedChange = onBlendArtworkDuringCrossfadeChanged,
                                    )
                                },
                                onClick = {
                                    onBlendArtworkDuringCrossfadeChanged(!blendArtworkDuringCrossfade)
                                },
                            ),
                        ),
                    containerStyle = ActionListContainerStyle.Plain,
                )
            }
        }
    }
}
