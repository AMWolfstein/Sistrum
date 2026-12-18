package com.amwolfstein.sistrum.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * One serialized, conflated writer. While a value is being saved, newer
 * submissions replace each other; the latest value is always saved next.
 */
internal class ConflatedWriter<T>(
    scope: CoroutineScope,
    private val save: suspend (T) -> Unit,
    private val onError: (Exception) -> Unit = {},
) {
    private val values = Channel<T>(Channel.CONFLATED)
    val job: Job =
        scope.launch {
            for (value in values) {
                try {
                    save(value)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    onError(error)
                }
            }
        }

    fun submit(value: T) {
        values.trySend(value)
    }
}
