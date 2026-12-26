package com.zarz.mornye

import java.io.EOFException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The DSD facts the library scan reads from the headers of a DSF, uncompressed
 * DSDIFF or WavPack DSD file. No audio is decoded.
 */
internal data class DsdInfo(val rate: Int, val channels: Int, val bytesPerChannel: Long) {
    val durationUs: Long get() = bytesPerChannel * 8_000_000 / rate

    companion object {
        private val rates = setOf(2_822_400, 5_644_800, 11_289_600, 22_579_200)

        /**
         * Null for a file these headers cannot describe: not DSD (PCM in .wv
         * too), compressed DST, truncated or otherwise unsupported. The
         * ordinary metadata reader then takes it.
         */
        fun read(path: String): DsdInfo? = RandomAccessFile(path, "r").use { file ->
            try {
                if (file.length() < 4) return@use null
                val info = when (file.id()) {
                    "DSD " -> file.dsf()
                    "FRM8" -> file.dff()
                    "wvpk" -> file.wavPack()
                    else -> null
                }
                info?.takeIf {
                    it.channels in 1..2 && it.rate in rates &&
                        it.bytesPerChannel in 1..Long.MAX_VALUE / 8_000_000
                }
            } catch (_: EOFException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun RandomAccessFile.bytes(length: Int) = ByteArray(length).also { readFully(it) }
        private fun RandomAccessFile.id() = String(bytes(4), Charsets.US_ASCII)
        private fun RandomAccessFile.le64() =
            ByteBuffer.wrap(bytes(8)).order(ByteOrder.LITTLE_ENDIAN).long
        private fun RandomAccessFile.be64() = ByteBuffer.wrap(bytes(8)).long

        private fun end(start: Long, size: Long, limit: Long): Long {
            require(size >= 0 && start <= limit && size <= limit - start) { "Truncated DSD chunk" }
            return start + size
        }

        /** After the "DSD " magic. */
        private fun RandomAccessFile.dsf(): DsdInfo? {
            require(le64() == 28L)
            val length = le64()
            le64() // Optional ID3 pointer.
            require(length in 28..length())
            var rate = 0
            var channels = 0
            var bytesPerChannel = 0L
            var blockSize = 0
            while (filePointer + 12 <= length) {
                val name = id()
                val size = le64()
                require(size >= 12)
                val next = end(filePointer, size - 12, length)
                when (name) {
                    "fmt " -> {
                        require(size >= 52)
                        val format = ByteBuffer.wrap(bytes(40)).order(ByteOrder.LITTLE_ENDIAN)
                        require(format.int == 1 && format.int == 0) { "Unsupported DSF format" }
                        format.int // Channel type.
                        channels = format.int
                        rate = format.int
                        val bitOrder = format.int
                        require(bitOrder == 1 || bitOrder == 8)
                        val samples = format.long
                        require(samples > 0 && samples <= Long.MAX_VALUE - 7)
                        bytesPerChannel = (samples + 7) / 8
                        blockSize = format.int
                        require(blockSize in 1..65536 && channels in 1..2)
                    }
                    "data" -> {
                        require(blockSize > 0 && bytesPerChannel > 0)
                        val blocks = (bytesPerChannel + blockSize - 1) / blockSize
                        require(blocks <= (size - 12) / blockSize / channels) { "Truncated DSF data" }
                        return DsdInfo(rate, channels, bytesPerChannel)
                    }
                }
                seek(next)
            }
            return null
        }

        /** After the "FRM8" magic. */
        private fun RandomAccessFile.dff(): DsdInfo? {
            val limit = end(12, be64(), length())
            require(id() == "DSD ")
            var rate = 0
            var channels = 0
            var compression = ""
            while (filePointer + 12 <= limit) {
                val name = id()
                val size = be64()
                val next = end(filePointer, size, limit)
                when (name) {
                    "PROP" -> {
                        require(size >= 4 && id() == "SND ")
                        while (filePointer + 12 <= next) {
                            val field = id()
                            val fieldSize = be64()
                            val fieldEnd = end(filePointer, fieldSize, next)
                            when (field) {
                                "FS  " -> { require(fieldSize >= 4); rate = readInt() }
                                "CHNL" -> { require(fieldSize >= 2); channels = readUnsignedShort() }
                                "CMPR" -> { require(fieldSize >= 4); compression = id() }
                            }
                            seek(fieldEnd + (fieldSize and 1))
                        }
                    }
                    "DSD " -> {
                        require(channels in 1..2 && compression == "DSD ") {
                            "Compressed DST is not supported"
                        }
                        require(size % channels == 0L)
                        return DsdInfo(rate, channels, size / channels)
                    }
                    "DST " -> return null
                }
                seek(next + (size and 1))
            }
            return null
        }

        private class WavPackBlock(val start: Long, val header: ByteBuffer) {
            val size = header.getInt(4).toLong() and 0xffffffffL
            val end get() = start + 8 + size
            val index = (header.getInt(16).toLong() and 0xffffffffL) +
                (header.get(10).toLong() and 0xff shl 32)
            val samples = header.getInt(20).toLong() and 0xffffffffL
            val flags = header.getInt(24)

            /** Null when the file's header does not say. */
            val totalSamples: Long?
                get() {
                    val low = header.getInt(12)
                    if (low == -1) return null
                    val high = header.get(11).toLong() and 0xff
                    return (low.toLong() and 0xffffffffL) + (high shl 32) - high
                }
        }

        private fun RandomAccessFile.wavPackBlock(start: Long): WavPackBlock {
            seek(start)
            val header = ByteBuffer.wrap(bytes(32)).order(ByteOrder.LITTLE_ENDIAN)
            require(String(header.array(), 0, 4, Charsets.US_ASCII) == "wvpk")
            require((header.getShort(8).toInt() and 0xffff) in 0x402..0x410)
            return WavPackBlock(start, header).also {
                require(it.size >= 24 && it.end <= length()) { "Truncated WavPack block" }
            }
        }

        /** The first block that holds samples says what the whole file is. */
        private fun RandomAccessFile.wavPack(): DsdInfo? {
            var block = wavPackBlock(0)
            while (block.samples == 0L) block = wavPackBlock(block.end)
            val flags = block.flags
            if (flags and Int.MIN_VALUE == 0) return null // PCM.
            require(flags and 0x1000 != 0) { "More than two channels" }
            require(block.size <= 1 shl 24)
            seek(block.start + 32)
            val metadata = ByteBuffer.wrap(bytes((block.size - 24).toInt()))
                .order(ByteOrder.LITTLE_ENDIAN)
            var sampleRate = WAVPACK_RATES.getOrElse(flags ushr 23 and 0xf) { 44100 }
            var multiplier = 0L
            while (metadata.remaining() >= 2) {
                val id = metadata.get().toInt() and 0xff
                var length = (metadata.get().toInt() and 0xff) shl 1
                if (id and 0x80 != 0) { // Large item: two more length bytes.
                    if (metadata.remaining() < 2) break
                    length += (metadata.get().toInt() and 0xff) shl 9
                    length += (metadata.get().toInt() and 0xff) shl 17
                }
                if (length > metadata.remaining()) break
                val data = metadata.position()
                val used = if (id and 0x40 != 0) length - 1 else length
                when (id and 0x3f) {
                    0x0e -> if (used >= 2) { // DSD block: its first byte scales the rate.
                        val shift = metadata.get(data).toInt() and 0xff
                        require(shift <= 31)
                        multiplier = 1L shl shift
                    }
                    0x27 -> if (used == 3 || used == 4) { // A rate outside the table.
                        sampleRate = (0 until used).sumOf { index ->
                            val byte = metadata.get(data + index).toInt() and if (index == 3) 0x7f else 0xff
                            byte shl (8 * index)
                        }
                    }
                }
                metadata.position(data + length)
            }
            val rate = sampleRate.toLong() * multiplier * 8
            require(rate in 1..Int.MAX_VALUE)
            val total = block.totalSamples?.takeIf { block.index == 0L } ?: run {
                // Not stated: count from the first block to the last one.
                var last = block
                while (last.end + 32 <= length()) last = wavPackBlock(last.end)
                last.index + last.samples - block.index
            }
            return DsdInfo(rate.toInt(), if (flags and 4 != 0) 1 else 2, total)
        }

        private val WAVPACK_RATES = intArrayOf(
            6000, 8000, 9600, 11025, 12000, 16000, 22050, 24000,
            32000, 44100, 48000, 64000, 88200, 96000, 192000,
        ).toList()
    }
}
