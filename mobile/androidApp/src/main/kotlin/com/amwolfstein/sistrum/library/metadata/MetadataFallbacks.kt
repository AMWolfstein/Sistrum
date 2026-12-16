package com.amwolfstein.sistrum.library.metadata

import com.amwolfstein.sistrum.domain.Track

/**
 * Desktop stores an empty title when the tag is missing; only the presentation
 * layer substitutes the file name, and it keeps the extension. The scan path
 * persists the extracted values unchanged, exactly like the original
 * `LibraryService`.
 */
internal object MetadataFallbacks {
    fun displayTitle(track: Track): String =
        track.title.ifEmpty { fileName(track.path) }

    fun fileName(path: String): String = path.trimEnd('/').substringAfterLast('/')
}
