package com.amwolfstein.sistrum.player

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences

/**
 * Application-scoped playback dependencies. Production leaves the defaults;
 * tests inject scripted backends and lifecycle gates through the application
 * graph instead of mutating static fields on the production service class.
 */
internal class PlaybackServiceDependencies {
    var moodRadioBackend: PlaybackService.MoodRadioBackend? = null
    var beforePreloadRelease: () -> Unit = {}
    var beforeQueueResizePreloadRelease: () -> Unit = {}
    var beforeSessionLoad: suspend () -> Unit = {}
    var beforeRestorePrepare: suspend () -> Unit = {}
    var beforeRestoredQueueAdopt: suspend () -> Unit = {}
    var beforeSelectionCommit: suspend () -> Unit = {}
    var preferencesStore: DataStore<Preferences>? = null
}
