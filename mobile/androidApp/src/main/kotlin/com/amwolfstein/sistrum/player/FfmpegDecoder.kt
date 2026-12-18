package com.amwolfstein.sistrum.player

import android.content.ContentResolver
import android.net.Uri
import java.io.Closeable
import java.io.File

/** Decoder input: a direct filesystem path or a SAF document reached by grant. */
internal sealed interface PlaybackSource {
    data class Path(
        val file: File,
    ) : PlaybackSource

    data class Document(
        val uri: String,
    ) : PlaybackSource
}

/**
 * Thin JNI boundary. FFmpeg owns both demuxing and decoding; Android only
 * receives already-decoded float PCM through AAudio.
 */
internal class FfmpegDecoder(
    private val resolver: ContentResolver? = null,
) : Closeable {
    private var handle: Long = nativeCreate()

    // Immutable so a worker opening a future deck never borrows an engine
    // handle that Stop, a route change or a newer selection could close.
    private val rate = nativeRate(handle)

    class Deck internal constructor(
        private var pointer: Long,
        val id: Long,
        val gainDb: Float,
    ) : Closeable {
        fun transfer(): Long =
            pointer.also {
                check(it != 0L)
                pointer = 0L
            }

        override fun close() {
            if (pointer != 0L) nativeRelease(transfer())
        }
    }

    /** Native identity of the deck currently installed as active. */
    var activeDeckId: Long = 0L
        private set

    /** Native identity of the deck installed as the preloaded next track. */
    var preloadedDeckId: Long = 0L
        private set

    fun openDeck(
        source: PlaybackSource,
        gain: Float,
    ): Deck {
        fun open(path: String): Deck {
            val pointer = nativeOpen(path.encodeToByteArray(), rate, gain)
            check(pointer != 0L) { "FFmpeg did not open the deck" }
            return Deck(pointer, nativeDeckId(pointer), gain)
        }
        return when (source) {
            is PlaybackSource.Path -> {
                open(source.file.absolutePath)
            }

            is PlaybackSource.Document -> {
                checkNotNull(resolver)
                    .openFileDescriptor(Uri.parse(source.uri), "r")
                    ?.use { open("/proc/self/fd/${it.fd}") }
                    ?: error("Cannot open ${source.uri}")
            }
        }
    }

    /** Returns the native deck id so tests and callers can keep gain bound to it. */
    fun prepare(
        source: PlaybackSource,
        normalizationGainDb: Float = 0f,
    ): Long {
        stop()
        return openDeck(source, normalizationGainDb).use {
            nativePrepare(requireHandle(), it.transfer())
            activeDeckId = it.id
            it.id
        }
    }

    /** Installs [deck] as the next track at [gainDb], as one native edit. */
    fun preload(
        deck: Deck,
        gainDb: Float = deck.gainDb,
    ): Boolean {
        val loaded = nativePreload(requireHandle(), deck.transfer(), gainDb)
        if (loaded) preloadedDeckId = deck.id
        return loaded
    }

    fun setGapless(enabled: Boolean) = nativeSetGapless(requireHandle(), enabled)

    fun startPreloaded(normalizationGainDb: Float): Boolean {
        val started = nativeStartPreloaded(requireHandle(), normalizationGainDb)
        if (started) {
            activeDeckId = preloadedDeckId
            preloadedDeckId = 0L
        }
        return started
    }

    fun supportsPlaybackRate(speed: Float) = nativeSupportsRate(requireHandle(), speed)

    /** Apply a gain to the deck that was resolved for it, never to a slot index. */
    fun setDeckNormalizationGain(
        deckId: Long,
        gainDb: Float,
    ) {
        if (deckId != 0L) nativeSetNormalizationGain(requireHandle(), deckId, gainDb)
    }

    fun setFocusGain(gain: Float) = nativeSetFocusGain(requireHandle(), gain)

    /**
     * Clears the preloaded deck only if [deckId] is still the queued slot.
     * Returns false when a native gapless promotion won the race; its deck id
     * must then stay recorded for [consumeTransition].
     */
    fun clearPreloaded(deckId: Long): Boolean {
        if (deckId == 0L) return false
        val cleared = nativeClearPreloaded(requireHandle(), deckId)
        if (cleared && preloadedDeckId == deckId) preloadedDeckId = 0L
        return cleared
    }

    fun hasPreloaded(): Boolean = nativeHasPreloaded(requireHandle())

    fun beginCrossfade(
        durationMs: Long,
        nextGainDb: Float,
    ): Boolean {
        val started = nativeBeginCrossfade(requireHandle(), durationMs, nextGainDb)
        if (started) {
            activeDeckId = preloadedDeckId
            preloadedDeckId = 0L
        }
        return started
    }

    fun snapCrossfade() = nativeSnapCrossfade(requireHandle())

    fun isCrossfading(): Boolean = nativeIsCrossfading(requireHandle())

    /** True while a promotion or fade start still waits for [consumeTransition]. */
    fun hasPendingTransition(): Boolean = nativeHasTransition(requireHandle())

    fun consumeTransition(): NativeTransition? =
        when (nativeConsumeTransition(requireHandle())) {
            NativeTransition.GaplessPromoted.code -> {
                // The render thread promotes the queued deck without a service
                // command. Keep the identities in step with the native slots.
                if (preloadedDeckId != 0L) activeDeckId = preloadedDeckId
                preloadedDeckId = 0L
                NativeTransition.GaplessPromoted
            }

            NativeTransition.CrossfadeStarted.code -> {
                NativeTransition.CrossfadeStarted
            }

            else -> {
                null
            }
        }

    fun setGlobalDspConfig(config: GlobalDspConfig) =
        nativeSetGlobalDspConfig(
            requireHandle(),
            config.preampGainDb,
            config.stereoWidth,
            config.eqBandGainsDb,
        )

    fun play() = nativePlay(requireHandle())

    fun pause() = nativePause(requireHandle())

    fun stop() {
        nativeStop(requireHandle())
        activeDeckId = 0L
        preloadedDeckId = 0L
    }

    fun seekTo(positionMs: Long) = nativeSeekTo(requireHandle(), positionMs)

    fun durationMs(): Long = nativeDurationMs(requireHandle())

    fun positionMs(): Long = nativePositionMs(requireHandle())

    fun takeEnd(): Boolean =
        when (nativeTakeEnd(requireHandle())) {
            -1 -> error("FFmpeg decoding failed")
            1 -> true
            else -> false
        }

    fun isOutputDisconnected(): Boolean = nativeIsOutputDisconnected(requireHandle())

    override fun close() {
        val current = handle
        handle = 0L
        activeDeckId = 0L
        preloadedDeckId = 0L
        if (current != 0L) nativeDestroy(current)
    }

    private fun requireHandle(): Long = checkNotNull(handle.takeIf { it != 0L }) { "Decoder is closed" }

    companion object {
        fun supportsStereoWidth(): Boolean = nativeSupportsWidth()

        @JvmStatic private external fun nativeSupportsWidth(): Boolean

        init {
            val host = System.getProperty("sistrum.player.hostLibrary")
            if (host == null) {
                System.loadLibrary("sistrum_player")
            } else {
                // Each Robolectric sandbox owns a class loader. The JVM binds a
                // native library path to one loader, even for identical JNI code.
                val source = File(host)
                val library = File.createTempFile("player-", ".so", source.parentFile)
                try {
                    source.inputStream().use { input -> library.outputStream().use { input.copyTo(it) } }
                    System.load(library.absolutePath)
                } finally {
                    library.delete()
                }
            }
        }

        @JvmStatic private external fun nativeRate(handle: Long): Int

        @JvmStatic private external fun nativeOpen(
            path: ByteArray,
            rate: Int,
            gain: Float,
        ): Long

        @JvmStatic private external fun nativeDeckId(deck: Long): Long

        @JvmStatic private external fun nativeRelease(deck: Long)

        @JvmStatic private external fun nativeSetGapless(
            handle: Long,
            enabled: Boolean,
        )

        @JvmStatic private external fun nativeStartPreloaded(
            handle: Long,
            nextGainDb: Float,
        ): Boolean

        @JvmStatic private external fun nativeSupportsRate(
            handle: Long,
            speed: Float,
        ): Boolean

        @JvmStatic private external fun nativeCreate(): Long

        @JvmStatic private external fun nativeDestroy(handle: Long)

        @JvmStatic private external fun nativePrepare(
            handle: Long,
            deck: Long,
        )

        @JvmStatic private external fun nativePreload(
            handle: Long,
            deck: Long,
            gainDb: Float,
        ): Boolean

        @JvmStatic private external fun nativeSetNormalizationGain(
            handle: Long,
            deckId: Long,
            gainDb: Float,
        )

        @JvmStatic private external fun nativeSetFocusGain(
            handle: Long,
            gain: Float,
        )

        @JvmStatic private external fun nativeClearPreloaded(
            handle: Long,
            deckId: Long,
        ): Boolean

        @JvmStatic private external fun nativeHasPreloaded(handle: Long): Boolean

        @JvmStatic private external fun nativeBeginCrossfade(
            handle: Long,
            durationMs: Long,
            nextGainDb: Float,
        ): Boolean

        @JvmStatic private external fun nativeSnapCrossfade(handle: Long)

        @JvmStatic private external fun nativeIsCrossfading(handle: Long): Boolean

        @JvmStatic private external fun nativeConsumeTransition(handle: Long): Int

        @JvmStatic private external fun nativeHasTransition(handle: Long): Boolean

        @JvmStatic private external fun nativeSetGlobalDspConfig(
            handle: Long,
            preampGainDb: Float,
            stereoWidth: Float,
            eqBandGainsDb: FloatArray,
        )

        @JvmStatic private external fun nativePlay(handle: Long)

        @JvmStatic private external fun nativePause(handle: Long)

        @JvmStatic private external fun nativeStop(handle: Long)

        @JvmStatic private external fun nativeSeekTo(
            handle: Long,
            positionMs: Long,
        )

        @JvmStatic private external fun nativeDurationMs(handle: Long): Long

        @JvmStatic private external fun nativePositionMs(handle: Long): Long

        @JvmStatic private external fun nativeTakeEnd(handle: Long): Int

        @JvmStatic private external fun nativeIsOutputDisconnected(handle: Long): Boolean
    }
}

internal enum class NativeTransition(
    internal val code: Int,
) {
    GaplessPromoted(1),
    CrossfadeStarted(2),
}

/** Shared post-mix processing. */
internal data class GlobalDspConfig(
    val preampGainDb: Float = 0f,
    val stereoWidth: Float = 1f,
    val eqBandGainsDb: FloatArray = FloatArray(10),
) {
    init {
        require(eqBandGainsDb.size == 10 && eqBandGainsDb.all { it in -12f..12f })
        require(preampGainDb in -12f..12f && stereoWidth in 0f..2f)
    }
}
