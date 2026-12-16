package com.amwolfstein.sistrum.artistartwork

import kotlinx.serialization.Serializable

@Serializable
internal data class ArtistArtworkProviderPreference(
    val id: String,
    val enabled: Boolean = true,
)

internal enum class ArtistArtworkPluginStatus { Ready, Missing, Invalid }

internal data class ArtistArtworkPlugin(
    val id: String,
    val name: String,
    val bundled: Boolean = false,
    val enabled: Boolean = true,
    val status: ArtistArtworkPluginStatus = ArtistArtworkPluginStatus.Invalid,
    val version: String? = null,
    val homepage: String? = null,
    val error: String? = null,
)

internal data class ArtistArtworkQuery(
    val artistName: String? = null,
    val musicBrainzArtistID: String? = null,
    val disambiguation: String? = null,
    val wikidataID: String? = null,
)

internal data class ArtistArtworkCandidate(
    val artistName: String,
    val externalID: String,
    val imageURL: String,
    val sourceURL: String,
    val musicBrainzArtistID: String? = null,
    val disambiguation: String? = null,
)

internal data class ArtistArtworkSearchResult(
    val candidate: ArtistArtworkCandidate,
    val providerName: String,
    val imageHosts: List<String>,
)

internal data class ArtistArtworkSearch(
    val results: List<ArtistArtworkSearchResult> = emptyList(),
    val hasEnabledProviders: Boolean = false,
    val failedProviders: Boolean = false,
)

internal data class ArtistArtworkSource(val providerID: String, val url: String)

internal data class ArtistArtworkState(val name: String, val key: String?, val attempted: Boolean)

internal class ArtistArtworkPluginException(message: String, cause: Throwable? = null) : Exception(message, cause)
