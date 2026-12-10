package me.misa198.airmedy.parity.domain

/** The T001 vector files live in the Android test resources; iOS tests are out of M001 scope. */
internal actual fun readVector(name: String): String =
    error("T001 vectors are read by the Android host test")
