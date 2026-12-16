package com.amwolfstein.sistrum.parity.domain

import java.io.File

/** Reads one T001 vector file from the repository used by the host test run. */
internal fun readVector(name: String): String {
    var directory: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
    while (directory != null) {
        if (File(directory, ".git").exists()) {
            return File(directory, "mobile/androidApp/src/test/resources/parity/vectors/$name.json").readText()
        }
        directory = directory.parentFile
    }
    error("cannot find the repository root for the T001 vectors")
}
