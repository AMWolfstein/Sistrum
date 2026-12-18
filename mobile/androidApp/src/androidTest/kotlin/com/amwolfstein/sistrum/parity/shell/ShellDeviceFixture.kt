package com.amwolfstein.sistrum.parity.shell

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.App
import com.amwolfstein.sistrum.AppDestination
import com.amwolfstein.sistrum.AppIntent
import com.amwolfstein.sistrum.AppStackPage
import com.amwolfstein.sistrum.AppUiState
import com.amwolfstein.sistrum.PlaybackModel
import com.amwolfstein.sistrum.destination
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.parity.support.awaitDeviceCondition
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackLibrary
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal val targetContext: Context get() = ApplicationProvider.getApplicationContext()

internal fun string(
    id: Int,
    vararg args: Any,
): String = targetContext.getString(id, *args)

internal val shellTracks = listOf("shell-a", "shell-b").map { LibraryTrack(it, "Title $it", "Artist") }

internal val shellItem = PlaybackItem("shell-a", "Title shell-a", "Artist", "/audio/shell-a.flac", durationMs = 120_000L)

internal fun shellPlayback(calls: MutableList<String> = mutableListOf()) =
    PlaybackModel(
        state = PlaybackState.Playing(shellItem, positionMs = 0L, durationMs = 120_000L),
        queue = PlaybackQueueSnapshot(activeTrackIds = shellTracks.map { it.id }, currentIndex = 0),
        queueTracks = shellTracks,
        livingArtworkBackground = false,
        onPrevious = { calls += "previous" },
        onPlayPause = { calls += "playPause" },
        onNext = { calls += "next" },
        onToggleMute = { calls += "mute" },
    )

/** The whole app over a tiny navigation reducer, with a player the test can watch. */
internal class ShellHarness(
    initialState: AppUiState = AppUiState(),
) {
    var state by mutableStateOf(initialState)
        private set
    var searchRequest by mutableStateOf(0)
    var playback by mutableStateOf(PlaybackModel())

    @Composable
    fun Render() {
        App(uiState = state, playback = playback, onIntent = ::dispatch, searchRequest = searchRequest)
    }

    private fun dispatch(intent: AppIntent) {
        state =
            when (intent) {
                is AppIntent.SelectDestination -> {
                    state.copy(selectedDestination = intent.destination)
                }

                is AppIntent.OpenPage -> {
                    push(intent.page)
                }

                is AppIntent.ShowPageFromRoot -> {
                    state.copy(
                        selectedDestination = intent.page.destination,
                        destinationStacks =
                            state.destinationStacks +
                                (intent.page.destination to listOf(AppStackPage.Root, intent.page)),
                    )
                }

                is AppIntent.OpenAlbumDetails -> {
                    push(AppStackPage.AlbumDetails).copy(selectedAlbumId = intent.albumId)
                }

                AppIntent.NavigateBack -> {
                    state.copy(
                        destinationStacks =
                            state.destinationStacks + (
                                state.selectedDestination to
                                    state.stackFor(state.selectedDestination).dropLast(1).ifEmpty { listOf(AppStackPage.Root) }
                            ),
                    )
                }

                else -> {
                    state
                }
            }
    }

    private fun push(page: AppStackPage): AppUiState {
        val destination: AppDestination = page.destination
        return state.copy(
            selectedDestination = destination,
            destinationStacks = state.destinationStacks + (destination to state.stackFor(destination) + page),
        )
    }
}

/** The real service over two short generated files, with no screen needed. */
internal class ShellPlayer {
    private val items =
        listOf("shell-a", "shell-b").map { id ->
            val file = File(targetContext.cacheDir, "$id.wav")
            writeSilence(file, seconds = 30)
            PlaybackItem(id, "Title $id", "Artist", file.absolutePath, durationMs = 30_000L)
        }

    val state get() = PlaybackService.state.value
    val queue get() = PlaybackService.queueState.value

    fun start() {
        // Some vendor builds refuse runtime grants from tests; install with -g grants it already.
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            targetContext.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                targetContext.packageName,
                "android.permission.POST_NOTIFICATIONS",
            )
        }
        AndroidPlaybackRuntime.initialize(targetContext, Library(items))
        command(PlaybackService.ActionPlay) { putExtra(PlaybackService.TrackIdsExtra, items.map { it.trackId }.toTypedArray()) }
        await { state is PlaybackState.Playing && queue.currentTrackId == "shell-a" }
    }

    fun command(
        action: String,
        edit: Intent.() -> Unit = {},
    ) {
        targetContext.startForegroundService(PlaybackService.intent(targetContext, action).apply(edit))
    }

    fun stop() {
        // Stop never starts playback, so like the app it is sent without a foreground promise.
        targetContext.startService(PlaybackService.intent(targetContext, PlaybackService.ActionStop))
        targetContext.stopService(Intent(targetContext, PlaybackService::class.java))
        // The state outlives the service; the next test must not start on this one's leftovers.
        await { state == PlaybackState.Idle }
    }

    fun await(condition: () -> Boolean) =
        awaitDeviceCondition(timeoutMs = 10_000, message = "timed out with $state and $queue", condition = condition)

    private fun writeSilence(
        file: File,
        seconds: Int,
    ) {
        val data = seconds * 8_000 * 2
        val header =
            ByteBuffer
                .allocate(44)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray())
                .putInt(36 + data)
                .put("WAVEfmt ".toByteArray())
                .putInt(16)
                .putShort(1)
                .putShort(1)
                .putInt(8_000)
                .putInt(16_000)
                .putShort(2)
                .putShort(16)
                .put("data".toByteArray())
                .putInt(data)
        file.outputStream().use { out ->
            out.write(header.array())
            out.write(ByteArray(data))
        }
    }

    private class Library(
        private val items: List<PlaybackItem>,
    ) : PlaybackLibrary {
        override suspend fun item(trackId: String) = items.firstOrNull { it.trackId == trackId }

        override suspend fun items(trackIds: List<String>) = trackIds.mapNotNull { item(it) }

        override suspend fun availableTrackIds(trackIds: Collection<String>) = trackIds.filter { item(it) != null }.toSet()

        override suspend fun libraryItems(
            offset: Int,
            limit: Int,
        ) = items.drop(offset).take(limit)

        override suspend fun albumItems(albumId: String): List<PlaybackItem> = emptyList()

        override suspend fun artistItems(artistId: String): List<PlaybackItem> = emptyList()

        override suspend fun genreItems(genreId: String): List<PlaybackItem> = emptyList()

        override suspend fun composerItems(composerId: String): List<PlaybackItem> = emptyList()

        override suspend fun sampleItems(limit: Int) = items.take(limit)
    }
}
