package com.amwolfstein.sistrum.parity.support

import android.os.SystemClock

/** Shared bounded condition wait for instrumentation tests, using the device uptime clock. */
fun awaitDeviceCondition(
    timeoutMs: Long = 10_000,
    message: String = "condition did not become true",
    condition: () -> Boolean,
) {
    awaitDeviceConditionReporting(timeoutMs, pollMs = 10, condition = condition, message = { message })
}

fun awaitDeviceConditionReporting(
    timeoutMs: Long,
    pollMs: Long = 10,
    condition: () -> Boolean,
    message: () -> String,
) {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (!condition()) {
        if (SystemClock.elapsedRealtime() >= deadline) {
            throw AssertionError(message())
        }
        Thread.sleep(pollMs)
    }
}

/** Bounded "best effort" variant whose timeout is reported to the caller as false. */
fun awaitDeviceConditionOrNull(
    timeoutMs: Long,
    condition: () -> Boolean,
    pollMs: Long = 10,
): Boolean {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (true) {
        if (runCatching(condition).getOrDefault(false)) return true
        if (SystemClock.elapsedRealtime() >= deadline) return false
        Thread.sleep(pollMs)
    }
}
