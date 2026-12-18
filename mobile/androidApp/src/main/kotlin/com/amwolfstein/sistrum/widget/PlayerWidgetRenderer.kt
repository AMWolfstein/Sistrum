package com.amwolfstein.sistrum.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.RepeatMode

internal val PlayerWidgetSeekSegments =
    intArrayOf(
        R.id.widget_seek_0,
        R.id.widget_seek_1,
        R.id.widget_seek_2,
        R.id.widget_seek_3,
        R.id.widget_seek_4,
        R.id.widget_seek_5,
        R.id.widget_seek_6,
        R.id.widget_seek_7,
        R.id.widget_seek_8,
        R.id.widget_seek_9,
        R.id.widget_seek_10,
        R.id.widget_seek_11,
        R.id.widget_seek_12,
        R.id.widget_seek_13,
        R.id.widget_seek_14,
        R.id.widget_seek_15,
        R.id.widget_seek_16,
        R.id.widget_seek_17,
        R.id.widget_seek_18,
        R.id.widget_seek_19,
    )

/** [localized] carries the in-app language; [context] owns the pending intents. */
@Suppress("UNUSED_PARAMETER")
internal fun playerWidgetViews(
    context: Context,
    localized: Context,
    snapshot: PlayerWidgetSnapshot,
    settings: PlayerWidgetSettings,
    artwork: Bitmap?,
    nowElapsedMs: Long = SystemClock.elapsedRealtime(),
): RemoteViews {
    val (day, night) = playerWidgetPalettes(settings.theme)

    fun RemoteViews.tintBackground(id: Int) =
        setColorStateList(
            id,
            "setBackgroundTintList",
            ColorStateList.valueOf(day.background),
            ColorStateList.valueOf(night.background),
        )
    if (!settings.enabled) {
        return RemoteViews(context.packageName, R.layout.widget_player_off).apply {
            tintBackground(R.id.widget_root)
            setTextViewText(R.id.widget_title, localized.getString(R.string.widget_off))
            setColorInt(R.id.widget_title, "setTextColor", day.title, night.title)
            setOnClickPendingIntent(R.id.widget_root, openApp(context))
        }
    }
    val views = RemoteViews(context.packageName, R.layout.widget_player)
    views.tintBackground(R.id.widget_root)
    val hasTrack = snapshot.trackId != null
    views.setTextViewText(
        R.id.widget_title,
        when {
            !hasTrack -> localized.getString(R.string.widget_no_track)
            snapshot.title.isBlank() -> localized.getString(R.string.widget_unknown_track)
            else -> snapshot.title
        },
    )
    views.setTextViewText(
        R.id.widget_artist,
        when {
            !hasTrack -> ""
            snapshot.artist.isBlank() -> localized.getString(R.string.widget_unknown_artist)
            else -> snapshot.artist
        },
    )
    views.setColorInt(R.id.widget_title, "setTextColor", day.title, night.title)
    views.setColorInt(R.id.widget_artist, "setTextColor", day.artist, night.artist)
    if (artwork != null) {
        views.setImageViewBitmap(R.id.widget_artwork, artwork)
    } else {
        views.setImageViewResource(R.id.widget_artwork, R.drawable.ic_launcher_monochrome)
    }
    listOf(R.id.widget_artwork, R.id.widget_title, R.id.widget_artist).forEach {
        views.setOnClickPendingIntent(it, openApp(context))
    }

    fun button(
        id: Int,
        icon: Int,
        label: Int,
        selected: Boolean,
        action: String,
        enabled: Boolean,
        trackId: String? = null,
    ) {
        views.setImageViewResource(id, icon)
        views.setContentDescription(id, localized.getString(label))
        views.setColorInt(
            id,
            "setColorFilter",
            if (selected) day.active else day.inactive,
            if (selected) night.active else night.inactive,
        )
        views.setBoolean(id, "setEnabled", enabled)
        if (enabled) views.setOnClickPendingIntent(id, command(context, action, trackId))
    }
    button(
        R.id.widget_favorite,
        if (snapshot.favorite) R.drawable.ic_widget_favorite else R.drawable.ic_widget_favorite_outline,
        if (snapshot.favorite) R.string.track_context_remove_from_favorites else R.string.track_context_add_to_favorites,
        snapshot.favorite,
        PlaybackService.ActionToggleFavorite,
        hasTrack,
        trackId = snapshot.trackId,
    )
    button(
        R.id.widget_shuffle,
        R.drawable.ic_widget_shuffle,
        if (snapshot.shuffle) R.string.player_shuffle_on else R.string.player_shuffle,
        snapshot.shuffle,
        PlaybackService.ActionToggleShuffle,
        true,
    )
    button(R.id.widget_previous, R.drawable.ic_widget_previous, R.string.player_previous, true, PlaybackService.ActionPrevious, hasTrack)
    // A launcher RemoteViews surface cannot verify later that the app process
    // is still alive, so its control is always neutral: it toggles live or
    // restores the saved session instead of promising Pause from a stale copy.
    button(
        R.id.widget_play_pause,
        R.drawable.ic_widget_play_pause,
        R.string.widget_play_pause,
        true,
        PlaybackService.ActionTogglePlayPause,
        true,
    )
    button(R.id.widget_next, R.drawable.ic_widget_next, R.string.player_next, true, PlaybackService.ActionNext, hasTrack)
    button(
        R.id.widget_repeat,
        if (snapshot.repeat == RepeatMode.One) R.drawable.ic_widget_repeat_one else R.drawable.ic_widget_repeat,
        when (snapshot.repeat) {
            RepeatMode.Off -> R.string.player_repeat_off
            RepeatMode.All -> R.string.player_repeat_all
            RepeatMode.One -> R.string.player_repeat_one
        },
        snapshot.repeat != RepeatMode.Off,
        PlaybackService.ActionCycleRepeat,
        true,
    )

    val duration = snapshot.durationMs.coerceAtLeast(0L)
    val position = snapshot.positionMs.coerceIn(0L, duration)
    views.setViewVisibility(R.id.widget_seek_row, if (hasTrack) View.VISIBLE else View.INVISIBLE)
    // Render the elapsed time as static text. The launcher cannot tell that the
    // app process died, so a Chronometer would keep counting from a stale copy;
    // the service republishes this snapshot while playback is really running.
    views.setTextViewText(R.id.widget_elapsed, if (hasTrack) playerWidgetTime(position) else "")
    views.setTextViewText(R.id.widget_duration, playerWidgetTime(duration))
    views.setColorInt(R.id.widget_elapsed, "setTextColor", day.artist, night.artist)
    views.setColorInt(R.id.widget_duration, "setTextColor", day.artist, night.artist)
    views
        .setProgressBar(R.id.widget_progress, ProgressScale, if (duration > 0L) (position * ProgressScale / duration).toInt() else 0, false)
    views
        .setColorStateList(
            R.id.widget_progress,
            "setProgressTintList",
            ColorStateList.valueOf(day.progress),
            ColorStateList.valueOf(night.progress),
        )
    views
        .setColorStateList(
            R.id.widget_progress,
            "setProgressBackgroundTintList",
            ColorStateList.valueOf(day.unplayed),
            ColorStateList.valueOf(night.unplayed),
        )
    PlayerWidgetSeekSegments.forEachIndexed { index, id ->
        val percent = index * 100 / PlayerWidgetSeekSegments.size
        views.setContentDescription(id, localized.getString(R.string.widget_seek_to, percent))
        val trackId = snapshot.trackId
        if (trackId != null && duration > 0L) {
            views.setOnClickPendingIntent(id, seek(context, index, trackId, duration * index / PlayerWidgetSeekSegments.size))
        }
    }
    return views
}

internal fun playerWidgetTime(milliseconds: Long): String {
    val seconds = milliseconds / 1_000L
    return "%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
}

private const val ProgressScale = 1_000

private fun openApp(context: Context): PendingIntent =
    PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

private fun serviceIntent(
    context: Context,
    action: String,
): Intent = Intent(context, PlaybackService::class.java).setAction(action).putExtra(PlaybackService.RemoteExtra, true)

private fun pending(
    context: Context,
    intent: Intent,
): PendingIntent =
    PendingIntent.getForegroundService(
        context,
        0,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

private fun command(
    context: Context,
    action: String,
    trackId: String?,
): PendingIntent {
    val data =
        Uri
            .Builder()
            .scheme("sistrum-widget")
            .authority("command")
            .appendPath(action)
            .apply { trackId?.let(::appendPath) }
            .build()
    val intent = serviceIntent(context, action).setData(data)
    if (trackId != null) intent.putExtra(PlaybackService.TrackIdExtra, trackId)
    return pending(context, intent)
}

private fun seek(
    context: Context,
    segment: Int,
    trackId: String,
    positionMs: Long,
): PendingIntent =
    pending(
        context,
        serviceIntent(context, PlaybackService.ActionSeek)
            .setData(
                Uri
                    .Builder()
                    .scheme("sistrum-widget")
                    .authority("seek")
                    .appendPath(trackId)
                    .appendPath(segment.toString())
                    .build(),
            ).putExtra(PlaybackService.PositionMsExtra, positionMs)
            .putExtra(PlaybackService.TrackIdExtra, trackId),
    )
