package com.amwolfstein.sistrum.settings

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal object PreferenceStorage {
    /** Counts successful saves, so a reader waiting after a failure reads again at once. */
    val saves = MutableStateFlow(0)

    /** One event for each change that could not be saved. */
    val failedSaves = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
}

/**
 * A read failure emits [fallback] and keeps the subscription: it reads again
 * after the next successful save, or after a growing pause.
 */
internal fun <T> Flow<T>.resumeAfterReadFailure(fallback: T): Flow<T> =
    retryWhen { error, attempt ->
        if (error !is IOException) return@retryWhen false
        val seen = PreferenceStorage.saves.value
        emit(fallback)
        withTimeoutOrNull(500L shl attempt.coerceAtMost(6L).toInt()) { PreferenceStorage.saves.first { it != seen } }
        true
    }

/** An unreadable preference file means "nothing saved"; it must not fail its reader. */
internal fun Flow<Preferences>.emptyOnReadFailure(): Flow<Preferences> = resumeAfterReadFailure(emptyPreferences())

/** A failed save must not crash its caller; the UI reports that it was not kept. */
internal suspend fun savePreference(write: suspend () -> Unit): Boolean =
    try {
        write()
        PreferenceStorage.saves.update { it + 1 }
        true
    } catch (error: IOException) {
        PreferenceStorage.failedSaves.tryEmit(Unit)
        false
    }
