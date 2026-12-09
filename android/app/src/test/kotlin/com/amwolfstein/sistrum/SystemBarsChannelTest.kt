package com.amwolfstein.sistrum

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Dart status-bar service and the native channel must name the same
 * channel and method, and the activity must register it and reapply the
 * hidden bar after a resume rewrites the window flags.
 */
class SystemBarsChannelTest {
    @Test
    fun dartAndNativeUseTheSameChannelAndMethod() {
        val native = source("src/main/kotlin/com/amwolfstein/sistrum/MainActivitySmallChannels.kt")
        val dart = source("lib/services/app_status_bar.dart")

        assertTrue(
            native,
            native.contains("MethodChannel(messenger, \"com.amwolfstein.sistrum/system_bars\")"),
        )
        assertTrue(native, native.contains("if (call.method != \"hideStatusBar\")"))
        assertTrue(dart, dart.contains("OptionalMethodChannel("))
        assertTrue(dart, dart.contains("'com.amwolfstein.sistrum/system_bars'"))
        assertTrue(dart, dart.contains("invokeMethod<void>('hideStatusBar', hide)"))
    }

    @Test
    fun theActivityRegistersTheChannelAndReappliesTheBarAfterResume() {
        val activity = source("src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt")

        assertTrue(activity, activity.contains("registerSystemBarsChannel(messenger)"))
        assertTrue(activity, activity.contains("override fun onPostResume()"))
        assertTrue(activity, activity.contains("keepStatusBarHidden()"))
        assertTrue(
            activity,
            activity.contains("systemBarsChannel?.setMethodCallHandler(null)"),
        )
    }

    private fun source(relative: String): String {
        val candidates = listOf(
            File(relative),
            File("app/$relative"),
            File("android/app/$relative"),
            File("../$relative"),
            File("../../$relative"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "$relative not found from ${File("").absolutePath}",
            )
        return file.readText(Charsets.UTF_8)
    }
}
