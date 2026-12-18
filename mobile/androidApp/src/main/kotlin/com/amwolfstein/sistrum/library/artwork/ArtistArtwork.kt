package com.amwolfstein.sistrum.library.artwork

import kotlinx.coroutines.flow.MutableSharedFlow

/** Process-wide wake-up for open artist surfaces after manual or automatic artwork writes. */
internal object LocalArtworkEvents {
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    fun changed() {
        changes.tryEmit(Unit)
    }
}

/** Stored artist artwork columns in desktop precedence order. */
internal data class ArtistArtworkRecord(
    val id: String,
    val name: String,
    val manualKey: String? = null,
    val localKey: String? = null,
    val onlineKey: String? = null,
    val provider: String? = null,
    val sourceURL: String? = null,
    val attempted: Boolean = false,
) {
    val key: String? get() = ArtistArtworkKeys.resolve(manualKey, localKey, onlineKey)
}

internal object ArtistArtworkKeys {
    /** Desktop COALESCE order: a manual choice wins over local folder art and online lookup. */
    fun resolve(
        manual: String?,
        local: String?,
        online: String?,
    ): String? =
        manual?.takeIf { it.isNotBlank() }
            ?: local?.takeIf { it.isNotBlank() }
            ?: online?.takeIf { it.isNotBlank() }

    fun resolve(record: ArtistArtworkRecord): String? = record.key
}
