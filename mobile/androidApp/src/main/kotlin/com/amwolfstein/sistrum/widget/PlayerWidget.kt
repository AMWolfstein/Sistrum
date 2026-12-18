package com.amwolfstein.sistrum.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.decodeSampledArtwork
import com.amwolfstein.sistrum.player.loadSavedPlayback
import com.amwolfstein.sistrum.player.playsNow
import com.amwolfstein.sistrum.settings.AppLocale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/** Every widget write runs here, one at a time and off the main thread, so the newest one is drawn last. */
internal object PlayerWidget {
    internal const val ReconcileAction = "com.amwolfstein.sistrum.widget.RECONCILE"

    /** How long a playing snapshot may stay on the launcher without a service heartbeat. */
    internal const val ReconcileLeaseMs = 12_000L

    private val scopes = WeakHashMap<Context, CoroutineScope>()

    /**
     * One serial queue per application instance. The app has one Application, so
     * writes stay ordered; tests create a new Application per test, so a job left
     * over from an earlier test runs on its own queue and cannot touch the next
     * test's widget state.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun scopeFor(application: Context): CoroutineScope =
        synchronized(scopes) {
            scopes.getOrPut(application) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
            }
        }

    fun publish(
        context: Context,
        snapshot: PlayerWidgetSnapshot,
    ): Job = update(context, persistWithoutWidget = false) { save(snapshot) }

    /** The player is gone, so whatever was playing no longer is. */
    fun publishStopped(context: Context): Job =
        update(context, persistWithoutWidget = false) { save(this.snapshot.first().copy(playing = false)) }

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ): Job = update(context, persistWithoutWidget = true) { setEnabled(enabled) }

    fun setTheme(
        context: Context,
        theme: PlayerWidgetTheme,
    ): Job = update(context, persistWithoutWidget = true) { setTheme(theme) }

    /**
     * Redraws after the launcher or the watchdog asks. Without a live player the
     * widget may have missed saves (none was placed), so it reads the saved session.
     */
    fun refresh(context: Context): Job = update(context, persistWithoutWidget = false, fromSession = true) {}

    private fun update(
        context: Context,
        persistWithoutWidget: Boolean,
        fromSession: Boolean = false,
        change: suspend PlayerWidgetStore.() -> Unit,
    ): Job {
        val application = context.applicationContext
        return scopeFor(application).launch {
            try {
                val manager = AppWidgetManager.getInstance(application)
                val widgetIds =
                    manager?.let {
                        it.getAppWidgetIds(ComponentName(application, PlayerWidgetProvider::class.java))
                    } ?: IntArray(0)
                if (widgetIds.isEmpty() && !persistWithoutWidget) {
                    scheduleReconcile(application, active = false)
                    return@launch
                }
                val store = PlayerWidgetStore(application)
                store.change()
                render(application, store, fromSession)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("SistrumWidget", "Unable to update the player widget", error)
            }
        }
    }

    private suspend fun render(
        context: Context,
        store: PlayerWidgetStore,
        fromSession: Boolean,
    ) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, PlayerWidgetProvider::class.java)
        val widgetIds = if (manager == null) IntArray(0) else manager.getAppWidgetIds(component)
        if (manager == null || widgetIds.isEmpty()) {
            scheduleReconcile(context, active = false)
            return
        }
        val saved = store.snapshot.first()
        var snapshot = saved
        var changed = false
        // The launcher only knows the last saved snapshot. Reconcile it with the
        // real player state: a live player supplies a newly placed widget, and a
        // process restart or a restore in flight is paused.
        when (val live = PlaybackService.state.value) {
            is PlaybackState.Playing, is PlaybackState.Paused, is PlaybackState.Preparing -> {
                val current = playerWidgetSnapshot(live, PlaybackService.queueState.value, saved)
                if (current != null && current != saved) {
                    snapshot = current
                    changed = true
                }
            }

            else -> {
                if (fromSession) {
                    val verified = sessionSnapshot(context)
                    // A newer publish ran while the session was read; it has drawn the widget.
                    if (PlaybackService.state.value !== live || store.snapshot.first() != saved) return
                    snapshot = verified
                    changed = verified != saved
                } else if (saved.playing && !playsNow(live)) {
                    snapshot = saved.copy(playing = false)
                    changed = true
                }
            }
        }
        if (changed) store.save(snapshot)
        val settings = store.settings.first()
        manager.updateAppWidget(
            widgetIds,
            playerWidgetViews(
                context,
                AppLocale.wrap(context),
                snapshot,
                settings,
                decodeSampledArtwork(snapshot.artworkPath, ArtworkSizePx),
            ),
        )
        scheduleReconcile(context, active = settings.enabled && snapshot.playing && snapshot.trackId != null)
    }

    /** What Play would resume. Anything unverified is neutral, so it carries no track actions. */
    private suspend fun sessionSnapshot(context: Context): PlayerWidgetSnapshot {
        val saved = loadSavedPlayback(context) ?: return PlayerWidgetSnapshot()
        val queue = saved.session.queue
        val neutral = PlayerWidgetSnapshot(shuffle = queue.shuffle, repeat = queue.repeatMode)
        val item = saved.item ?: return neutral
        return neutral.copy(
            trackId = item.trackId,
            title = item.title,
            artist = item.artist,
            artworkPath = item.artworkPath,
            favorite = item.isFavorite,
            positionMs = if (saved.session.trackId == item.trackId) saved.session.positionMs else 0L,
            durationMs = item.durationMs,
        )
    }

    /**
     * While playing, a best-effort watchdog rechecks the widget after a short
     * lease. Each service heartbeat republishes the snapshot and pushes the
     * lease forward; if the process died without onDestroy the alarm wakes this
     * receiver, which sees no live player and redraws the saved state. Doze may
     * delay this alarm, so the widget itself never claims Pause from it.
     */
    private fun scheduleReconcile(
        context: Context,
        active: Boolean,
    ) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = reconcileIntent(context)
        if (!active) {
            alarms.cancel(pending)
            return
        }
        val triggerAt = SystemClock.elapsedRealtime() + ReconcileLeaseMs
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
    }

    private fun reconcileIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            ReconcileRequestCode,
            Intent(context, PlayerWidgetReconcileReceiver::class.java).setAction(ReconcileAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private const val ArtworkSizePx = 192
    private const val ReconcileRequestCode = 4207
}

class PlayerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        // The read of the saved player runs off the main thread while the broadcast stays alive.
        val pending = goAsync()
        PlayerWidget.refresh(context).invokeOnCompletion { pending?.finish() }
    }
}

/** Receives the playing-snapshot lease alarm and reconciles stale widget state. */
class PlayerWidgetReconcileReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != PlayerWidget.ReconcileAction) return
        val pending = goAsync()
        PlayerWidget.refresh(context).invokeOnCompletion { pending?.finish() }
    }
}
