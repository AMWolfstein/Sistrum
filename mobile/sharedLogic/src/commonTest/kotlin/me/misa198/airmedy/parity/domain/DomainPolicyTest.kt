package me.misa198.airmedy.parity.domain

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.misa198.airmedy.domain.Album
import me.misa198.airmedy.domain.AudioQuality
import me.misa198.airmedy.domain.LexoRank
import me.misa198.airmedy.domain.InvalidRankException
import me.misa198.airmedy.domain.LibraryError
import me.misa198.airmedy.domain.LibraryException
import me.misa198.airmedy.domain.LibraryPolicy
import me.misa198.airmedy.domain.LibrarySettings
import me.misa198.airmedy.domain.MetadataEditError
import me.misa198.airmedy.domain.MetadataEditException
import me.misa198.airmedy.domain.MetadataRead
import me.misa198.airmedy.domain.MetadataUpdate
import me.misa198.airmedy.domain.PartialMetadataDate
import me.misa198.airmedy.domain.PlaybackState
import me.misa198.airmedy.domain.ThemeColor
import me.misa198.airmedy.domain.ThemeColors
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.player.PlaybackQueue
import me.misa198.airmedy.player.QueueRulesMode
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.player.QueueTransition
import me.misa198.airmedy.player.RepeatMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * T002 domain contracts. Expected LexoRank values come from the T001 vector
 * file, which was extracted from the pinned desktop XCTest; queue IDs come
 * from the same vector set.
 */
class DomainPolicyTest {

    @Test
    fun D_DOM_01_path_is_the_track_identity() {
        val metadata = MetadataRead(Track(path = "/Music/one.flac", title = "Title"), Album())
        val imported = LibraryPolicy.build(metadata, LibrarySettings()) { "id:$it" }
        assertEquals("id:/Music/one.flac", imported.track.id)
        assertEquals("/Music/one.flac", imported.track.path)
        assertNull(imported.track.albumID)
        assertEquals("", metadata.track.id)
    }

    @Test
    fun D_DOM_02_raw_metadata_is_kept_and_split() {
        val track = Track(
            path = "/Music/one.flac",
            rawArtistNames = "Artist A; Artist B",
            rawAlbumArtistNames = "Album Artist",
            rawGenreNames = "Rock; Pop",
            rawComposerNames = "Composer",
        )
        val album = Album(title = "Album")
        val imported = LibraryPolicy.build(MetadataRead(track, album), LibrarySettings()) { "id:$it" }
        assertEquals("Artist A; Artist B", imported.track.rawArtistNames)
        assertEquals("Album Artist", imported.track.rawAlbumArtistNames)
        assertEquals("Rock; Pop", imported.track.rawGenreNames)
        assertEquals("Composer", imported.track.rawComposerNames)
        assertEquals(listOf("Artist A", "Artist B"), imported.artists.map { it.name })
        assertEquals(listOf("Album Artist"), imported.albumArtists.map { it.name })
        assertEquals(listOf("Rock", "Pop"), imported.genres.map { it.name })
        assertEquals(listOf("Composer"), imported.composers.map { it.name })
    }

    @Test
    fun D_DOM_03_default_delimiters_and_interval() {
        val settings = LibrarySettings()
        assertEquals(listOf(";", "\\\\", ","), LibrarySettings.defaultDelimiters)
        assertEquals(LibrarySettings.defaultDelimiters, settings.artists)
        assertEquals(LibrarySettings.defaultDelimiters, settings.albumArtists)
        assertEquals(LibrarySettings.defaultDelimiters, settings.genres)
        assertEquals(LibrarySettings.defaultDelimiters, settings.composers)
        assertEquals("1h", settings.interval)
    }

    @Test
    fun D_DOM_04_valid_intervals_and_periods() {
        val expected = mapOf(
            "manual" to null,
            "launch" to null,
            "15s" to 15,
            "15m" to 900,
            "30m" to 1_800,
            "1h" to 3_600,
        )
        for ((interval, seconds) in expected) {
            val settings = LibrarySettings(interval = interval)
            assertEquals(seconds, settings.periodSeconds, interval)
            settings.validate()
        }
        val invalid = LibrarySettings(interval = "2h")
        assertEquals(LibraryError.InvalidSettings, assertFailsWith<LibraryException> { invalid.validate() }.error)
    }

    @Test
    fun D_DOM_05_delimiter_validation() {
        for (list in listOf(
            listOf(""),
            listOf("\u00A0"),
            listOf("123456"),
            listOf(";", ";"),
            // Canonically equivalent precomposed/decomposed e-acute.
            listOf("\u00E9", "e\u0301"),
        )) {
            val settings = LibrarySettings(artists = list)
            assertEquals(LibraryError.InvalidSettings, assertFailsWith<LibraryException> { settings.validate() }.error)
        }
        LibrarySettings(artists = listOf(";", "\\\\", ",")).validate()
        // Validation keeps the configured spelling, it does not rewrite it.
        val configured = LibrarySettings(artists = listOf("\u00E9"))
        configured.validate()
        assertEquals("\u00E9", configured.artists.single())
    }

    @Test
    fun D_DOM_06_signature_excludes_interval_and_keeps_order() {
        val expected = """[[";","\\\\",","],[";","\\\\",","],[";","\\\\",","],[";","\\\\",","]]"""
        val settings = LibrarySettings()
        assertEquals(expected, settings.signature())
        assertEquals(expected, settings.copy(interval = "15m").signature())
        assertTrue(settings.copy(artists = listOf("|", ";")).signature() != expected)

        // Swift JSONEncoder escapes a slash and control characters; there are
        // no object keys in this signature, so key order cannot vary.
        val slash = LibrarySettings(artists = listOf("/"))
        assertEquals(
            """[["\/"],[";","\\\\",","],[";","\\\\",","],[";","\\\\",","]]""",
            slash.signature(),
        )
        val control = LibrarySettings(artists = listOf("\u0001"))
        assertEquals(
            """[["\u0001"],[";","\\\\",","],[";","\\\\",","],[";","\\\\",","]]""",
            control.signature(),
        )
    }

    @Test
    fun D_DOM_07_split_trims_and_deduplicates_by_canonical_lowercase() {
        assertEquals(
            listOf("Artist A", "Artist B", "composer c"),
            LibraryPolicy.split(" Artist A ; Artist B , composer c ; artist a ", listOf(";", ",")),
        )
        // Swift's lowercased String set is canonical: these two spellings are
        // the same name, while the unaccented spelling stays distinct.
        assertEquals(
            listOf("Bj\u00F6rk", "Bjork"),
            LibraryPolicy.split("Bj\u00F6rk ; Bjo\u0308rk ; Bjork", listOf(";")),
        )
        assertEquals(
            listOf("Beyonc\u00E9", "Beyonce"),
            LibraryPolicy.split("Beyonc\u00E9 ; Beyonce\u0301 ; Beyonce", listOf(";")),
        )
        assertEquals(
            listOf("A", "B"),
            LibraryPolicy.split("\u00A0A\u00A0 ; \u2003B\u3000", listOf(";")),
        )
    }

    @Test
    fun D_DOM_08_normalization_key_folds_accents_and_whitespace() {
        assertEquals("duong nang", LibraryPolicy.normalizationKey("  Đường   Nắng "))
        assertEquals("bjork", LibraryPolicy.normalizationKey("Björk"))
        assertEquals("bjork", LibraryPolicy.normalizationKey("Bjo\u0308rk"))
        // Swift Character.isWhitespace collapses both non-breaking spaces.
        assertEquals("a b", LibraryPolicy.normalizationKey("A\u00A0B"))
        assertEquals("a b", LibraryPolicy.normalizationKey("A\u202FB"))
        assertEquals("a b", LibraryPolicy.normalizationKey("\u2003A\u2003B\u3000"))
    }

    @Test
    fun D_DOM_09_sort_key_is_natural_and_article_insensitive() {
        assertEquals("Track 0002", LibraryPolicy.sort("The Track 2"))
        assertEquals("Apple", LibraryPolicy.sort("An Apple"))
        assertEquals("0012 Apples", LibraryPolicy.sort("!!! 12 Apples"))
        // Swift drops a leading Character while all of its scalars are
        // punctuation, symbols or whitespace (Library.swift:161-173).
        assertEquals("0002", LibraryPolicy.sort("\uD83D\uDCBF 2"))
        assertEquals("0012", LibraryPolicy.sort("\uD83D\uDCBF 12"))
        assertEquals("Song\u201D", LibraryPolicy.sort("\u201CSong\u201D"))
        assertEquals("Song", LibraryPolicy.sort("\u00A0Song"))
        assertEquals("Song", LibraryPolicy.sort("Song\u00A0"))
        // Swift's article regex uses Unicode `\s`, including U+00A0.
        assertEquals("Track 0002", LibraryPolicy.sort("The\u00A0Track 2"))
    }

    @Test
    fun D_DOM_10_library_error_cases_are_exact() {
        assertEquals(
            listOf(
                "busy", "duplicateFolder", "coveredFolder", "invalidSettings",
                "invalidMetadata", "unavailableFolder", "storageClosed", "missingTrack",
            ),
            LibraryError.entries.map { it.raw },
        )
    }

    @Test
    fun D_DOM_11_audio_quality_format_mapping() {
        assertEquals(AudioQuality.Lossy, AudioQuality.from("mp3", "", 0, 0))
        assertEquals(AudioQuality.Lossy, AudioQuality.from("aac", "", 0, 0))
        assertEquals(AudioQuality.Lossy, AudioQuality.from("ogg", "", 0, 0))
        assertEquals(AudioQuality.Lossy, AudioQuality.from("opus", "", 0, 0))
        assertEquals(AudioQuality.Dsd, AudioQuality.from("dsf", "", 1, 2_822_400))
        assertEquals(AudioQuality.Dsd, AudioQuality.from("dff", "", 1, 2_822_400))
        assertEquals(AudioQuality.Lossless, AudioQuality.from("m4a", "alac", 16, 44_100))
        assertEquals(AudioQuality.Lossy, AudioQuality.from("m4a", "aac", 16, 44_100))
        assertNull(AudioQuality.from("m4a", "", 16, 44_100))
        assertEquals(AudioQuality.Lossless, AudioQuality.from("flac", "", 16, 44_100))
        // Remaining configured lossless formats (AudioQuality.swift:8-14).
        assertEquals(AudioQuality.Lossless, AudioQuality.from("wav", "", 16, 44_100))
        assertEquals(AudioQuality.Lossless, AudioQuality.from("aiff", "", 16, 44_100))
        assertEquals(AudioQuality.Lossless, AudioQuality.from("ape", "", 16, 44_100))
        assertEquals(AudioQuality.Lossless, AudioQuality.from("wv", "", 16, 44_100))
        assertEquals(AudioQuality.Lossless, AudioQuality.from("mp4", "alac", 16, 44_100))
        assertEquals(AudioQuality.Lossy, AudioQuality.from("mp4", "aac", 16, 44_100))
        assertNull(AudioQuality.from("mp4", "", 16, 44_100))
        // The pinned source maps `aiff` but not the `aif` alias.
        assertNull(AudioQuality.from("aif", "", 16, 44_100))
        assertNull(AudioQuality.from("unknown", "", 16, 44_100))
    }

    @Test
    fun D_DOM_12_lossless_is_promoted_strictly_above_16_bit_or_48_khz() {
        assertEquals(AudioQuality.Lossless, AudioQuality.from("flac", "", 16, 48_000))
        assertEquals(AudioQuality.HiRes, AudioQuality.from("flac", "", 24, 44_100))
        assertEquals(AudioQuality.HiRes, AudioQuality.from("flac", "", 16, 48_001))
        // Long sample rates above Int range must not narrow before comparison.
        assertEquals(AudioQuality.HiRes, AudioQuality.from("flac", "", 16, 3_000_000_000L))
    }

    @Test
    fun D_DOM_13_playback_state_raw_values() {
        assertEquals(listOf("playing", "paused", "stopped"), PlaybackState.entries.map { it.raw })
        assertEquals("\"playing\"", Json.encodeToString(PlaybackState.serializer(), PlaybackState.Playing))
        assertEquals(PlaybackState.Paused, Json.decodeFromString(PlaybackState.serializer(), "\"paused\""))
    }

    @Test
    fun D_DOM_14_repeat_mode_raw_values_and_cycle() {
        assertEquals(listOf("off", "one", "all"), RepeatMode.entries.map { it.raw })
        assertEquals(RepeatMode.All, RepeatMode.Off.next())
        assertEquals(RepeatMode.One, RepeatMode.All.next())
        assertEquals(RepeatMode.Off, RepeatMode.One.next())
        assertEquals("\"off\"", Json.encodeToString(RepeatMode.serializer(), RepeatMode.Off))
        assertEquals(RepeatMode.Off, Json.decodeFromString(RepeatMode.serializer(), "\"Off\""))
        assertEquals(RepeatMode.All, Json.decodeFromString(RepeatMode.serializer(), "\"all\""))
    }

    @Test
    fun D_DOM_15_queue_capacity_defaults_and_truncates_without_dropping_current() {
        val ids = (0..1_100).map { "t$it" }
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        assertEquals(1_000, queue.maxSize)
        queue.play(PlaybackRequest(ids))
        assertEquals(1_000, queue.snapshot().activeTrackIds.size)
        assertEquals("t0", queue.snapshot().currentTrackId)

        queue.setMaxSize(3)
        assertEquals(3, queue.snapshot().activeTrackIds.size)
        assertEquals("t0", queue.snapshot().currentTrackId)

        val restored = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        restored.setMaxSize(2)
        restored.restore(PlaybackQueueSnapshot(ids, ids, 0))
        assertEquals(2, restored.snapshot().activeTrackIds.size)

        val appended = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        appended.setMaxSize(2)
        appended.play(PlaybackRequest(listOf("a", "b")))
        appended.append(listOf("c"))
        assertEquals(listOf("a", "c"), appended.snapshot().activeTrackIds)
        assertEquals("a", appended.snapshot().currentTrackId)
    }

    @Test
    fun D_DOM_15_append_batch_excludes_existing_ids_before_trimming() {
        // PlaybackQueueTests.swift:62-72, IDs supplied by vectors/queue.json.
        val vectorIds = queueVectorStrings()
        listOf("current", "future", "history", "one", "two", "three").forEach {
            assertTrue(it in vectorIds, "$it is missing from the queue vector")
        }
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.setMaxSize(3)
        queue.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("current", "future", "history"),
                activeTrackIds = listOf("history", "current", "future"),
                currentIndex = 1,
                shuffle = true,
            ),
        )
        queue.append(listOf("future", "one", "one", "two", "three"))
        assertEquals(listOf("current", "one", "two"), queue.snapshot().activeTrackIds)
        assertEquals("current", queue.snapshot().currentTrackId)
        queue.setShuffle(false)
        assertEquals(listOf("current", "one", "two"), queue.snapshot().activeTrackIds)

        // PlaybackQueueTests.swift:54-60.
        val single = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        single.setMaxSize(2)
        single.play(PlaybackRequest(listOf("a", "b"), 0))
        single.append(listOf("c"))
        assertEquals(listOf("a", "c"), single.snapshot().activeTrackIds)
        assertEquals("a", single.snapshot().currentTrackId)
    }

    @Test
    fun D_DOM_15_play_next_batch_moves_existing_tracks_at_capacity() {
        // PlaybackQueueTests.swift:32-45.
        val ids = queueVectorStrings()
        listOf("current", "future", "history", "last").forEach {
            assertTrue(it in ids, "$it is missing from the queue vector")
        }
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.setMaxSize(4)
        queue.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("current", "future", "history", "last"),
                activeTrackIds = listOf("history", "current", "future", "last"),
                currentIndex = 1,
                shuffle = true,
            ),
        )
        queue.playNext(listOf("current", "future", "new", "future", "history", "extra"))
        assertEquals(listOf("current", "future", "new", "history"), queue.snapshot().activeTrackIds)
        assertEquals("current", queue.snapshot().currentTrackId)
        queue.setShuffle(false)
        assertEquals(listOf("current", "future", "new", "history"), queue.snapshot().activeTrackIds)
    }

    @Test
    fun D_DOM_15_shuffled_restore_filters_whole_order_and_validates_shuffle() {
        val vectorIds = queueVectorStrings()
        listOf("a", "b", "c", "current").forEach {
            assertTrue(it in vectorIds, "$it is missing from the queue vector")
        }
        val valid = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        valid.setMaxSize(3)
        valid.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("a", "b", "c"),
                activeTrackIds = listOf("c", "current", "a", "b"),
                currentIndex = 2,
                shuffle = true,
            ),
        )
        assertEquals(listOf("c", "a", "b"), valid.snapshot().activeTrackIds)
        assertEquals("a", valid.snapshot().currentTrackId)
        assertTrue(valid.snapshot().shuffle)

        val invalid = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        invalid.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("a", "b"),
                activeTrackIds = listOf("a"),
                currentIndex = 0,
                shuffle = true,
            ),
        )
        assertEquals(listOf("a", "b"), invalid.snapshot().activeTrackIds)
        assertEquals("a", invalid.snapshot().currentTrackId)
        assertEquals(false, invalid.snapshot().shuffle)
    }

    @Test
    fun D_DOM_15_desktop_restore_missing_or_ordinary_unselected_id_stays_unselected() {
        val missing = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        missing.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("a", "b"),
                activeTrackIds = listOf("c"),
                currentIndex = 0,
            ),
        )
        assertEquals(-1, missing.snapshot().currentIndex)
        assertNull(missing.snapshot().currentTrackId)

        val unselected = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        unselected.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("a", "b"),
                activeTrackIds = listOf("a", "b"),
                currentIndex = -1,
            ),
        )
        assertEquals(-1, unselected.snapshot().currentIndex)
        assertNull(unselected.snapshot().currentTrackId)

        val pastEnd = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        pastEnd.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("a", "b"),
                activeTrackIds = listOf("a", "b"),
                currentIndex = 2,
            ),
        )
        assertEquals(2, pastEnd.snapshot().currentIndex)
        assertNull(pastEnd.snapshot().currentTrackId)

        val emptyActive = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        emptyActive.restore(
            PlaybackQueueSnapshot(
                originalTrackIds = listOf("a", "b"),
                activeTrackIds = emptyList(),
                currentIndex = 0,
            ),
        )
        assertEquals(-1, emptyActive.snapshot().currentIndex)
        assertNull(emptyActive.snapshot().currentTrackId)
    }

    @Test
    fun D_DOM_15_restore_preserves_past_end_stopped_cursor() {
        val ids = queueIds().take(2)
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.restore(PlaybackQueueSnapshot(originalTrackIds = ids, activeTrackIds = ids, currentIndex = ids.size))
        assertEquals(ids.size, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        // The stopped item stays displayable, and the reference cursor still
        // steps back onto the final track rather than the first one.
        assertEquals(QueueTransition.Play(ids[1]), queue.previous())
    }

    @Test
    fun D_DOM_15_zero_capacity_play_leaves_an_empty_queue() {
        // PlaybackQueue.swift:33-39 replaces with prefix(0) and index -1.
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.setMaxSize(0)
        assertEquals(QueueTransition.Stop, queue.play(PlaybackRequest(listOf("a", "b"), 1)))
        assertEquals(emptyList(), queue.snapshot().originalTrackIds)
        assertEquals(emptyList(), queue.snapshot().activeTrackIds)
        assertEquals(-1, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)

        assertEquals(QueueTransition.Stop, queue.playShuffled(PlaybackRequest(listOf("a", "b"))))
        assertEquals(emptyList(), queue.snapshot().activeTrackIds)
        assertEquals(-1, queue.snapshot().currentIndex)
    }

    @Test
    fun D_DOM_16_next_and_previous_follow_repeat_rules() {
        val ids = queueIds().take(3)
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.play(PlaybackRequest(ids))
        assertEquals(ids[1], queue.peekNext())
        queue.setRepeatMode(RepeatMode.One)
        assertEquals(ids[0], queue.peekNext())
        queue.setRepeatMode(RepeatMode.Off)
        queue.next()
        queue.next()
        assertNull(queue.peekNext())
        queue.setRepeatMode(RepeatMode.All)
        assertEquals(ids[0], queue.peekNext())

        queue.select(ids[0])
        queue.setRepeatMode(RepeatMode.Off)
        queue.previous()
        assertEquals(ids[0], queue.snapshot().currentTrackId)
        queue.setRepeatMode(RepeatMode.All)
        queue.previous()
        assertEquals(ids[2], queue.snapshot().currentTrackId)

        queue.select(ids[1])
        queue.setRepeatMode(RepeatMode.One)
        queue.previous()
        assertEquals(ids[0], queue.snapshot().currentTrackId)
    }

    @Test
    fun D_DOM_16_previous_after_repeat_off_exhaustion_plays_final_track() {
        val ids = queueIds().take(2)
        assertEquals(2, ids.size)
        val queue = PlaybackQueue(rulesMode = QueueRulesMode.Desktop)
        queue.play(PlaybackRequest(ids, 0))
        assertEquals(QueueTransition.Play(ids[1]), queue.next())
        assertEquals(QueueTransition.StopAtCurrent, queue.next())
        // PlaybackQueue.swift:59 leaves index == order.count after exhaustion.
        assertEquals(2, queue.snapshot().currentIndex)
        assertNull(queue.snapshot().currentTrackId)
        assertNull(queue.peekNext())
        // PlaybackQueue.swift:63-67: Previous from index 2 returns b, not a.
        assertEquals(QueueTransition.Play(ids[1]), queue.previous())
        assertEquals(ids[1], queue.snapshot().currentTrackId)

        // Repeat one re-anchors a past-the-end cursor on the last item.
        assertEquals(QueueTransition.StopAtCurrent, queue.next())
        queue.setRepeatMode(RepeatMode.One)
        assertEquals(QueueTransition.Play(ids[1]), queue.next())

        // Repeat all wraps look-ahead to the first item, but Previous from a
        // past-the-end cursor steps onto the final item.
        queue.setRepeatMode(RepeatMode.Off)
        assertEquals(QueueTransition.StopAtCurrent, queue.next())
        queue.setRepeatMode(RepeatMode.All)
        assertEquals(ids[0], queue.peekNext())
        assertEquals(QueueTransition.Play(ids[1]), queue.previous())
    }

    @Test
    fun D_DOM_17_lexorank_fixed_values_match_vectors() {
        val literals = lexoLiterals()
        assertEquals(literals[0], LexoRank.min.toString())
        assertEquals(literals[1], LexoRank.max.toString())
        assertEquals(literals[2], LexoRank.middle.toString())
        assertEquals(literals[3], LexoRank.min.between(LexoRank.min.next()).toString())
        val previous = LexoRank.max.previous()
        val between = LexoRank.max.between(previous)
        assertEquals(literals[4], between.toString())
        // PlaylistTests.swift:297 keeps the desktop lexical ordering assertion.
        assertTrue(previous.toString() < between.toString())
        assertTrue(between.toString() < LexoRank.max.toString())
    }

    @Test
    fun D_DOM_18_lexorank_between_vectors() {
        val literals = lexoLiterals()
        for ((leftStep, rightStep, expected) in listOf(
            Triple(0, 1, "0|0i0000:"),
            Triple(1, 0, "0|0i0000:"),
            Triple(3, 5, "0|10000o:"),
            Triple(5, 3, "0|10000o:"),
            Triple(15, 30, "0|10004s:"),
            Triple(31, 32, "0|10006s:"),
            Triple(100, 200, "0|1000x4:"),
            Triple(200, 100, "0|1000x4:"),
        )) {
            assertTrue(literals.contains(expected), "$expected is not in the T001 vector")
            var left = LexoRank.min
            var right = LexoRank.min
            repeat(leftStep) { left = left.next() }
            repeat(rightStep) { right = right.next() }
            assertEquals(expected, left.between(right).toString(), "$leftStep,$rightStep")
        }
    }

    @Test
    fun D_DOM_19_invalid_lexorank_strings_are_rejected() {
        val literals = lexoLiterals()
        assertNull(LexoRank.parse("badformat"))
        assertNull(LexoRank.parse("9|000000:"))
        assertNull(LexoRank.parse("0|00:00:"))
        assertEquals(LexoRank.middle, LexoRank.parse(literals[2]))
        assertFailsWith<InvalidRankException> { LexoRank.min.between(LexoRank.min) }
        assertFailsWith<InvalidRankException> { LexoRank.min.between(LexoRank.min.inNextBucket()) }
    }

    @Test
    fun D_DOM_32_metadata_dates_and_numbers_validate_without_a_year_field() {
        for (date in listOf("", "1998", "2024-02", "2024-02-29")) {
            val update = MetadataUpdate(releaseDate = date, originalDate = date)
            update.validate()
        }
        for (date in listOf(
            "0000", "2023-02-29", "2024-13", "24", "2024-1", "2024-01-32",
            "2024-01-01T12:00:00Z", "2024-00", "2024-01-00",
        )) {
            val update = MetadataUpdate(releaseDate = date)
            assertEquals(
                MetadataEditError.InvalidDate,
                assertFailsWith<MetadataEditException> { update.validate() }.error,
                date,
            )
        }
        for (number in listOf(-1)) {
            val update = MetadataUpdate(trackNumber = number)
            assertEquals(
                MetadataEditError.InvalidNumber,
                assertFailsWith<MetadataEditException> { update.validate() }.error,
            )
        }
        val nul = MetadataUpdate(title = "bad\u0000title")
        assertEquals(LibraryError.InvalidMetadata, assertFailsWith<LibraryException> { nul.validate() }.error)
    }

    @Test
    fun D_DOM_32_partial_date_parser_accepts_timestamp_suffixes() {
        // LibraryTests.swift:223 feeds a tagged timestamp; PartialMetadataDate
        // keeps the date part and accepts the suffixes below (MetadataUpdate.swift:70-84).
        for ((raw, expected) in listOf(
            "2024-02-29T13:05:00Z" to "2024-02-29",
            "2024-02-29 13:05" to "2024-02-29",
            "2024-02-29T13:05:00.123+02:00" to "2024-02-29",
            "2024-02-29T13:05:00+0200" to "2024-02-29",
            " 1998-05 " to "1998-05",
            "\u00A01998-05\u00A0" to "1998-05",
        )) {
            assertEquals(expected, PartialMetadataDate.parse(raw), raw)
        }
        assertNull(PartialMetadataDate.parse("2024-02T13:05:00Z"))
        assertNull(PartialMetadataDate.parse("2024-02-29T13:05:00Europe/Warsaw"))
    }

    @Test
    fun D_DOM_33_theme_colors_parse_and_compute_foreground() {
        assertEquals("#E11D48", ThemeColors.fallback.vibrant)
        assertEquals("#6B7280", ThemeColors.fallback.muted)
        assertEquals("#1F2937", ThemeColors.fallback.dominant)
        assertEquals("#1F2937", ThemeColors.fallback.backdrop)
        assertEquals("#EA580C", ThemeColor.parse(" #ea580c ")?.hex)
        assertEquals("#EA580C", ThemeColor.parse("\u00A0#ea580c\u00A0")?.hex)
        assertEquals("#FFFFFF", ThemeColor.parse("#EA580C")?.foreground)
        assertEquals("#FFFFFF", ThemeColor.parse("#E11D48")?.foreground)
        assertEquals("#18181B", ThemeColor.parse("#FEF3C7")?.foreground)
        assertEquals("#18181B", ThemeColor.parse("#FFFFFF")?.foreground)
        for (invalid in listOf("#F00", "#12345678", "red", "#GG0000", "#１２３４５６")) {
            assertNull(ThemeColor.parse(invalid), invalid)
        }
    }

    @Test
    fun D_TST_17_required_lexorank_vectors_are_present_and_reproduced() {
        val literals = lexoLiterals()
        for (expected in listOf("0|0i0000:", "0|10000o:", "0|10004s:", "0|10006s:", "0|1000x4:")) {
            assertTrue(literals.contains(expected), "$expected is missing from the T001 vector")
        }
        var left = LexoRank.min
        var right = LexoRank.min
        repeat(100) { left = left.next() }
        repeat(200) { right = right.next() }
        assertEquals("0|1000x4:", left.between(right).toString())
    }

    private fun lexoLiterals(): List<String> = vectorStrings("lexorank", "PlaylistTests#testLexoRankMatchesDesktopVectors")

    private fun queueVectorStrings(): List<String> = vectorStrings("queue", "PlaybackQueueTests")

    private fun queueIds(): List<String> =
        queueVectorStrings().filter { it.length == 1 && it[0] in 'a'..'z' }.ifEmpty {
            error("queue vector has no track IDs")
        }

    private fun vectorStrings(name: String, key: String): List<String> {
        val value = Json.parseToJsonElement(readVector(name)).jsonObject.getValue(key).jsonArray
        return value.mapNotNull { it.jsonPrimitive.content.trim('"') }
    }
}
