package me.misa198.airmedy.parity.plugins

import android.app.Application
import java.io.File
import kotlinx.coroutines.runBlocking
import me.misa198.airmedy.artistartwork.AndroidArtistArtworkPluginStore
import me.misa198.airmedy.artistartwork.ArtistArtworkCandidate
import me.misa198.airmedy.artistartwork.ArtistArtworkManifest
import me.misa198.airmedy.artistartwork.ArtistArtworkPluginStatus
import me.misa198.airmedy.artistartwork.ArtistArtworkQuery
import me.misa198.airmedy.artistartwork.ArtistArtworkRuntime
import me.misa198.airmedy.artistartwork.WikimediaPluginId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The bundled Wikimedia artist-artwork plugin is opened from the APK's assets,
 * exactly like the shipped app. Unit tests that read the plugin bundle from the
 * source tree cannot see a missing Android asset packaging entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ArtistArtworkAssetsParityTest {
    private class RecordingRuntime : ArtistArtworkRuntime {
        var validations = 0

        override suspend fun validate(manifest: ArtistArtworkManifest, script: ByteArray) {
            validations++
        }

        override suspend fun search(
            manifest: ArtistArtworkManifest,
            script: ByteArray,
            installationId: String,
            query: ArtistArtworkQuery,
        ): List<ArtistArtworkCandidate> = emptyList()
    }

    @Test
    fun D_ART_23_bundled_wikimedia_plugin_ships_in_app_assets() = runBlocking {
        val application = RuntimeEnvironment.getApplication()
        val root = File(application.cacheDir, "artist-artwork-assets-${System.nanoTime()}").apply { mkdirs() }
        try {
            val manifestBytes = application.assets.open("artist-artwork/wikimedia/plugin.json")
                .use { it.readBytes() }
            val scriptBytes = application.assets.open("artist-artwork/wikimedia/main.lua")
                .use { it.readBytes() }
            assertTrue("The bundled Wikimedia manifest is empty", manifestBytes.isNotEmpty())
            assertTrue("The bundled Wikimedia Lua script is empty", scriptBytes.isNotEmpty())
            val manifest = ArtistArtworkManifest.read(manifestBytes, WikimediaPluginId)
            assertEquals("artist_artwork_provider", manifest.type)
            assertEquals("Wikimedia", manifest.name)

            val runtime = RecordingRuntime()
            val store = AndroidArtistArtworkPluginStore(
                root = root.toPath(),
                openAsset = { path -> application.assets.open("artist-artwork/$path") },
                runtime = runtime,
            )
            val plugin = store.inspect(WikimediaPluginId)
            assertEquals(ArtistArtworkPluginStatus.Ready, plugin.status)
            assertEquals("Wikimedia", plugin.name)
            assertNull(plugin.error)
            assertEquals(1, runtime.validations)
        } finally {
            root.deleteRecursively()
        }
    }
}
