package com.amwolfstein.sistrum.parity.storage

import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class LibraryRepositoryOwnerParityTest {
    @Test
    fun application_bootstrap_and_playlist_runtime_share_one_library_repository() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication() as StartupGateApplication
            app.releaseStartup()
            withTimeout(10_000) {
                app.bootstrap.status.first { it is BootstrapStatus.Ready }
            }
            assertSame(app.libraryRepository, app.bootstrap.graph?.library)
            AndroidPlaylistRuntime.initialize(app, app)
            assertSame(app.libraryRepository, AndroidPlaylistRuntime.library())
            app.storage.close()
        }
}
