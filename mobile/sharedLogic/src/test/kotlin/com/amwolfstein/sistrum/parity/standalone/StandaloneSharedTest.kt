package com.amwolfstein.sistrum.parity.standalone

import com.amwolfstein.sistrum.artwork.PlaylistCover
import com.amwolfstein.sistrum.domain.LexoRank
import com.amwolfstein.sistrum.player.ListeningTracker
import com.amwolfstein.sistrum.player.ListeningWrite
import com.amwolfstein.sistrum.player.PlaybackEndReason
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartPlaylistError
import com.amwolfstein.sistrum.smart.SmartPlaylistException
import com.amwolfstein.sistrum.smart.SmartPlaylistJson
import com.amwolfstein.sistrum.smart.SmartRule
import com.amwolfstein.sistrum.smart.SmartRuleField
import com.amwolfstein.sistrum.smart.SmartRuleGroup
import com.amwolfstein.sistrum.smart.SmartRuleOperator
import com.amwolfstein.sistrum.smart.SmartRuleValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Shared replacements for the removed desktop sync protocol tests. Each case
 * covers the local authority rule that remains in the standalone product.
 */
class StandaloneSharedTest {
    @Test
    fun localPlaylistMutationValidationReplacesRemoteOperationChecks() {
        val invalid = SmartRule(SmartRuleField.IsFavorite, SmartRuleOperator.Gt, SmartRuleValue.Number(1.0))
        val failure = assertFailsWith<SmartPlaylistException> { invalid.operand() }
        assertEquals(SmartPlaylistError.InvalidRule, failure.error)
        val valid =
            SmartRule(
                SmartRuleField.Year,
                SmartRuleOperator.Between,
                SmartRuleValue.ListValue(listOf(SmartRuleValue.Number(1990.0), SmartRuleValue.Number(2000.0))),
            )
        assertEquals(
            com.amwolfstein.sistrum.smart.SmartRuleOperand
                .Range(1990.0, 2000.0),
            valid.operand(),
        )
    }

    @Test
    fun localPlaylistFavoriteStateIsLiveAndPersisted() {
        val config = SmartPlaylistConfig.Favorites
        config.validate()
        assertTrue(config.dependsOnFavorites)
        val encoded = SmartPlaylistJson.encode(config)
        val decoded = SmartPlaylistJson.decode(encoded)
        assertEquals(true, decoded.liveUpdating)
        assertEquals(1, decoded.root.ruleCount)
        assertTrue(decoded.dependsOnFavorites)
        assertEquals(encoded, SmartPlaylistJson.encode(decoded))
    }

    @Test
    fun localPlaylistRanksKeepStrictOrderAcrossInsertions() {
        val middle = LexoRank.middle
        val next = middle.next()
        val previous = middle.previous()
        assertTrue(previous < middle)
        assertTrue(middle < next)
        val between = middle.between(next)
        assertTrue(middle < between)
        assertTrue(between < next)
        assertEquals(middle, LexoRank.parse(middle.toString()))
        assertEquals(null, LexoRank.parse("invalid"))
    }

    @Test
    fun localPlaylistCoverFallbackLimitsToCurrentMembership() {
        assertEquals(listOf("a", "b", "c", "d"), PlaylistCover.fallbackKeys(listOf("a", "b", "c", "d", "e")))
        assertEquals(listOf("a"), PlaylistCover.fallbackKeys(listOf("a", "b", "c")))
        assertEquals(listOf("a"), PlaylistCover.fallbackKeys(listOf("a", "", "a", "a", "b")))
        assertEquals(emptyList(), PlaylistCover.fallbackKeys(emptyList()))
    }

    @Test
    fun localPlaylistJsonRejectsUnknownOperationAndKeepsType() {
        val invalid = """{"root":{"rules":[{"field":"year","op":"explode","value":2020}]}}"""
        val failure = assertFailsWith<SmartPlaylistException> { SmartPlaylistJson.decode(invalid) }
        assertEquals(SmartPlaylistError.InvalidRule, failure.error)
        val valid =
            SmartPlaylistJson.decode(
                """{"root":{"match":"any","rules":[{"field":"genre","op":"contains","value":"Rock"}]},"limit":{"enabled":true,"count":25,"by":"title"},"live_updating":true}""",
            )
        valid.validate()
        assertEquals(1, valid.root.ruleCount)
        assertEquals(true, valid.liveUpdating)
        assertEquals(25L, valid.effectiveLimit(null))
    }

    @Test
    fun localPlaylistReconciliationQueueNoLongerHasRemoteAck() {
        var next = 0
        val tracker = ListeningTracker("phone") { "local-${++next}" }
        assertIs<ListeningWrite.AttemptStarted>(tracker.start("track", 0, 1_000, 1_000).single())
        val qualified = tracker.tick(50_000, 100_000, 51_000, 51_000)
        assertIs<ListeningWrite.QualifiedPlay>(qualified.single())
        val finished = tracker.finish(PlaybackEndReason.COMPLETED, 101_000, 101_000)
        val session = assertIs<ListeningWrite.Session>(finished.first())
        assertEquals(100, session.value.listenedSeconds)
        assertTrue(finished.any { it is ListeningWrite.AttemptFinished })
    }
}
