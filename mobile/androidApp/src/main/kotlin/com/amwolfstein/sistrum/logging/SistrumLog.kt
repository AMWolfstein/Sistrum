package com.amwolfstein.sistrum.logging

import com.amwolfstein.sistrum.BuildConfig
import android.util.Log as AndroidLog

/**
 * Android counterpart of desktop `AppLog`: one subsystem for logcat and the
 * rotating file. Messages are redacted before either sink, debug file output
 * is limited to debug builds, and the file sink is an asynchronous queue so
 * playback never waits for disk (D-DB-34/35).
 */
internal object SistrumLog {
    const val Subsystem = "amwolfstein.sistrum"

    // android.util.Log constants, so call sites can use this object as `Log`.
    const val VERBOSE = 2
    const val DEBUG = 3
    const val INFO = 4
    const val WARN = 5
    const val ERROR = 6
    const val ASSERT = 7

    @Volatile
    private var file: RotatingLogFile? = null

    fun install(logFile: RotatingLogFile) {
        file = logFile
        logFile.start()
    }

    fun v(
        tag: String,
        message: String,
    ) {
        if (BuildConfig.DEBUG) emit(VERBOSE, "VERBOSE", tag, message, null)
    }

    fun d(
        tag: String,
        message: String,
    ) {
        if (BuildConfig.DEBUG) emit(DEBUG, "DEBUG", tag, message, null)
    }

    fun i(
        tag: String,
        message: String,
    ) = emit(INFO, "INFO", tag, message, null)

    fun w(
        tag: String,
        message: String,
    ) = emit(WARN, "WARN", tag, message, null)

    fun w(
        tag: String,
        message: String,
        throwable: Throwable,
    ) = emit(WARN, "WARN", tag, message, throwable)

    fun e(
        tag: String,
        message: String,
    ) = emit(ERROR, "ERROR", tag, message, null)

    fun e(
        tag: String,
        message: String,
        throwable: Throwable,
    ) = emit(ERROR, "ERROR", tag, message, throwable)

    @Suppress("UNUSED_PARAMETER")
    fun isLoggable(
        tag: String,
        level: Int,
    ): Boolean = true

    internal fun redact(message: String): String = LogRedaction.redact(message)

    private fun emit(
        priority: Int,
        level: String,
        tag: String,
        event: String,
        throwable: Throwable?,
    ) {
        // Call sites pass a constant operation name. The redactor and token
        // guard are backstops; exception text, causes, payloads and URLs must
        // never be handed to this method (D-DB-34).
        val safeEvent = LogRedaction.redact(LogRedaction.safeEvent(event))
        val error = throwable?.let { " error=${it::class.java.simpleName}" }.orEmpty()
        val line = "operation=$safeEvent$error"
        val logcatTag = "$Subsystem/${tag.take(96)}"
        AndroidLog.println(priority, logcatTag, line)
        file?.enqueue(FileLogEntry(level = level, category = tag, message = line))
    }
}
