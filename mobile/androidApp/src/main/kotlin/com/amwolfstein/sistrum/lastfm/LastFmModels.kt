package com.amwolfstein.sistrum.lastfm

/** An authorized Last.fm web-service session. The key is a credential. */
internal data class LastFmSession(val username: String, val key: String)

/** Track fields sent to track.updateNowPlaying, track.scrobble and track.love. */
data class LastFmTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumArtist: String = "",
    val trackNumber: Int = 0,
    val duration: Int = 0,
)

data class LastFmStatus(
    val connected: Boolean = false,
    val username: String = "",
    val working: Boolean = false,
    val configured: Boolean = true,
    val failed: Boolean = false,
    val avatarPath: String? = null,
)

internal sealed class LastFmError(message: String) : Exception(message) {
    data object NotConfigured : LastFmError("Last.fm is not configured")
    data object UnexpectedCallback : LastFmError("Unexpected Last.fm callback")
    data object InvalidResponse : LastFmError("Invalid Last.fm response")
    data class Api(val code: Int, val description: String) : LastFmError("Last.fm error $code: $description")
    data class ScrobbleIgnored(val code: Int) : LastFmError("Last.fm ignored the scrobble ($code)")
}

internal interface LastFmSessionStore {
    suspend fun load(): LastFmSession?
    suspend fun save(session: LastFmSession)
    suspend fun delete()
    suspend fun avatarPath(): String? = null
    suspend fun setAvatarPath(path: String?) {}
}

internal interface LastFmApi {
    val isConfigured: Boolean
    fun authorizationUrl(callback: String): String?
    suspend fun session(token: String): LastFmSession
    suspend fun avatarUrl(username: String): String?
    suspend fun updateNowPlaying(track: LastFmTrack, session: LastFmSession)
    suspend fun scrobble(track: LastFmTrack, startedAtSeconds: Long, session: LastFmSession)
    suspend fun setLoved(loved: Boolean, track: LastFmTrack, session: LastFmSession)
}

internal fun interface LastFmAvatarDownloader {
    /** Returns an app-private relative path, or null when the image cannot be stored. */
    suspend fun download(url: String): String?
}
