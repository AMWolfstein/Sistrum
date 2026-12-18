package com.amwolfstein.sistrum.lyrics

/** Sidecar file name extension for a lyric format (`LyricsFormat.sidecarExtension`). */
val LyricsFormat.sidecarExtension: String
    get() = if (this == LyricsFormat.PLAIN_TEXT) "txt" else name.lowercase()

/**
 * The format a destination client without extended lyric support can read. SPL shares the LRC
 * parser on older mobile clients.
 */
val LyricsFormat.mobileFormat: LyricsFormat?
    get() =
        when (this) {
            LyricsFormat.LRC, LyricsFormat.SPL -> LyricsFormat.LRC
            LyricsFormat.TTML, LyricsFormat.PLAIN_TEXT -> this
            else -> null
        }

/** Completed copy of a saved order: missing formats are appended in default order. */
fun completedLyricsFormats(formats: List<LyricsFormat>): List<LyricsFormat> = (formats + LyricsFormat.entries).distinct()
