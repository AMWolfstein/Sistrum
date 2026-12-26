package com.zarz.mornye

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

/**
 * What Android says about the audio output and calls, for
 * `com.zarz.mornye/audio_route` and `com.zarz.mornye/spatial_audio`. Nothing
 * here changes routing, volume or playback, and no Activity is needed.
 */
internal class AudioRoutePlugin : FlutterPlugin {
    private var route: MethodChannel? = null
    private var spatialAudio: EventChannel? = null
    private var spatialAudioEvents: SpatialAudioEvents? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) =
        attach(binding.applicationContext, binding.binaryMessenger)

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) = detach()

    /** Apart from the engine binding so a device test can send the calls itself. */
    fun attach(context: Context, messenger: BinaryMessenger) {
        val main = Handler(Looper.getMainLooper())
        route = MethodChannel(messenger, "com.zarz.mornye/audio_route").apply {
            setMethodCallHandler { call, result ->
                when (call.method) {
                    "callActive" -> result.success(callActive(context))
                    "read" -> {
                        val path = call.argument<String>("path")
                        // Opening an extractor touches storage; keep it off the main thread.
                        Thread {
                            val info = runCatching { AudioRouteInfo.read(context, path) }
                            main.post {
                                info.onSuccess(result::success)
                                    .onFailure { result.error("audio_route", it.message, null) }
                            }
                        }.start()
                    }
                    else -> result.notImplemented()
                }
            }
        }
        spatialAudio = EventChannel(messenger, "com.zarz.mornye/spatial_audio").apply {
            setStreamHandler(SpatialAudioEvents(context).also { spatialAudioEvents = it })
        }
    }

    fun detach() {
        route?.setMethodCallHandler(null)
        route = null
        spatialAudio?.setStreamHandler(null)
        spatialAudio = null
        spatialAudioEvents?.onCancel(null)
        spatialAudioEvents = null
    }

    /** Ringing, a phone call or a voice or video call in another app. */
    private fun callActive(context: Context): Boolean {
        val mode = context.getSystemService(AudioManager::class.java).mode
        return mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_CALL_SCREENING
    }
}
