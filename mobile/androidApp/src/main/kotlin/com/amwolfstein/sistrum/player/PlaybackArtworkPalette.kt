package com.amwolfstein.sistrum.player

import com.amwolfstein.sistrum.library.artwork.ArtworkPalettePublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * Production bridge from the playback snapshot to the artwork palette. The
 * desktop `PlaybackService.refreshPalette` watches the current track's artwork
 * key and replaces the published theme when it changes (`PlaybackService.swift:151-180`).
 * Android's current playback snapshot carries the resolved artwork file path;
 * this observer publishes its palette and clears it when no track is current.
 * T021's main/mini/fullscreen surfaces collect the same snapshot flow.
 */
internal class PlaybackArtworkPalette(
    private val state: StateFlow<PlaybackState>,
    private val publisher: ArtworkPalettePublisher,
    scope: CoroutineScope,
) {
    private val job =
        scope.launch {
            state.map { currentArtworkPath(it) }.distinctUntilChanged().collect { path ->
                publisher.selectFile(path?.let(::File))
            }
        }

    fun close() {
        job.cancel()
        // The palette is app-scoped and outlives this service. Publish the
        // default before the service goes away so a destroyed player cannot
        // leave the previous track's colors on screen.
        publisher.selectFile(null)
    }

    companion object {
        fun currentArtworkPath(state: PlaybackState): String? =
            when (state) {
                is PlaybackState.Preparing -> state.item.artworkPath
                is PlaybackState.Playing -> state.item.artworkPath
                is PlaybackState.Paused -> state.item.artworkPath
                PlaybackState.Idle, is PlaybackState.Failed -> null
            }
    }
}
