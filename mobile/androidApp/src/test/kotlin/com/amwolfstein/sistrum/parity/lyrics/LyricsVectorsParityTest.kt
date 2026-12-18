package com.amwolfstein.sistrum.parity.lyrics

import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.PrepareLyrics
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Reads the committed desktop LYS vector file and feeds its literal through the Android parser. */
class LyricsVectorsParityTest {
    @Test
    fun D_TST_22_LYS_vectors_are_consumed_with_bg_duet_times_and_words() {
        val resource =
            javaClass.classLoader!!.getResource("parity/vectors/lyrics.json")
                ?: throw AssertionError("vectors/lyrics.json is missing")
        val raw = File(resource.toURI()).readText()
        val vectors = Json.parseToJsonElement(raw).jsonObject["LyricsParserTests"]!!.jsonArray
        for (literal in listOf("Hello", " world", "echo", " back", "(Main)", "Echo", "1_000", "1_100", "2_100", "2_200")) {
            check(raw.contains(literal)) { "LYS vector lacks $literal" }
        }
        val content = vectors[0].jsonPrimitive.content.trimIndent()
        val result = PrepareLyrics.parse(content, LyricsFormat.LYS)
        assertEquals(listOf(false, true, false, true), result.lines.map { it.isBG })
        assertEquals(listOf(true, true, false, false), result.lines.map { it.isDuet })
        assertEquals(listOf(1_000, 1_100, 2_100, 2_200), result.lines.map { it.startTime })
        assertEquals(listOf(2_000, 1_900, 2_300, 2_400), result.lines.map { it.endTime })
        assertEquals(
            listOf(listOf("Hello", " world"), listOf("echo", " back"), listOf("(Main)"), listOf("Echo")),
            result.lines.map { line -> line.words.map { it.word } },
        )
    }
}
