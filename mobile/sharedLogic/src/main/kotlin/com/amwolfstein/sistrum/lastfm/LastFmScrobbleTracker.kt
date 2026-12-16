package com.amwolfstein.sistrum.lastfm

enum class LastFmPlaybackEvent {
    NowPlaying,
    Scrobble,
}

/** Desktop-compatible Last.fm thresholds for one playback instance. */
class LastFmScrobbleTracker {
    private var trackId: String? = null
    private var nowPlayingSent = false
    private var scrobbled = false
    private var confirmedStart = true

    val currentTrackId: String? get() = trackId

    fun start(trackId: String, confirmed: Boolean = true) {
        this.trackId = trackId
        nowPlayingSent = false
        scrobbled = false
        confirmedStart = confirmed
    }

    fun confirmStart() {
        confirmedStart = true
    }

    fun update(trackId: String, positionMs: Long, durationMs: Long, playing: Boolean): List<LastFmPlaybackEvent> {
        if (!playing || trackId != this.trackId || !confirmedStart) return emptyList()
        return buildList {
            if (!nowPlayingSent && positionMs >= 3_000) {
                nowPlayingSent = true
                add(LastFmPlaybackEvent.NowPlaying)
            }
            if (!scrobbled && lastFmQualifies(positionMs, durationMs)) {
                scrobbled = true
                add(LastFmPlaybackEvent.Scrobble)
            }
        }
    }

    private fun lastFmQualifies(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 30_000 && (positionMs >= durationMs / 2 || positionMs >= 240_000)
}
