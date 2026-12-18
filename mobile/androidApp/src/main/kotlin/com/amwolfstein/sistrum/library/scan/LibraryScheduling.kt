package com.amwolfstein.sistrum.library.scan

import com.amwolfstein.sistrum.domain.LibrarySettings
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Matches desktop `LibraryClock`; tests drive scheduling without wall time. */
internal interface LibraryClock {
    suspend fun sleep(duration: Duration)
}

internal object SystemLibraryClock : LibraryClock {
    override suspend fun sleep(duration: Duration) {
        delay(duration)
    }
}

/**
 * Android background shape of an interval. WorkManager cannot repeat faster
 * than 15 minutes and `launch`/`manual` are not periodic at all; the in-process
 * scheduler keeps the exact desktop timing while the app is alive.
 */
internal data class ScanWorkPolicy(
    val periodicMinutes: Long? = null,
)

internal fun scanWorkPolicy(interval: String): ScanWorkPolicy =
    when (interval) {
        "15m" -> ScanWorkPolicy(periodicMinutes = 15)
        "30m" -> ScanWorkPolicy(periodicMinutes = 30)
        "1h" -> ScanWorkPolicy(periodicMinutes = 60)
        else -> ScanWorkPolicy()
    }

internal val schedulerStartupDelay: Duration
    get() = 5.seconds

/** Applies the platform background schedule; the service scheduler stays exact. */
internal interface ScanScheduling {
    fun apply(settings: LibrarySettings)

    object None : ScanScheduling {
        override fun apply(settings: LibrarySettings) = Unit
    }
}
