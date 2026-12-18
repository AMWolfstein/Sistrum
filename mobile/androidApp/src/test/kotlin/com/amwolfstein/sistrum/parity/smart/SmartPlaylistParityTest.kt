package com.amwolfstein.sistrum.parity.smart

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.playlists.FilePlaylistFiles
import com.amwolfstein.sistrum.library.playlists.LocalPlaylistRepository
import com.amwolfstein.sistrum.library.playlists.Playlist
import com.amwolfstein.sistrum.library.playlists.PlaylistArtworkStore
import com.amwolfstein.sistrum.library.playlists.PlaylistError
import com.amwolfstein.sistrum.library.playlists.PlaylistException
import com.amwolfstein.sistrum.library.playlists.PlaylistService
import com.amwolfstein.sistrum.library.playlists.SmartPlaylistDraft
import com.amwolfstein.sistrum.library.playlists.SmartPlaylistNumberInput
import com.amwolfstein.sistrum.library.playlists.SmartPlaylistSql
import com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryTimestamp
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.mood.MoodRadioBatchSize
import com.amwolfstein.sistrum.mood.MoodRadioCandidateLimit
import com.amwolfstein.sistrum.mood.MoodRadioTrack
import com.amwolfstein.sistrum.mood.selectMoodRadioCandidates
import com.amwolfstein.sistrum.parity.support.TestReference
import com.amwolfstein.sistrum.parity.support.repoRoot
import com.amwolfstein.sistrum.smart.MoodDensityGrid
import com.amwolfstein.sistrum.smart.MoodPlaylistSelection
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartPlaylistError
import com.amwolfstein.sistrum.smart.SmartPlaylistException
import com.amwolfstein.sistrum.smart.SmartPlaylistJson
import com.amwolfstein.sistrum.smart.SmartPlaylistLimit
import com.amwolfstein.sistrum.smart.SmartPlaylistOrder
import com.amwolfstein.sistrum.smart.SmartRule
import com.amwolfstein.sistrum.smart.SmartRuleField
import com.amwolfstein.sistrum.smart.SmartRuleGroup
import com.amwolfstein.sistrum.smart.SmartRuleMatch
import com.amwolfstein.sistrum.smart.SmartRuleOperator
import com.amwolfstein.sistrum.smart.SmartRuleValue
import com.amwolfstein.sistrum.ui.screens.moodSelectionFromPoints
import com.amwolfstein.sistrum.ui.screens.moodSelectionMoved
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class SmartPlaylistParityTest {
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var repository: LocalPlaylistRepository
    private lateinit var service: PlaylistService
    private lateinit var analysis: LocalAnalysisRepository

    @Before
    fun setUp() =
        runBlocking {
            root = File(System.getProperty("java.io.tmpdir"), "sistrum-smart-${System.nanoTime()}").apply { mkdirs() }
            storage =
                SistrumStorage(
                    RuntimeEnvironment.getApplication(),
                    root,
                    development = false,
                    ioDispatcher = Dispatchers.IO,
                )
            storage.start()
            library = LocalLibraryRepository(storage.database)
            repository = LocalPlaylistRepository(storage.database, library)
            analysis = LocalAnalysisRepository(storage.database)
            var nextID = 0
            service =
                PlaylistService(
                    repository = repository,
                    files = FilePlaylistFiles(),
                    artwork = PlaylistArtworkStore { DiskArtworkCache(File(root, "artwork"), Dispatchers.IO).publishCover(it) },
                    makeID = { "p${nextID++}" },
                )
        }

    @After
    fun tearDown() {
        storage.close()
        root.deleteRecursively()
    }

    private fun db(): SupportSQLiteDatabase = storage.database.openHelper.writableDatabase

    private fun insertTrack(
        id: String,
        title: String = id,
        favorite: Boolean = false,
        created: String = LocalLibraryTimestamp.format(),
        playCount: Int = 0,
        year: String = "",
        albumId: String? = null,
        artist: String? = null,
        genre: String? = null,
    ) {
        db().execSQL(
            """
            INSERT INTO tracks
                (id,path,title,sort_title,album_id,release_date,raw_artist_names,raw_genre_names,
                 play_count,is_favorite,mtime,created_at,updated_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,0,?,?)
            """.trimIndent(),
            arrayOf<Any?>(
                id,
                "/Music/$id.mp3",
                title,
                title,
                albumId,
                year,
                artist.orEmpty(),
                genre.orEmpty(),
                playCount,
                if (favorite) 1 else 0,
                created,
                created,
            ),
        )
        if (artist != null) {
            db().execSQL(
                "INSERT OR IGNORE INTO artists (id,name,sort_name,normalization_key,created_at,updated_at) VALUES (?,?,?,?,?,?)",
                arrayOf("ar-$artist", artist, artist, artist.lowercase(), created, created),
            )
            db().execSQL(
                "INSERT INTO track_artists (track_id,artist_id,position) VALUES (?,?,0)",
                arrayOf(id, "ar-$artist"),
            )
        }
        if (genre != null) {
            db().execSQL(
                "INSERT OR IGNORE INTO genres (id,name,normalization_key) VALUES (?,?,?)",
                arrayOf("g-$genre", genre, genre.lowercase()),
            )
            db().execSQL(
                "INSERT INTO track_genres (track_id,genre_id,position) VALUES (?,?,0)",
                arrayOf(id, "g-$genre"),
            )
        }
    }

    private fun insertFeatures(
        id: String,
        energy: Double?,
        danceability: Double?,
        brightness: Double?,
        tempo: Double?,
    ) {
        db().execSQL(
            "INSERT INTO track_features (track_id,analyzed_at,energy,danceability,brightness,tempo) VALUES (?,?,?,?,?,?)",
            arrayOf<Any?>(id, "2026-01-01", energy, danceability, brightness, tempo),
        )
    }

    private fun rule(
        field: SmartRuleField,
        op: SmartRuleOperator,
        value: SmartRuleValue,
    ) = SmartRule(field, op, value)

    private fun favoriteRule() = rule(SmartRuleField.IsFavorite, SmartRuleOperator.Is, SmartRuleValue.Bool(true))

    @Test
    fun D_DOM_20_D_PLN_10_D_TST_04_decodes_desktop_json_and_validates_the_rule_tree() {
        val json =
            """
            {"root":{"match":"any","rules":[],"groups":[
              {"match":"all","groups":[],"rules":[{"field":"genre","op":"is","value":"Rock"},{"field":"year","op":"between","value":[1990,1999]}]},
              {"match":"","rules":[{"field":"bpm","op":"lt","value":"100"},{"field":"is_favorite","op":"is","value":true}]}]},
             "limit":{"enabled":true,"count":25,"by":"most_played"},"live_updating":true}
        """.trimIndent()
        val config = SmartPlaylistJson.decode(json)
        assertEquals(SmartRuleMatch.Any, config.root.match)
        assertEquals(SmartRuleMatch.All, config.root.groups[1].match)
        assertEquals(4, config.root.ruleCount)
        assertEquals(SmartPlaylistLimit(true, 25, SmartPlaylistOrder.MostPlayed), config.limit)
        assertTrue(config.liveUpdating)
        assertTrue(config.dependsOnFavorites)
        config.validate()
        val second =
            config.root.groups[1]
                .rules[0]
                .operand()
        assertEquals(
            com.amwolfstein.sistrum.smart.SmartRuleOperand
                .Number(100.0),
            second,
        )
        assertEquals(config, SmartPlaylistJson.decode(SmartPlaylistJson.encode(config)))
        val encoded = SmartPlaylistJson.encode(config)
        assertTrue(encoded.contains("\"live_updating\":true"))
        assertTrue(encoded.contains("\"groups\":[]"))
        assertTrue(encoded.contains("\"rules\":[]"))

        // Swift `decodeIfPresent`: missing and JSON null both take the default.
        val defaults =
            SmartPlaylistJson.decode(
                """{"root":null,"limit":null,"live_updating":null}""",
            )
        assertEquals(SmartRuleGroup(), defaults.root)
        assertEquals(SmartPlaylistLimit(enabled = false, count = 0, by = SmartPlaylistOrder.Title), defaults.limit)
        assertFalse(defaults.liveUpdating)
        val nullableChildren =
            SmartPlaylistJson.decode(
                """{"root":{"match":null,"rules":null,"groups":null},"limit":{"enabled":null,"count":null,"by":null}}""",
            )
        assertEquals(SmartRuleGroup(), nullableChildren.root)
        assertEquals(SmartPlaylistOrder.Title, nullableChildren.limit.by)
        for (invalid in listOf(
            """{"root":{"match":"xor","rules":[]}}""",
            """{"root":{"rules":[{"field":"path; DROP TABLE tracks;--","op":"is","value":"x"}]}}""",
            // Wrong-typed branches must reject, never become an empty 1=1 group.
            """{"root":{"rules":"not-a-list"}}""",
            """{"root":{"groups":{"match":"all"}}}""",
            """{"root":{"groups":[1]}}""",
            """{"root":{"groups":[{"rules":"not-a-list"}]}}""",
            """{"root":[]}""",
            """{"root":{"rules":[]},"live_updating":"true"}""",
            """{"root":{"rules":[]},"limit":{"count":"25"}}""",
        )) {
            assertThrows(SmartPlaylistException::class.java) { SmartPlaylistJson.decode(invalid) }
        }
        // Swift Int is 64-bit; SQLite accepts that value as LIMIT.
        val largeLimit =
            SmartPlaylistJson.decode(
                """{"root":{"rules":[]},"limit":{"enabled":true,"count":9223372036854775807,"by":"title"}}""",
            )
        assertEquals(Long.MAX_VALUE, largeLimit.limit.count)
        val beyondInt =
            SmartPlaylistJson.decode(
                """{"root":{"rules":[]},"limit":{"enabled":true,"count":2147483648}}""",
            )
        assertEquals(2_147_483_648L, beyondInt.limit.count)
        assertEquals(2_147_483_648L, SmartPlaylistJson.decode(SmartPlaylistJson.encode(beyondInt)).limit.count)

        // Exact 64-bit integers only: nothing is rounded back into range.
        fun count(literal: String) =
            SmartPlaylistJson
                .decode(
                    """{"root":{"rules":[]},"limit":{"enabled":true,"count":$literal}}""",
                ).limit.count
        assertEquals(9_007_199_254_740_993L, count("9007199254740993.0"))
        assertEquals(25L, count("25.0"))
        assertEquals(1_000L, count("1e3"))
        assertEquals(25L, count("250e-1"))
        for (literal in listOf("9223372036854775808", "9223372036854775807.5", "1e19", "25.5", "1e999999999999")) {
            assertThrows(literal, SmartPlaylistException::class.java) { count(literal) }
        }
        for (invalid in listOf(
            SmartPlaylistConfig(
                root = SmartRuleGroup(rules = listOf(rule(SmartRuleField.Year, SmartRuleOperator.Is, SmartRuleValue.Number(2000.0)))),
            ),
            SmartPlaylistConfig(
                root = SmartRuleGroup(rules = listOf(rule(SmartRuleField.Year, SmartRuleOperator.Gt, SmartRuleValue.Text("not-a-number")))),
            ),
            SmartPlaylistConfig(
                root =
                    SmartRuleGroup(
                        rules =
                            listOf(
                                rule(
                                    SmartRuleField.Year,
                                    SmartRuleOperator.Between,
                                    SmartRuleValue.ListValue(listOf(SmartRuleValue.Number(1.0))),
                                ),
                            ),
                    ),
            ),
            SmartPlaylistConfig(
                root = SmartRuleGroup(rules = listOf(rule(SmartRuleField.Genre, SmartRuleOperator.Is, SmartRuleValue.Number(1.0)))),
            ),
            SmartPlaylistConfig(
                root = SmartRuleGroup(rules = listOf(rule(SmartRuleField.IsFavorite, SmartRuleOperator.Is, SmartRuleValue.Number(1.0)))),
            ),
        )) {
            assertThrows(SmartPlaylistException::class.java) { invalid.validate() }
        }
        assertThrows(SmartPlaylistException::class.java) { SmartPlaylistConfig().validate() }
        assertEquals(
            SmartPlaylistError.NoRules,
            assertThrows(SmartPlaylistException::class.java) { SmartPlaylistConfig().validate() }.error,
        )
        val many =
            SmartPlaylistConfig(
                root = SmartRuleGroup(rules = List(17) { rule(SmartRuleField.Bpm, SmartRuleOperator.Gt, SmartRuleValue.Number(1.0)) }),
            )
        assertEquals(
            SmartPlaylistError.TooManyRules,
            assertThrows(SmartPlaylistException::class.java) { many.validate() }.error,
        )
        val limited =
            SmartPlaylistConfig(
                root = SmartRuleGroup(rules = listOf(rule(SmartRuleField.Bpm, SmartRuleOperator.Gt, SmartRuleValue.Number(1.0)))),
                limit = SmartPlaylistLimit(enabled = true, count = 0, by = SmartPlaylistOrder.Title),
            )
        assertEquals(
            SmartPlaylistError.InvalidLimit,
            assertThrows(SmartPlaylistException::class.java) { limited.validate() }.error,
        )
        assertFalse(SmartPlaylistConfig(root = SmartRuleGroup(rules = listOf(favoriteRule()))).dependsOnFavorites)
    }

    @Test
    fun D_DOM_21_D_PLN_11_D_PLN_12_where_clause_matches_desktop_translation() {
        val now = Instant.ofEpochMilli(1_800_000_000_123)

        fun compile(group: SmartRuleGroup): Pair<String, List<Any>> = SmartPlaylistSql.whereClause(group, now)
        assertEquals("1=1", compile(SmartRuleGroup()).first)
        val (columns, columnArgs) =
            compile(
                SmartRuleGroup(
                    rules =
                        listOf(
                            rule(
                                SmartRuleField.Year,
                                SmartRuleOperator.Between,
                                SmartRuleValue.ListValue(listOf(SmartRuleValue.Number(1990.0), SmartRuleValue.Number(1999.0))),
                            ),
                            rule(SmartRuleField.IsFavorite, SmartRuleOperator.Is, SmartRuleValue.Bool(true)),
                            rule(SmartRuleField.Bitrate, SmartRuleOperator.Gte, SmartRuleValue.Number(320.0)),
                        ),
                ),
            )
        assertEquals(
            "(CAST(substr(t.release_date,1,4) AS INTEGER) BETWEEN ? AND ? AND t.is_favorite = ? AND t.bitrate >= ?)",
            columns,
        )
        assertEquals(listOf<Any>(1990.0, 1999.0, 1L, 320.0), columnArgs)
        val (mood, moodArgs) =
            compile(
                SmartRuleGroup(
                    match = SmartRuleMatch.Any,
                    rules =
                        listOf(
                            rule(
                                SmartRuleField.Energy,
                                SmartRuleOperator.Between,
                                SmartRuleValue.ListValue(listOf(SmartRuleValue.Number(0.6), SmartRuleValue.Number(1.0))),
                            ),
                            rule(SmartRuleField.Danceability, SmartRuleOperator.Gte, SmartRuleValue.Number(0.5)),
                            rule(SmartRuleField.Brightness, SmartRuleOperator.Lt, SmartRuleValue.Number(0.8)),
                        ),
                ),
            )
        assertEquals("(tf.energy BETWEEN ? AND ? OR tf.danceability >= ? OR tf.brightness < ?)", mood)
        assertEquals(4, moodArgs.size)
        val (genre, genreArgs) =
            compile(
                SmartRuleGroup(rules = listOf(rule(SmartRuleField.Genre, SmartRuleOperator.Contains, SmartRuleValue.Text("Ro")))),
            )
        assertEquals(
            "(EXISTS (SELECT 1 FROM track_genres j JOIN genres n ON j.genre_id = n.id WHERE j.track_id = t.id AND n.name LIKE ?))",
            genre,
        )
        assertEquals(listOf<Any>("%Ro%"), genreArgs)
        val (artist, artistArgs) =
            compile(
                SmartRuleGroup(rules = listOf(rule(SmartRuleField.Artist, SmartRuleOperator.IsNot, SmartRuleValue.Text("A")))),
            )
        assertTrue(artist.startsWith("(NOT EXISTS (SELECT 1 FROM track_artists j JOIN artists n ON j.artist_id = n.id"))
        assertEquals(listOf<Any>("A"), artistArgs)
        val (added, addedArgs) =
            compile(
                SmartRuleGroup(rules = listOf(rule(SmartRuleField.AddedAt, SmartRuleOperator.InLastDays, SmartRuleValue.Number(30.0)))),
            )
        assertEquals("(t.created_at >= ?)", added)
        assertEquals(listOf<Any>(LocalLibraryTimestamp.format(now.minusMillis(30 * 86_400_000L))), addedArgs)
        val (fractional, fractionalArgs) =
            compile(
                SmartRuleGroup(rules = listOf(rule(SmartRuleField.AddedAt, SmartRuleOperator.InLastDays, SmartRuleValue.Number(0.00001)))),
            )
        assertEquals("(t.created_at >= ?)", fractional)
        assertEquals(listOf<Any>(LocalLibraryTimestamp.format(now.minusMillis(864))), fractionalArgs)
        val rock =
            SmartRuleGroup(
                rules =
                    listOf(
                        rule(SmartRuleField.Genre, SmartRuleOperator.Is, SmartRuleValue.Text("Rock")),
                        rule(
                            SmartRuleField.Year,
                            SmartRuleOperator.Between,
                            SmartRuleValue.ListValue(listOf(SmartRuleValue.Number(1990.0), SmartRuleValue.Number(1999.0))),
                        ),
                    ),
            )
        val jazz =
            SmartRuleGroup(
                rules =
                    listOf(
                        rule(SmartRuleField.Genre, SmartRuleOperator.Is, SmartRuleValue.Text("Jazz")),
                        rule(SmartRuleField.Bpm, SmartRuleOperator.Lt, SmartRuleValue.Number(100.0)),
                    ),
            )
        val (nested, nestedArgs) = compile(SmartRuleGroup(match = SmartRuleMatch.Any, groups = listOf(rock, jazz)))
        assertTrue(nested.startsWith("(("))
        assertEquals(2, nested.split(") OR (").size)
        assertEquals(5, nestedArgs.size)
        assertThrows(SmartPlaylistException::class.java) {
            compile(
                SmartRuleGroup(
                    groups =
                        listOf(
                            SmartRuleGroup(rules = listOf(rule(SmartRuleField.Year, SmartRuleOperator.Is, SmartRuleValue.Number(1.0)))),
                        ),
                ),
            )
        }
        assertEquals("t.sort_title", SmartPlaylistSql.orderBy(SmartPlaylistOrder.Title))
        assertEquals("RANDOM()", SmartPlaylistSql.orderBy(SmartPlaylistOrder.Random))
        assertEquals("a.title, t.disc_number, t.track_number", SmartPlaylistSql.orderBy(SmartPlaylistOrder.Album))
        assertEquals("t.play_count DESC", SmartPlaylistSql.orderBy(SmartPlaylistOrder.MostPlayed))

        assertEquals(SmartRuleField.entries.size, SmartRuleField.entries.toSet().size)
        assertEquals(3, SmartPlaylistDraft.Rule().operators.size)
        assertEquals(
            setOf(SmartRuleOperator.Is, SmartRuleOperator.IsNot, SmartRuleOperator.Contains),
            SmartRuleField.Genre.operators,
        )
        assertEquals(setOf(SmartRuleOperator.Is), SmartRuleField.IsFavorite.operators)
        assertEquals(setOf(SmartRuleOperator.InLastDays), SmartRuleField.AddedAt.operators)
    }

    @Test
    fun D_PLN_13_effective_limit_and_evaluation_filter_order_limit() =
        runBlocking {
            var config = SmartPlaylistConfig()
            assertNull(config.effectiveLimit(null))
            assertEquals(4L, config.effectiveLimit(4))
            assertEquals(SmartPlaylistOrder.Title, config.order)
            config = config.copy(limit = SmartPlaylistLimit(enabled = true, count = 25, by = SmartPlaylistOrder.Random))
            assertEquals(25L, config.effectiveLimit(null))
            assertEquals(4L, config.effectiveLimit(4))
            assertEquals(SmartPlaylistOrder.Random, config.order)
            config = config.copy(limit = config.limit.copy(count = 2))
            assertEquals(2L, config.effectiveLimit(4))
            config = config.copy(limit = config.limit.copy(count = 2_147_483_648L))
            assertEquals(2_147_483_648L, config.effectiveLimit(null))

            insertTrack("b", title = "B", playCount = 9, year = "1999", favorite = true)
            insertTrack("a", title = "A", playCount = 5, year = "1995", favorite = true)
            insertTrack("c", title = "C", playCount = 7, year = "2010", favorite = false)
            val allFavorites =
                SmartPlaylistConfig(
                    root = SmartRuleGroup(rules = listOf(favoriteRule())),
                    limit = SmartPlaylistLimit(enabled = true, count = 1, by = SmartPlaylistOrder.MostPlayed),
                )
            val matched = repository.matchingTracks(allFavorites)
            assertEquals(listOf("b"), matched.map(Track::id))
            val preview = repository.matchingTracks(allFavorites, cap = 1)
            assertEquals(listOf("b"), preview.map(Track::id))
            // A 64-bit LIMIT must reach SQLite, not reject or saturate.
            val hugeLimit =
                allFavorites.copy(
                    limit = SmartPlaylistLimit(enabled = true, count = Long.MAX_VALUE, by = SmartPlaylistOrder.Title),
                )
            assertEquals(listOf("a", "b"), repository.matchingTracks(hugeLimit).map(Track::id))
            val hugePlaylist = service.createSmart("Huge limit", config = hugeLimit)
            assertEquals(listOf("a", "b"), service.trackIDs(hugePlaylist.id))
            assertEquals(
                Long.MAX_VALUE,
                service
                    .playlist(hugePlaylist.id)
                    .smartConfig!!
                    .limit.count,
            )
            val unlimited = allFavorites.copy(limit = allFavorites.limit.copy(enabled = false))
            assertEquals(listOf("a", "b"), repository.matchingTracks(unlimited).map(Track::id))
            val filtered =
                SmartPlaylistConfig(
                    root =
                        SmartRuleGroup(
                            rules =
                                listOf(
                                    favoriteRule(),
                                    rule(
                                        SmartRuleField.Year,
                                        SmartRuleOperator.Between,
                                        SmartRuleValue.ListValue(listOf(SmartRuleValue.Number(1990.0), SmartRuleValue.Number(1999.0))),
                                    ),
                                ),
                        ),
                )
            assertEquals(listOf("a", "b"), repository.matchingTracks(filtered).map(Track::id))
        }

    @Test
    fun D_PLN_14_live_frozen_and_favorites_snapshots() =
        runBlocking {
            insertTrack("a", title = "A", favorite = true, playCount = 5)
            insertTrack("b", title = "B", favorite = false)
            insertTrack("c", title = "C", favorite = true, playCount = 9)
            insertTrack("d", title = "D", favorite = false)

            val live =
                service.createSmart(
                    "Favs",
                    config = SmartPlaylistConfig(root = SmartRuleGroup(rules = listOf(favoriteRule())), liveUpdating = true),
                )
            val frozen =
                service.createSmart(
                    "Frozen",
                    description = "Favorite tracks",
                    config =
                        SmartPlaylistConfig(
                            root = SmartRuleGroup(rules = listOf(favoriteRule())),
                            limit = SmartPlaylistLimit(enabled = true, count = 5, by = SmartPlaylistOrder.MostPlayed),
                            liveUpdating = false,
                        ),
                )
            assertEquals(listOf("a", "c"), service.tracks(live.id).map(Track::id))
            assertEquals(listOf("c", "a"), service.tracks(frozen.id).map(Track::id))
            assertEquals(0, count("SELECT count(*) FROM playlist_tracks WHERE playlist_id='${live.id}'"))
            assertTrue(repository.playlist(frozen.id)!!.smartConfig != null)

            db().execSQL("UPDATE tracks SET is_favorite=1 WHERE id='b'")
            db().execSQL("UPDATE tracks SET raw_genre_names='Rock' WHERE id IN ('b','d')")
            db().execSQL("INSERT INTO genres (id,name,normalization_key) VALUES ('g-rock','Rock','rock')")
            db().execSQL("INSERT INTO track_genres (track_id,genre_id,position) VALUES ('b','g-rock',0),('d','g-rock',0)")
            insertFeatures("a", 0.9, 0.7, 0.5, 100.0)
            insertFeatures("b", 0.2, 0.7, 0.5, 100.0)
            assertEquals(listOf("a", "b", "c"), service.tracks(live.id).map(Track::id))
            assertEquals(listOf("c", "a"), service.tracks(frozen.id).map(Track::id))
            assertEquals(listOf("a", "b"), service.previewTracks(live.id, 2).map(Track::id))
            assertEquals(
                listOf("a", "b", "c"),
                service.tracks(com.amwolfstein.sistrum.library.playlists.FavoritesPlaylistID).map(Track::id),
            )
            assertEquals(
                listOf("a"),
                service.previewTracks(com.amwolfstein.sistrum.library.playlists.FavoritesPlaylistID, 1).map(Track::id),
            )

            service.updateSmartRules(
                frozen.id,
                SmartPlaylistConfig(
                    root =
                        SmartRuleGroup(
                            match = SmartRuleMatch.Any,
                            rules =
                                listOf(
                                    rule(SmartRuleField.Genre, SmartRuleOperator.Is, SmartRuleValue.Text("Rock")),
                                    rule(
                                        SmartRuleField.Energy,
                                        SmartRuleOperator.Between,
                                        SmartRuleValue.ListValue(listOf(SmartRuleValue.Number(0.8), SmartRuleValue.Number(1.0))),
                                    ),
                                ),
                        ),
                ),
                name = "Renamed Frozen",
            )
            assertEquals(listOf("a", "b", "d"), service.tracks(frozen.id).map(Track::id))
            assertEquals("Renamed Frozen", service.playlist(frozen.id).name)
            assertEquals("Favorite tracks", service.playlist(frozen.id).description)

            // Saving again is the only way to refresh a frozen snapshot.
            val frozenAgain =
                service.createSmart(
                    "Again",
                    config = SmartPlaylistConfig(root = SmartRuleGroup(rules = listOf(favoriteRule())), liveUpdating = false),
                )
            assertEquals(listOf("a", "b", "c"), service.tracks(frozenAgain.id).map(Track::id))
            service.updateSmartRules(
                frozenAgain.id,
                SmartPlaylistConfig(
                    root = SmartRuleGroup(rules = listOf(favoriteRule())),
                    liveUpdating = true,
                ),
            )
            assertEquals(0, count("SELECT count(*) FROM playlist_tracks WHERE playlist_id='${frozenAgain.id}'"))

            // Manual and system membership is never hand-edited.
            for ((id, expected) in listOf(live.id to PlaylistError.SmartTracksLocked, "favorites" to PlaylistError.SystemPlaylist)) {
                assertEquals(
                    expected,
                    assertThrows(PlaylistException::class.java) { runBlocking { service.addTracks(id, listOf("d")) } }.error,
                )
                assertEquals(
                    expected,
                    assertThrows(PlaylistException::class.java) { runBlocking { service.removeTracks(id, listOf("a")) } }.error,
                )
            }

            // Unreadable stored rules keep the row listed but evaluation fails.
            db().execSQL(
                "UPDATE playlists SET rules=? WHERE id=?",
                arrayOf("""{"root":{"rules":[{"field":"nope","op":"is","value":1}]}}""", live.id),
            )
            assertEquals(4, service.playlists().size)
            assertEquals(
                PlaylistError.InvalidRule,
                assertThrows(PlaylistException::class.java) { runBlocking { service.tracks(live.id) } }.error,
            )
        }

    @Test
    fun D_PLN_15_D_DOM_24_D_ANL_19_mood_playlist_selection_is_only_constrained_rules() {
        var selection = MoodPlaylistSelection()
        val limit = SmartPlaylistLimit(enabled = true, count = 5, by = SmartPlaylistOrder.Title)
        val defaultConfig = selection.config(limit, liveUpdating = true)
        assertEquals(SmartRuleMatch.All, defaultConfig.root.match)
        assertEquals(listOf(SmartRuleField.Energy, SmartRuleField.Danceability), defaultConfig.root.rules.map(SmartRule::field))
        assertEquals(MoodPlaylistSelection.Bounds(0.0, 1.0), MoodPlaylistSelection.from(defaultConfig)!!.brightness)
        assertEquals(
            com.amwolfstein.sistrum.smart.SmartRuleOperand
                .Range(0.25, 0.75),
            defaultConfig.root.rules[0].operand(),
        )
        assertTrue(defaultConfig.liveUpdating)

        selection = selection.copy(brightness = MoodPlaylistSelection.Bounds(0.1, 0.7))
        val constrained = selection.config(limit, liveUpdating = false)
        assertEquals(
            listOf(SmartRuleField.Energy, SmartRuleField.Danceability, SmartRuleField.Brightness),
            constrained.root.rules.map(SmartRule::field),
        )
        assertEquals(constrained, MoodPlaylistSelection.from(constrained)!!.config(constrained.limit, constrained.liveUpdating))
        assertEquals(
            com.amwolfstein.sistrum.smart.SmartRuleOperand
                .Range(0.1, 0.7),
            constrained.root.rules[2].operand(),
        )
        assertEquals(limit, constrained.limit)
        assertFalse(constrained.liveUpdating)
        assertNull(MoodPlaylistSelection.from(constrained.copy(root = constrained.root.copy(groups = listOf(SmartRuleGroup())))))

        assertThrows(SmartPlaylistException::class.java) {
            selection.copy(danceability = MoodPlaylistSelection.Bounds(0.5, 0.5)).config(limit, false)
        }
        assertThrows(SmartPlaylistException::class.java) {
            selection.copy(danceability = MoodPlaylistSelection.Bounds(0.5, 1.01)).config(limit, false)
        }
    }

    @Test
    fun G_11_D_PLN_16_editor_rejects_invalid_rules_and_preserves_groups() {
        val locale = Locale.FRANCE
        val limit = SmartPlaylistLimit(enabled = true, count = 10, by = SmartPlaylistOrder.MostPlayed)
        var draft = SmartPlaylistDraft()
        assertEquals(
            SmartPlaylistError.NoRules,
            assertThrows(SmartPlaylistException::class.java) { draft.config(locale, limit, liveUpdating = false) }.error,
        )

        var genre = SmartPlaylistDraft.Rule().copy(value = " ")
        draft = draft.copy(groups = listOf(SmartPlaylistDraft.Group(rules = listOf(genre))))
        assertThrows(SmartPlaylistException::class.java) { draft.config(locale, limit, false) }
        genre = genre.copy(value = "Jazz")
        var tempo = SmartPlaylistDraft.Rule().selectField(SmartRuleField.Bpm).selectOperator(SmartRuleOperator.Between)
        tempo = tempo.copy(value = "120,5", upper = "90")
        draft =
            draft.copy(
                match = SmartRuleMatch.Any,
                groups =
                    listOf(
                        SmartPlaylistDraft.Group(match = SmartRuleMatch.Any, rules = listOf(genre, tempo)),
                        SmartPlaylistDraft.Group(),
                        SmartPlaylistDraft.Group(rules = listOf(genre)),
                    ),
            )
        assertThrows(SmartPlaylistException::class.java) { draft.config(locale, limit, false) }
        draft =
            draft.copy(
                groups =
                    draft.groups.toMutableList().also {
                        it[0] = it[0].copy(rules = listOf(genre, tempo.copy(upper = "140")))
                    },
            )
        val config = draft.config(locale, limit, liveUpdating = false)
        assertEquals(SmartRuleMatch.Any, config.root.match)
        assertEquals(listOf(SmartRuleMatch.Any, SmartRuleMatch.All), config.root.groups.map(SmartRuleGroup::match))
        assertEquals(
            com.amwolfstein.sistrum.smart.SmartRuleOperand
                .Range(120.5, 140.0),
            config.root.groups[0]
                .rules[1]
                .operand(),
        )
        assertEquals(limit, config.limit)
        assertFalse(config.liveUpdating)
        val restored = SmartPlaylistDraft.from(config.root, locale)!!
        assertEquals("120,5", restored.groups[0].rules[1].value)
        assertEquals(config, restored.config(locale, limit, false))
        val legacy =
            SmartPlaylistDraft.from(
                SmartRuleGroup(match = SmartRuleMatch.Any, rules = listOf(config.root.groups[0].rules[0])),
                locale,
            )!!
        assertEquals(SmartRuleMatch.Any, legacy.groups[0].match)
        assertEquals("Jazz", legacy.groups[0].rules[0].value)
        assertNull(SmartPlaylistDraft.from(SmartRuleGroup(groups = listOf(SmartRuleGroup(groups = config.root.groups))), locale))
        assertNull(SmartPlaylistNumberInput.parse("12x", locale))
        assertNull(SmartPlaylistNumberInput.limitCount("1,5", locale))
        assertEquals(1L, SmartPlaylistNumberInput.limitCount("", locale))
        assertEquals(1L, SmartPlaylistNumberInput.limitCount("-2", locale))
        assertEquals(25L, SmartPlaylistNumberInput.limitCount("25", locale))
        assertEquals(2_147_483_648L, SmartPlaylistNumberInput.limitCount("2147483648", locale))
        assertEquals(Long.MAX_VALUE, SmartPlaylistNumberInput.limitCount("9223372036854775807", locale))
        assertNull(SmartPlaylistNumberInput.limitCount("9223372036854775808", locale))

        tempo = tempo.copy(value = "", upper = "")
        val zeroRange =
            draft
                .copy(
                    groups = listOf(SmartPlaylistDraft.Group(rules = listOf(tempo))),
                ).config(locale, limit, liveUpdating = true)
        assertEquals(
            com.amwolfstein.sistrum.smart.SmartRuleOperand
                .Range(0.0, 0.0),
            zeroRange.root.groups[0]
                .rules[0]
                .operand(),
        )
        val greater = tempo.selectOperator(SmartRuleOperator.Gt)
        assertEquals(
            com.amwolfstein.sistrum.smart.SmartRuleOperand
                .Number(0.0),
            greater.rule(locale).operand(),
        )
        assertThrows(SmartPlaylistException::class.java) {
            draft.copy(groups = listOf(SmartPlaylistDraft.Group(rules = List(17) { genre }))).config(locale, limit, false)
        }

        // Save-time validation writes nothing.
        assertThrows(PlaylistException::class.java) {
            runBlocking { service.createSmart("Bad", config = SmartPlaylistConfig()) }
        }.also { assertEquals(PlaylistError.NoRules, it.error) }
        assertEquals(1, runBlocking { service.playlists() }.size)
    }

    @Test
    fun G_11_mood_density_map_drag_draws_and_moves_a_valid_region() {
        val size = Size(200f, 200f)
        val drawn = moodSelectionFromPoints(Offset(20f, 180f), Offset(120f, 80f), size)
        assertEquals(0.1, drawn.danceability.lower, 1e-6)
        assertEquals(0.6, drawn.danceability.upper, 1e-6)
        assertEquals(0.1, drawn.energy.lower, 1e-6)
        assertEquals(0.6, drawn.energy.upper, 1e-6)
        assertTrue(drawn.isValid)

        val moved = moodSelectionMoved(drawn, Offset(20f, -20f), size)
        assertEquals(0.2, moved.danceability.lower, 1e-6)
        assertEquals(0.7, moved.danceability.upper, 1e-6)
        assertEquals(0.2, moved.energy.lower, 1e-6)
        assertEquals(0.7, moved.energy.upper, 1e-6)
        assertTrue(moved.isValid)

        val thin = moodSelectionFromPoints(Offset(50f, 100f), Offset(50f, 100f), size)
        assertTrue("a tap becomes a thin valid band, never an invalid zero box", thin.isValid)
    }

    @Test
    fun D_PLN_20_D_TST_14_smart_export_writes_current_evaluated_results_in_order() =
        runBlocking {
            insertTrack("b", title = "B", favorite = true, artist = "A", genre = "Jazz", year = "1999")
            insertTrack("a", title = "A", favorite = true, artist = "A", genre = "Jazz", year = "1999")
            val smart =
                service.createSmart(
                    "Smart",
                    config = SmartPlaylistConfig(root = SmartRuleGroup(rules = listOf(favoriteRule())), liveUpdating = true),
                )
            val target = File(root, "Export.m3u8")
            service.exportM3U8(smart.id, target.absolutePath)
            val text = target.readText()
            val header = "#EXTM3U\n#EXTENC:UTF-8\n"
            assertTrue(text.startsWith(header + "#PLAYLIST:Smart\n"))
            assertTrue(text.indexOf("/Music/a.mp3") < text.indexOf("/Music/b.mp3"))

            // The export follows live data, not a stale materialized snapshot.
            insertTrack("c", title = "C", favorite = true, artist = "A", genre = "Jazz", year = "1999")
            service.exportM3U8(smart.id, target.absolutePath)
            assertTrue(target.readText().contains("/Music/c.mp3"))
            assertEquals(0, count("SELECT count(*) FROM playlist_tracks WHERE playlist_id='${smart.id}'"))

            // Frozen exports keep the saved snapshot order and limit.
            db().execSQL("UPDATE tracks SET play_count=9 WHERE id='b'")
            val frozen =
                service.createSmart(
                    "Frozen",
                    config =
                        SmartPlaylistConfig(
                            root = SmartRuleGroup(rules = listOf(favoriteRule())),
                            limit = SmartPlaylistLimit(enabled = true, count = 2, by = SmartPlaylistOrder.MostPlayed),
                            liveUpdating = false,
                        ),
                )
            service.exportM3U8(frozen.id, target.absolutePath)
            val frozenText = target.readText()
            assertTrue(frozenText.indexOf("/Music/b.mp3") < frozenText.indexOf("/Music/a.mp3"))
            assertFalse(frozenText.contains("/Music/c.mp3"))
            assertEquals(2, count("SELECT count(*) FROM playlist_tracks WHERE playlist_id='${frozen.id}'"))
        }

    @Test
    fun D_DOM_23_D_TST_07_D_ANL_18_G_17_mood_radio_selection_ranking_and_refill_match_the_vectors() =
        runBlocking {
            fun candidate(
                id: String,
                album: String? = null,
                artist: String? = null,
            ) = MoodRadioTrack(id, album.orEmpty(), artist.orEmpty(), 0.5, 0.5, 0.5, 100.0)
            val diverse =
                listOf(
                    candidate("one", "a", "a"),
                    candidate("two", "b", "a"),
                    candidate("three", "a", "b"),
                    candidate("four", "c", "c"),
                )
            assertEquals(
                listOf("one", "four", "three", "two"),
                selectMoodRadioCandidates(diverse, random = { 0.0 }).map(MoodRadioTrack::id),
            )
            val ranked = (0 until MoodRadioCandidateLimit).map { candidate(it.toString()) }
            val selected = selectMoodRadioCandidates(ranked, random = { 0.9999 }).map(MoodRadioTrack::id)
            assertEquals(listOf("19", "20", "21", "79"), selected.take(4))
            assertEquals(MoodRadioBatchSize, selected.size)
            assertEquals(selected.size, selected.toSet().size)
            assertEquals(emptyList<String>(), selectMoodRadioCandidates(emptyList()).map(MoodRadioTrack::id))

            // Real SQLite ranking: only complete tracks, exclusions before the limit.
            for (id in listOf("seed", "nearest", "brightness", "tempo", "incomplete", "unanalyzed")) insertTrack(id)
            insertFeatures("seed", 0.5, 0.5, 0.5, 100.0)
            insertFeatures("nearest", 0.5, 0.5, 0.5, 100.0)
            insertFeatures("brightness", 0.5, 0.5, 0.6, 100.0)
            insertFeatures("tempo", 0.5, 0.5, 0.5, 140.0)
            insertFeatures("incomplete", 0.5, 0.5, null, 100.0)
            assertEquals(
                listOf("nearest", "brightness", "tempo"),
                analysis.similarTrackIDs("seed", emptyList(), 80),
            )
            val exclusions = (0 until 33_000).map { "queued-$it" } + "nearest"
            assertEquals(listOf("brightness"), analysis.similarTrackIDs("seed", exclusions, 1))
            assertTrue(analysis.similarTrackIDs("incomplete", emptyList(), 80).isEmpty())
            assertTrue(analysis.similarTrackIDs("unanalyzed", emptyList(), 80).isEmpty())

            // The action is offered for every local track while analysis is on,
            // not only tracks that already have a complete feature vector.
            db().execSQL("UPDATE app_settings SET library_analysis_enabled=1 WHERE id=1")
            assertTrue("unanalyzed" in library.moodRadioEligibleTrackIDs())
            assertTrue("incomplete" in library.moodRadioEligibleTrackIDs())
            db().execSQL("UPDATE app_settings SET library_analysis_enabled=0 WHERE id=1")
            assertTrue(library.moodRadioEligibleTrackIDs().isEmpty())

            // The ranked rows feed the selection; incomplete rows never enter the pool.
            val pool = library.moodRadioTracks().associateBy(MoodRadioTrack::id)
            val rankedTracks = analysis.similarTrackIDs("seed", emptyList(), MoodRadioCandidateLimit).mapNotNull(pool::get)
            assertEquals(listOf("nearest", "brightness", "tempo"), rankedTracks.map(MoodRadioTrack::id))
            assertEquals(listOf("nearest"), selectMoodRadioCandidates(rankedTracks, limit = 1, random = { 0.0 }).map(MoodRadioTrack::id))
            // Refill hydrates only the ranked candidate IDs, never the whole library.
            assertEquals(
                listOf("nearest"),
                library.moodRadioTracks(listOf("nearest", "missing")).map(MoodRadioTrack::id),
            )
        }

    @Test
    fun D_ANL_20_mood_density_grid_buckets_both_axes_and_excludes_missing_features() =
        runBlocking {
            for (id in listOf("a", "b", "c", "d", "e")) insertTrack(id)
            val empty = analysis.moodDensityGrid()
            assertEquals(5, empty.totalCount)
            assertEquals(0, empty.analyzedCount)
            assertEquals(0, empty.counts.flatten().sum())
            assertEquals(MoodDensityGrid.Size, empty.counts.size)
            assertEquals(MoodDensityGrid.Size, empty.counts[0].size)

            insertFeatures("a", 1.0, 0.11, null, null)
            insertFeatures("b", 0.98, 0.1, null, null)
            insertFeatures("c", 0.05, 1.0, null, null)
            insertFeatures("d", null, 0.5, null, null)
            val grid = analysis.moodDensityGrid()
            assertEquals(2, grid.counts[3][31])
            assertEquals(1, grid.counts[31][1])
            assertEquals(3, grid.analyzedCount)
            assertEquals(5, grid.totalCount)
            assertEquals(grid.analyzedCount, grid.counts.flatten().sum())
            assertNotEquals(0, grid.counts[3][31])
        }

    @Test
    fun D_TST_04_D_TST_07_ported_suites_match_the_pinned_desktop_test_names() {
        val playlists = TestReference.text("AirmedyTests/PlaylistTests.swift")
        val mood = TestReference.text("AirmedyTests/MoodRadioTests.swift")
        assertTrue(playlists.isNotBlank())
        assertTrue(mood.isNotBlank())
        assertEquals(24, playlists.lineSequence().count { it.trim().startsWith("func test") })
        assertEquals(6, mood.lineSequence().count { it.trim().startsWith("func test") })
        val required =
            listOf(
                "testSmartConfigDecodesDesktopJSONAndValidates",
                "testEffectiveLimitAndOrder",
                "testWhereClauseMatchesDesktopTranslation",
                "testSmartPlaylistsLiveFrozenAndFavorites",
                "testMoodPlaylistSelectionProducesOnlyConstrainedRules",
                "testSmartPlaylistFilterDraftValidatesAndPreservesGroups",
                "testMoodDensityGridBucketsBothAxesAndHandlesMissingFeatures",
                "testM3U8ExportWritesOrderedUTF8MetadataAndSmartResults",
            )
        for (name in required) assertTrue(name, playlists.contains("func $name"))
        assertTrue(mood.contains("func testSelectionDiversifiesAndRestrictsTheFirstThreeDraws"))
        assertTrue(mood.contains("func testSQLiteRanksOnlyCompleteTracksAndExcludesBeforeLimit"))
    }

    private fun count(sql: String): Int = db().query(sql).use { if (it.moveToFirst()) it.getInt(0) else 0 }
}
