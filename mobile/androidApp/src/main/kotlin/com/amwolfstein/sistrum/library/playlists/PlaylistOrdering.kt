package com.amwolfstein.sistrum.library.playlists

import com.amwolfstein.sistrum.domain.InvalidRankException
import com.amwolfstein.sistrum.domain.LexoRank

/** Port of desktop `PlaylistOrdering`, using the shared byte-compatible LexoRank. */
internal object PlaylistOrdering {
    /** Desktop rebalances once a rank string grows beyond this many characters. */
    const val maxRankLength: Int = 10

    fun appended(
        last: String?,
        count: Int,
    ): List<String> {
        if (last.isNullOrEmpty()) return sequence(LexoRank.middle, count)
        val parsed = LexoRank.parse(last) ?: throw PlaylistException(PlaylistError.InvalidRank)
        return sequence(parsed.next(), count)
    }

    private fun sequence(
        start: LexoRank,
        count: Int,
    ): List<String> {
        var rank = start
        val ranks = ArrayList<String>(maxOf(0, count))
        repeat(maxOf(0, count)) {
            ranks += rank.toString()
            rank = rank.next()
        }
        return ranks
    }

    fun position(
        previous: String?,
        next: String?,
    ): String {
        fun parse(text: String?): LexoRank? {
            if (text == null) return null
            return LexoRank.parse(text) ?: throw PlaylistException(PlaylistError.InvalidRank)
        }
        return when {
            previous == null && next == null -> {
                LexoRank.middle.toString()
            }

            previous == null && next != null -> {
                parse(next)!!.previous().toString()
            }

            previous != null && next == null -> {
                parse(previous)!!.next().toString()
            }

            else -> {
                try {
                    parse(previous)!!.between(parse(next)!!).toString()
                } catch (_: InvalidRankException) {
                    throw PlaylistException(PlaylistError.InvalidRank)
                }
            }
        }
    }

    fun needsRebalance(rank: String): Boolean = rank.length > maxRankLength

    fun rebalanced(count: Int): List<String> = sequence(LexoRank.middle, count)
}
