package me.misa198.airmedy.interop

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import me.misa198.airmedy.mood.MoodRadioTrack
import me.misa198.airmedy.mood.selectMoodRadio
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/** Exposes a typed List to Swift, since Kotlin Iterable is exported as Any. */
object IosMoodRadio {
    fun selectTrackIds(seedId: String, tracks: List<MoodRadioTrack>, excludedIds: Set<String>): List<String> =
        selectMoodRadio(seedId, tracks, excludedIds).map(MoodRadioTrack::id)
}

/** Copies bytes across the Swift boundary without per-element bridging. */
@OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
object IosBytes {
    fun toByteArray(data: NSData): ByteArray {
        val size = data.length.toInt()
        if (size == 0) return ByteArray(0)
        return ByteArray(size).apply { usePinned { memcpy(it.addressOf(0), data.bytes, data.length) } }
    }

    fun toData(bytes: ByteArray): NSData {
        if (bytes.isEmpty()) return NSData()
        return bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    }
}
