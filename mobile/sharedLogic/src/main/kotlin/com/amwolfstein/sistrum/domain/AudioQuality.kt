package com.amwolfstein.sistrum.domain

/** Desktop audio-quality tiers. */
enum class AudioQuality {
    Lossy,
    Lossless,
    HiRes,
    Dsd,
    ;

    companion object {
        fun from(
            format: String,
            codec: String,
            bitDepth: Int,
            sampleRate: Long,
        ): AudioQuality? =
            when (canonicalKey(format.lowercase())) {
                "mp3", "aac", "ogg", "opus" -> {
                    Lossy
                }

                "dsf", "dff" -> {
                    Dsd
                }

                "m4a", "mp4" -> {
                    when {
                        codec.isEmpty() -> null
                        canonicalEquals(codec, "alac") -> losslessTier(bitDepth, sampleRate)
                        else -> Lossy
                    }
                }

                "flac", "wav", "aiff", "ape", "wv" -> {
                    losslessTier(bitDepth, sampleRate)
                }

                else -> {
                    null
                }
            }

        fun from(track: Track): AudioQuality? = from(track.format, track.codec, track.bitDepth, track.sampleRate.toLong())

        private fun losslessTier(
            bitDepth: Int,
            sampleRate: Long,
        ): AudioQuality = if (bitDepth > 16 || sampleRate > 48_000) HiRes else Lossless
    }
}
