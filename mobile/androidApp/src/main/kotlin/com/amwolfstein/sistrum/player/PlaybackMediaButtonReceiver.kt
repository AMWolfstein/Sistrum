package com.amwolfstein.sistrum.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.KeyEvent
import com.amwolfstein.sistrum.logging.SistrumLog as Log

internal data class MediaButtonCommand(
    val action: String,
    val offsetMs: Long? = null,
)

/** Media keys map to the same service commands as the in-app and notification controls. */
internal fun mediaButtonCommand(keyCode: Int): MediaButtonCommand? =
    when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY -> {
            MediaButtonCommand(PlaybackService.ActionResume)
        }

        KeyEvent.KEYCODE_MEDIA_PAUSE -> {
            MediaButtonCommand(PlaybackService.ActionPause)
        }

        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
            MediaButtonCommand(PlaybackService.ActionTogglePlayPause)
        }

        KeyEvent.KEYCODE_MEDIA_NEXT -> {
            MediaButtonCommand(PlaybackService.ActionNext)
        }

        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
            MediaButtonCommand(PlaybackService.ActionPrevious)
        }

        KeyEvent.KEYCODE_MEDIA_STOP -> {
            MediaButtonCommand(PlaybackService.ActionStop)
        }

        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
            MediaButtonCommand(PlaybackService.ActionSeekBy, 10_000L)
        }

        KeyEvent.KEYCODE_MEDIA_REWIND -> {
            MediaButtonCommand(PlaybackService.ActionSeekBy, -10_000L)
        }

        else -> {
            null
        }
    }

/**
 * System media-button entry point. When the process is gone the session is gone
 * too, so the MediaSession's media-button PendingIntent reaches this receiver;
 * it starts the same foreground service, which restores the saved session and
 * applies the requested play/pause/next command.
 */
class PlaybackMediaButtonReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return
        val event = keyEvent(intent) ?: return
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return
        val command = mediaButtonCommand(event.keyCode) ?: return
        val serviceIntent =
            PlaybackService
                .intent(context, command.action)
                .putExtra(PlaybackService.RemoteExtra, true)
        command.offsetMs?.let { serviceIntent.putExtra(PlaybackService.PositionMsExtra, it) }
        try {
            context.startForegroundService(serviceIntent)
        } catch (error: Exception) {
            Log.w(PlaybackLogTag, "Media button command could not start playback", error)
        }
    }

    private fun keyEvent(intent: Intent): KeyEvent? {
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
    }
}
