package com.amwolfstein.sistrum.parity.browse

import android.os.Bundle
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The folder picker outlives the Activity, including a rotation while it is open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class LibraryRelinkLifecycleTest {
    @Test
    fun U_SET_05_relink_target_survives_activity_recreation() {
        val folder = WatchedFolder(id = "root", path = "/Music")
        val first =
            Robolectric
                .buildActivity(MainActivity::class.java)
                .create()
                .start()
                .resume()
        first.get().rememberLibraryRelinkTarget(folder)
        val state = Bundle()
        first
            .saveInstanceState(state)
            .pause()
            .stop()
            .destroy()

        val recreated =
            Robolectric
                .buildActivity(MainActivity::class.java)
                .create(state)
                .start()
                .resume()
        assertEquals(folder, recreated.get().pendingLibraryRelinkTarget())
        // The result callback consumes the target once and restores access
        // instead of falling through to Add, which the duplicate check rejects.
        assertEquals(folder, recreated.get().takeLibraryRelinkTarget())
        assertNull(recreated.get().pendingLibraryRelinkTarget())
        recreated.pause().stop().destroy()
    }
}
