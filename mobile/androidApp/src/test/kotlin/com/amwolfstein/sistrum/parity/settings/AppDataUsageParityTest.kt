package com.amwolfstein.sistrum.parity.settings

import android.content.Context
import android.provider.Settings
import com.amwolfstein.sistrum.settings.AppDataUsage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class AppDataUsageParityTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val root = File(System.getProperty("java.io.tmpdir"), "sistrum-data-size-${System.nanoTime()}")

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun D_26_U_SET_18_app_data_size_is_computed_off_the_ui_and_storage_settings_open() =
        runBlocking {
            root.mkdirs()
            File(root, "a").writeBytes(ByteArray(11))
            File(root, "nested").mkdirs()
            File(root, "nested/b").writeBytes(ByteArray(31))
            assertEquals(42L, AppDataUsage.compute(root))
            val intent = AppDataUsage.storageSettingsIntent(context)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
            assertEquals("package:${context.packageName}", intent.data.toString())
            assertTrue(AppDataUsage.format(context, 42).isNotBlank())
        }
}
