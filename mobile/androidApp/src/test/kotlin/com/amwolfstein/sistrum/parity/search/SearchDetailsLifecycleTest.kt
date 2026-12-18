package com.amwolfstein.sistrum.parity.search

import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkManager
import com.amwolfstein.sistrum.MainActivity
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.awaitConditionSuspend
import com.amwolfstein.sistrum.ui.screens.AlbumDetailsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Detail view models outlive the Activity, so their local rows must too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class SearchDetailsLifecycleTest {
    @Test
    fun G_09_local_details_keep_loading_after_activity_recreation() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as StartupGateApplication
            // The test manifest has no initializer; the scan runtime schedules through it.
            runCatching { WorkManager.initialize(app, Configuration.Builder().build()) }
            val controller =
                Robolectric
                    .buildActivity(MainActivity::class.java)
                    .create()
                    .start()
                    .resume()
            app.releaseStartup()
            await { app.bootstrap.status.value is BootstrapStatus.Ready }
            // The gated bootstrap stops at Ready; attach the graph as production does.
            app.libraryRuntime.attach(requireNotNull(app.bootstrap.graph))

            // The view model the first Activity creates is the one rotation retains.
            val viewModel =
                MainActivity::class.java
                    .getDeclaredMethod("getAlbumDetailsViewModel")
                    .apply { isAccessible = true }
                    .invoke(controller.get()) as AlbumDetailsViewModel
            controller.recreate()

            val value =
                LibraryPolicy.build(
                    MetadataRead(
                        track = Track(path = "/Music/turned.flac", title = "Turned", mtime = 1),
                        album = Album(title = "Turned Album"),
                    ),
                    LibrarySettings(),
                    Md5LibraryIdentity::id,
                )
            AndroidPlaylistRuntime.library().persist(value)

            val collector = launch(Dispatchers.Default) { viewModel.uiState.collect {} }
            await {
                viewModel.uiState.value.albums
                    .any { it.title == "Turned Album" }
            }
            collector.cancel()
            controller.pause().stop().destroy()
            Unit
        }

    private suspend fun await(condition: () -> Boolean) =
        awaitConditionSuspend(
            timeoutMs = 15_000,
            message = "condition did not become true",
            pumpMain = true,
            pollMs = 10,
            condition = condition,
        )
}
