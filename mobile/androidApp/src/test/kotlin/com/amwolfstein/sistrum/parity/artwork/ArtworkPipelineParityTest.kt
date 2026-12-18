package com.amwolfstein.sistrum.parity.artwork

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.amwolfstein.sistrum.artwork.ArtworkPalette
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.ThemeColor
import com.amwolfstein.sistrum.domain.ThemeColors
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.domain.TrackImport
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.artwork.ArtistArtworkKeys
import com.amwolfstein.sistrum.library.artwork.ArtworkPalettePublisher
import com.amwolfstein.sistrum.library.artwork.ArtworkPaletteReader
import com.amwolfstein.sistrum.library.artwork.ArtworkSampling
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.MetadataExtractor
import com.amwolfstein.sistrum.library.metadata.MetadataImporter
import com.amwolfstein.sistrum.library.metadata.ScanFile
import com.amwolfstein.sistrum.library.scan.AccessibleFolder
import com.amwolfstein.sistrum.library.scan.FolderTree
import com.amwolfstein.sistrum.library.scan.ForegroundScanOwner
import com.amwolfstein.sistrum.library.scan.LibraryService
import com.amwolfstein.sistrum.library.scan.LibraryWalk
import com.amwolfstein.sistrum.library.scan.ScanScheduling
import com.amwolfstein.sistrum.library.scan.TreeDirectory
import com.amwolfstein.sistrum.library.scan.TreeEntry
import com.amwolfstein.sistrum.library.scan.TreeListing
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.parity.scan.FakeExtractor
import com.amwolfstein.sistrum.parity.scan.FakeLibraryFiles
import com.amwolfstein.sistrum.parity.scan.TestLibraryClock
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.parity.support.PlaybackStateResetRule
import com.amwolfstein.sistrum.parity.support.awaitConditionWithoutLooper
import com.amwolfstein.sistrum.parity.support.sha256
import com.amwolfstein.sistrum.player.PlaybackArtworkPalette
import com.amwolfstein.sistrum.player.PlaybackItem
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.ui.navigation.LivingArtworkImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkPipelineParityTest {
    @get:Rule val playbackStateReset = PlaybackStateResetRule()
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-artwork-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun D_ART_05_album_cover_is_the_stored_key_only() =
        runBlocking {
            val storage = storage()
            try {
                val db = storage.database.openHelper.writableDatabase
                db.execSQL(
                    "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                        "VALUES ('album-a','Album A','Album A','album-a','', '2026-01-01','2026-01-01')",
                )
                db.execSQL(
                    "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                        "VALUES ('album-b','Album B','Album B','album-b','album-cover', '2026-01-01','2026-01-01')",
                )
                db.execSQL(
                    "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                        "VALUES ('album-c','Album C','Album C','album-c','', '2026-01-01','2026-01-01')",
                )
                for ((id, disc, track, artwork) in listOf(
                    Quad("late", 2, 9, "cover-late"),
                    Quad("first", 1, 1, "cover-first"),
                    Quad("second", 1, 2, "cover-second"),
                    Quad("third", 1, 3, ""),
                )) {
                    db.execSQL(
                        "INSERT INTO tracks (id,path,title,sort_title,album_id,disc_number,track_number,artwork_key,mtime,created_at,updated_at) " +
                            "VALUES ('$id','/Music/$id.mp3','$id','$id','album-a',$disc,$track,'$artwork',0,'2026-01-01','2026-01-01')",
                    )
                }
                val repository = LocalLibraryRepository(storage.database)

                // The pinned desktop returns albums.artwork_key directly. An empty
                // album key draws the placeholder even when a track has artwork.
                assertNull(repository.albumArtworkKey("album-a"))
                assertEquals("album-cover", repository.albumArtworkKey("album-b"))
                assertNull(repository.albumArtworkKey("album-missing"))

                // Track rows still keep their own key, and the stored album key is
                // never replaced by the first track's artwork.
                val rows = repository.tracks(null).associateBy { it.track.id }
                assertEquals("cover-first", rows["first"]?.track?.artworkKey)
                assertEquals("", rows["first"]?.album?.artworkKey)

                // Persist keeps the desktop assignment rule: artwork written with a
                // track also writes the album key; a later blank track inherits it.
                fun import(
                    albumID: String,
                    albumKey: String,
                    trackArtwork: String,
                    path: String,
                ) = TrackImport(
                    track =
                        Track(
                            id = path,
                            path = path,
                            title = "T",
                            albumID = albumID,
                            artworkKey = trackArtwork,
                        ),
                    album =
                        Album(
                            id = albumID,
                            title = "Album",
                            normalizationKey = albumID,
                            artworkKey = albumKey,
                        ),
                    artists = emptyList(),
                    albumArtists = emptyList(),
                    genres = emptyList(),
                    composers = emptyList(),
                    lyrics = "",
                )
                repository.persist(import("album-c", "cover-new", "cover-new", "/Music/new.mp3"))
                assertEquals("cover-new", repository.albumArtworkKey("album-c"))
                repository.persist(import("album-c", "", "", "/Music/inherit.mp3"))
                assertEquals("cover-new", repository.albumArtworkKey("album-c"))
                repository.persist(import("album-a", "", "", "/Music/blank.mp3"))
                assertNull("a blank stored album key stays blank", repository.albumArtworkKey("album-a"))
            } finally {
                storage.close()
            }
        }

    @Test
    fun D_ART_05_album_revisions_follow_the_stored_key_only() =
        runBlocking {
            val storage = storage()
            try {
                val db = storage.database.openHelper.writableDatabase

                fun insertTrack(
                    id: String,
                    path: String,
                    album: String,
                    disc: Int,
                    track: Int,
                    artwork: String,
                ) {
                    db.execSQL(
                        "INSERT INTO tracks (id,path,title,sort_title,album_id,disc_number,track_number,artwork_key,mtime,created_at,updated_at) " +
                            "VALUES ('$id','$path','$id','$id','$album',$disc,$track,'$artwork',0,'2026-01-01','2026-01-01')",
                    )
                }
                db.execSQL(
                    "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                        "VALUES ('album-a','Album A','Album A','album-a','', '2026-01-01','2026-01-01')",
                )
                db.execSQL(
                    "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                        "VALUES ('album-b','Album B','Album B','album-b','album-cover', '2026-01-01','2026-01-01')",
                )
                db.execSQL(
                    "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                        "VALUES ('album-c','Album C','Album C','album-c','folder-cover', '2026-01-01','2026-01-01')",
                )
                insertTrack("first", "/Music/first.mp3", "album-a", 1, 1, "cover-first")
                insertTrack("second", "/Music/second.mp3", "album-a", 1, 2, "cover-second")
                insertTrack("third", "/Music/third.mp3", "album-a", 1, 3, "")
                insertTrack("folder-track", "/Folder/folder-track.mp3", "album-c", 1, 1, "other-track-cover")
                db.execSQL(
                    "INSERT INTO watched_folders (id,path,bookmark_data,created_at) " +
                        "VALUES ('folder','/Folder',x'00','2026-01-01')",
                )
                val repository = LocalLibraryRepository(storage.database)

                // Removing an earlier artwork track cannot change a blank stored
                // album key, so it must not publish an album revision.
                assertNull(repository.albumArtworkKey("album-a"))
                val beforeReconcile = repository.artworkRevisions.snapshot()
                val deleted =
                    repository.reconcile(
                        "/Music",
                        found = setOf("/Music/second.mp3", "/Music/third.mp3"),
                    )
                assertEquals(setOf("first"), deleted)
                assertNull(repository.albumArtworkKey("album-a"))
                assertEquals(emptySet<String>(), repository.artworkRevisions.changedSince(beforeReconcile))

                // Removing a folder removes an album whose stored key was visible,
                // so that deletion publishes.
                val beforeRemove = repository.artworkRevisions.snapshot()
                repository.removeFolder(WatchedFolder("folder", "/Folder"))
                assertNull(repository.albumArtworkKey("album-c"))
                assertEquals(setOf("album-c"), repository.artworkRevisions.changedSince(beforeRemove))
                assertEquals(0L, repository.artworkRevisions.revision("album-b"))

                // A persisted stored-key change publishes; repeating it does not.
                fun import(artwork: String) =
                    TrackImport(
                        track =
                            Track(
                                id = "t",
                                path = "/Music/t.mp3",
                                title = "T",
                                albumID = "album-a",
                                artworkKey = artwork,
                            ),
                        album = Album(id = "album-a", title = "Album A", artworkKey = artwork),
                        artists = emptyList(),
                        albumArtists = emptyList(),
                        genres = emptyList(),
                        composers = emptyList(),
                        lyrics = "",
                    )
                val beforePersist = repository.artworkRevisions.snapshot()
                repository.persist(import("cover-new"))
                assertEquals("cover-new", repository.albumArtworkKey("album-a"))
                assertEquals(setOf("album-a"), repository.artworkRevisions.changedSince(beforePersist))
                val stable = repository.artworkRevisions.snapshot()
                repository.persist(import("cover-new"))
                assertEquals(emptySet<String>(), repository.artworkRevisions.changedSince(stable))
                assertEquals(0L, repository.artworkRevisions.revision("album-b"))
            } finally {
                storage.close()
            }
        }

    @Test
    fun D_ART_05_relationship_rebuild_publishes_stored_cover_changes() =
        runBlocking {
            val storage = storage()
            try {
                val db = storage.database.openHelper.writableDatabase
                db.execSQL(
                    "INSERT INTO albums (id,title,sort_title,normalization_key,artwork_key,created_at,updated_at) " +
                        "VALUES ('album-old','Album','Album','album|old','cover-old','2026-01-01','2026-01-01')",
                )
                for (id in listOf("one", "two")) {
                    db.execSQL(
                        "INSERT INTO tracks (id,path,title,sort_title,album_id,raw_album_artist_names,artwork_key,mtime,created_at,updated_at) " +
                            "VALUES ('$id','/Music/$id.mp3','$id','$id','album-old','A|B','',0,'2026-01-01','2026-01-01')",
                    )
                }
                val repository = LocalLibraryRepository(storage.database)
                assertEquals("cover-old", repository.albumArtworkKey("album-old"))
                val before = repository.artworkRevisions.snapshot()
                repository.saveSettings(repository.settings().copy(albumArtists = listOf("|")))

                // The old album disappears after the tracks move to the split album.
                assertNull(repository.albumArtworkKey("album-old"))
                assertTrue("the removed old album is invalidated", repository.artworkRevisions.revision("album-old") > 0)
                assertTrue("the moved album is invalidated", repository.artworkRevisions.changedSince(before).size >= 2)
            } finally {
                storage.close()
            }
        }

    @Test
    fun D_ART_07_extraction_samples_64_and_24_pixels_and_clusters_three_colors() =
        runBlocking {
            val source = stripedPng(1000, 500)
            val sample64 = requireNotNull(ArtworkSampling.sample(source, 64))
            val sample24 = requireNotNull(ArtworkSampling.sample(source, 24))
            assertEquals(64, sample64.width)
            assertEquals(32, sample64.height)
            assertEquals(24, sample24.width)
            assertEquals(12, sample24.height)
            assertTrue(sample64.pixels.isNotEmpty())
            assertTrue(sample24.pixels.isNotEmpty())

            val centers = ArtworkPalette.kMeans(sample64.pixels, requested = 3, iterations = 10)
            assertEquals(3, centers.size)
            assertEquals(centers, ArtworkPalette.kMeans(sample64.pixels, requested = 3, iterations = 10))

            val directory = File(root, "sample")
            val cache = DiskArtworkCache(directory)
            val key = cache.save(source)
            val reader = ArtworkPaletteReader(directory)
            val colors = requireNotNull(reader.palette(key))
            for (hex in listOf(colors.vibrant, colors.muted, colors.dominant, colors.backdrop)) {
                assertTrue(hex, hex.matches(Regex("#[0-9A-F]{6}")))
            }
        }

    @Test
    fun D_ART_07_translucent_artwork_uses_premultiplied_srgb_bytes() =
        runBlocking {
            // alpha 126/127 skipped, alpha 128 red -> #800000, then the rounded
            // premultiplied neighbours and fully opaque values are kept.
            val sampled = requireNotNull(ArtworkSampling.sample(translucentStripPng(), 64))
            assertEquals(
                listOf(
                    ArtworkPalette.RGB(128, 0, 0),
                    ArtworkPalette.RGB(129, 0, 0),
                    ArtworkPalette.RGB(255, 0, 0),
                    ArtworkPalette.RGB(0, 64, 0),
                    ArtworkPalette.RGB(0, 0, 64),
                ),
                sampled.pixels,
            )

            val directory = File(root, "translucent")
            val cache = DiskArtworkCache(directory)
            val key = cache.save(translucentSolidPng(100, 100, red = 255, alpha = 128))
            val colors = requireNotNull(ArtworkPaletteReader(directory).palette(key))
            assertEquals("#800000", colors.vibrant)
            assertEquals("#800000", colors.muted)
            assertEquals("#800000", colors.dominant)
            assertEquals("#800000", colors.backdrop)
        }

    @Test
    fun D_ART_12_every_theme_color_derives_a_readable_foreground() {
        val colors =
            listOf(
                ThemeColors.fallback.vibrant,
                ThemeColors.fallback.muted,
                ThemeColors.fallback.dominant,
                ThemeColors.fallback.backdrop,
                "#EA580C",
                "#2563EB",
                "#FEF3C7",
                "#FFFFFF",
                "#18181B",
                "#000000",
            )
        for (hex in colors) {
            val color = requireNotNull(ThemeColor.parse(hex))
            assertNotEquals(hex, color.foreground)
            assertTrue(color.foreground == "#FFFFFF" || color.foreground == "#18181B")
        }
        assertEquals("#FFFFFF", ThemeColor.parse("#E11D48")?.foreground)
        assertEquals("#18181B", ThemeColor.parse("#FEF3C7")?.foreground)
        assertEquals("#FFFFFF", ThemeColor.parse("#000000")?.foreground)
        assertEquals("#18181B", ThemeColor.parse("#FFFFFF")?.foreground)
    }

    @Test
    fun D_ART_11_missing_and_corrupt_artwork_use_the_default_palette() =
        runBlocking {
            val directory = File(root, "defaults").apply { mkdirs() }
            val reader = ArtworkPaletteReader(directory)
            val missing = "a".repeat(64) + ".png"
            assertNull(reader.palette(missing))
            assertEquals(ThemeColors.fallback, reader.themeOrDefault(missing))

            val corrupt = "b".repeat(64) + ".png"
            File(directory, corrupt).writeBytes(
                byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a),
            )
            var threw = false
            try {
                reader.palette(corrupt)
            } catch (_: IOException) {
                threw = true
            }
            assertTrue("a corrupt nonempty original fails extraction", threw)
            assertEquals(ThemeColors.fallback, reader.themeOrDefault(corrupt))
        }

    @Test
    fun D_ART_13_palette_reader_rechecks_the_original_and_falls_back_safely() =
        runBlocking {
            val directory = File(root, "local")
            val cache = DiskArtworkCache(directory)
            val source = solidPng(100, 100, Color(220, 10, 30))
            val key = cache.save(source)
            val reader = ArtworkPaletteReader(directory)

            val colors = requireNotNull(reader.palette(key))
            assertEquals("#DC0A1E", colors.vibrant)
            assertEquals("#DC0A1E", colors.muted)
            assertEquals("#DC0A1E", colors.dominant)
            assertEquals("#DC0A1E", colors.backdrop)
            assertEquals(colors, reader.themeOrDefault(key))

            // The pinned reader checks existence and size every time: deleting the
            // cached original invalidates the entry on the same reader.
            assertTrue("the cached original can be removed", File(directory, key).delete())
            assertNull("the stale palette is not served after cleanup", reader.palette(key))
            assertEquals(ThemeColors.fallback, reader.themeOrDefault(key))

            // Recreating the bytes repopulates the cache; a corrupt nonempty file
            // must not keep the old colors and must not escape themeOrDefault.
            File(directory, key).writeBytes(source)
            assertEquals(colors, reader.palette(key))
            File(directory, key).writeBytes(source.copyOf(24))
            var threw = false
            try {
                reader.palette(key)
            } catch (_: IOException) {
                threw = true
            }
            assertTrue("a truncated original fails extraction", threw)
            assertEquals(ThemeColors.fallback, reader.themeOrDefault(key))
            assertNull(reader.palette("../" + key))
        }

    @Test
    fun D_ART_13_playback_reuses_the_stamp_keyed_file_palette_cache() =
        runBlocking {
            val directory = File(root, "playback-file-cache").apply { mkdirs() }
            val red = File(directory, "red.png").apply { writeBytes(solidPng(80, 80, Color(220, 10, 30))) }
            val green = File(directory, "green.png").apply { writeBytes(solidPng(80, 80, Color(10, 200, 30))) }
            val redHash = sha256(red.readBytes())
            val greenHash = sha256(green.readBytes())
            val samples = ConcurrentHashMap<String, Int>()
            val reader =
                ArtworkPaletteReader(directory, Dispatchers.IO) { data, size ->
                    samples.merge("${sha256(data)}:$size", 1, Int::plus)
                    ArtworkSampling.sample(data, size)
                }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val publisher = ArtworkPalettePublisher(reader, scope) { reader.paletteForFile(it) }
            val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
            val binding = PlaybackArtworkPalette(state, publisher, scope)

            fun item(
                id: String,
                path: String,
            ) = PlaybackItem(
                trackId = id,
                title = id,
                artist = "Artist",
                audioPath = "/music/$id.mp3",
                artworkPath = path,
            )
            try {
                state.value = PlaybackState.Playing(item("red", red.absolutePath), 0, 1_000)
                val firstRed =
                    withTimeout(5_000) {
                        publisher.snapshot.first { it.artworkKey == "file:${red.absolutePath}" && it.palette != null }
                    }
                assertEquals("#DC0A1E", firstRed.colors.vibrant)

                state.value = PlaybackState.Paused(item("green", green.absolutePath), 0, 1_000)
                val greenSnapshot =
                    withTimeout(5_000) {
                        publisher.snapshot.first { it.artworkKey == "file:${green.absolutePath}" && it.palette != null }
                    }
                assertEquals("#0AC81E", greenSnapshot.colors.vibrant)

                // Returning to A must reuse the cached palette: the production
                // binding never decodes a second time for an unchanged file.
                state.value = PlaybackState.Playing(item("red", red.absolutePath), 0, 1_000)
                val secondRed =
                    withTimeout(5_000) {
                        publisher.snapshot.first { it.artworkKey == "file:${red.absolutePath}" && it.palette != null }
                    }
                assertEquals("#DC0A1E", secondRed.colors.vibrant)

                assertEquals(1, samples["$redHash:64"])
                assertEquals(1, samples["$redHash:24"])
                assertEquals(1, samples["$greenHash:64"])
                assertEquals(1, samples["$greenHash:24"])
                assertEquals(4, samples.values.sum())
            } finally {
                binding.close()
                scope.cancel()
            }
        }

    @Test
    fun D_ART_13_file_palette_cache_invalidates_missing_changed_and_corrupt_files() =
        runBlocking {
            val directory = File(root, "playback-file-invalidation").apply { mkdirs() }
            val redBytes = solidPng(80, 80, Color(220, 10, 30))
            val greenBytes = solidPng(80, 80, Color(10, 200, 30))
            val file = File(directory, "cover.png").apply { writeBytes(redBytes) }
            var decodes = 0
            val reader =
                ArtworkPaletteReader(directory, Dispatchers.IO) { data, size ->
                    decodes++
                    ArtworkSampling.sample(data, size)
                }

            assertEquals("#DC0A1E", requireNotNull(reader.paletteForFile(file)).vibrant)
            val firstDecodes = decodes
            assertEquals("#DC0A1E", requireNotNull(reader.paletteForFile(file)).vibrant)
            assertEquals("an unchanged file is served from the path cache", firstDecodes, decodes)

            // Same dimensions, different pixels and an explicitly changed stamp.
            val stamp = file.lastModified()
            file.writeBytes(greenBytes)
            assertTrue("the test changes the file stamp", file.setLastModified(stamp + 2_000))
            assertEquals("#0AC81E", requireNotNull(reader.paletteForFile(file)).vibrant)

            assertTrue(file.delete())
            assertNull("a missing file invalidates the cached palette", reader.paletteForFile(file))

            file.writeBytes(redBytes.copyOf(24))
            assertNull("corrupt data returns the default instead of throwing", reader.paletteForFile(file))
        }

    @Test
    fun D_ART_14_palette_changes_publish_one_snapshot_to_every_surface() =
        runBlocking {
            val directory = File(root, "publisher")
            val cache = DiskArtworkCache(directory)
            val redKey = cache.save(solidPng(80, 80, Color(220, 10, 30)))
            val greenKey = cache.save(solidPng(80, 80, Color(10, 200, 30)))
            val reader = ArtworkPaletteReader(directory)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val publisher = ArtworkPalettePublisher(reader, scope)
                val firstSurface =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        publisher.snapshot.first { it.artworkKey == greenKey && it.palette != null }
                    }
                val secondSurface =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        publisher.snapshot.first { it.artworkKey == greenKey && it.palette != null }
                    }

                publisher.select(redKey)
                publisher.awaitIdle()
                assertEquals(redKey, publisher.snapshot.value.artworkKey)
                assertEquals("#DC0A1E", publisher.snapshot.value.colors.vibrant)

                publisher.select(greenKey)
                publisher.awaitIdle()
                val first = firstSurface.await()
                val second = secondSurface.await()
                assertEquals("both surfaces receive the same snapshot", first, second)
                assertEquals(greenKey, first.artworkKey)
                assertEquals("#0AC81E", first.colors.vibrant)

                // A late extraction for replaced artwork is discarded.
                publisher.deliver(redKey, ThemeColors("#FFFFFF", "#FFFFFF", "#FFFFFF", "#FFFFFF"))
                assertEquals(greenKey, publisher.snapshot.value.artworkKey)
                assertEquals("#0AC81E", publisher.snapshot.value.colors.vibrant)

                publisher.select("")
                assertEquals(ThemeColors.fallback, publisher.snapshot.value.colors)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun D_ART_14_playback_snapshot_selects_the_current_artwork_in_production() =
        runBlocking {
            val directory = File(root, "playback-palette").apply { mkdirs() }
            val red = File(directory, "red.png").apply { writeBytes(solidPng(80, 80, Color(220, 10, 30))) }
            val green = File(directory, "green.png").apply { writeBytes(solidPng(80, 80, Color(10, 200, 30))) }
            val reader = ArtworkPaletteReader(directory)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val publisher = ArtworkPalettePublisher(reader, scope) { reader.paletteForFile(it) }
            val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
            val binding = PlaybackArtworkPalette(state, publisher, scope)

            fun item(
                id: String,
                path: String,
            ) = PlaybackItem(
                trackId = id,
                title = id,
                artist = "Artist",
                audioPath = "/music/$id.mp3",
                artworkPath = path,
            )
            try {
                state.value = PlaybackState.Playing(item("red", red.absolutePath), 0, 1_000)
                val redSnapshot =
                    withTimeout(5_000) {
                        publisher.snapshot.first { it.artworkKey == "file:${red.absolutePath}" && it.palette != null }
                    }
                assertEquals("#DC0A1E", redSnapshot.colors.vibrant)

                state.value = PlaybackState.Paused(item("green", green.absolutePath), 0, 1_000)
                val greenSnapshot =
                    withTimeout(5_000) {
                        publisher.snapshot.first { it.artworkKey == "file:${green.absolutePath}" && it.palette != null }
                    }
                assertEquals("#0AC81E", greenSnapshot.colors.vibrant)

                state.value = PlaybackState.Idle
                val idle =
                    withTimeout(5_000) {
                        publisher.snapshot.first { it.artworkKey.isEmpty() && it.palette == null }
                    }
                assertEquals(ThemeColors.fallback, idle.colors)
            } finally {
                binding.close()
                scope.cancel()
            }
        }

    @Test
    fun D_ART_14_bridge_close_clears_the_app_scoped_palette() =
        runBlocking {
            val directory = File(root, "playback-teardown").apply { mkdirs() }
            val red = File(directory, "red.png").apply { writeBytes(solidPng(80, 80, Color(220, 10, 30))) }
            val reader = ArtworkPaletteReader(directory)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val publisher = ArtworkPalettePublisher(reader, scope) { reader.paletteForFile(it) }
            val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
            val binding = PlaybackArtworkPalette(state, publisher, scope)
            try {
                state.value =
                    PlaybackState.Playing(
                        PlaybackItem(
                            trackId = "red",
                            title = "red",
                            artist = "Artist",
                            audioPath = "/music/red.mp3",
                            artworkPath = red.absolutePath,
                        ),
                        0,
                        1_000,
                    )
                withTimeout(5_000) {
                    publisher.snapshot.first { it.artworkKey == "file:${red.absolutePath}" && it.palette != null }
                }

                // The service publishes Idle after closing the bridge on the real
                // teardown path. Closing must itself clear the app-scoped palette.
                binding.close()
                val cleared =
                    withTimeout(5_000) {
                        publisher.snapshot.first { it.artworkKey.isEmpty() && it.palette == null }
                    }
                assertEquals(ThemeColors.fallback, cleared.colors)
            } finally {
                state.value = PlaybackState.Idle
                scope.cancel()
            }
        }

    @Test
    @Config(application = StartupGateApplication::class)
    fun D_ART_14_playback_service_destruction_clears_the_published_palette() {
        val app = RuntimeEnvironment.getApplication() as StartupGateApplication
        app.releaseStartup()
        runBlocking {
            withTimeout(15_000) {
                app.bootstrap.status.first { it is BootstrapStatus.Ready }
            }
        }
        val runtime = app.libraryRuntime
        val artwork =
            File(runtime.artworkDirectory, "teardown-cover.png").apply {
                parentFile?.mkdirs()
                writeBytes(solidPng(80, 80, Color(220, 10, 30)))
            }
        var destroyed = false
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            PlaybackService.state.value =
                PlaybackState.Playing(
                    PlaybackItem(
                        trackId = "teardown",
                        title = "teardown",
                        artist = "Artist",
                        audioPath = "/music/teardown.mp3",
                        artworkPath = artwork.absolutePath,
                    ),
                    0,
                    1_000,
                )
            awaitCondition {
                runtime.palettePublisher.snapshot.value.artworkKey == "file:${artwork.absolutePath}" &&
                    runtime.palettePublisher.snapshot.value.palette != null
            }

            controller.destroy()
            destroyed = true
            awaitCondition {
                runtime.palettePublisher.snapshot.value.artworkKey
                    .isEmpty() &&
                    runtime.palettePublisher.snapshot.value.palette == null
            }
            assertEquals(
                ThemeColors.fallback,
                runtime.palettePublisher.snapshot.value.colors,
            )
        } finally {
            PlaybackService.state.value = PlaybackState.Idle
            if (!destroyed) controller.destroy()
        }
    }

    private fun awaitCondition(
        timeoutMs: Long = 15_000,
        condition: () -> Boolean,
    ) = awaitConditionWithoutLooper(timeoutMs = timeoutMs, message = "condition did not become true", condition = condition)

    @Test
    fun D_ART_17_living_artwork_is_ui_only_and_never_rewrites_stored_pixels() =
        runBlocking {
            val directory = File(root, "living")
            val cache = DiskArtworkCache(directory)
            val key = cache.save(stripedPng(120, 60))
            val original = requireNotNull(cache.original(key))
            val beforeFiles = directory.listFiles().orEmpty().associate { it.name to sha256(it.readBytes()) }
            val reader = ArtworkPaletteReader(directory)
            val beforeColors = requireNotNull(reader.palette(key))

            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val rgba = ByteArray(pixels.size * 4)
            pixels.forEachIndexed { index, pixel ->
                rgba[index * 4] = (pixel shr 16 and 0xFF).toByte()
                rgba[index * 4 + 1] = (pixel shr 8 and 0xFF).toByte()
                rgba[index * 4 + 2] = (pixel and 0xFF).toByte()
                rgba[index * 4 + 3] = (pixel ushr 24 and 0xFF).toByte()
            }
            val alphas = rgba.copyOf().filterIndexed { index, _ -> index % 4 == 3 }
            LivingArtworkImage.filter(rgba, bitmap.width, bitmap.height)
            assertArrayEquals(
                "the living-artwork filter leaves alpha untouched",
                alphas.toByteArray(),
                rgba.filterIndexed { index, _ -> index % 4 == 3 }.toByteArray(),
            )
            bitmap.recycle()

            assertArrayEquals("stored original bytes are untouched", original, cache.original(key))
            val afterFiles = directory.listFiles().orEmpty().associate { it.name to sha256(it.readBytes()) }
            assertEquals("no cached file or hash changed", beforeFiles, afterFiles)
            assertEquals(beforeColors, requireNotNull(ArtworkPaletteReader(directory).palette(key)))
        }

    @Test
    fun artist_artwork_storage_prefers_manual_then_local_then_online() =
        runBlocking {
            assertEquals("manual", ArtistArtworkKeys.resolve("manual", "local", "online"))
            assertEquals("local", ArtistArtworkKeys.resolve("", "local", "online"))
            assertEquals("online", ArtistArtworkKeys.resolve(null, " ", "online"))
            assertNull(ArtistArtworkKeys.resolve(null, "", null))

            val storage = storage()
            try {
                val db = storage.database.openHelper.writableDatabase
                db.execSQL(
                    "INSERT INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) " +
                        "VALUES ('artist','Artist','Artist','artist','2026-01-01','2026-01-01')",
                )
                val repository = LocalLibraryRepository(storage.database)
                assertNull(repository.artistArtwork("artist")?.key)

                repository.saveOnlineArtistArtwork("artist", "online-key")
                assertEquals("online-key", repository.artistArtwork("artist")?.key)

                db.execSQL("UPDATE artists SET artwork_key_local='local-key' WHERE id='artist'")
                assertEquals("local-key", repository.artistArtwork("artist")?.key)

                repository.saveManualArtistArtwork("artist", "manual-key")
                assertEquals("manual-key", repository.artistArtwork("artist")?.key)
            } finally {
                storage.close()
            }
        }

    @Test
    fun G_06_local_artwork_extraction_cache_thumbnails_and_artist_artwork() =
        runBlocking {
            val directory = File(root, "g06")
            val cache = DiskArtworkCache(directory)
            val picture = solidPng(1000, 500, Color(40, 160, 220))

            // Embedded artwork goes through the real importer and cache.
            val importer =
                MetadataImporter(
                    artwork = cache,
                    extractor =
                        object : MetadataExtractor {
                            override suspend fun extract(file: ScanFile) =
                                MetadataRead(
                                    track = Track(path = file.path, title = "Song"),
                                    album = Album(title = "Album"),
                                    artwork = picture,
                                )
                        },
                )
            val imported = importer.read(ScanFile("/Music/song.flac", 1, 1))
            val key = imported.track.artworkKey
            assertTrue("embedded artwork is cached", key.isNotEmpty())
            assertEquals(key, imported.album.artworkKey)
            assertArrayEquals("the cache keeps the exact source bytes", picture, cache.original(key))

            // Thumbnails are the desktop 64 px and 640 px variants.
            val small = requireNotNull(cache.artwork(key, com.amwolfstein.sistrum.domain.ArtworkSize.Small))
            val medium = requireNotNull(cache.artwork(key, com.amwolfstein.sistrum.domain.ArtworkSize.Medium))
            assertEquals(64, maxSide(small))
            assertEquals(640, maxSide(medium))

            // A folder artist sidecar is found by the real directory walker.
            val folder = AccessibleFolder("music", "/Music", ByteArray(0))
            val tree =
                object : FolderTree {
                    override suspend fun list(directory: TreeDirectory): TreeListing =
                        if (directory.path == "/Music") {
                            TreeListing(
                                listOf(
                                    TreeEntry(
                                        "artist.jpg",
                                        "/Music/artist.jpg",
                                        "artist",
                                        directory = false,
                                        size = picture.size.toLong(),
                                        mtime = 1,
                                    ),
                                    TreeEntry("song.flac", "/Music/song.flac", "song", directory = false, size = 10, mtime = 1),
                                ),
                            )
                        } else {
                            TreeListing(emptyList())
                        }
                }
            val scan = LibraryWalk.scan(folder, tree)
            assertEquals(listOf("/Music"), scan.imageDirectories)
            assertEquals(listOf("/Music/song.flac"), scan.files.map { it.path })

            // The sidecar bytes use the fetched-artist cache rules and resolve as artist artwork.
            assertTrue(cache.registerArtistArtwork(picture))
            assertEquals(ArtistArtworkKeys.resolve(null, key, null), key)
            assertEquals(ArtistArtworkKeys.resolve("manual", key, "online"), "manual")
        }

    @Test
    fun G_06_scan_persists_sidecar_artist_artwork() =
        runBlocking {
            val storage = storage()
            val directory = File(root, "g06-scan")
            val cache = DiskArtworkCache(directory)
            val picture = solidPng(200, 100, Color(40, 160, 220))
            val files = FakeLibraryFiles()
            files.set(
                "/Music",
                listOf(ScanFile("/Music/song.flac", 10, 1)),
                images = listOf("/Music"),
            )
            files.artistImages["/Music"] = picture
            val extractor = FakeExtractor()
            extractor.rawArtists["/Music/song.flac"] = "Music"
            extractor.rawAlbumArtists["/Music/song.flac"] = "Music"
            extractor.albumTitles["/Music/song.flac"] = "Album"
            val repository = LocalLibraryRepository(storage.database)
            val scan =
                LibraryService(
                    repository = repository,
                    files = files,
                    extractor = extractor,
                    artwork = cache,
                    clock = TestLibraryClock(),
                    scheduling = ScanScheduling.None,
                    foregroundOwner = ForegroundScanOwner.Direct,
                )
            try {
                scan.start()
                scan.addFolder("/Music")
                scan.waitForSync()

                val db = storage.database.openHelper.writableDatabase
                val artistID =
                    db.query("SELECT id FROM artists WHERE name = 'Music'").use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }
                assertNotNull("the scan created the album artist", artistID)
                val artwork = repository.artistArtwork(requireNotNull(artistID))
                assertNotNull("the scan saved sidecar artwork on the artist", artwork)
                val key = requireNotNull(artwork?.key)
                assertArrayEquals("sidecar bytes are cached unchanged", picture, cache.original(key))
                assertTrue("the cached sidecar stays active", repository.artworkKeys().contains(key))
                assertEquals(setOf("/Music"), files.scans.keys)
            } finally {
                scan.shutdown()
                storage.close()
            }
        }

    private fun maxSide(bytes: ByteArray): Int {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return maxOf(bounds.outWidth, bounds.outHeight)
    }

    private fun storage(): SistrumStorage =
        SistrumStorage(
            context = RuntimeEnvironment.getApplication(),
            filesDir = root,
            development = false,
            ioDispatcher = Dispatchers.IO,
        ).also { runBlocking { it.start() } }

    private data class Quad(
        val id: String,
        val disc: Int,
        val track: Int,
        val artwork: String,
    )

    private fun solidPng(
        width: Int,
        height: Int,
        color: Color,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.color = color
        graphics.fillRect(0, 0, width, height)
        graphics.dispose()
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "png", out)
            out.toByteArray()
        }
    }

    private fun stripedPng(
        width: Int,
        height: Int,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        val colors = listOf(Color(190, 35, 55), Color(56, 94, 112), Color(250, 210, 40), Color(30, 30, 30))
        for (index in colors.indices) {
            graphics.color = colors[index]
            graphics.fillRect(width * index / colors.size, 0, width / colors.size, height)
        }
        graphics.dispose()
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "png", out)
            out.toByteArray()
        }
    }

    private fun translucentSolidPng(
        size: Int,
        alpha: Int,
    ): ByteArray = translucentSolidPng(size, size, red = 255, alpha = alpha)

    private fun translucentSolidPng(
        width: Int,
        height: Int,
        red: Int,
        alpha: Int,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val pixel = (alpha shl 24) or (red shl 16)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, pixel)
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "png", out)
            out.toByteArray()
        }
    }

    private fun translucentStripPng(): ByteArray {
        val pixels =
            intArrayOf(
                (126 shl 24) or (255 shl 16),
                (127 shl 24) or (255 shl 16),
                (128 shl 24) or (255 shl 16),
                (129 shl 24) or (255 shl 16),
                (255 shl 24) or (255 shl 16),
                (128 shl 24) or (128 shl 8),
                (128 shl 24) or 128,
                (0 shl 24) or (255 shl 16),
            )
        val image = BufferedImage(pixels.size, 1, BufferedImage.TYPE_INT_ARGB)
        for ((x, pixel) in pixels.withIndex()) image.setRGB(x, 0, pixel)
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "png", out)
            out.toByteArray()
        }
    }
}
