package com.amwolfstein.sistrum.widget

import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.RepeatMode

/** What the home-screen player shows. It is saved, so the widget survives a process restart. */
internal data class PlayerWidgetSnapshot(
    val trackId: String? = null,
    val title: String = "",
    val artist: String = "",
    val artworkPath: String? = null,
    val favorite: Boolean = false,
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.Off,
) {
    /** The elapsed label ticks by itself; only a coarse step or another change needs a redraw. */
    fun rendersLike(other: PlayerWidgetSnapshot): Boolean =
        copy(positionMs = positionMs / ProgressStepMs) == other.copy(positionMs = other.positionMs / ProgressStepMs)

    private companion object {
        const val ProgressStepMs = 5_000L
    }
}

/** Null keeps what the widget already shows, because the player has nothing newer to say. */
internal fun playerWidgetSnapshot(
    state: PlaybackState,
    queue: PlaybackQueueSnapshot,
    previous: PlayerWidgetSnapshot?,
): PlayerWidgetSnapshot? {
    fun of(
        item: PlaybackItem,
        playing: Boolean,
        positionMs: Long,
        durationMs: Long,
    ) = PlayerWidgetSnapshot(
        trackId = item.trackId,
        title = item.title,
        artist = item.artist,
        artworkPath = item.artworkPath,
        favorite = item.isFavorite,
        playing = playing,
        positionMs = positionMs,
        durationMs = durationMs,
        shuffle = queue.shuffle,
        repeat = queue.repeatMode,
    )
    return when (state) {
        is PlaybackState.Preparing -> {
            of(state.item, !state.startPaused, 0L, state.item.durationMs)
        }

        is PlaybackState.Playing -> {
            of(state.item, true, state.positionMs, state.durationMs)
        }

        is PlaybackState.Paused -> {
            of(state.item, false, state.positionMs, state.durationMs)
        }

        is PlaybackState.Failed -> {
            previous?.copy(playing = false, shuffle = queue.shuffle, repeat = queue.repeatMode)
        }

        PlaybackState.Idle -> {
            if (queue.currentTrackId == null) {
                PlayerWidgetSnapshot(shuffle = queue.shuffle, repeat = queue.repeatMode)
            } else {
                previous?.copy(playing = false, shuffle = queue.shuffle, repeat = queue.repeatMode)
            }
        }
    }
}

/** Panel themes of the desktop menu-bar panel; values are saved. */
internal enum class PlayerWidgetTheme(
    val storageValue: String,
) {
    System("system"),
    Light("light"),
    Dark("dark"),
    Black("black"),
    ;

    companion object {
        fun fromStorage(value: String?): PlayerWidgetTheme = entries.firstOrNull { it.storageValue == value } ?: System
    }
}

internal data class PlayerWidgetPalette(
    val background: Int,
    val title: Int,
    val artist: Int,
    val active: Int,
    val inactive: Int,
    val progress: Int,
    val unplayed: Int,
)

private val LightPalette =
    PlayerWidgetPalette(
        background = 0xFFECECEC.toInt(),
        title = 0xFF303030.toInt(),
        artist = 0xFF707070.toInt(),
        active = 0xFF181818.toInt(),
        inactive = 0xFF777777.toInt(),
        progress = 0xFF303030.toInt(),
        unplayed = 0xFFDEDEDE.toInt(),
    )
private val DarkPalette =
    PlayerWidgetPalette(
        background = 0xFF262626.toInt(),
        title = 0xFFE6E6E6.toInt(),
        artist = 0xFF858585.toInt(),
        active = 0xFFFCFCFC.toInt(),
        inactive = 0xFF9B9B9B.toInt(),
        progress = 0xFFA3A3A3.toInt(),
        unplayed = 0xFF393939.toInt(),
    )
private val BlackPalette =
    PlayerWidgetPalette(
        background = 0xFF000000.toInt(),
        title = 0xFFDFDFDF.toInt(),
        artist = 0xFF686868.toInt(),
        active = 0xFFFCFCFC.toInt(),
        inactive = 0xFF878787.toInt(),
        progress = 0xFF949494.toInt(),
        unplayed = 0xFF232323.toInt(),
    )

/** Day and night colors; a fixed theme uses the same palette for both. */
internal fun playerWidgetPalettes(theme: PlayerWidgetTheme): Pair<PlayerWidgetPalette, PlayerWidgetPalette> =
    when (theme) {
        PlayerWidgetTheme.System -> LightPalette to DarkPalette
        PlayerWidgetTheme.Light -> LightPalette to LightPalette
        PlayerWidgetTheme.Dark -> DarkPalette to DarkPalette
        PlayerWidgetTheme.Black -> BlackPalette to BlackPalette
    }
