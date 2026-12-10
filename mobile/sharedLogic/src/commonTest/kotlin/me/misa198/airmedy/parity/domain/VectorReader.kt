package me.misa198.airmedy.parity.domain

/** Reads one T001 vector file from the repository used by the host test run. */
internal expect fun readVector(name: String): String
