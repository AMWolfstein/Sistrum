package com.amwolfstein.sistrum.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Persisted transport state from `Domain/Playback/PlaybackQueue.swift`. */
@Serializable
enum class PlaybackState(
    val raw: String,
) {
    @SerialName("playing")
    Playing("playing"),

    @SerialName("paused")
    Paused("paused"),

    @SerialName("stopped")
    Stopped("stopped"),
}
