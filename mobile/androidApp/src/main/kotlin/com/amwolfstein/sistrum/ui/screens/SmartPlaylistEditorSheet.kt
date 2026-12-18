package com.amwolfstein.sistrum.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.library.playlists.SmartPlaylistDraft
import com.amwolfstein.sistrum.library.playlists.SmartPlaylistNumberInput
import com.amwolfstein.sistrum.smart.MoodDensityGrid
import com.amwolfstein.sistrum.smart.MoodPlaylistSelection
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartPlaylistLimit
import com.amwolfstein.sistrum.smart.SmartPlaylistOrder
import com.amwolfstein.sistrum.smart.SmartRuleField
import com.amwolfstein.sistrum.smart.SmartRuleMatch
import com.amwolfstein.sistrum.smart.SmartRuleOperator
import com.amwolfstein.sistrum.ui.components.MaterialSymbols
import com.amwolfstein.sistrum.ui.components.SistrumBottomSheet
import com.amwolfstein.sistrum.ui.components.SistrumGlassIconButton
import com.amwolfstein.sistrum.ui.components.SistrumTextField
import com.amwolfstein.sistrum.ui.components.SistrumTextFieldSize
import com.amwolfstein.sistrum.ui.theme.LocalSistrumColors
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Smart playlist rule and mood editor. The same sheet creates a new smart
 * playlist and edits an existing one; the saved value is an ordinary
 * [SmartPlaylistConfig] so live and frozen playlists share the evaluator.
 */
@Composable
internal fun SmartPlaylistEditorSheet(
    editing: Boolean,
    initialName: String = "",
    initialConfig: SmartPlaylistConfig? = null,
    moodAnalysisEnabled: Boolean = false,
    loadMoodGrid: suspend () -> MoodDensityGrid? = { null },
    recheckMoodAnalysis: suspend () -> Boolean = { moodAnalysisEnabled },
    onDismiss: () -> Unit,
    onSave: (String, SmartPlaylistConfig) -> Unit,
) {
    val locale = Locale.getDefault()
    val saveScope = rememberCoroutineScope()
    var name by remember(initialName) { mutableStateOf(initialName) }
    val initialMood = remember(initialConfig) { initialConfig?.let(MoodPlaylistSelection::from) }
    val initialDraft =
        remember(initialConfig, locale) {
            if (initialMood != null) null else initialConfig?.let { SmartPlaylistDraft.from(it.root, locale) }
        }
    var tab by remember(initialConfig) { mutableStateOf(if (initialMood != null) 1 else 0) }
    var draft by remember(initialConfig) {
        mutableStateOf(if (editing) initialDraft ?: SmartPlaylistDraft() else SmartPlaylistDraft.empty())
    }
    var mood by remember(initialConfig) {
        mutableStateOf(initialMood ?: MoodPlaylistSelection())
    }
    var limitEnabled by remember(initialConfig) { mutableStateOf(initialConfig?.limit?.enabled ?: false) }
    var limitCount by remember(initialConfig) {
        mutableStateOf(initialConfig?.limit?.count?.toString() ?: "25")
    }
    var limitBy by remember(initialConfig) { mutableStateOf(initialConfig?.limit?.by ?: SmartPlaylistOrder.Random) }
    var liveUpdating by remember(initialConfig) { mutableStateOf(initialConfig?.liveUpdating ?: true) }
    var saving by remember(initialConfig) { mutableStateOf(false) }
    var grid by remember { mutableStateOf<MoodDensityGrid?>(null) }
    var moodState by remember { mutableStateOf(if (moodAnalysisEnabled) "loading" else "disabled") }

    LaunchedEffect(tab, moodAnalysisEnabled) {
        if (!moodAnalysisEnabled) {
            // The analysis switch is the authority: a loaded map is stale once
            // analysis is turned off, and saving must be blocked again.
            grid = null
            moodState = "disabled"
        } else if (tab == 1 && grid == null) {
            moodState = "loading"
            grid = runCatching { loadMoodGrid() }.getOrNull()
            moodState = if (grid == null) "failed" else "ready"
        }
    }

    val parsedLimit = if (limitEnabled) SmartPlaylistNumberInput.limitCount(limitCount, locale) else null
    val configuredLimit =
        SmartPlaylistLimit(
            enabled = limitEnabled,
            count = parsedLimit ?: 0,
            by = limitBy,
        )
    // Desktop refuses trees the editor cannot represent instead of flattening
    // them into an empty form that would overwrite the saved rules.
    val canEditRules = !editing || (initialConfig != null && (initialDraft != null || initialMood != null))
    val config =
        when {
            !canEditRules -> {
                null
            }

            name.trim().isEmpty() -> {
                null
            }

            tab == 0 -> {
                runCatching {
                    draft.config(locale, configuredLimit, liveUpdating)
                }.getOrNull()
            }

            moodState == "ready" && moodAnalysisEnabled -> {
                runCatching {
                    mood.config(configuredLimit, liveUpdating)
                }.getOrNull()
            }

            else -> {
                null
            }
        }
    val latestConfig by rememberUpdatedState(config)
    val latestName by rememberUpdatedState(name)
    val latestTab by rememberUpdatedState(tab)
    val latestRecheck by rememberUpdatedState(recheckMoodAnalysis)
    val colors = LocalSistrumColors.current

    SistrumBottomSheet(
        title = {
            Text(
                stringResource(if (editing) R.string.playlist_edit_rules else R.string.playlist_new_smart),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textMain,
            )
        },
        onDismiss = onDismiss,
        leadingAction = { dismiss ->
            SistrumGlassIconButton(
                hazeState = null,
                symbol = MaterialSymbols.Close,
                label = stringResource(R.string.cancel),
                onClick = dismiss,
            )
        },
        trailingAction = {
            SistrumGlassIconButton(
                hazeState = null,
                symbol = MaterialSymbols.Check,
                label = stringResource(R.string.save),
                onClick = {
                    // One save per approval: what was on screen at the tap is
                    // what gets saved, and a second tap does nothing.
                    val request = latestConfig
                    val requestName = latestName.trim()
                    if (request != null && !saving) {
                        saving = true
                        // Desktop re-reads the analysis switch inside save; a
                        // composed Ready state may predate turning it off.
                        if (latestTab == 1) {
                            saveScope.launch {
                                if (runCatching { latestRecheck() }.getOrDefault(false)) {
                                    onSave(requestName, request)
                                } else {
                                    grid = null
                                    moodState = "disabled"
                                    saving = false
                                }
                            }
                        } else {
                            onSave(requestName, request)
                        }
                    }
                },
                modifier = Modifier.testTag("smart-playlist-save"),
            )
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SistrumTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth().testTag("smart-playlist-name"),
                placeholder = stringResource(R.string.playlist_name),
                size = SistrumTextFieldSize.Medium,
            )
            if (!canEditRules) {
                Text(stringResource(R.string.playlist_smart_unsupported_rules), color = colors.qualityHiRes)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(stringResource(R.string.playlist_smart_filters), tab == 0) { tab = 0 }
                    ChoiceChip(
                        stringResource(R.string.playlist_smart_mood),
                        tab == 1,
                        Modifier.testTag("smart-mood-tab"),
                    ) { tab = 1 }
                }
                if (tab == 0) {
                    draft.groups.forEachIndexed { groupIndex, group ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(colors.glassElevated, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(groupMatchLabel(group.match), style = MaterialTheme.typography.labelMedium)
                                MatchChoice(group.match) { value ->
                                    draft =
                                        draft.copy(
                                            groups =
                                                draft.groups.toMutableList().also {
                                                    it[groupIndex] = it[groupIndex].copy(match = value)
                                                },
                                        )
                                }
                                Text(
                                    stringResource(R.string.playlist_smart_rule_count, draft.ruleCount),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                )
                                Box(Modifier.weight(1f))
                                Text(
                                    stringResource(R.string.remove),
                                    color = colors.textMuted,
                                    modifier =
                                        Modifier.clickable {
                                            draft = draft.copy(groups = draft.groups.filterIndexed { index, _ -> index != groupIndex })
                                        },
                                )
                            }
                            group.rules.forEachIndexed { ruleIndex, rule ->
                                RuleRow(
                                    rule = rule,
                                    onRule = { updated ->
                                        draft =
                                            draft.copy(
                                                groups =
                                                    draft.groups.toMutableList().also { groups ->
                                                        groups[groupIndex] =
                                                            groups[groupIndex].copy(
                                                                rules =
                                                                    groups[groupIndex].rules.toMutableList().also {
                                                                        it[ruleIndex] = updated
                                                                    },
                                                            )
                                                    },
                                            )
                                    },
                                    onRemove = {
                                        draft =
                                            draft.copy(
                                                groups =
                                                    draft.groups.toMutableList().also { groups ->
                                                        groups[groupIndex] =
                                                            groups[groupIndex].copy(
                                                                rules =
                                                                    groups[groupIndex].rules.filterIndexed { index, _ ->
                                                                        index != ruleIndex
                                                                    },
                                                            )
                                                    },
                                            )
                                    },
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    stringResource(R.string.playlist_smart_add_rule),
                                    color = colors.primary,
                                    modifier =
                                        Modifier.clickable {
                                            draft =
                                                draft.copy(
                                                    groups =
                                                        draft.groups.toMutableList().also { groups ->
                                                            groups[groupIndex] =
                                                                groups[groupIndex].copy(
                                                                    rules = groups[groupIndex].rules + SmartPlaylistDraft.Rule(),
                                                                )
                                                        },
                                                )
                                        },
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(
                            stringResource(R.string.playlist_smart_add_group),
                            color = colors.primary,
                            modifier =
                                Modifier.clickable {
                                    draft =
                                        draft.copy(
                                            groups = draft.groups + SmartPlaylistDraft.Group(rules = listOf(SmartPlaylistDraft.Rule())),
                                        )
                                },
                        )
                        if (draft.groups.size > 1) {
                            Text(
                                stringResource(R.string.playlist_smart_match_groups, matchLabel(draft.match)),
                                modifier =
                                    Modifier.clickable {
                                        draft =
                                            draft.copy(
                                                match = if (draft.match == SmartRuleMatch.All) SmartRuleMatch.Any else SmartRuleMatch.All,
                                            )
                                    },
                            )
                        }
                    }
                } else {
                    when (moodState) {
                        "disabled" -> {
                            Text(stringResource(R.string.playlist_smart_mood_requires_analysis), color = colors.textMuted)
                        }

                        "failed" -> {
                            Text(stringResource(R.string.playlist_smart_mood_failed), color = colors.textMuted)
                        }

                        "loading" -> {
                            Text(stringResource(R.string.playlist_smart_mood_loading), color = colors.textMuted)
                        }

                        else -> {
                            val density = grid
                            if (density != null) {
                                Text(
                                    stringResource(R.string.playlist_smart_mood_coverage, density.analyzedCount, density.totalCount),
                                    color = colors.textMuted,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                MoodDensityMap(density, mood) { mood = it }
                            }
                            MoodRange(stringResource(R.string.playlist_smart_energy), mood.energy) { mood = mood.copy(energy = it) }
                            MoodRange(stringResource(R.string.playlist_smart_danceability), mood.danceability) {
                                mood = mood.copy(danceability = it)
                            }
                            MoodRange(stringResource(R.string.playlist_smart_brightness), mood.brightness) {
                                mood = mood.copy(brightness = it)
                            }
                            if (!mood.isValid) {
                                Text(stringResource(R.string.playlist_smart_mood_invalid), color = colors.qualityHiRes)
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.playlist_smart_limit), Modifier.weight(1f))
                    Switch(
                        checked = limitEnabled,
                        onCheckedChange = { limitEnabled = it },
                        modifier = Modifier.testTag("smart-limit-switch"),
                    )
                }
                if (limitEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SistrumTextField(
                            value = limitCount,
                            onValueChange = { limitCount = it },
                            modifier = Modifier.size(width = 96.dp, height = 48.dp).testTag("smart-limit-count"),
                            placeholder = "25",
                            size = SistrumTextFieldSize.Medium,
                        )
                        OrderChoice(limitBy) { limitBy = it }
                    }
                    if (parsedLimit == null) {
                        Text(stringResource(R.string.playlist_smart_limit_invalid), color = colors.qualityHiRes)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.playlist_smart_live))
                        Text(
                            stringResource(R.string.playlist_smart_live_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                        )
                    }
                    Switch(checked = liveUpdating, onCheckedChange = { liveUpdating = it })
                }
            }
        }
    }
}

@Composable
internal fun MoodDensityMap(
    grid: MoodDensityGrid,
    selection: MoodPlaylistSelection,
    onSelection: (MoodPlaylistSelection) -> Unit,
) {
    val colors = LocalSistrumColors.current
    val latestSelection by rememberUpdatedState(selection)
    val latestOnSelection by rememberUpdatedState(onSelection)
    val peak = grid.counts.maxOfOrNull { row -> row.maxOrNull() ?: 0 }?.coerceAtLeast(1) ?: 1
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .testTag("smart-mood-map")
            .semantics {
                contentDescription = "Mood density map ${grid.analyzedCount} of ${grid.totalCount}"
            }.pointerInput(grid) {
                var mode: MoodMapDrag? = null
                detectDragGestures(
                    onDragStart = { start ->
                        val current = latestSelection
                        val mapSize = size.toSize()
                        val rect = moodSelectionRect(current, mapSize)
                        mode =
                            when {
                                rect == null -> {
                                    MoodMapDrag.Draw(start)
                                }

                                else -> {
                                    val corners = moodRectCorners(rect)
                                    val corner =
                                        corners.indexOfFirst { candidate ->
                                            (candidate - start).getDistance() <= MoodMapCornerTouchPx
                                        }
                                    when {
                                        corner >= 0 -> MoodMapDrag.Draw(corners[3 - corner])
                                        rect.contains(start) -> MoodMapDrag.Move(current, start)
                                        else -> MoodMapDrag.Draw(start)
                                    }
                                }
                            }
                    },
                    onDragEnd = { mode = null },
                    onDragCancel = { mode = null },
                ) { change, _ ->
                    val mapSize = size.toSize()
                    val current = latestSelection
                    when (val active = mode) {
                        is MoodMapDrag.Draw -> {
                            latestOnSelection(
                                moodSelectionFromPoints(
                                    active.anchor,
                                    change.position,
                                    mapSize,
                                    brightness = current.brightness,
                                ),
                            )
                        }

                        is MoodMapDrag.Move -> {
                            latestOnSelection(
                                moodSelectionMoved(active.original, change.position - active.start, mapSize),
                            )
                        }

                        null -> {
                            Unit
                        }
                    }
                }
            },
    ) {
        val cellWidth = size.width / MoodDensityGrid.Size
        val cellHeight = size.height / MoodDensityGrid.Size
        for (x in 0 until MoodDensityGrid.Size) {
            for (y in 0 until MoodDensityGrid.Size) {
                val count = grid.counts[x][y]
                if (count <= 0) continue
                val alpha = 0.18f + 0.72f * (count.toFloat() / peak.toFloat())
                drawRect(
                    color = colors.primary.copy(alpha = alpha),
                    topLeft = Offset(x * cellWidth, size.height - (y + 1) * cellHeight),
                    size = Size(cellWidth, cellHeight),
                )
            }
        }
        val rect = moodSelectionRect(selection, size)
        if (rect != null) {
            drawRect(
                color = colors.textMain.copy(alpha = 0.16f),
                topLeft = rect.topLeft,
                size = rect.size,
            )
            drawRect(
                color = colors.textMain,
                topLeft = rect.topLeft,
                size = rect.size,
                style =
                    androidx.compose.ui.graphics.drawscope
                        .Stroke(width = 2f),
            )
        }
    }
}

private sealed interface MoodMapDrag {
    data class Draw(
        val anchor: Offset,
    ) : MoodMapDrag

    data class Move(
        val original: MoodPlaylistSelection,
        val start: Offset,
    ) : MoodMapDrag
}

/** Desktop's 10-point corner handle; Compose maps the same radius to pixels. */
private const val MoodMapCornerTouchPx = 24f

private fun moodRectCorners(rect: Rect): List<Offset> =
    listOf(
        Offset(rect.left, rect.top),
        Offset(rect.right, rect.top),
        Offset(rect.left, rect.bottom),
        Offset(rect.right, rect.bottom),
    )

private fun androidx.compose.ui.unit.IntSize.toSize(): Size = Size(width.toFloat(), height.toFloat())

internal fun moodSelectionRect(
    selection: MoodPlaylistSelection,
    size: Size,
): Rect? {
    if (!selection.isValid || size.width <= 0f || size.height <= 0f) return null
    val left = (selection.danceability.lower.coerceIn(0.0, 1.0) * size.width).toFloat()
    val right = (selection.danceability.upper.coerceIn(0.0, 1.0) * size.width).toFloat()
    val top = ((1.0 - selection.energy.upper.coerceIn(0.0, 1.0)) * size.height).toFloat()
    val bottom = ((1.0 - selection.energy.lower.coerceIn(0.0, 1.0)) * size.height).toFloat()
    return Rect(left, top, right, bottom)
}

internal fun moodSelectionFromPoints(
    first: Offset,
    second: Offset,
    size: Size,
    brightness: MoodPlaylistSelection.Bounds = MoodPlaylistSelection().brightness,
): MoodPlaylistSelection {
    val left = minOf(first.x, second.x).coerceIn(0f, size.width)
    val right = maxOf(first.x, second.x).coerceIn(0f, size.width)
    val top = minOf(first.y, second.y).coerceIn(0f, size.height)
    val bottom = maxOf(first.y, second.y).coerceIn(0f, size.height)

    fun axis(
        lower: Double,
        upper: Double,
    ): MoodPlaylistSelection.Bounds {
        val span = upper - lower
        if (span >= 0.02) return MoodPlaylistSelection.Bounds(lower, upper)
        val center = ((lower + upper) / 2.0).coerceIn(0.01, 0.99)
        return MoodPlaylistSelection.Bounds(center - 0.01, center + 0.01)
    }
    return MoodPlaylistSelection(
        energy =
            axis(
                1.0 - (bottom / size.height).toDouble(),
                1.0 - (top / size.height).toDouble(),
            ),
        danceability =
            axis(
                (left / size.width).toDouble(),
                (right / size.width).toDouble(),
            ),
        // Drawing a new rectangle changes only the two mapped axes.
        brightness = brightness,
    )
}

internal fun moodSelectionMoved(
    original: MoodPlaylistSelection,
    delta: Offset,
    size: Size,
): MoodPlaylistSelection {
    val dx = (delta.x / size.width).toDouble()
    val dy = (delta.y / size.height).toDouble()

    fun move(
        bounds: MoodPlaylistSelection.Bounds,
        by: Double,
    ): MoodPlaylistSelection.Bounds {
        val width = bounds.upper - bounds.lower
        val lower = (bounds.lower + by).coerceIn(0.0, 1.0 - width)
        return MoodPlaylistSelection.Bounds(lower, lower + width)
    }
    return original.copy(
        danceability = move(original.danceability, dx),
        energy = move(original.energy, -dy),
    )
}

@Composable
private fun RuleRow(
    rule: SmartPlaylistDraft.Rule,
    onRule: (SmartPlaylistDraft.Rule) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalSistrumColors.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            DropdownChoice(rule.field.raw, SmartRuleField.entries.map { it.raw to it.raw }) { raw ->
                SmartRuleField.fromRaw(raw)?.let { onRule(rule.selectField(it)) }
            }
            DropdownChoice(rule.op.raw, rule.operators.map { it.raw to it.raw }) { raw ->
                SmartRuleOperator.fromRaw(raw)?.let { onRule(rule.selectOperator(it)) }
            }
            Text(stringResource(R.string.remove), color = colors.textMuted, modifier = Modifier.clickable(onClick = onRemove))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (rule.field.valueKind == com.amwolfstein.sistrum.smart.SmartRuleValueKind.Bool) {
                DropdownChoice(if (rule.flag) "true" else "false", listOf("true" to "Yes", "false" to "No")) {
                    onRule(rule.copy(flag = it == "true"))
                }
            } else {
                SistrumTextField(
                    value = rule.value,
                    onValueChange = { onRule(rule.copy(value = it)) },
                    modifier = Modifier.weight(1f).testTag("smart-rule-value"),
                    placeholder = if (rule.op == SmartRuleOperator.Between) "min" else "value",
                    size = SistrumTextFieldSize.Small,
                )
                if (rule.op == SmartRuleOperator.Between) {
                    SistrumTextField(
                        value = rule.upper,
                        onValueChange = { onRule(rule.copy(upper = it)) },
                        modifier = Modifier.weight(1f).testTag("smart-rule-upper"),
                        placeholder = "max",
                        size = SistrumTextFieldSize.Small,
                    )
                }
            }
        }
    }
}

@Composable
private fun MoodRange(
    label: String,
    bounds: MoodPlaylistSelection.Bounds,
    onChange: (MoodPlaylistSelection.Bounds) -> Unit,
) {
    Column {
        Row {
            Text(label, Modifier.weight(1f))
            Text("%.2f – %.2f".format(Locale.US, bounds.lower, bounds.upper))
        }
        Slider(
            value = bounds.lower.toFloat().coerceIn(0f, 1f),
            onValueChange = { onChange(bounds.copy(lower = it.toDouble())) },
            valueRange = 0f..1f,
        )
        Slider(
            value = bounds.upper.toFloat().coerceIn(0f, 1f),
            onValueChange = { onChange(bounds.copy(upper = it.toDouble())) },
            valueRange = 0f..1f,
        )
    }
}

@Composable
private fun ChoiceChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalSistrumColors.current
    Box(
        modifier
            .border(1.dp, if (selected) colors.primary else colors.borderGlass, RoundedCornerShape(18.dp))
            .background(if (selected) colors.primary.copy(alpha = 0.18f) else colors.glassElevated, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(label, color = if (selected) colors.primary else colors.textMain)
    }
}

@Composable
private fun MatchChoice(
    match: SmartRuleMatch,
    onChange: (SmartRuleMatch) -> Unit,
) {
    DropdownChoice(matchLabel(match), listOf("all" to "All", "any" to "Any")) { raw ->
        onChange(if (raw == "any") SmartRuleMatch.Any else SmartRuleMatch.All)
    }
}

@Composable
private fun OrderChoice(
    order: SmartPlaylistOrder,
    onChange: (SmartPlaylistOrder) -> Unit,
) {
    DropdownChoice(order.raw, SmartPlaylistOrder.entries.map { it.raw to it.raw }) { raw ->
        SmartPlaylistOrder.fromRaw(raw)?.let(onChange)
    }
}

@Composable
private fun DropdownChoice(
    label: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = LocalSistrumColors.current
    Box {
        Box(
            Modifier
                .border(1.dp, colors.borderGlass, RoundedCornerShape(10.dp))
                .clickable { expanded = true }
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .semantics { contentDescription = label },
        ) { Text(label, style = MaterialTheme.typography.labelMedium) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (raw, display) ->
                DropdownMenuItem(text = { Text(display) }, onClick = {
                    expanded = false
                    onSelect(raw)
                })
            }
        }
    }
}

private fun matchLabel(match: SmartRuleMatch): String = if (match == SmartRuleMatch.Any) "Any" else "All"

private fun groupMatchLabel(match: SmartRuleMatch): String = if (match == SmartRuleMatch.Any) "Match any" else "Match all"
