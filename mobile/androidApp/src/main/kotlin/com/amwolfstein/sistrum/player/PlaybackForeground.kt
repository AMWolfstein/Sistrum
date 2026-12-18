package com.amwolfstein.sistrum.player

/**
 * Owns who may remove the playback notification. A startup placeholder is shown
 * when a foreground-service command arrives while no real playback notification
 * is active yet, and it stays while any admitted command can still replace it
 * with real playback. A real playback notification is promoted and removed
 * exactly when playback asks for it. Every operation shares one lock, so removal
 * cannot overtake a promotion.
 */
internal class PlaybackForeground(
    private val startPlaceholder: () -> Unit,
    private val stopForeground: () -> Unit,
) {
    private var placeholderShown = false
    private var playbackShown = false
    private var outstandingCommands = 0

    /** Runs [block] so that no command can finish while another is being admitted. */
    @Synchronized
    fun admitting(block: () -> Unit) = block()

    /** True while a placeholder or real playback notification has been promoted. */
    @Synchronized
    fun isForegroundShown(): Boolean = placeholderShown || playbackShown

    @Synchronized
    fun showPlaceholder() {
        if (placeholderShown || playbackShown) return
        startPlaceholder()
        placeholderShown = true
    }

    @Synchronized
    fun commandAdmitted() {
        outstandingCommands++
    }

    /** [whenIdle] runs once the last outstanding command has finished. */
    @Synchronized
    fun commandFinished(
        hasPlayback: () -> Boolean,
        whenIdle: () -> Unit,
    ) {
        outstandingCommands--
        if (outstandingCommands > 0) return
        if (placeholderShown && !hasPlayback()) remove()
        whenIdle()
    }

    @Synchronized
    fun promote(startPlayback: () -> Unit) {
        startPlayback()
        playbackShown = true
        placeholderShown = false
    }

    @Synchronized
    fun remove() {
        if (placeholderShown && outstandingCommands > 0) return
        stopForeground()
        placeholderShown = false
        playbackShown = false
    }
}
