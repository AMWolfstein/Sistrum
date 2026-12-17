package com.amwolfstein.sistrum.parity.settings

import android.content.Context
import kotlinx.coroutines.runBlocking
import com.amwolfstein.sistrum.settings.LicenseAssets
import com.amwolfstein.sistrum.settings.LicenseDocument
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** D-NTV-13: every bundled notice/license is present and non-empty in the APK assets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LicenseAssetsParityTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun D_NTV_13_T019_app_notices_and_engine_licenses_ship_in_the_apk() {
        for (document in LicenseDocument.entries) {
            val text = runBlocking { LicenseAssets.read(context, document) }
            assertTrue("${document.assetPath} is empty", text.length > 500)
        }
    }

    @Test
    fun D_NTV_13_T019_license_texts_name_the_shipped_components() {
        val license = runBlocking { LicenseAssets.read(context, LicenseDocument.AppLicense) }
        val notices = runBlocking { LicenseAssets.read(context, LicenseDocument.ThirdPartyNotices) }
        val taglib = runBlocking { LicenseAssets.read(context, LicenseDocument.TagLib) }
        val lua = runBlocking { LicenseAssets.read(context, LicenseDocument.Lua) }
        assertTrue(license.contains("GNU GENERAL PUBLIC LICENSE"))
        assertTrue(notices.contains("TagLib"))
        assertTrue(notices.contains("Lua"))
        assertTrue(taglib.contains("GNU LESSER GENERAL PUBLIC LICENSE"))
        assertTrue(lua.contains("Lua 5.5.1"))
    }
}
