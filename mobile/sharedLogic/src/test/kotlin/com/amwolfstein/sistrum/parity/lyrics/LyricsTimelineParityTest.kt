package com.amwolfstein.sistrum.parity.lyrics

import com.amwolfstein.sistrum.lyrics.LyricAuxiliaryText
import com.amwolfstein.sistrum.lyrics.LyricLine
import com.amwolfstein.sistrum.lyrics.LyricWord
import com.amwolfstein.sistrum.lyrics.LyricsAuxiliaryChoices
import com.amwolfstein.sistrum.lyrics.LyricsAuxiliaryTrackId
import com.amwolfstein.sistrum.lyrics.LyricsAuxiliaryTracks
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsInterlude
import com.amwolfstein.sistrum.lyrics.LyricsTimeline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ports of the pinned desktop `LyricsTimelineTests`, `KaraokeLyricsTextTests` and auxiliary tests. */
class LyricsTimelineParityTest {
    @Test
    fun D_LYR_22_active_line_is_last_started_and_gaps_do_not_keep_the_previous_line() {
        val timeline = LyricsTimeline(listOf(line(1_000, 2_000), line(8_999, 10_000)), LyricsFormat.LRC)
        assertEquals(LyricsTimeline.Frame(focus = LyricsTimeline.Row.Group(0)), timeline.frame(0.0))
        assertEquals(LyricsTimeline.Frame(highlighted = setOf(0), focus = LyricsTimeline.Row.Group(0)), timeline.frame(8_998.0))
        assertEquals(LyricsTimeline.Frame(setOf(1), setOf(1), LyricsTimeline.Row.Group(1)), timeline.frame(8_999.0))
        assertEquals(LyricsTimeline.Frame(focus = LyricsTimeline.Row.Group(1)), timeline.frame(20_000.0))
        assertEquals(emptySet<Int>(), timeline.frame(20_000.0).playing)
    }

    @Test
    fun D_LYR_22_overlapping_duet_groups_and_interludes_use_latest_end() {
        val duet = line(19_000, 20_000).copy(isDuet = true)
        val timeline = LyricsTimeline(listOf(line(7_000, 12_000), line(8_000, 9_000), duet), LyricsFormat.TTML)
        assertEquals(
            LyricsTimeline.Row.Interlude(LyricsInterlude(0.0, 7_000.0, 0)),
            timeline.frame(0.0).focus,
        )
        assertEquals(setOf(0), timeline.frame(7_000.0).playing)
        assertEquals(setOf(0, 1), timeline.frame(8_999.0).playing)
        assertEquals(setOf(0), timeline.frame(9_000.0).playing)
        assertEquals(setOf(0, 1), timeline.frame(11_999.0).highlighted)
        val gap = LyricsInterlude(12_000.0, 19_000.0, 2)
        assertEquals(LyricsTimeline.Frame(focus = LyricsTimeline.Row.Interlude(gap)), timeline.frame(12_000.0))
        assertEquals(listOf(LyricsTimeline.Row.Interlude(gap), LyricsTimeline.Row.Group(2)), timeline.rows.takeLast(2))
        assertEquals(setOf(2), timeline.frame(19_000.0).highlighted)
        assertEquals(LyricsTimeline.Frame(focus = LyricsTimeline.Row.Group(2)), timeline.frame(20_000.0))
        assertEquals(LyricsTimeline.Row.Group(0), timeline.frame(8_000.0).focus)
    }

    @Test
    fun D_LYR_23_word_highlighting_advances_by_word_start_and_end() {
        assertEquals(0.0, LyricsTimeline.wordProgress(1_000, 1_400, 999.0))
        assertEquals(0.0, LyricsTimeline.wordProgress(1_000, 1_400, 1_000.0))
        assertEquals(0.25, LyricsTimeline.wordProgress(1_000, 1_400, 1_100.0))
        assertEquals(0.75, LyricsTimeline.wordProgress(1_000, 1_400, 1_300.0))
        assertEquals(1.0, LyricsTimeline.wordProgress(1_000, 1_400, 1_400.0))
        assertEquals(1.0, LyricsTimeline.wordProgress(1_000, 1_400, 2_000.0))
        assertEquals(0.0, LyricsTimeline.wordProgress(1_000, 1_000, 999.0))
        assertEquals(1.0, LyricsTimeline.wordProgress(1_000, 1_000, 1_000.0))
    }

    @Test
    fun D_LYR_24_backward_seek_updates_line_and_word_without_animation_state() {
        val timeline =
            LyricsTimeline(
                listOf(
                    line(1_000, 2_000),
                    LyricLine(
                        words = listOf(LyricWord(2_000, 2_500, "a "), LyricWord(2_500, 3_000, "b")),
                        startTime = 2_000,
                        endTime = 3_000,
                    ),
                ),
                LyricsFormat.LRC,
            )
        assertEquals(LyricsTimeline.Row.Group(1), timeline.frame(2_750.0).focus)
        assertEquals(LyricsTimeline.Row.Group(0), timeline.frame(1_500.0).focus)
        assertEquals(0.0, LyricsTimeline.wordProgress(2_000, 2_500, 1_500.0))
        assertEquals(1.0, LyricsTimeline.wordProgress(2_000, 2_500, 3_000.0))
        // Repeated samples at the same seek position are identical: nothing carries over.
        assertEquals(timeline.frame(1_500.0), timeline.frame(1_500.0))
    }

    @Test
    fun D_LYR_25_auxiliary_tracks_are_matched_by_language_and_index_not_merged() {
        val timeline =
            LyricsTimeline(
                listOf(
                    line(1_000, 2_000).copy(
                        translations = listOf(LyricAuxiliaryText(null, " One "), LyricAuxiliaryText(null, "Two")),
                        romanizations = listOf(LyricAuxiliaryText("ja-Latn", "kon")),
                    ),
                    line(2_000, 3_000).copy(
                        translations = listOf(LyricAuxiliaryText("en", "Hi"), LyricAuxiliaryText("en", "Dup")),
                    ),
                ),
                LyricsFormat.TTML,
            )
        val tracks = LyricsAuxiliaryTracks(timeline)
        assertEquals(
            listOf(
                LyricsAuxiliaryTrackId.Untagged(1),
                LyricsAuxiliaryTrackId.Untagged(2),
                LyricsAuxiliaryTrackId.Language("en"),
            ),
            tracks.translations,
        )
        assertEquals(listOf(LyricsAuxiliaryTrackId.Language("ja-Latn")), tracks.romanizations)
        val choices = LyricsAuxiliaryChoices(translation = LyricsAuxiliaryTrackId.Untagged(1))
        assertEquals("One", tracks.lines[0][0].translation(choices))
        assertEquals(
            "Hi",
            tracks.lines[1][0].translation(choices.copy(translation = LyricsAuxiliaryTrackId.Language("en"))),
        )
        assertTrue(tracks.hasSelection(choices))
        assertFalse(tracks.hasSelection(LyricsAuxiliaryChoices(romanization = LyricsAuxiliaryTrackId.Language("ko"))))
        // The main line text is untouched by the selected auxiliary track.
        assertEquals("Lyrics", timeline.groups[0].lines[0].text)
    }

    @Test
    fun D_LYR_23_D_LYR_26_render_time_pins_inactive_rows_without_changing_word_progress_or_dots() {
        val group =
            LyricsTimeline.Group(
                listOf(
                    LyricLine(
                        words = listOf(LyricWord(900, 1_500, "a "), LyricWord(1_500, 2_300, "b")),
                        startTime = 1_000,
                        endTime = 2_000,
                    ),
                ),
            )
        assertEquals(group.renderTime(0.0), group.renderTime(899.0))
        assertEquals(group.renderTime(2_300.0), group.renderTime(60_000.0))
        assertEquals(1_200.0, group.renderTime(1_200.0))
        assertEquals(group.renderTime(60_000.0) + 500, group.renderTime(60_000.0, trailingDuration = 500.0))
        var time = 0.0
        while (time <= 3_000) {
            for (word in group.lines[0].words) {
                assertEquals(
                    LyricsTimeline.wordProgress(word.startTime, word.endTime, time),
                    LyricsTimeline.wordProgress(word.startTime, word.endTime, group.renderTime(time)),
                )
            }
            time += 50
        }

        val gap = LyricsInterlude(2_000.0, 10_000.0, 0)
        assertEquals(gap.renderTime(0.0), gap.renderTime(1_999.0))
        assertEquals(gap.renderTime(10_000.0), gap.renderTime(20_000.0))
        for (sample in 0..12_000 step 250) {
            for (dot in 0 until LyricsInterlude.DOT_COUNT) {
                assertEquals(gap.isDotLit(dot, sample.toDouble()), gap.isDotLit(dot, gap.renderTime(sample.toDouble())))
            }
        }
    }

    @Test
    fun D_LYR_22_interlude_lights_dots_in_the_last_three_seconds() {
        val gap = LyricsInterlude(2_000.0, 10_000.0, 0)

        fun dots(time: Double) = (0 until LyricsInterlude.DOT_COUNT).map { gap.isDotLit(it, time) }
        assertEquals(listOf(false, false, false), dots(6_999.0))
        assertEquals(listOf(true, false, false), dots(7_000.0))
        assertEquals(listOf(true, false, false), dots(7_999.0))
        assertEquals(listOf(true, true, false), dots(8_000.0))
        assertEquals(listOf(true, true, true), dots(9_999.0))
        assertEquals(listOf(false, false, false), dots(10_000.0))
        assertEquals(listOf(false, false, false), dots(10_001.0))
    }

    private fun line(
        start: Int,
        end: Int,
    ) = LyricLine(words = listOf(LyricWord(start, end, "Lyrics")), startTime = start, endTime = end)
}
