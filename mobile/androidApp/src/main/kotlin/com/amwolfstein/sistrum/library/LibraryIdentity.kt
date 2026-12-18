package com.amwolfstein.sistrum.library

import java.security.MessageDigest

/**
 * Stable entity identity from the pinned `MD5LibraryIdentity.swift`.
 *
 * The namespace bytes and the version/variant nibble rewrite are part of the
 * persisted ID format; changing them would orphan every local row.
 */
internal object Md5LibraryIdentity {
    private val namespace =
        byteArrayOf(
            0x6b,
            0xa7.toByte(),
            0xb8.toByte(),
            0x11,
            0x9d.toByte(),
            0xad.toByte(),
            0x11,
            0xd1.toByte(),
            0x80.toByte(),
            0xb4.toByte(),
            0x00,
            0xc0.toByte(),
            0x4f,
            0xd4.toByte(),
            0x30,
            0xc8.toByte(),
        )

    fun id(seed: String): String {
        val digest = MessageDigest.getInstance("MD5")
        digest.update(namespace)
        val bytes = digest.digest(seed.toByteArray(Charsets.UTF_8))
        bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x30).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
        return buildString(36) {
            for (index in bytes.indices) {
                if (index == 4 || index == 6 || index == 8 || index == 10) append('-')
                append(HEX[(bytes[index].toInt() shr 4) and 0x0f])
                append(HEX[bytes[index].toInt() and 0x0f])
            }
        }
    }

    private const val HEX = "0123456789abcdef"
}
