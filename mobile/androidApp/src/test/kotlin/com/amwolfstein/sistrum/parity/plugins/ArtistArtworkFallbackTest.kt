package com.amwolfstein.sistrum.parity.plugins

import android.graphics.Bitmap
import android.graphics.Color
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkAutoFetcher
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkCandidate
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkImageDownload
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPlugin
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginService
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginSettings
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginStatus
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkPluginStore
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkProvider
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkProviderPreference
import com.amwolfstein.sistrum.artistartwork.ArtistArtworkQuery
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.Artist
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.ui.screens.LocalDetailSnapshots
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class ArtistArtworkFallbackTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var repository: LocalLibraryRepository
    private lateinit var cache: DiskArtworkCache

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-artist-fallback-${System.nanoTime()}").apply { mkdirs() }
            storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, development = false)
            storage.start()
            repository = LocalLibraryRepository(storage.database)
            cache = DiskArtworkCache(File(root, "artwork"))
            repository.persist(
                TrackImport(
                    track = Track(id = "base", path = "/Music/Base.flac", title = "Base", sortTitle = "Base"),
                    album = Album(id = "base-album", title = "Base", sortTitle = "Base", normalizationKey = "base"),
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

    private fun jpeg(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private suspend fun publish(color: Int): String {
        val publication = cache.publish(jpeg(color))
        try {
            return publication.key
        } finally {
            publication.release()
        }
    }

    private fun cachePath(key: String): String? =
        cache.artworkFile(key, ArtworkSize.Medium)?.absolutePath ?: cache.artworkFile(key)?.absolutePath

    private suspend fun persistTrack(
        repo: LocalLibraryRepository,
        id: String,
        albumId: String,
        artworkKey: String,
        releaseDate: String,
    ) {
        repo.persist(
            TrackImport(
                track =
                    Track(
                        id = id,
                        path = "/Music/$id.flac",
                        title = id,
                        sortTitle = id,
                        albumID = albumId,
                        artworkKey = artworkKey,
                        releaseDate = releaseDate,
                    ),
                album =
                    Album(
                        id = albumId,
                        title = albumId,
                        sortTitle = albumId,
                        normalizationKey = albumId,
                        artworkKey = artworkKey,
                        releaseDate = releaseDate,
                    ),
                artists = listOf(Artist(id = "artist", name = "Artist", normalizationKey = "artist", sortName = "Artist")),
                albumArtists = listOf(Artist(id = "artist", name = "Artist", normalizationKey = "artist", sortName = "Artist")),
                genres = emptyList(),
                composers = emptyList(),
                lyrics = "",
            ),
        )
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
    fun artist_cover_uses_newest_release_then_saved_artwork_wins(): Unit =
        runBlocking {
            var clock = "2026-01-01T00:00:00.000Z"
            val repo = LocalLibraryRepository(storage.database, timestamp = { clock })
            val oldKey = publish(Color.RED)
            val olderKey = publish(Color.YELLOW)
            val newKey = publish(Color.GREEN)
            val manualKey = publish(Color.BLUE)
            persistTrack(repo, "old", "old-album", oldKey, "2019-01-01")
            val updates = MutableStateFlow(LibrarySnapshot())
            var revision = 0L
            val snapshots = LocalDetailSnapshots(repo, cache, updates, kotlinx.coroutines.flow.emptyFlow())
            val initial =
                withTimeout(5_000) {
                    snapshots.state.filterNotNull().first { snapshot -> snapshot.artists.any { it.id == "artist" } }
                }
            assertEquals(cachePath(oldKey), initial.artists.first { it.id == "artist" }.artworkPath)

            // Added later, but an older release: the newest release still supplies the cover.
            clock = "2026-02-01T00:00:00.000Z"
            persistTrack(repo, "older-release", "older-album", olderKey, "2018-01-01")
            updates.value = LibrarySnapshot(revision = ++revision)
            val stillOldRelease =
                withTimeout(5_000) {
                    snapshots.state.filterNotNull().first { snapshot ->
                        snapshot.tracks.any { it.id == "older-release" } && snapshot.artists.any { it.id == "artist" }
                    }
                }
            assertEquals(cachePath(oldKey), stillOldRelease.artists.first { it.id == "artist" }.artworkPath)

            persistTrack(repo, "new", "new-album", newKey, "2024-06-01")
            updates.value = LibrarySnapshot(revision = ++revision)
            val newest =
                withTimeout(5_000) {
                    snapshots.state.filterNotNull().first { snapshot ->
                        snapshot.artists.first { it.id == "artist" }.artworkPath == cachePath(newKey)
                    }
                }
            assertEquals(cachePath(newKey), newest.artists.first { it.id == "artist" }.artworkPath)

            repo.saveManualArtistArtwork("artist", manualKey)
            val saved =
                withTimeout(5_000) {
                    snapshots.state.filterNotNull().first { snapshot ->
                        snapshot.artists.first { it.id == "artist" }.artworkPath == cachePath(manualKey)
                    }
                }
            assertEquals(cachePath(manualKey), saved.artists.first { it.id == "artist" }.artworkPath)
        }

    @Test
    fun automatic_artist_artwork_is_cached_and_replaces_the_newest_track_cover(): Unit =
        runBlocking {
            val trackKey = publish(Color.RED)
            val onlineJpeg = jpeg(Color.GREEN)
            persistTrack(repository, "new", "new-album", trackKey, "2024-06-01")
            repository.saveArtistArtworkAutomaticFetchEnabled(true)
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

                                override suspend fun search(query: ArtistArtworkQuery) =
                                    listOf(
                                        ArtistArtworkCandidate(
                                            artistName = query.artistName.orEmpty(),
                                            externalID = "id",
                                            imageURL = "https://img.example.com/a.jpg",
                                            sourceURL = "https://example.com/a",
                                        ),
                                    )
                            }
                        }

                    override suspend fun install(archive: ByteArray) = "custom"

                    override suspend fun remove(id: String) = Unit
                }
            val settings =
                object : ArtistArtworkPluginSettings {
                    private val providers = mutableListOf(ArtistArtworkProviderPreference("custom", true))

                    override suspend fun automaticFetchEnabled() = true

                    override suspend fun setAutomaticFetchEnabled(enabled: Boolean) = Unit

                    override suspend fun providerPreferences() = providers.toList()

                    override suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>) {
                        this.providers.clear()
                        this.providers += providers
                    }
                }
            val service =
                ArtistArtworkPluginService(
                    store,
                    settings,
                    fakeMusicBrainz(),
                    ArtistArtworkImageDownload { _, _ -> onlineJpeg },
                )
            val fetcher = ArtistArtworkAutoFetcher(repository, service, cache)
            assertEquals(ArtistArtworkPluginService.ArtworkResolution.Registered, fetcher.ensure("artist", "Artist"))
            val record = repository.artistArtwork("artist")!!
            assertNotNull(record.onlineKey)
            assertNotNull(cache.original(record.onlineKey!!))
            assertNotEquals(cachePath(trackKey), cachePath(record.key!!))

            val snapshots =
                LocalDetailSnapshots(
                    repository,
                    cache,
                    MutableStateFlow(LibrarySnapshot()),
                    kotlinx.coroutines.flow.emptyFlow(),
                )
            val snapshot =
                withTimeout(5_000) {
                    snapshots.state.filterNotNull().first { value -> value.artists.any { it.id == "artist" } }
                }
            assertEquals(cachePath(record.key!!), snapshot.artists.first { it.id == "artist" }.artworkPath)
        }
}
