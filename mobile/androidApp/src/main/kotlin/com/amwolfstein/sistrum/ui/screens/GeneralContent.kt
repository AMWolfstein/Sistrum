package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.ui.components.ActionList
import com.amwolfstein.sistrum.ui.components.ActionListContainerStyle
import com.amwolfstein.sistrum.ui.components.ActionListItem
import com.amwolfstein.sistrum.ui.components.Card
import com.amwolfstein.sistrum.ui.components.LabeledCard
import com.amwolfstein.sistrum.ui.components.Selection
import com.amwolfstein.sistrum.ui.components.SelectionOption
import com.amwolfstein.sistrum.ui.components.TextHelper
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import dev.chrisbanes.haze.HazeState

/** Desktop General → behavior, limited to the settings Android can honour. */
@Composable
internal fun GeneralContent(
    queueSize: Int,
    onQueueSizeChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    automaticUpdates: Boolean = true,
    onAutomaticUpdatesChanged: (Boolean) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
) {
    val colors = LocalSistrumColors.current
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsSectionSpacing),
    ) {
        LabeledCard(label = stringResource(R.string.general_behavior_title)) {
            Card {
                Selection(
                    labelRes = R.string.playback_max_queue_size,
                    options =
                        SettingsDefaults.QueueSizes.map { size ->
                            SelectionOption(size, label = size.toString())
                        },
                    selectedValue = queueSize,
                    onValueSelected = onQueueSizeChanged,
                    hazeState = hazeState,
                    modifier = Modifier.testTag("general.queueSize"),
                )
            }
            TextHelper(text = stringResource(R.string.playback_max_queue_size_desc))
        }
        LabeledCard(label = stringResource(R.string.general_updates_title)) {
            Card {
                ActionList(
                    items =
                        listOf(
                            ActionListItem(
                                labelRes = R.string.general_auto_updates,
                                trailingContent = {
                                    Switch(
                                        checked = automaticUpdates,
                                        onCheckedChange = onAutomaticUpdatesChanged,
                                        modifier = Modifier.testTag("general.autoUpdates"),
                                    )
                                },
                                onClick = { onAutomaticUpdatesChanged(!automaticUpdates) },
                            ),
                            ActionListItem(
                                labelRes = R.string.general_check_updates,
                                onClick = onCheckForUpdates,
                            ),
                        ),
                    containerStyle = ActionListContainerStyle.Plain,
                )
            }
            TextHelper(text = stringResource(R.string.general_updates_manual), modifier = Modifier.testTag("general.updatesManual"))
        }
    }
}
