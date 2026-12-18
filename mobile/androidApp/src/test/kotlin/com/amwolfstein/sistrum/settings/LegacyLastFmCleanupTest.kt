package com.amwolfstein.sistrum.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LegacyLastFmCleanupTest {
    @Test
    fun clearRemovesLegacySessionFilesAndDeletesTheKeystoreKey() {
        val root = Files.createTempDirectory("sistrum-legacy-lastfm").toFile()
        try {
            val otherDataStore =
                File(root, "datastore/other.preferences_pb").apply {
                    parentFile.mkdirs()
                    writeText("keep")
                }
            val unrelated =
                File(root, "logs/app.log").apply {
                    parentFile.mkdirs()
                    writeText("keep")
                }
            File(root, "datastore/lastfm.preferences_pb").apply { writeText("session") }
            File(root, "datastore/lastfm.preferences_pb.tmp").apply { writeText("temp") }
            File(root, "lastfm/avatar/profile.png").apply {
                parentFile.mkdirs()
                writeText("avatar")
            }
            val deletedKeys = mutableListOf<String>()

            LegacyLastFmCleanup.clear(root, deleteKey = { deletedKeys += it })

            assertFalse(File(root, "datastore/lastfm.preferences_pb").exists())
            assertFalse(File(root, "datastore/lastfm.preferences_pb.tmp").exists())
            assertFalse(File(root, "lastfm").exists())
            assertEquals(listOf(LegacyLastFmCleanup.KeystoreAlias), deletedKeys)
            assertTrue(otherDataStore.isFile)
            assertTrue(unrelated.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun clearStillRemovesFilesWhenKeyDeletionFailsAndReportsTheError() {
        val root = Files.createTempDirectory("sistrum-legacy-lastfm-error").toFile()
        try {
            val sessionFile =
                File(root, "datastore/lastfm.preferences_pb").apply {
                    parentFile.mkdirs()
                    writeText("session")
                }
            val errors = mutableListOf<Throwable>()

            LegacyLastFmCleanup.clear(
                filesDir = root,
                deleteKey = { error("keystore unavailable") },
                onError = { errors += it },
            )

            assertFalse(sessionFile.exists())
            assertEquals(listOf("keystore unavailable"), errors.map { it.message })
        } finally {
            root.deleteRecursively()
        }
    }
}
