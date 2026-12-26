package com.zarz.mornye

import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.StandardMethodCodec
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The route and spatial channels, on engines that never see an Activity. */
@RunWith(AndroidJUnit4::class)
class AudioRoutePluginTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun theSharedConfiguratorAddsTheRouteChannelsToEveryEngineWithoutAnActivity() {
        repeat(2) {
            instrumentation.runOnMainSync {
                val engine = FlutterEngine(context)
                try {
                    SharedEngineChannels.configure(context, engine)
                    assertTrue(engine.plugins.has(AudioRoutePlugin::class.java))
                } finally {
                    engine.destroy()
                }
            }
        }
    }

    @Test
    fun theChannelsAnswerDetachAndAnswerAgainAfterARestart() {
        val manager = context.getSystemService(AudioManager::class.java)
        assumeTrue(manager.mode == AudioManager.MODE_NORMAL)
        val plugin = AudioRoutePlugin()
        repeat(2) {
            val messenger = Messages()
            instrumentation.runOnMainSync { plugin.attach(context, messenger) }
            try {
                assertEquals(false, messenger.call(ROUTE, "callActive"))
                val info = messenger.call(ROUTE, "read", mapOf("path" to null)) as Map<*, *>
                assertEquals("android", info["platform"])
                assertEquals(manager.getStreamVolume(AudioManager.STREAM_MUSIC), info["volume"])
                assertNull(info["stream"])
                messenger.call(SPATIAL, "listen")
                val event = messenger.events.poll(10, TimeUnit.SECONDS)
                assertNotNull("No spatial audio event", event)
                assertEquals("android", (event as Map<*, *>)["platform"])
                messenger.call(SPATIAL, "cancel")
            } finally {
                instrumentation.runOnMainSync { plugin.detach() }
            }
            assertTrue("A handler stayed after detach", messenger.handlers.isEmpty())
        }
    }

    /** Stands where Dart is: calls the handlers and keeps the events. */
    private inner class Messages : BinaryMessenger {
        private val codec = StandardMethodCodec.INSTANCE
        val handlers = HashMap<String, BinaryMessenger.BinaryMessageHandler>()
        val events = LinkedBlockingQueue<Any>()

        override fun send(channel: String, message: ByteBuffer?) = send(channel, message, null)

        override fun send(channel: String, message: ByteBuffer?, callback: BinaryMessenger.BinaryReply?) {
            if (channel == SPATIAL && message != null) {
                message.flip()
                codec.decodeEnvelope(message)?.let(events::add)
            }
        }

        override fun setMessageHandler(channel: String, handler: BinaryMessenger.BinaryMessageHandler?) {
            if (handler == null) handlers.remove(channel) else handlers[channel] = handler
        }

        fun call(channel: String, method: String, arguments: Any? = null): Any? {
            val replies = LinkedBlockingQueue<ByteBuffer>()
            val message = codec.encodeMethodCall(MethodCall(method, arguments)).apply { flip() }
            instrumentation.runOnMainSync {
                handlers.getValue(channel).onMessage(message) { reply ->
                    replies.add(checkNotNull(reply) { "$method is not implemented" })
                }
            }
            val reply = checkNotNull(replies.poll(10, TimeUnit.SECONDS)) { "$method timed out" }
            reply.flip()
            return codec.decodeEnvelope(reply)
        }
    }

    private companion object {
        const val ROUTE = "com.zarz.mornye/audio_route"
        const val SPATIAL = "com.zarz.mornye/spatial_audio"
    }
}
