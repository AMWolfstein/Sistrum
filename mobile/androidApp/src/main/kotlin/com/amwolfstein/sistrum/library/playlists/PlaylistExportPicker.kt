package com.amwolfstein.sistrum.library.playlists

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Owns the export destination picker at activity level. Android can kill the
 * process while the system picker is in front, and the app then restarts on
 * Home, so neither the receiver nor the pending playlist may belong to a page.
 *
 * Create it as an activity property: the receiver must be registered before the
 * activity starts, in the same order on every creation.
 */
internal class PlaylistExportPicker(
    private val activity: ComponentActivity,
    private val awaitReady: suspend () -> Unit,
    private val export: (String, Uri) -> Unit,
) : DefaultLifecycleObserver {
    private var playlistId: String? = null
    private var destination: Uri? = null
    private val launcher =
        activity.registerForActivityResult(
            ActivityResultContracts.CreateDocument("audio/x-mpegurl"),
        ) { uri ->
            if (uri == null) {
                playlistId = null
            } else {
                destination = uri
                deliver()
            }
        }

    init {
        activity.lifecycle.addObserver(this)
    }

    fun pick(
        playlistId: String,
        fileName: String,
    ) {
        this.playlistId = playlistId
        destination = null
        launcher.launch(fileName)
    }

    override fun onCreate(owner: LifecycleOwner) {
        val saved = activity.savedStateRegistry.consumeRestoredStateForKey(STATE_KEY)
        playlistId = saved?.getString(PLAYLIST_ID)
        destination = saved?.getString(DESTINATION)?.let(Uri::parse)
        activity.savedStateRegistry.registerSavedStateProvider(STATE_KEY) {
            Bundle().apply {
                putString(PLAYLIST_ID, playlistId)
                putString(DESTINATION, destination?.toString())
            }
        }
        deliver()
    }

    private fun deliver() {
        if (playlistId == null || destination == null) return
        activity.lifecycleScope.launch {
            // The library opens asynchronously after a process restart.
            awaitReady()
            val id = playlistId ?: return@launch
            val uri = destination ?: return@launch
            playlistId = null
            destination = null
            export(id, uri)
        }
    }

    private companion object {
        const val STATE_KEY = "playlist-export"
        const val PLAYLIST_ID = "playlistId"
        const val DESTINATION = "destination"
    }
}
