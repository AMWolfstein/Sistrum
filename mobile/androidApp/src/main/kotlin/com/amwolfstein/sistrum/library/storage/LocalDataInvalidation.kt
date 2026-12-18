package com.amwolfstein.sistrum.library.storage

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription

/**
 * Change notifications for the native-schema tables. The native tables are not
 * Room entities, so Room's invalidation tracker does not know their names;
 * repositories announce writes here and readers expose a cold flow that reads
 * the table again whenever one of its tables changed.
 */
internal object LocalDataInvalidation {
    private val changes =
        MutableSharedFlow<Set<String>>(
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    fun changed(vararg tables: String) {
        changes.tryEmit(tables.toSet())
    }

    fun observe(vararg tables: String): Flow<Unit> =
        changes
            .onSubscription { emit(emptySet()) }
            .filter { set -> set.isEmpty() || tables.any(set::contains) }
            .map { }
}
