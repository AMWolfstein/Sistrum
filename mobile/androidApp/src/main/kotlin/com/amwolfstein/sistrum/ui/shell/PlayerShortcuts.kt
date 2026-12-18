package com.amwolfstein.sistrum.ui.shell

import android.view.KeyEvent
import androidx.compose.runtime.compositionLocalOf
import com.amwolfstein.sistrum.player.PlaybackController

/** Desktop's window-local player keys for hardware keyboards; Ctrl or Meta stands in for Cmd. */
internal enum class PlayerShortcut(
    val repeats: Boolean = false,
) {
    TogglePlayPause,
    Next(repeats = true),
    Previous(repeats = true),
    FastForward(repeats = true),
    Rewind(repeats = true),
    VolumeUp(repeats = true),
    VolumeDown(repeats = true),
    ToggleMute,
    ToggleShuffle,
    CycleRepeat,
    Search,
}

/** [character] is what the key types on the current layout, so letters follow non-QWERTY layouts. */
internal fun matchPlayerShortcut(
    keyCode: Int,
    character: Char?,
    command: Boolean,
    alt: Boolean,
    shift: Boolean,
): PlayerShortcut? {
    if (keyCode == KeyEvent.KEYCODE_SPACE) {
        return PlayerShortcut.TogglePlayPause.takeIf { !command && !alt && !shift }
    }
    if (!command || shift) return null
    if (alt) {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> PlayerShortcut.FastForward
            KeyEvent.KEYCODE_DPAD_LEFT -> PlayerShortcut.Rewind
            KeyEvent.KEYCODE_DPAD_DOWN -> PlayerShortcut.ToggleMute
            else -> null
        }
    }
    return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            PlayerShortcut.Next
        }

        KeyEvent.KEYCODE_DPAD_LEFT -> {
            PlayerShortcut.Previous
        }

        KeyEvent.KEYCODE_DPAD_UP -> {
            PlayerShortcut.VolumeUp
        }

        KeyEvent.KEYCODE_DPAD_DOWN -> {
            PlayerShortcut.VolumeDown
        }

        else -> {
            when (character?.lowercaseChar()) {
                's' -> PlayerShortcut.ToggleShuffle
                'r' -> PlayerShortcut.CycleRepeat
                'f' -> PlayerShortcut.Search
                else -> null
            }
        }
    }
}

/** What the shortcuts drive: the same player commands as the on-screen controls. */
internal interface PlayerShortcutTarget {
    val hasQueue: Boolean

    fun togglePlayPause()

    fun next()

    fun previous()

    fun seekBy(offsetMs: Long)

    fun stepVolume(direction: Int)

    fun toggleMute()

    fun toggleShuffle()

    fun cycleRepeat()

    fun search()
}

internal const val ShortcutSeekStepMs = 10_000L

internal fun PlayerShortcutTarget.run(shortcut: PlayerShortcut) {
    when (shortcut) {
        PlayerShortcut.TogglePlayPause -> togglePlayPause()
        PlayerShortcut.Next -> if (hasQueue) next()
        PlayerShortcut.Previous -> if (hasQueue) previous()
        PlayerShortcut.FastForward -> if (hasQueue) seekBy(ShortcutSeekStepMs)
        PlayerShortcut.Rewind -> if (hasQueue) seekBy(-ShortcutSeekStepMs)
        PlayerShortcut.VolumeUp -> stepVolume(1)
        PlayerShortcut.VolumeDown -> stepVolume(-1)
        PlayerShortcut.ToggleMute -> toggleMute()
        PlayerShortcut.ToggleShuffle -> toggleShuffle()
        PlayerShortcut.CycleRepeat -> cycleRepeat()
        PlayerShortcut.Search -> search()
    }
}

/**
 * Returns true when the key belongs to the player, so no view sees it. A focused
 * text editor keeps every key. Dialogs and sheets are their own windows and
 * never reach the caller.
 */
internal fun handlePlayerShortcutKey(
    event: KeyEvent,
    textEditorFocused: Boolean,
    target: PlayerShortcutTarget,
): Boolean {
    if (textEditorFocused) return false
    val shortcut =
        matchPlayerShortcut(
            keyCode = event.keyCode,
            character = event.getUnicodeChar(0).takeIf { it > 0 }?.toChar(),
            command = event.isCtrlPressed || event.isMetaPressed,
            alt = event.isAltPressed,
            shift = event.isShiftPressed,
        ) ?: return false
    // The release is consumed too, so a focused button does not also click.
    if (event.action == KeyEvent.ACTION_DOWN && (event.repeatCount == 0 || shortcut.repeats)) target.run(shortcut)
    return true
}

/** Shortcuts over the same playback service as every other surface; volume follows the visible system slider. */
internal class PlaybackShortcutTarget(
    private val controller: PlaybackController,
    private val stepSystemVolume: (Int) -> Unit,
    private val openSearch: () -> Unit,
) : PlayerShortcutTarget {
    override val hasQueue: Boolean get() = controller.queue.value.currentTrackId != null

    override fun togglePlayPause() {
        controller.togglePlayPause()
    }

    override fun next() {
        controller.next()
    }

    override fun previous() {
        controller.previous()
    }

    override fun seekBy(offsetMs: Long) {
        controller.seekBy(offsetMs)
    }

    override fun stepVolume(direction: Int) {
        // Desktop: stepping the volume unmutes.
        if (controller.muted.value) controller.setMuted(false)
        stepSystemVolume(direction)
    }

    override fun toggleMute() {
        controller.toggleMute()
    }

    override fun toggleShuffle() {
        controller.toggleShuffle()
    }

    override fun cycleRepeat() {
        controller.cycleRepeat()
    }

    override fun search() {
        openSearch()
    }
}

/** Set by the search shortcut until the search field has taken focus once. */
internal data class SearchFocus(
    val pending: Boolean = false,
    val onHandled: () -> Unit = {},
)

internal val LocalSearchFocus = compositionLocalOf { SearchFocus() }
