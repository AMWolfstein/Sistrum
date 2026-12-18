package com.amwolfstein.sistrum.parity.plugins

import com.amwolfstein.sistrum.artistartwork.ArtistArtworkCandidate
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPlugin
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginStatus
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginStore
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkProvider
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkProviderPreference
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkQuery
import com.amwolfstein.sistrum.artistartwork.WikimediaPluginId
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Artist
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.library.artwork.ArtistArtworkKeys
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.support.awaitTestScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class ArtistArtworkDatabaseParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-artist-artwork-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false)
            storage.start()
            repository = LocalLibraryRepository(storage.database)
            repository.persist(
                TrackImport(
                    track = Track(id = "track", path = "/Music/One.flac", title = "One", sortTitle = "One"),
                    album = Album(id = "album", title = "Album", sortTitle = "Album", normalizationKey = "album"),
                    artists = listOf(Artist(id = "artist", name = "Artist", normalizationKey = "artist", sortName = "Artist")),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "",
                ),
            )
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    private class EditorStore : ArtistArtworkPluginStore {
        private val provider =
            object : ArtistArtworkProvider {
                override val name = "custom"
                override val requiresMusicBrainz = false
                override val imageHosts = listOf("img.example.com")
                override val allowedHosts = listOf("example.com")
                override val rateLimits = emptyMap<String, Long>()

                override suspend fun search(query: ArtistArtworkQuery): List<ArtistArtworkCandidate> {
                    val name = query.artistName.orEmpty()
                    if (name == "Artist A") delay(100)
                    return listOf(
                        ArtistArtworkCandidate(
                            artistName = name,
                            externalID = "id-${name.replace(" ", "-")}",
                            imageURL = "https://img.example.com/good.jpg",
                            sourceURL = "https://example.com/a",
                        ),
                        ArtistArtworkCandidate(
                            artistName = name,
                            externalID = "id-${name.replace(" ", "-")}",
                            imageURL = "https://img.example.com/bad.jpg",
                            sourceURL = "https://example.com/a",
                        ),
                    )
                }
            }

        override suspend fun inspect(id: String) = ArtistArtworkPlugin(id, id, status = ArtistArtworkPluginStatus.Ready, enabled = true)

        override suspend fun provider(id: String): ArtistArtworkProvider = if (id == "custom") provider else error("provider failed")

        override suspend fun install(archive: ByteArray): String = "custom"

        override suspend fun remove(id: String) = Unit
    }

    private fun fakeMusicBrainz(): com.amwolfstein.sistrum.musicbrainz.MusicBrainzService {
        val cache =
            object : com.amwolfstein.sistrum.musicbrainz.MusicBrainzCache {
                override suspend fun payload(
                    key: String,
                    nowMillis: Long,
                ): ByteArray? = null

                override suspend fun save(
                    key: String,
                    payload: ByteArray,
                    nowMillis: Long,
                    expiresAtMillis: Long?,
                ) = Unit

                override suspend fun deleteExpired(nowMillis: Long) = Unit

                override suspend fun delete(key: String) = Unit
            }
        val transport =
            object : com.amwolfstein.sistrum.musicbrainz.MusicBrainzTransport {
                override suspend fun send(url: String): com.amwolfstein.sistrum.musicbrainz.MusicBrainzHttpResponse =
                    error("Unexpected MusicBrainz request")
            }
        return com.amwolfstein.sistrum.musicbrainz
            .MusicBrainzService(cache, transport)
    }

    @Test
    fun D_DB_22_D_DB_26_provider_order_automatic_fetch_and_attempt_state(): Unit =
        runBlocking {
            assertFalse(repository.artistArtworkAutomaticFetchEnabled())
            assertEquals(emptyList<ArtistArtworkProviderPreference>(), repository.artistArtworkProviderPreferences())

            repository.saveArtistArtworkAutomaticFetchEnabled(true)
            val order =
                listOf(
                    ArtistArtworkProviderPreference(WikimediaPluginId, true),
                    ArtistArtworkProviderPreference("custom", false),
                )
            repository.saveArtistArtworkProviderPreferences(order)
            assertTrue(repository.artistArtworkAutomaticFetchEnabled())
            assertEquals(order, repository.artistArtworkProviderPreferences())
        }

    @Test
    fun D_DB_24_D_ART_22_online_source_attempt_and_manual_precedence(): Unit =
        runBlocking {
            val initial = repository.artistArtwork("artist")!!
            assertNull(initial.key)
            assertFalse(initial.attempted)

            // The desktop write re-checks the automatic-fetch switch.
            assertFalse(repository.finishArtistArtwork("artist", "Artist", "online-key", "wikimedia", "https://example.com"))
            repository.saveArtistArtworkAutomaticFetchEnabled(true)
            assertTrue(
                repository.finishArtistArtwork(
                    "artist",
                    "Artist",
                    "online-key",
                    "wikimedia",
                    "https://commons.wikimedia.org/wiki/File:Artist.jpg",
                ),
            )
            val online = repository.artistArtwork("artist")!!
            assertEquals("online-key", online.onlineKey)
            assertEquals("wikimedia", online.provider)
            assertEquals("https://commons.wikimedia.org/wiki/File:Artist.jpg", online.sourceURL)
            assertTrue(online.attempted)
            assertEquals("online-key", online.key)

            repository.saveManualArtistArtwork("artist", "manual-key")
            val manual = repository.artistArtwork("artist")!!
            assertEquals("manual-key", manual.key)
            assertEquals("manual-key", ArtistArtworkKeys.resolve(manual))

            // A lookup that started before the manual choice cannot replace it or record a new attempt.
            assertFalse(repository.finishArtistArtwork("artist", "Artist", "late-online", "wikimedia", "https://example.com"))
            assertEquals("manual-key", repository.artistArtwork("artist")!!.key)
            assertEquals("online-key", repository.artistArtwork("artist")!!.onlineKey)
        }

    @Test
    fun D_ART_22_exhausted_lookup_is_recorded_once_after_the_automatic_fetch_was_enabled(): Unit =
        runBlocking {
            repository.saveArtistArtworkAutomaticFetchEnabled(true)
            assertTrue(repository.finishArtistArtwork("artist", "Artist", null, null, null))
            assertTrue(repository.artistArtwork("artist")!!.attempted)
            // A second completed search does not rewrite the attempt.
            assertFalse(repository.finishArtistArtwork("artist", "Artist", null, null, null))
            repository.saveArtistArtworkAutomaticFetchEnabled(false)
            val other = repository.artistArtwork("artist")!!
            assertTrue(other.attempted)
        }

    @Test
    fun D_ART_22_a_corrupt_candidate_is_skipped_and_concurrent_lookups_are_merged(): Unit =
        runBlocking {
            repository.saveArtistArtworkAutomaticFetchEnabled(true)
            val bitmap = android.graphics.Bitmap.createBitmap(80, 80, android.graphics.Bitmap.Config.ARGB_8888)
            val jpeg =
                java.io
                    .ByteArrayOutputStream()
                    .also {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                    }.toByteArray()
            val searches =
                java.util.concurrent.atomic
                    .AtomicInteger()
            val store =
                object : ArtistArtworkPluginStore {
                    override suspend fun inspect(id: String) = ArtistArtworkPlugin(id, id, status = ArtistArtworkPluginStatus.Ready)

                    override suspend fun provider(id: String): ArtistArtworkProvider =
                        if (id != "custom") {
                            error("provider failed")
                        } else {
                            object : ArtistArtworkProvider {
                                override val name = "custom"
                                override val requiresMusicBrainz = false
                                override val imageHosts = listOf("img.example.com")
                                override val allowedHosts = listOf("example.com")
                                override val rateLimits = emptyMap<String, Long>()

                                override suspend fun search(query: ArtistArtworkQuery): List<ArtistArtworkCandidate> {
                                    searches.incrementAndGet()
                                    delay(100)
                                    return listOf(
                                        ArtistArtworkCandidate(
                                            artistName = query.artistName.orEmpty(),
                                            externalID = "same-id",
                                            imageURL = "https://img.example.com/bad.jpg",
                                            sourceURL = "https://example.com/bad",
                                        ),
                                        ArtistArtworkCandidate(
                                            artistName = query.artistName.orEmpty(),
                                            externalID = "same-id",
                                            imageURL = "https://img.example.com/good.jpg",
                                            sourceURL = "https://example.com/good",
                                        ),
                                    )
                                }
                            }
                        }

                    override suspend fun install(archive: ByteArray) = "custom"

                    override suspend fun remove(id: String) = Unit
                }
            val settings =
                object : com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginSettings {
                    var providers = mutableListOf(ArtistArtworkProviderPreference("custom", true))

                    override suspend fun automaticFetchEnabled() = true

                    override suspend fun setAutomaticFetchEnabled(enabled: Boolean) = Unit

                    override suspend fun providerPreferences() = providers.toList()

                    override suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>) {
                        this.providers = providers.toMutableList()
                    }
                }
            val service =
                com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginService(
                    store,
                    settings,
                    fakeMusicBrainz(),
                    com.amwolfstein.sistrum.artistartwork.ArtistArtworkImageDownload { url, _ ->
                        if (url.endsWith("bad.jpg")) byteArrayOf(0, 1, 2) else jpeg
                    },
                )
            val fetcher =
                com.amwolfstein.sistrum.artistartwork.ArtistArtworkAutoFetcher(
                    repository,
                    service,
                    com.amwolfstein.sistrum.library.metadata
                        .DiskArtworkCache(File(root, "corrupt-artwork")),
                )
            kotlinx.coroutines.coroutineScope {
                val first = async { fetcher.ensure("artist", "Artist") }
                val second = async { fetcher.ensure("artist", "Artist") }
                listOf(first, second).awaitAll()
            }
            assertEquals(1, searches.get())
            assertEquals("custom", repository.artistArtwork("artist")!!.provider)
            assertEquals("https://example.com/good", repository.artistArtwork("artist")!!.sourceURL)
            assertNotNull(repository.artistArtwork("artist")!!.key)
        }

    @Test
    fun G_24_preview_decoding_is_sampled_to_the_display_size() {
        val bitmap = android.graphics.Bitmap.createBitmap(3000, 2250, android.graphics.Bitmap.Config.ARGB_8888)
        val jpeg =
            java.io
                .ByteArrayOutputStream()
                .also {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it)
                }.toByteArray()
        val decoded =
            com.amwolfstein.sistrum.ui.screens
                .decodeSampledArtwork(jpeg, 192)
        assertNotNull(decoded)
        assertTrue(decoded!!.width <= 192 * 2)
        assertTrue(decoded.height <= 192 * 2)
    }

    @Test
    fun G_24_a_saved_artist_picture_is_published_to_the_artist_details_snapshot(): Unit =
        runBlocking {
            val bitmap = android.graphics.Bitmap.createBitmap(80, 80, android.graphics.Bitmap.Config.ARGB_8888)
            val data =
                java.io
                    .ByteArrayOutputStream()
                    .also {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                    }.toByteArray()
            val cache =
                com.amwolfstein.sistrum.library.metadata
                    .DiskArtworkCache(File(root, "snapshot-artwork"))
            val publication = cache.publish(data)
            repository.saveManualArtistArtwork("artist", publication.key)
            publication.release()
            val snapshots =
                com.amwolfstein.sistrum.ui.screens.LocalDetailSnapshots(
                    repository,
                    cache,
                    kotlinx.coroutines.flow.MutableStateFlow(
                        com.amwolfstein.sistrum.library.scan
                            .LibrarySnapshot(),
                    ),
                    kotlinx.coroutines.flow.emptyFlow(),
                )
            val snapshot = kotlinx.coroutines.withTimeout(5_000) { snapshots.state.first { it != null } }!!
            assertNotNull(snapshot.artists.first { it.id == "artist" }.artworkPath)
        }

    @Test
    fun D_ART_22_auto_fetch_runs_for_the_opened_artist_and_records_an_exhausted_search_once(): Unit =
        runBlocking {
            repository.saveArtistArtworkAutomaticFetchEnabled(true)
            repository.persist(
                TrackImport(
                    track = Track(id = "track-2", path = "/Music/Two.flac", title = "Two", sortTitle = "Two"),
                    album = Album(id = "album-2", title = "Album 2", sortTitle = "Album 2", normalizationKey = "album-2"),
                    artists =
                        listOf(
                            com.amwolfstein.sistrum.domain.Artist(
                                id = "other",
                                name = "Other Artist",
                                normalizationKey = "other-artist",
                                sortName = "Other Artist",
                            ),
                        ),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "",
                ),
            )
            val bitmap = android.graphics.Bitmap.createBitmap(80, 80, android.graphics.Bitmap.Config.ARGB_8888)
            val jpeg =
                java.io
                    .ByteArrayOutputStream()
                    .also {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                    }.toByteArray()
            val calls =
                java.util.concurrent.atomic
                    .AtomicInteger()
            val store =
                object : ArtistArtworkPluginStore {
                    override suspend fun inspect(id: String) = ArtistArtworkPlugin(id, id, status = ArtistArtworkPluginStatus.Ready)

                    override suspend fun provider(id: String): ArtistArtworkProvider =
                        if (id != "custom") {
                            error("provider failed")
                        } else {
                            object : ArtistArtworkProvider {
                                override val name = "custom"
                                override val requiresMusicBrainz = false
                                override val imageHosts = listOf("img.example.com")
                                override val allowedHosts = listOf("example.com")
                                override val rateLimits = emptyMap<String, Long>()

                                override suspend fun search(query: ArtistArtworkQuery): List<ArtistArtworkCandidate> {
                                    calls.incrementAndGet()
                                    if (query.artistName == "Other Artist") return emptyList()
                                    return listOf(
                                        ArtistArtworkCandidate(
                                            artistName = query.artistName.orEmpty(),
                                            externalID = "id",
                                            imageURL = "https://img.example.com/a.jpg",
                                            sourceURL = "https://example.com/a",
                                        ),
                                    )
                                }
                            }
                        }

                    override suspend fun install(archive: ByteArray) = "custom"

                    override suspend fun remove(id: String) = Unit
                }
            val settings =
                object : com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginSettings {
                    var providers = mutableListOf(ArtistArtworkProviderPreference("custom", true))

                    override suspend fun automaticFetchEnabled() = true

                    override suspend fun setAutomaticFetchEnabled(enabled: Boolean) = Unit

                    override suspend fun providerPreferences() = providers.toList()

                    override suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>) {
                        this.providers = providers.toMutableList()
                    }
                }
            val service =
                com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginService(
                    store,
                    settings,
                    fakeMusicBrainz(),
                    com.amwolfstein.sistrum.artistartwork
                        .ArtistArtworkImageDownload { _, _ -> jpeg },
                )
            val fetcher =
                com.amwolfstein.sistrum.artistartwork.ArtistArtworkAutoFetcher(
                    repository,
                    service,
                    com.amwolfstein.sistrum.library.metadata
                        .DiskArtworkCache(File(root, "auto-artwork")),
                )
            // The actual opened artist id is passed in, not an empty aggregate state.
            assertEquals(
                com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginService.ArtworkResolution.Registered,
                fetcher.ensure("artist", "Artist"),
            )
            assertEquals("custom", repository.artistArtwork("artist")!!.provider)
            assertNotNull(repository.artistArtwork("artist")!!.key)
            val afterSuccess = calls.get()
            fetcher.ensure("artist", "Artist")
            assertEquals(afterSuccess, calls.get())

            assertEquals(
                com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginService.ArtworkResolution.Exhausted,
                fetcher.ensure("other", "Other Artist"),
            )
            assertTrue(repository.artistArtwork("other")!!.attempted)
            val afterExhausted = calls.get()
            fetcher.ensure("other", "Other Artist")
            assertEquals(afterExhausted, calls.get())
        }

    @Test
    fun G_24_editor_results_bind_to_the_editor_that_asked_and_saving_is_explicit() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val bitmap = android.graphics.Bitmap.createBitmap(80, 80, android.graphics.Bitmap.Config.ARGB_8888)
                val jpeg =
                    java.io
                        .ByteArrayOutputStream()
                        .also {
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                        }.toByteArray()
                val store = EditorStore()
                val settings =
                    object : com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginSettings {
                        var providers =
                            mutableListOf(
                                ArtistArtworkProviderPreference("custom", true),
                                ArtistArtworkProviderPreference(WikimediaPluginId, true),
                            )

                        override suspend fun automaticFetchEnabled() = true

                        override suspend fun setAutomaticFetchEnabled(enabled: Boolean) = Unit

                        override suspend fun providerPreferences() = providers.toList()

                        override suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>) {
                            this.providers = providers.toMutableList()
                        }
                    }
                val service =
                    com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginService(
                        store,
                        settings,
                        fakeMusicBrainz(),
                        com.amwolfstein.sistrum.artistartwork.ArtistArtworkImageDownload { url, _ ->
                            if (url.endsWith("bad.jpg")) throw IllegalStateException("broken image")
                            jpeg
                        },
                    )
                val cache =
                    com.amwolfstein.sistrum.library.metadata
                        .DiskArtworkCache(File(root, "editor-artwork"))
                val viewModel =
                    com.amwolfstein.sistrum.ui.screens
                        .ArtistArtworkEditorViewModel(service, repository, cache)

                viewModel.open("Artist A")
                viewModel.search()
                advanceUntilIdle()
                val first = viewModel.uiState.value
                assertEquals(2, first.results.size)
                assertEquals(
                    "Artist A",
                    first.results
                        .first()
                        .candidate.artistName,
                )
                assertTrue(first.partialFailure)
                assertEquals(
                    "https://example.com/a",
                    first.results
                        .first()
                        .candidate.sourceURL,
                )
                val good = first.results.first { it.candidate.imageURL.endsWith("good.jpg") }
                val bad = first.results.first { it.candidate.imageURL.endsWith("bad.jpg") }

                fun awaitEditor(condition: () -> Boolean) =
                    awaitTestScheduler(
                        testScheduler,
                        timeoutMs = 15_000,
                        message = "Timed out waiting for the artwork editor",
                        condition = condition,
                    )
                viewModel.loadThumbnail(good)
                awaitEditor {
                    viewModel.uiState.value.thumbnails
                        .containsKey(good.candidate.imageURL)
                }
                assertNotNull(viewModel.uiState.value.thumbnails[good.candidate.imageURL])

                val tokenForA = viewModel.beginLocalPick()
                viewModel.open("Artist B")
                advanceUntilIdle()
                assertEquals("Artist B", viewModel.uiState.value.query)
                assertTrue(
                    viewModel.uiState.value.results
                        .isEmpty(),
                )
                // A local read started for editor A must not become B's draft or error.
                viewModel.setLocalDraft(jpeg, tokenForA)
                viewModel.reportFileError(tooLarge = true, token = tokenForA)
                assertNull(viewModel.uiState.value.draft)
                assertNull(viewModel.uiState.value.error)

                viewModel.search()
                advanceUntilIdle()
                val secondGood =
                    viewModel.uiState.value.results
                        .first { it.candidate.imageURL.endsWith("good.jpg") }
                val secondBad =
                    viewModel.uiState.value.results
                        .first { it.candidate.imageURL.endsWith("bad.jpg") }
                viewModel.select(secondBad)
                awaitEditor { viewModel.uiState.value.error != null }
                assertEquals(
                    com.amwolfstein.sistrum.ui.screens.ArtistArtworkEditorError.Download,
                    viewModel.uiState.value.error,
                )
                // The failed download keeps both candidates selectable.
                assertEquals(2, viewModel.uiState.value.results.size)
                viewModel.select(secondGood)
                awaitEditor { viewModel.uiState.value.draft != null || viewModel.uiState.value.error != null }
                assertNotNull(viewModel.uiState.value.draft)
                assertFalse(viewModel.uiState.value.saved)
                assertNull(repository.artistArtwork("artist")!!.manualKey)

                viewModel.save("artist")
                awaitEditor { viewModel.uiState.value.saved || viewModel.uiState.value.error != null }
                assertTrue(viewModel.uiState.value.saved)
                assertNotNull(repository.artistArtwork("artist")!!.manualKey)

                viewModel.setLocalDraft(ByteArray((32 shl 20) + 1))
                assertEquals(
                    com.amwolfstein.sistrum.ui.screens.ArtistArtworkEditorError.TooLarge,
                    viewModel.uiState.value.error,
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun G_24_a_saved_artist_picture_survives_cache_cleanup_until_its_key_is_recorded(): Unit =
        runBlocking {
            val bitmap = android.graphics.Bitmap.createBitmap(80, 80, android.graphics.Bitmap.Config.ARGB_8888)
            val data =
                java.io
                    .ByteArrayOutputStream()
                    .also {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                    }.toByteArray()
            val cache =
                com.amwolfstein.sistrum.library.metadata
                    .DiskArtworkCache(File(root, "artwork"))
            val publication = cache.publish(data)
            // A library scan may run between the cache write and the database commit.
            cache.cleanup { emptySet() }
            assertNotNull(cache.original(publication.key))
            repository.saveManualArtistArtwork("artist", publication.key)
            publication.release()
            assertEquals(publication.key, repository.artistArtwork("artist")!!.key)
        }

    @Test
    fun G_24_a_sync_only_artist_does_not_offer_an_edit_that_cannot_save() {
        val artist =
            com.amwolfstein.sistrum.library.model
                .LibraryArtist(id = "artist", name = "Artist", sortName = "Artist")
        val synced =
            com.amwolfstein.sistrum.ui.screens
                .ArtistDetailsUiState()
        assertFalse(
            com.amwolfstein.sistrum.ui.screens
                .canEditArtistArtwork(synced, "artist"),
        )
        val local = synced.copy(allArtists = listOf(artist))
        assertTrue(
            com.amwolfstein.sistrum.ui.screens
                .canEditArtistArtwork(local, "artist"),
        )
    }

    @Test
    fun G_24_the_opened_artist_is_resolved_from_the_details_selection_not_the_aggregate() {
        val artist =
            com.amwolfstein.sistrum.library.model
                .LibraryArtist(id = "artist", name = "Artist", sortName = "Artist")
        val state =
            com.amwolfstein.sistrum.ui.screens
                .ArtistDetailsUiState(allArtists = listOf(artist))
        assertEquals(
            artist,
            com.amwolfstein.sistrum.ui.screens
                .artistArtworkTarget(state, "artist"),
        )
        assertNull(
            com.amwolfstein.sistrum.ui.screens
                .ArtistDetailsUiState()
                .artist,
        )
    }

    @Test
    fun G_24_artist_artwork_editor_state_reads_the_same_manual_key(): Unit =
        runBlocking {
            repository.saveManualArtistArtwork("artist", "manual-key")
            val record = repository.artistArtwork("artist")!!
            val key = ArtistArtworkKeys.resolve(record)
            assertEquals("manual-key", key)
            assertEquals("Artist", record.name)
        }
}
