package com.zarz.mornye

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DsdInfoTest {
    private val rates = listOf(2_822_400, 5_644_800, 11_289_600, 22_579_200)

    private fun dsf(rate: Int = 2_822_400, channels: Int = 2, samples: Long = 48): ByteArray {
        val data = (samples + 7) / 8 / 4 * 4 * channels + if ((samples + 7) / 8 % 4 == 0L) 0 else 4 * channels
        val buffer = ByteBuffer.allocate((28 + 52 + 12 + data).toInt()).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("DSD ".toByteArray()).putLong(28).putLong(buffer.capacity().toLong()).putLong(0)
        buffer.put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(channels)
            .putInt(channels).putInt(rate).putInt(1).putLong(samples).putInt(4).putInt(0)
        buffer.put("data".toByteArray()).putLong(12 + data)
        return buffer.array()
    }

    private fun chunk(name: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use {
            it.writeBytes(name)
            it.writeLong(data.size.toLong())
            it.write(data)
            if (data.size % 2 == 1) it.writeByte(0)
        }
        return out.toByteArray()
    }

    private fun dff(rate: Int = 2_822_400, channels: Int = 2, compression: String = "DSD "): ByteArray {
        val property = "SND ".toByteArray() +
            chunk("FS  ", ByteBuffer.allocate(4).putInt(rate).array()) +
            chunk("CHNL", byteArrayOf(0, channels.toByte()) + "SLFTSRGT".toByteArray().copyOf(4 * channels)) +
            chunk("CMPR", compression.toByteArray())
        val data = ByteArray(6 * channels) { it.toByte() }
        return chunk("FRM8", "DSD ".toByteArray() + chunk("PROP", property) + chunk("DSD ", data))
    }

    /** One WavPack block: its header, then one DSD block item (rate 88200 x 4 x 8). */
    private fun wavPack(
        flags: Int = 0x961c1800.toInt(),
        samples: Int = 16384,
        total: Int = 16384,
        index: Int = 0,
    ): ByteArray {
        val item = byteArrayOf(0x0e, 1, 2, 1)
        return ByteBuffer.allocate(32 + item.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("wvpk".toByteArray()).putInt(24 + item.size).putShort(0x410)
            .put(0).put(0).putInt(total).putInt(index).putInt(samples).putInt(flags).putInt(0)
            .put(item).array()
    }

    private fun read(data: ByteArray, name: String = "song.audio"): DsdInfo? {
        val file = File.createTempFile("mornye-dsd-", name)
        try {
            file.writeBytes(data)
            return DsdInfo.read(file.absolutePath)
        } finally {
            file.delete()
        }
    }

    @Test fun dsfRateChannelsAndDurationAtEveryRate() {
        for (rate in rates) for (channels in 1..2) {
            val info = read(dsf(rate, channels, rate.toLong() * 3), "song.dsf")!!
            assertEquals(rate, info.rate)
            assertEquals(channels, info.channels)
            assertEquals(3_000_000L, info.durationUs)
        }
        // Six DSD bytes a channel.
        assertEquals(17L, read(dsf())!!.durationUs)
    }

    @Test fun dffRateChannelsAndDurationAtEveryRate() {
        for (rate in rates) for (channels in 1..2) {
            val info = read(dff(rate, channels), "song.dff")!!
            assertEquals(rate, info.rate)
            assertEquals(channels, info.channels)
            assertEquals(6 * 8_000_000L / rate, info.durationUs)
        }
    }

    @Test fun compressedDstAndUnsupportedRatesOrChannelsAreLeftToTheOrdinaryReader() {
        assertNull(read(dff(compression = "DST "), "song.dff"))
        assertNull(read(dff(rate = 44_100), "song.dff"))
        assertNull(read(dsf(rate = 1_000_000), "song.dsf"))
        assertNull(read(dsf(channels = 6), "song.dsf"))
    }

    @Test fun truncatedAndOversizedChunksAreLeftToTheOrdinaryReader() {
        val dsf = dsf()
        val oversizedDff = dff().apply { for (i in 4..11) this[i] = 127 }
        val negativeDff = dff().apply { for (i in 4..11) this[i] = -1 }
        val longData = dsf().apply { this[28 + 52 + 4] = 127 }
        for (data in listOf(dsf.copyOf(dsf.size - 1), dsf.copyOf(40), dsf.copyOf(3), dff().copyOf(30),
            oversizedDff, negativeDff, longData, wavPack().copyOf(34), wavPack().copyOf(20))) {
            assertNull(read(data))
        }
    }

    @Test fun otherFormatsAreLeftToTheOrdinaryReaderDespiteTheirName() {
        for (name in listOf("song.dsf", "song.dff", "song.wv")) {
            assertNull(read("fLaC1234".toByteArray(), name))
            assertNull(read(ByteArray(0), name))
        }
    }

    @Test fun wavPackDsdComesFromItsFirstAudioBlock() {
        val info = read(wavPack(), "song.wv")!!
        assertEquals(2_822_400, info.rate)
        assertEquals(2, info.channels)
        assertEquals(46_439L, info.durationUs)
        assertEquals(1, read(wavPack(flags = 0x961c1804.toInt()), "song.wv")!!.channels)
        // A file written to a pipe states no length: the last block ends it.
        val piped = wavPack(total = -1) + wavPack(total = -1, index = 16384)
        assertEquals(92_879L, read(piped, "song.wv")!!.durationUs)
        // A leading block without samples does not describe the audio.
        assertEquals(2, read(wavPack(samples = 0) + wavPack(), "song.wv")!!.channels)
    }

    @Test fun theDsdFixtureReadsAsItsWavPackLibraryReportedIt() {
        val info = DsdInfo.read("src/androidTest/assets/dsd-pattern.wv")!!
        assertEquals(DsdInfo(2_822_400, 2, 16_384), info)
    }

    @Test fun pcmAndMultichannelWavPackAreLeftToTheOrdinaryReader() {
        assertNull(read(wavPack(flags = 0x161c1800), "song.wv"))
        assertNull(read(wavPack(flags = 0x961c0800.toInt()), "song.wv"))
    }
}
