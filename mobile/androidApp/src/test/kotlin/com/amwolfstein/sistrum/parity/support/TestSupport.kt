package com.amwolfstein.sistrum.parity.support

import android.os.Looper
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.player.CrossfadeDisabledSeconds
import com.amwolfstein.sistrum.player.MaxPlaybackQueueSize
import com.amwolfstein.sistrum.player.PlaybackLyricsState
import com.amwolfstein.sistrum.player.PlaybackQueueSnapshot
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackSessionStore
import com.amwolfstein.sistrum.player.PlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Draws queued work on the Robolectric main looper. */
fun idleMainLooper() {
    shadowOf(Looper.getMainLooper()).idle()
}

/**
 * Polls [condition] while drawing the main looper, until it holds or the generous
 * hang-guard deadline passes. The deadline is never a timing assertion.
 */
fun awaitCondition(
    timeoutMs: Long = 10_000,
    message: String = "condition did not become true",
    condition: () -> Boolean,
) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (true) {
        idleMainLooper()
        if (condition()) return
        if (System.nanoTime() >= deadline) throw AssertionError("$message (waited $timeoutMs ms)")
        Thread.sleep(10)
    }
}

/** Polls a condition with a small sleep, without touching the main looper. */
fun awaitConditionWithoutLooper(
    timeoutMs: Long = 10_000,
    message: String = "condition did not become true",
    condition: () -> Boolean,
) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (true) {
        if (condition()) return
        if (System.nanoTime() >= deadline) throw AssertionError("$message (waited $timeoutMs ms)")
        Thread.sleep(10)
    }
}

/** Waits for a coroutine job while drawing the main looper, with a bounded deadline. */
fun awaitJob(
    job: Job,
    timeoutMs: Long = 10_000,
    message: String = "job did not complete",
) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (!job.isCompleted) {
        idleMainLooper()
        if (System.nanoTime() >= deadline) throw AssertionError("$message (waited $timeoutMs ms)")
        Thread.sleep(5)
    }
    assertTrue(message, job.isCompleted)
    idleMainLooper()
}

/** Joins a job with a real timeout; callers that need main-looper pumping should use [awaitJob]. */
fun joinBounded(
    job: Job,
    timeoutMs: Long = 10_000,
    message: String = "job did not complete",
) {
    try {
        runBlocking { withTimeout(timeoutMs) { job.join() } }
    } catch (timeout: TimeoutCancellationException) {
        throw AssertionError("$message (waited $timeoutMs ms)", timeout)
    }
}

/** Suspending condition wait used by coroutine tests. */
suspend fun awaitConditionSuspend(
    timeoutMs: Long = 10_000,
    message: String = "condition did not become true",
    pumpMain: Boolean = true,
    pollMs: Long = 5,
    condition: suspend () -> Boolean,
) {
    try {
        withTimeout(timeoutMs) {
            while (true) {
                if (pumpMain) idleMainLooper()
                if (condition()) return@withTimeout
                delay(pollMs)
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        throw AssertionError("$message (waited $timeoutMs ms)", timeout)
    } catch (cancelled: CancellationException) {
        throw cancelled
    }
}

/** The repository root, found from a checked-in directory rather than `.git` (tarball safe). */
fun repoRoot(): File =
    generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "mobile/androidApp").isDirectory && File(it, "mobile/parity").isDirectory }
        ?: error("cannot find the repository root from ${System.getProperty("user.dir")}")

/** Cached reference text from the pinned desktop baseline; no git history needed at test time. */
object TestReference {
    private val loader: ClassLoader =
        TestReference::class.java.classLoader
            ?: error("missing class loader for test reference fixtures")

    fun bytes(path: String): ByteArray =
        loader.getResourceAsStream("parity/reference/$path")?.use { it.readBytes() }
            ?: error("missing reference fixture parity/reference/$path")

    fun text(path: String): String = bytes(path).toString(Charsets.UTF_8)
}

fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Resets every process-wide playback flow before and after each test, including on failure,
 * so test order cannot leak playback state between classes.
 */
class PlaybackStateResetRule : ExternalResource() {
    override fun before() {
        resetPlaybackState()
    }

    override fun after() {
        resetPlaybackState()
    }
}

fun resetPlaybackState() {
    PlaybackService.state.value = PlaybackState.Idle
    PlaybackService.queueState.value = PlaybackQueueSnapshot()
    PlaybackService.maxQueueSize.value = MaxPlaybackQueueSize
    PlaybackService.mutedState.value = false
    PlaybackService.lyricsState.value = PlaybackLyricsState()
    PlaybackService.lyricsPlay.value = 0
    PlaybackService.lyricsGeneration.set(0)
    PlaybackService.crossfadeSeconds.value = CrossfadeDisabledSeconds
    PlaybackService.blendArtworkDuringCrossfade.value = true
    PlaybackService.artworkCrossfade.value = null
    PlaybackService.moodRadioActive.value = false
    val app = RuntimeEnvironment.getApplication()
    if (app is SistrumApplication) {
        val dependencies = app.playbackDependencies
        dependencies.moodRadioBackend = null
        dependencies.beforePreloadRelease = {}
        dependencies.beforeQueueResizePreloadRelease = {}
        dependencies.beforeSessionLoad = {}
        dependencies.beforeRestorePrepare = {}
        dependencies.beforeRestoredQueueAdopt = {}
        dependencies.beforeSelectionCommit = {}
        dependencies.preferencesStore = null
    }
    try {
        // clear() only drops the live session key; the pre-local-only copy and its
        // checked flag must be dropped too, or preservation state leaks between tests.
        runBlocking {
            withTimeout(5_000) {
                val store = PlaybackSessionStore(app)
                store.clear()
                store.forgetPreservationForTest()
            }
        }
        idleMainLooper()
    } catch (error: Throwable) {
        throw AssertionError("Playback state reset failed or exceeded its 5 s deadline", error)
    }
}

/** Explicit skip message for the Lua host-library parity tests when the host JNI library is absent. */
fun requireHostLyricsLibrary() {
    org.junit.Assume.assumeTrue(
        "Host Lua library is not configured; run with -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so and -PhostJniDir=build/host-jni",
        System.getProperty("sistrum.lyrics.hostLibrary") != null,
    )
}

/** Non-suspending test-scheduler condition wait: advances queued tasks and draws the main looper. */
fun awaitTestScheduler(
    scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
    timeoutMs: Long = 10_000,
    message: String = "condition did not become true",
    condition: () -> Boolean,
) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (true) {
        scheduler.advanceUntilIdle()
        idleMainLooper()
        if (condition()) return
        if (System.nanoTime() >= deadline) throw AssertionError("$message (waited $timeoutMs ms)")
        Thread.sleep(5)
    }
}

/** Suspending test-scheduler condition wait used by scheduler-driven coroutine tests. */
suspend fun awaitSchedulerConditionSuspend(
    scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
    timeoutMs: Long = 10_000,
    message: String = "condition did not become true",
    pollMs: Long = 5,
    condition: () -> Boolean,
) {
    try {
        withTimeout(timeoutMs) {
            while (true) {
                scheduler.advanceUntilIdle()
                if (condition()) return@withTimeout
                delay(pollMs)
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        throw AssertionError("$message (waited $timeoutMs ms)", timeout)
    } catch (cancelled: CancellationException) {
        throw cancelled
    }
}
