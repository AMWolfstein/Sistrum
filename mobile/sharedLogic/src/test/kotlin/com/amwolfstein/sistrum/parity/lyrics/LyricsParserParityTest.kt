package com.amwolfstein.sistrum.parity.lyrics

import com.amwolfstein.sistrum.lyrics.LrcLyricsParser
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricLine
import com.amwolfstein.sistrum.lyrics.LyricWord
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.LyricsParsingText
import com.amwolfstein.sistrum.lyrics.LyricsPlaybackContent
import com.amwolfstein.sistrum.lyrics.LyricsTimeline
import com.amwolfstein.sistrum.lyrics.PrepareLyrics
import com.amwolfstein.sistrum.lyrics.TtmlLyricsParser
import com.amwolfstein.sistrum.lyrics.completedLyricsFormats
import com.amwolfstein.sistrum.lyrics.formatLyricsSource
import com.amwolfstein.sistrum.lyrics.mobileFormat
import com.amwolfstein.sistrum.lyrics.sidecarExtension
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Ports of the pinned desktop `LyricsParserTests` plus the format-sidecar helpers. */
class LyricsParserParityTest {
    @Test
    fun D_LYR_08_D_LYR_20_all_nine_formats_keep_the_desktop_parse_shape() {
        val samples =
            linkedMapOf(
                LyricsFormat.TTML to
                    "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"1s\" end=\"2s\">Hi</p></div></body></tt>",
                LyricsFormat.LQE to "[lyrics: format@Lyricify Syllable]\n[4]Hi (1000,500)there(1500,500)",
                LyricsFormat.LYS to "[4]Hi (1000,500)there(1500,500)",
                LyricsFormat.YRC to "[1000,1000](1000,500,0)Hi (1500,500,0)there",
                LyricsFormat.QRC to "[1000,1000]Hi (1000,500)there(1500,500)",
                LyricsFormat.SPL to "[00:01.00]<00:01.00>Hi <00:01.50>there<00:02.00>",
                LyricsFormat.LRC to "[00:01.00]Hi",
                LyricsFormat.LYL to "[type:LyricifyLines]\n[1000,2000]Hi there",
                LyricsFormat.PLAIN_TEXT to "Line one\n\n line two \n",
            )
        assertEquals(LyricsFormat.entries.toSet(), samples.keys)

        for ((format, content) in samples) {
            val parsed = PrepareLyrics.parse(content, format)
            when (format) {
                LyricsFormat.PLAIN_TEXT -> {
                    assertTrue(parsed.lines.isEmpty())
                    assertTrue(parsed.metadata.isEmpty())
                }

                LyricsFormat.TTML, LyricsFormat.LRC, LyricsFormat.SPL,
                LyricsFormat.YRC, LyricsFormat.QRC, LyricsFormat.LYS, LyricsFormat.LQE,
                -> {
                    val line = parsed.lines.single()
                    val expected = if (format == LyricsFormat.TTML || format == LyricsFormat.LRC) "Hi" else "Hi there"
                    assertEquals(1_000, line.startTime, format.name)
                    // The LRC/SPL family gives a lone line the maximum timestamp.
                    assertEquals(if (format == LyricsFormat.LRC) LrcLyricsParser.MAX_TIMESTAMP else 2_000, line.endTime, format.name)
                    assertEquals(expected, line.text, format.name)
                    assertEquals(format !in setOf(LyricsFormat.TTML, LyricsFormat.LRC), line.words.size > 1, format.name)
                    assertFalse(line.isBG)
                }

                LyricsFormat.LYL -> {
                    val line = parsed.lines.single()
                    assertEquals(LyricWord(1_000, 2_000, "Hi there"), line.words.single())
                    assertEquals(1_000, line.startTime)
                    assertEquals(2_000, line.endTime)
                }
            }
            // The parse result always carries ordered lines with start/end/words/isBG/isDuet and
            // flat metadata entries; no format invents fields.
            assertNotNull(parsed.lines)
            assertNotNull(parsed.metadata)
            for (line in parsed.lines) {
                assertTrue(line.endTime >= line.startTime)
                assertTrue(line.words.all { it.endTime >= it.startTime })
            }
        }
    }

    @Test
    fun D_LYR_09_plain_text_is_kept_verbatim_and_never_synthesizes_timings() {
        val text = "Line one\n\n  line two  \n"
        val playback = PrepareLyrics(Lyric(text, "test", LyricsFormat.PLAIN_TEXT))
        assertEquals(LyricsPlaybackContent.Plain(text), playback)
        assertEquals(emptyList<LyricLine>(), PrepareLyrics.parse(text, LyricsFormat.PLAIN_TEXT).lines)
    }

    @Test
    fun D_LYR_10_D_LYR_11_LRC_timestamps_metadata_and_pinned_offset_behavior() {
        val result =
            LrcLyricsParser.parse(
                "[ti:Song]\r\n[AR:A]\r\n[ar:B]\r\n[ar:A]\r\n[offset:-250]\r\n# comment\r\n// note\r\n" +
                    "[00:01.00]<00:01.00>Hi <00:01.50>there<00:02.00>\r\n" +
                    "[00:03.2]Plain line\r\n[00:05.00]Last\r\n[999:59.999]Maximum",
            )

        assertEquals(
            listOf(
                "ti" to listOf("Song"),
                "ar" to listOf("A", "B"),
                "offset" to listOf("-250"),
            ),
            result.metadata.map { it.key to it.values },
        )
        assertEquals(listOf(1_000, 3_200, 5_000, LrcLyricsParser.MAX_TIMESTAMP), result.lines.map { it.startTime })
        assertEquals(
            listOf(LyricWord(1_000, 1_500, "Hi "), LyricWord(1_500, 2_000, "there")),
            result.lines[0].words,
        )
        assertEquals(2_000, result.lines[0].endTime)
        assertEquals(listOf(LyricWord(3_200, 5_000, "Plain line")), result.lines[1].words)
        // Pinned desktop source stores `offset` but does not apply it to line times.
        assertEquals(1_000, result.lines[0].startTime)
    }

    @Test
    fun D_LYR_10_short_millisecond_parts_are_right_padded_and_overflow_is_rejected() {
        val parsed = LrcLyricsParser.parse("[00:01.1]a\n[00:02.123456]b\n[1000:00.000]c")
        assertEquals(listOf(1_100, 2_123), parsed.lines.map { it.startTime })
        // Four-digit minute values do not match the pinned timestamp grammar.
        assertEquals(2, parsed.lines.size)
    }

    @Test
    fun D_LYR_12_SPL_uses_the_LRC_parser_and_keeps_word_timing() {
        val result =
            LrcLyricsParser.parse(
                "[ti:Song]\n// SPL can mix square and angle timestamps.\n" +
                    "[00:01.00]One [00:02.00]two <00:03.00>three[00:04.00]\n[00:01.00]Một hai ba",
            )
        assertEquals(listOf("One two three"), result.lines.map { it.text })
        assertEquals(
            listOf(
                LyricWord(1_000, 2_000, "One "),
                LyricWord(2_000, 3_000, "two "),
                LyricWord(3_000, 4_000, "three"),
            ),
            result.lines[0].words,
        )
        assertEquals("Một hai ba", result.lines[0].translatedLyric)
        assertEquals(LyricsFormat.LRC, LyricsFormat.SPL.mobileFormat)
    }

    @Test
    fun D_LYR_13_YRC_absolute_and_qrc_suffix_word_timings() {
        val yrc =
            PrepareLyrics.parse(
                "{\"t\":0,\"c\":[]}\r\n[1000,1200](1100,350,0)Hi (1500,500,0)there(x)\r\n" +
                    "[1500,500](1500,200,0)（oh (1700,300,0)yeah）",
                LyricsFormat.YRC,
            )
        assertEquals(
            listOf(
                LyricLine(
                    words = listOf(LyricWord(1_100, 1_450, "Hi "), LyricWord(1_500, 2_000, "there(x)")),
                    startTime = 1_000,
                    endTime = 2_200,
                ),
                LyricLine(
                    words = listOf(LyricWord(1_500, 1_700, "oh "), LyricWord(1_700, 2_000, "yeah")),
                    isBG = true,
                    startTime = 1_500,
                    endTime = 2_000,
                ),
            ),
            yrc.lines,
        )

        val qrc =
            PrepareLyrics.parse(
                "[ti:Song]\r\n[1000,1200]  A(x)B(1100,350) C(1500,500)\r\n" +
                    "[1500,500]（oh(1500,200) yeah）(1700,300)",
                LyricsFormat.QRC,
            )
        assertEquals(
            listOf(
                LyricLine(
                    words = listOf(LyricWord(1_100, 1_450, "A(x)B"), LyricWord(1_500, 2_000, " C")),
                    startTime = 1_000,
                    endTime = 2_200,
                ),
                LyricLine(
                    words = listOf(LyricWord(1_500, 1_700, "oh"), LyricWord(1_700, 2_000, " yeah")),
                    isBG = true,
                    startTime = 1_500,
                    endTime = 2_000,
                ),
            ),
            qrc.lines,
        )
    }

    @Test
    fun D_LYR_13_YRC_and_QRC_skip_untimed_and_overflowing_words() {
        assertEquals(
            listOf(LyricWord(0, 10, "Valid")),
            PrepareLyrics
                .parse(
                    "[0,10]No word timestamps\n[0,10](0,10,1)Unsupported timestamp\n[0,10](0,10,0)\n" +
                        "[-1,10](0,10,0)Invalid start\n[${Int.MAX_VALUE},1](0,10,0)Overflowing line end\n" +
                        "[0,10](${Int.MAX_VALUE},1,0)Overflowing word end\n[0,10](0,10,0)Valid",
                    LyricsFormat.YRC,
                ).lines
                .single()
                .words,
        )
        assertEquals(
            listOf(LyricWord(0, 10, "Valid")),
            PrepareLyrics
                .parse(
                    "[0,10]No word timestamps\n[0,10]YRC stamp(0,10,0)\n[0,10](0,10)\n" +
                        "[${Int.MAX_VALUE},1]Overflowing line end(0,10)\n[0,10]Overflowing word end(${Int.MAX_VALUE},1)\n" +
                        "[0,10]Valid(0,10)",
                    LyricsFormat.QRC,
                ).lines
                .single()
                .words,
        )
    }

    @Test
    fun D_LYR_14_D_TST_22_LYS_syllable_timing_vocal_properties_and_overflow() {
        val result =
            PrepareLyrics.parse(
                """
            [5]Hello(1000,400) world(1500,500)
            [8]（echo(1100,400) back）(1600,300)
            [4](Main)(2100,200)
            [0](Echo)(2200,200)
            [0]Overflow(${Int.MAX_VALUE},1)
            [0]Untimed
            """.trimIndent(),
                LyricsFormat.LYS,
            )

        assertEquals(listOf(false, true, false, true), result.lines.map { it.isBG })
        assertEquals(listOf(true, true, false, false), result.lines.map { it.isDuet })
        assertEquals(listOf(1_000, 1_100, 2_100, 2_200), result.lines.map { it.startTime })
        assertEquals(listOf(2_000, 1_900, 2_300, 2_400), result.lines.map { it.endTime })
        assertEquals(
            listOf(listOf("Hello", " world"), listOf("echo", " back"), listOf("(Main)"), listOf("Echo")),
            result.lines.map { line -> line.words.map { it.word } },
        )
    }

    @Test
    fun D_LYR_15_quick_export_matches_sparse_and_repeated_auxiliary_timestamps() {
        val result =
            PrepareLyrics.parse(
                """
            [Lyricify Quick Export]
            [version:1.0]
            [lyrics: format@Lyricify Syllable]
            [4]A(1000,500)
            [8]B(1000,500)
            [4]C(2000,500)
            [translation: format@LRC]
            [00:00.500]Unmatched
            [00:02.000]Third
            [00:01.000]First
            [00:01.000]Second
            [pronunciation: format@LRC, language@romaji]
            [00:02.000]See
            [notes: example]
            [00:01.000]Ignored
            """.trimIndent(),
                LyricsFormat.LQE,
            )
        assertEquals(listOf("First", "Second", "Third"), result.lines.map { it.translatedLyric })
        assertEquals(listOf("", "", "See"), result.lines.map { it.romanLyric })
        assertEquals(1, result.lines[0].translations.size)
        assertEquals(1, result.lines[2].romanizations.size)
    }

    @Test
    fun D_LYR_16_LYL_line_format_has_no_word_timings_and_rejects_inverted_spans() {
        val result =
            PrepareLyrics.parse(
                "[type:LyricifyLines]\r\n[1000,3000] Hello world \r\n" +
                    "[1500,2000]（ oh yeah ）\n[3000,3000]Empty span\n[3000,2000]Reversed span\n" +
                    "[3000,4000]  \n[3000,4000]( )\n[3000,99999999999999999999]Overflow",
                LyricsFormat.LYL,
            )
        assertEquals(
            listOf(
                LyricLine(
                    words = listOf(LyricWord(1_000, 3_000, "Hello world")),
                    startTime = 1_000,
                    endTime = 3_000,
                ),
                LyricLine(
                    words = listOf(LyricWord(1_500, 2_000, "oh yeah")),
                    isBG = true,
                    startTime = 1_500,
                    endTime = 2_000,
                ),
            ),
            result.lines,
        )
    }

    @Test
    fun D_LYR_17_TTML_words_roles_translations_and_itunes_metadata() {
        val result = PrepareLyrics.parse(MULTI_LANGUAGE_TTML, LyricsFormat.TTML)
        val line = result.lines[0]

        assertEquals(listOf("en", "vi"), line.translations.map { it.language })
        assertEquals(listOf("Hello world", "Xin chào"), line.translations.map { it.text })
        assertEquals("Hello world", line.translatedLyric)
        assertEquals(listOf("ja-Kana", "ja-Latn", "ja-Hrkt"), line.romanizations.map { it.language })
        assertEquals("コンニチハ", line.romanLyric)
        assertEquals(listOf("kon", "nichiwa"), line.romanizations[1].alignedWords)
        assertEquals(listOf("こん", "にちは"), line.romanizations[2].alignedWords)
        assertEquals(listOf("", ""), line.words.map { it.romanWord })
        assertEquals(listOf("en", "vi"), result.translationLanguages)
        assertEquals(listOf("ja-Kana", "ja-Latn", "ja-Hrkt"), result.romanizationLanguages)

        assertEquals(3, result.lines.size)
        assertEquals(listOf("We ", "talk"), result.lines[1].words.map { it.word })
        assertTrue(result.lines[1].isDuet)
        assertEquals(listOf("oh"), result.lines[2].words.map { it.word })
        assertTrue(result.lines[2].isBG)
        assertTrue(result.lines[2].isDuet)
        assertEquals(5_000, result.lines[1].endTime)
        assertEquals("ja", result.metadataValue("language"))
        assertEquals("Word", result.metadataValue("timingMode"))
    }

    @Test
    fun D_LYR_17_TTML_keeps_timed_lines_without_apple_keys_and_ignores_unknown_markup() {
        val result =
            PrepareLyrics.parse(
                """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal">
              <head><metadata><iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal">
                <translations><translation xml:lang="en"><text for="L2">Keyed</text></translation></translations>
              </iTunesMetadata></metadata></head>
              <body><div>
                <p begin="0.000" end="1.000">First</p>
                <p begin="1.000" end="2.000" itunes:key="L2">Second</p>
                <p><span begin="2.000" end="2.500">Span</span> <span begin="2.500" end="3.000">timed</span></p>
                <p>untimed</p>
                <p begin="3.000" end="4.000"><span begin="3.000" end="4.000">Known</span><foo> unsupported</foo></p>
              </div></body>
            </tt>
            """.trimIndent(),
                LyricsFormat.TTML,
            )
        assertEquals(listOf("First", "Second", "Span timed", "Known"), result.lines.map { it.text })
        assertEquals(listOf(0, 1_000, 2_000, 3_000), result.lines.map { it.startTime })
        assertEquals(listOf(1_000, 2_000, 3_000, 4_000), result.lines.map { it.endTime })
        assertEquals(listOf("", "Keyed", "", ""), result.lines.map { it.translatedLyric })
    }

    @Test
    fun D_LYR_18_TTML_no_timed_paragraph_is_empty_but_malformed_xml_is_an_error() {
        val empty =
            PrepareLyrics.parse(
                "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p>untimed</p></div></body></tt>",
                LyricsFormat.TTML,
            )
        assertTrue(empty.lines.isEmpty())
        val withDoctype =
            PrepareLyrics.parse(
                "<!DOCTYPE tt><tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"1s\" end=\"2s\">One</p></div></body></tt>",
                LyricsFormat.TTML,
            )
        assertEquals(listOf("One"), withDoctype.lines.map { it.text })
        assertFailsWith<TtmlLyricsParser.ParseException> { PrepareLyrics.parse("<tt><body><p>", LyricsFormat.TTML) }
        assertFailsWith<TtmlLyricsParser.ParseException> { PrepareLyrics.parse("", LyricsFormat.TTML) }
        assertFailsWith<TtmlLyricsParser.ParseException> { PrepareLyrics.parse("<tt><body></tt>", LyricsFormat.TTML) }
        assertFailsWith<TtmlLyricsParser.ParseException> {
            PrepareLyrics.parse(
                "<!DOCTYPE tt [<!ENTITY x \"y\">]><tt><body><p begin=\"1s\" end=\"2s\">&x;</p></body></tt>",
                LyricsFormat.TTML,
            )
        }
    }

    @Test
    fun D_LYR_19_content_parser_ignores_comments_cdata_and_doctype_before_text() {
        val content =
            """
            <tt xmlns="http://www.w3.org/ns/ttml"><body><div>
              <!-- <p begin="1s" end="2s">Comment</p> -->
              <?processing ignored?>
              <p begin="1s" end="2s">Hi &amp; <span>bye</span><br/>Next line</p>
              <p begin="3s" end="4s"><![CDATA[A &amp; B]]></p>
              <unknown>ignored wrapper</unknown>
            </div></body></tt>
        """.trimIndent()
        val result = PrepareLyrics.parse(content, LyricsFormat.TTML)
        // Comments, processing instructions and CDATA are never lyric text; unknown wrapper markup
        // is ignored, and `<br/>` is not a TTML line element.
        assertEquals(listOf("Hi & byeNext line", ""), result.lines.map { it.text })
        assertEquals(listOf(1_000, 3_000), result.lines.map { it.startTime })
        val playback = assertIs<LyricsPlaybackContent.Timed>(PrepareLyrics(Lyric(content, "plugin", LyricsFormat.TTML)))
        assertEquals(listOf("Hi & byeNext line"), playback.timeline.groups.map { it.lines.single().text })
        val formatted = formatLyricsSource(Lyric(content, "plugin", LyricsFormat.TTML))
        assertTrue(formatted.contains("<!-- <p begin=\"1s\" end=\"2s\">Comment</p> -->"))
        assertTrue(formatted.contains("\n  <body>"))
        assertTrue(formatted.contains("</span><br/>Next line</p>"))
        assertFailsWith<TtmlLyricsParser.ParseException> {
            PrepareLyrics
                .parse("<!DOCTYPE tt [<!ENTITY x \"y\">]><tt><body><p begin=\"1s\" end=\"2s\">&x;</p></body></tt>", LyricsFormat.TTML)
        }
        assertFailsWith<TtmlLyricsParser.ParseException> {
            PrepareLyrics
                .parse("<!DOCTYPE tt SYSTEM \"x.dtd\"><tt><body><p begin=\"1s\" end=\"2s\">&xxe;</p></body></tt>", LyricsFormat.TTML)
        }
        assertFailsWith<TtmlLyricsParser.ParseException> {
            PrepareLyrics.parse("<!DOCTYPE tt SYSTEM><tt><body><p begin=\"1s\" end=\"2s\">One</p></body></tt>", LyricsFormat.TTML)
        }
        assertFailsWith<TtmlLyricsParser.ParseException> {
            PrepareLyrics.parse("<!DOCTYPE tt><!DOCTYPE tt><tt><body><p begin=\"1s\" end=\"2s\">One</p></body></tt>", LyricsFormat.TTML)
        }
        assertFailsWith<TtmlLyricsParser.ParseException> {
            PrepareLyrics.parse("<tt><body><p begin=\"1s\" end=\"2s\">One</p></body></tt><!DOCTYPE tt>", LyricsFormat.TTML)
        }
        val body = "<tt><body><p begin=\"1s\" end=\"2s\">One</p></body></tt>"
        val harmlessSubset =
            "<!DOCTYPE tt [\n  <!-- generator metadata -->\n  <?gen v=\"1\"?>\n" +
                "  <!ELEMENT tt (head?, body)>\n  <!ATTLIST tt xml:lang CDATA #IMPLIED>\n]>"
        assertEquals(listOf("One"), PrepareLyrics.parse(harmlessSubset + body, LyricsFormat.TTML).lines.map { it.text })
        for (broken in listOf(
            "<!DOCTYPE\u00A0tt>",
            "<!DOCTYPE tt\u00A0SYSTEM \"x.dtd\">",
            "<!DOCTYPE tt [ junk ]>",
            "<!DOCTYPE tt [<!ELEMENT tt>]>",
            "<!DOCTYPE tt [<!-- a -- b -->]>",
            "<!DOCTYPE tt [<!-- open ]>",
            "<!DOCTYPE tt [ %external; ]>",
        )) {
            assertFailsWith<TtmlLyricsParser.ParseException>(broken) { PrepareLyrics.parse(broken + body, LyricsFormat.TTML) }
        }
        assertFailsWith<TtmlLyricsParser.ParseException> { PrepareLyrics.parse("<tt><body><p>", LyricsFormat.TTML) }
    }

    @Test
    fun D_LYR_18_TTML_DOCTYPE_is_well_formed_and_its_attribute_defaults_apply() {
        val body = "<tt><body><p begin=\"1s\" end=\"2s\">One</p></body></tt>"
        for (broken in listOf(
            "<!DOCTYPE tt PUBLIC \"Studio & Friends\" \"x.dtd\">",
            "<!DOCTYPE tt [<!NOTATION n PUBLIC \"a<b\">]>",
            "<!DOCTYPE tt [<?xml version=\"1.0\"?>]>",
            "<!DOCTYPE tt [<?XML x?>]>",
            "<!DOCTYPE tt [<?1?>]>",
            "<!DOCTYPE tt [<!ATTLIST p a CDATA \"&undefined;\">]>",
        )) {
            assertFailsWith<TtmlLyricsParser.ParseException>(broken) { PrepareLyrics.parse(broken + body, LyricsFormat.TTML) }
        }
        for (broken in listOf(
            " <?xml version=\"1.0\"?>$body",
            "<tt><?xml version=\"1.0\"?></tt>",
            "<tt><body><p begin=\"1s\" end=\"2s\">a]]>b</p></body></tt>",
            "<tt><body><p begin=\"1s\" end=\"2s\">a\u0001b</p></body></tt>",
            "<tt><body><p begin=\"1s\" end=\"2s\">a&#1;b</p></body></tt>",
            "<tt><body><p begin=\"1s\" end=\"2s\">a&#x+41;b</p></body></tt>",
        )) {
            assertFailsWith<TtmlLyricsParser.ParseException>(broken) { PrepareLyrics.parse(broken, LyricsFormat.TTML) }
        }
        val declared =
            "<?xml version=\"1.0\"?><!DOCTYPE tt PUBLIC \"-//W3C//DTD TTML 1.0//EN\" \"x.dtd\" [" +
                "<!ATTLIST p begin CDATA \"1s\" end CDATA #FIXED \"2s\"><!ATTLIST p begin CDATA \"9s\">]>"
        val lines = PrepareLyrics.parse(declared + "<tt><body><p>One</p><p end=\"3s\">Two</p></body></tt>", LyricsFormat.TTML).lines
        assertEquals(listOf("One", "Two"), lines.map { it.text })
        assertEquals(listOf(1_000, 1_000), lines.map { it.startTime })
        assertEquals(listOf(2_000, 3_000), lines.map { it.endTime })
    }

    @Test
    fun D_LYR_21_inverted_and_zero_length_intervals_never_reach_the_timeline() {
        val lyl = PrepareLyrics.parse("[3000,3000]Empty span\n[3000,2000]Reversed span", LyricsFormat.LYL)
        assertTrue(lyl.lines.isEmpty())

        val yrc =
            PrepareLyrics.parse(
                "[0,0](0,0,0)Hello\n[10,10](0,10,0)Valid\n[20,10](0,10,0)Inverted",
                LyricsFormat.YRC,
            )
        assertTrue(yrc.lines.all { it.words.all { word -> word.endTime >= word.startTime } })
        val timeline = LyricsTimeline(yrc.lines, LyricsFormat.YRC)
        assertTrue(timeline.rows.isNotEmpty())
        assertTrue(timeline.frame(0.0).playing.none { it < 0 })

        val lrc = LrcLyricsParser.parse("[00:03.00]Ends early\n[00:02.00]\n[00:04.00]After")
        assertTrue(lrc.lines.all { it.endTime >= it.startTime })
        assertEquals(4_000, lrc.lines[0].endTime)
    }

    @Test
    fun D_LYR_08_sidecar_extensions_and_completed_format_order() {
        assertEquals(
            listOf("ttml", "lqe", "lys", "yrc", "qrc", "spl", "lrc", "lyl", "txt"),
            LyricsFormat.entries.map { it.sidecarExtension },
        )
        assertEquals(LyricsFormat.entries, completedLyricsFormats(emptyList()))
        assertEquals(
            listOf(LyricsFormat.LRC, LyricsFormat.TTML),
            completedLyricsFormats(listOf(LyricsFormat.LRC, LyricsFormat.TTML)).take(2),
        )
        assertEquals(LyricsFormat.entries.size, completedLyricsFormats(listOf(LyricsFormat.LYL)).size)
        assertEquals("Ị", LyricsParsingText.trim("\uFEFF Ị "))
    }

    @Test
    fun D_LYR_20_timed_playback_trims_line_edges_and_keeps_word_spacing() {
        val text =
            "[00:01.00] Hình như anh đang say\n[00:01.00] Vietnamese lyric\n" +
                "[00:03.00] <00:03.10>  Nếu <00:04.00>muốn khóc  <00:05.00> <00:06.00>"
        val timeline = assertIs<LyricsPlaybackContent.Timed>(PrepareLyrics(Lyric(text, "test", LyricsFormat.LRC))).timeline
        assertFalse(timeline.hasWordTiming)
        assertEquals(
            listOf("Hình như anh đang say"),
            timeline.groups[0]
                .lines[0]
                .words
                .map { it.word },
        )
        assertEquals("Vietnamese lyric", timeline.groups[0].lines[0].translatedLyric)
        assertEquals(
            listOf(LyricWord(3_100, 4_000, "Nếu "), LyricWord(4_000, 5_000, "muốn khóc")),
            timeline.groups[1].lines[0].words,
        )
        assertEquals(3_000, timeline.groups[1].seekTime)
    }

    private companion object {
        val MULTI_LANGUAGE_TTML =
            """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal" itunes:timing="Word" xml:lang="ja">
              <head><metadata>
                <ttm:agent type="person" xml:id="v1"/><ttm:agent type="person" xml:id="v2"/>
                <iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal">
                  <translations>
                    <translation xml:lang="en"><text for="L1">Hello world</text></translation>
                    <translation xml:lang="vi"><text for="L1">Xin chào</text></translation>
                  </translations>
                  <transliterations>
                    <transliteration xml:lang="ja-Latn">
                      <text for="L1"><span begin="1.000" end="1.500">kon</span><span begin="1.500" end="2.000">nichiwa</span></text>
                    </transliteration>
                    <transliteration xml:lang="ja-Hrkt">
                      <text for="L1"><span begin="1.000" end="1.500">こん</span><span begin="1.500" end="2.000">にちは</span></text>
                    </transliteration>
                  </transliterations>
                </iTunesMetadata>
              </metadata></head>
              <body><div>
                <p begin="1.000" end="2.000" itunes:key="L1" ttm:agent="v1"><span begin="1.000" end="1.500">今</span><span begin="1.500" end="2.000">日は</span><span ttm:role="x-roman" xml:lang="ja-Kana">コンニチハ</span></p>
                <p begin="3.000" end="5.000" itunes:key="L2" ttm:agent="v2"><span begin="3.000" end="3.500">We</span> <span begin="3.500" end="4.000">talk</span><span ttm:role="x-bg" begin="4.000" end="5.000"><span begin="4.000" end="5.000">(oh)</span></span></p>
              </div></body>
            </tt>
        """.trimIndent()
    }
}
