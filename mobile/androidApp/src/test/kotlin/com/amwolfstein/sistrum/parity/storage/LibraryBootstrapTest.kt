package com.amwolfstein.sistrum.parity.storage

import androidx.room.Room
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.library.storage.LibraryBootstrap
import com.amwolfstein.sistrum.library.storage.LibraryStorage
import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.library.storage.StorageStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class LibraryBootstrapTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-bootstrap-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun database(name: String): SistrumDatabase {
        val context = RuntimeEnvironment.getApplication()
        return Room.databaseBuilder(context, SistrumDatabase::class.java, File(root, name).absolutePath).build()
    }

    @Test
    fun D_APP_01_one_object_graph_is_built() {
        val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false)
        val bootstrap = LibraryBootstrap(storage)
        runBlocking { bootstrap.start().join() }
        assertEquals(BootstrapStatus.Ready, bootstrap.status.value)
        val graph = bootstrap.graph
        assertNotNull(graph)
        assertSame(storage, graph!!.storage)
        assertSame(storage.database, graph.database)
        assertNotNull(graph.library)
        storage.close()
    }

    @Test
    fun D_APP_02_constructor_is_synchronous_and_start_publishes_ready() {
        val fakeDatabase = database("fake.db")
        val gate = CompletableDeferred<Unit>()
        val fake =
            FakeStorage(fakeDatabase) {
                gate.await()
                StorageStatus.Ready
            }
        val bootstrap = LibraryBootstrap(fake)
        // Constructing the bootstrap does not open or migrate anything.
        assertEquals(BootstrapStatus.Loading, bootstrap.status.value)
        runBlocking {
            val job = bootstrap.start()
            yield()
            assertEquals(BootstrapStatus.Loading, bootstrap.status.value)
            gate.complete(Unit)
            job.join()
        }
        assertEquals(BootstrapStatus.Ready, bootstrap.status.value)
        assertNotNull(bootstrap.graph)
        fake.close()
    }

    @Test
    fun D_APP_03_startup_failure_is_blocking_and_keeps_the_graph_unpublished() {
        val fakeDatabase = database("failed.db")
        val fake = FakeStorage(fakeDatabase) { StorageStatus.Failed("database is locked") }
        val bootstrap = LibraryBootstrap(fake)
        runBlocking { bootstrap.start().join() }
        assertEquals(BootstrapStatus.Failed("database is locked"), bootstrap.status.value)
        assertNull(bootstrap.graph)
        fake.close()
    }

    @Test
    fun D_APP_03_failed_startup_retries_on_the_same_owner() {
        val fakeDatabase = database("retry.db")
        var attempt = 0
        val fake =
            FakeStorage(fakeDatabase) {
                attempt++
                if (attempt == 1) StorageStatus.Failed("database is locked") else StorageStatus.Ready
            }
        val bootstrap = LibraryBootstrap(fake)
        runBlocking { bootstrap.start().join() }
        assertEquals(BootstrapStatus.Failed("database is locked"), bootstrap.status.value)
        assertNull(bootstrap.graph)
        runBlocking { bootstrap.retry().join() }
        assertEquals(BootstrapStatus.Ready, bootstrap.status.value)
        assertNotNull(bootstrap.graph)
        fake.close()
    }

    private class FakeStorage(
        override val database: SistrumDatabase,
        private val result: suspend () -> StorageStatus,
    ) : LibraryStorage {
        private val _status = MutableStateFlow<StorageStatus>(StorageStatus.Loading)
        override val status: StateFlow<StorageStatus> = _status

        override suspend fun start() {
            _status.value = result()
        }

        override fun close() {
            database.close()
        }
    }
}
