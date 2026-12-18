package com.amwolfstein.sistrum.update

import java.net.URI

internal fun releaseNotesUrl(
    destination: String,
    version: String,
    image: Boolean = false,
): String? =
    runCatching {
        val base =
            if (image) {
                "https://raw.githubusercontent.com/AMWolfstein/Sistrum/android-v$version/"
            } else {
                "https://github.com/AMWolfstein/Sistrum/blob/android-v$version/"
            }
        val resolved = URI(base).resolve(destination)
        resolved
            .takeIf {
                if (image) {
                    it.scheme == "https" && !it.host.isNullOrBlank() && it.userInfo == null &&
                        isAllowedReleaseImage(it)
                } else {
                    it.scheme == "https" && !it.host.isNullOrBlank() && it.userInfo == null
                }
            }?.toString()
    }.getOrNull()

/** Release notes are trusted GitHub content, but images are fetched by the app itself. */
private fun isAllowedReleaseImage(uri: URI): Boolean {
    val path = uri.path.orEmpty()
    return when (uri.host.lowercase()) {
        "raw.githubusercontent.com" -> path.startsWith("/AMWolfstein/Sistrum/")
        "github.com" -> path.startsWith("/AMWolfstein/Sistrum/") || path.startsWith("/user-attachments/")
        else -> false
    }
}
