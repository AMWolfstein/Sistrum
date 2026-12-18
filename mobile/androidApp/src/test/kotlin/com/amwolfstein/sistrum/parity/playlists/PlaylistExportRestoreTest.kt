package com.amwolfstein.sistrum.parity.playlists

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import com.amwolfstein.sistrum.library.playlists.PlaylistExportPicker
import com.amwolfstein.sistrum.parity.support.idleMainLooper
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** Stands in for MainActivity: the picker is a property and no playlist page exists. */
class ExportHostActivity : ComponentActivity() {
    val ready = CompletableDeferred<Unit>()
    val exported = mutableListOf<Pair<String, Uri>>()
    internal val picker = PlaylistExportPicker(this, { ready.await() }) { id, uri -> exported += id to uri }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class PlaylistExportRestoreTest {
    private val destination = Uri.parse("content://docs/Mix.m3u8")

    private fun idle() = idleMainLooper()

    /** Android saves the state, kills the process, then creates a new activity from it. */
    private fun processDeath(old: ActivityController<ExportHostActivity>): ActivityController<ExportHostActivity> {
        val state = Bundle()
        old
            .pause()
            .stop()
            .saveInstanceState(state)
            .destroy()
        return Robolectric.buildActivity(ExportHostActivity::class.java).create(state)
    }

    @Test
    fun G_12_pending_export_completes_after_process_death_once_the_library_is_ready() {
        val first = Robolectric.buildActivity(ExportHostActivity::class.java).setup()
        first.get().picker.pick("mix", "Mix.m3u8")
        idle()
        val request = shadowOf(first.get()).nextStartedActivityForResult

        val second = processDeath(first)
        second.get().activityResultRegistry.dispatchResult(
            request.requestCode,
            Activity.RESULT_OK,
            Intent().setData(destination),
        )
        second.start().resume()
        idle()
        assertEquals("nothing is written before the library opens", emptyList<Any>(), second.get().exported)

        // A second restart while the library is still opening keeps the result.
        val third = processDeath(second).start().resume()
        third.get().ready.complete(Unit)
        idle()
        assertEquals(listOf("mix" to destination), third.get().exported)

        val fourth = processDeath(third).start().resume()
        fourth.get().ready.complete(Unit)
        idle()
        assertEquals("a delivered export is not repeated", emptyList<Any>(), fourth.get().exported)
        fourth.pause().stop().destroy()
    }
}
