package com.amwolfstein.sistrum.settings

import android.content.Context
import androidx.annotation.StringRes
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.amwolfstein.sistrum.R

/** License documents shipped inside the APK under `assets/licenses/`. */
internal enum class LicenseDocument(
    val assetPath: String,
    @StringRes val labelRes: Int,
) {
    AppLicense("licenses/LICENSE", R.string.about_license),
    ThirdPartyNotices("licenses/NOTICES", R.string.about_third_party_licenses),
    TagLib("licenses/TagLib-COPYING.LGPL", R.string.about_taglib_license),
    Lua("licenses/Lua-LICENSE.txt", R.string.about_lua_license),
}

internal object LicenseAssets {
    const val Directory = "licenses"

    suspend fun read(context: Context, document: LicenseDocument): String = withContext(Dispatchers.IO) {
        try {
            context.applicationContext.assets.open(document.assetPath).use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            }
        } catch (_: FileNotFoundException) {
            throw IllegalStateException("Bundled license is missing: ${document.assetPath}")
        }
    }
}
