package com.amwolfstein.sistrum.parity.storage

import java.io.File
import com.amwolfstein.sistrum.library.storage.StoragePaths
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StoragePathsTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-paths-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun D_DB_04_database_path_uses_development_and_product_directories() {
        assertEquals(
            File(root, "amwolfstein.sistrum-dev/sistrum.sqlite"),
            StoragePaths.databaseFile(root, development = true),
        )
        assertEquals(
            File(root, "amwolfstein.sistrum/sistrum.sqlite"),
            StoragePaths.databaseFile(root, development = false),
        )
    }

    @Test
    fun D_DB_06_development_and_product_storage_never_cross() {
        val legacy = File(root, StoragePaths.LegacyDirectory).apply { mkdirs() }
        val dev = File(root, StoragePaths.DevelopmentDirectory).apply { mkdirs() }
        File(legacy, StoragePaths.DatabaseName).writeText("legacy")
        File(dev, StoragePaths.DatabaseName).writeText("dev")

        assertFalse(StoragePaths.moveLegacyStorage(root, development = true))
        assertEquals("legacy", File(legacy, StoragePaths.DatabaseName).readText())
        assertEquals("dev", File(dev, StoragePaths.DatabaseName).readText())
        assertEquals(0, File(root, StoragePaths.ProductDirectory).listFiles()?.size ?: 0)

        assertTrue(StoragePaths.moveLegacyStorage(root, development = false))
        assertEquals("legacy", File(root, "amwolfstein.sistrum/sistrum.sqlite").readText())
        assertEquals("dev", File(dev, StoragePaths.DatabaseName).readText())
    }

    @Test
    fun D_DB_06_existing_product_storage_is_not_overwritten() {
        val legacy = File(root, StoragePaths.LegacyDirectory).apply { mkdirs() }
        val product = File(root, StoragePaths.ProductDirectory).apply { mkdirs() }
        File(legacy, StoragePaths.DatabaseName).writeText("old")
        File(product, StoragePaths.DatabaseName).writeText("new")

        try {
            StoragePaths.moveLegacyStorage(root, development = false)
            org.junit.Assert.fail("An existing product directory must not be overwritten")
        } catch (_: IllegalStateException) {
        }
        assertEquals("old", File(legacy, StoragePaths.DatabaseName).readText())
        assertEquals("new", File(product, StoragePaths.DatabaseName).readText())
    }
}
