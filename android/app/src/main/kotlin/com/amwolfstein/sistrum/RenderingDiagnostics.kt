package com.amwolfstein.sistrum

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.Build
import android.os.Process
import android.util.DisplayMetrics
import android.view.Display
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.TimeUnit

/** Hardware and renderer facts for the Log Export, read only when it asks. */
internal fun MainActivity.registerRenderingDiagnosticsChannel(messenger: BinaryMessenger) {
    val context = applicationContext
    MethodChannel(messenger, "com.amwolfstein.sistrum/rendering_diagnostics")
        .setMethodCallHandler { call, result ->
            if (call.method != "collect") {
                result.notImplemented()
            } else {
                // A thread of its own: the GL query binds a context to it.
                Thread {
                    val values = renderingDiagnostics(context)
                    runOnUiThread { result.success(values) }
                }.start()
            }
        }
}

/** A value that cannot be read is left out, and the export says Unavailable. */
private fun renderingDiagnostics(context: Context): Map<String, String> {
    val values = mutableMapOf<String, String>()
    fun put(key: String, read: () -> Any?) {
        val value = runCatching(read).getOrNull()?.toString()
        if (!value.isNullOrBlank() && value != Build.UNKNOWN) values[key] = value
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        put("socManufacturer") { Build.SOC_MANUFACTURER }
        put("socModel") { Build.SOC_MODEL }
    }
    put("board") { Build.BOARD }
    val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    put("totalRamBytes") { ActivityManager.MemoryInfo().also(activity::getMemoryInfo).totalMem }
    put("lowRamDevice") { activity.isLowRamDevice }
    put("deviceGlEsVersion") { activity.deviceConfigurationInfo.glEsVersion }
    put("vulkanApiVersion") {
        context.packageManager.systemAvailableFeatures
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
            ?.version
            ?.let { "${it shr 22}.${(it shr 12) and 0x3ff}.${it and 0xfff}" }
    }
    put("densityDpi") { context.resources.displayMetrics.densityDpi }
    put("stableDensityDpi") { DisplayMetrics.DENSITY_DEVICE_STABLE }
    val display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
        .getDisplay(Display.DEFAULT_DISPLAY)
    put("refreshRate") { display.refreshRate }
    put("supportedRefreshRates") {
        display.supportedModes.map { it.refreshRate }.distinct().sorted().joinToString()
    }
    put("impellerDisabledByApp") { shouldDisableImpeller() }
    put("impellerBackendLog") { impellerBackendLog() }
    runCatching { readGlStrings(values) }
        .onFailure { values["gpuQueryError"] = it.toString() }
    return values
}

/** The engine's own startup line, while this process's logcat still holds it. */
private fun impellerBackendLog(): String? {
    val marker = "Using the Impeller rendering backend"
    val logcat = ProcessBuilder("logcat", "-d", "--pid=${Process.myPid()}", "-e", marker).start()
    return try {
        val lines = logcat.inputStream.bufferedReader().readLines()
        lines.lastOrNull { marker in it }?.substringAfter(marker)?.trim()
    } finally {
        if (!logcat.waitFor(1, TimeUnit.SECONDS)) logcat.destroy()
    }
}

/** The OpenGL ES driver's strings, from a throwaway one pixel context. */
private fun readGlStrings(values: MutableMap<String, String>) {
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, null, 0, null, 0)) {
        values["gpuQueryError"] = "EGL did not initialize (${eglError()})"
        return
    }
    var context = EGL14.EGL_NO_CONTEXT
    var surface = EGL14.EGL_NO_SURFACE
    try {
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        val attributes = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)
        val config = configs[0]
        if (config == null) {
            values["gpuQueryError"] = "No EGL config (${eglError()})"
            return
        }
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        val contextError = eglError()
        surface = EGL14.eglCreatePbufferSurface(
            display, config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        val surfaceError = eglError()
        // glGetString without a current context segfaults on some devices (seen on a
        // Moto G75, Android 16), and eglMakeCurrent also succeeds when it is given
        // no context and no surface. So check what is really current.
        val current = context != EGL14.EGL_NO_CONTEXT &&
            surface != EGL14.EGL_NO_SURFACE &&
            EGL14.eglMakeCurrent(display, surface, surface, context) &&
            EGL14.eglGetCurrentContext() == context
        if (!current) {
            values["gpuQueryError"] = "No current OpenGL ES context " +
                "(context $contextError, surface $surfaceError, current ${eglError()})"
            return
        }
        GLES20.glGetString(GLES20.GL_VENDOR)?.let { values["gpuVendor"] = it }
        GLES20.glGetString(GLES20.GL_RENDERER)?.let { values["gpuRenderer"] = it }
        GLES20.glGetString(GLES20.GL_VERSION)?.let { values["glVersion"] = it }
    } finally {
        // No eglTerminate: the display is shared with the renderer.
        EGL14.eglMakeCurrent(
            display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
        )
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}

private fun eglError(): String = "EGL 0x" + Integer.toHexString(EGL14.eglGetError())
