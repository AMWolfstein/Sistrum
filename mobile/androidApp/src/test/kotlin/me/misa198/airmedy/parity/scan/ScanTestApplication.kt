package me.misa198.airmedy.parity.scan

import android.content.Context
import me.misa198.airmedy.AirmedyApplication
import me.misa198.airmedy.library.scan.AndroidLibraryRuntime
import me.misa198.airmedy.library.scan.LibraryService

/** Test host that skips the real startup graph and supplies one prepared scanner. */
internal class ScanTestApplication : AirmedyApplication() {
    var runtime: AndroidLibraryRuntime? = null

    override val libraryRuntime: AndroidLibraryRuntime
        get() = runtime ?: error("The test did not install a runtime")

    override fun onCreate() {
        // The real bootstrap is not needed for service/worker ownership tests.
    }
}

internal class FixedLibraryRuntime(
    context: Context,
    private val scanner: LibraryService,
) : AndroidLibraryRuntime(context) {
    override val service: LibraryService get() = scanner

    override suspend fun awaitService(): LibraryService = scanner
}
