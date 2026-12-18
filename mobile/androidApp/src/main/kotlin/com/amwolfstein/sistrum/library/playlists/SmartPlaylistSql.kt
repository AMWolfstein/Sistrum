package com.amwolfstein.sistrum.library.playlists

import com.amwolfstein.sistrum.library.storage.LocalLibraryTimestamp
import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartPlaylistError
import com.amwolfstein.sistrum.smart.SmartPlaylistException
import com.amwolfstein.sistrum.smart.SmartPlaylistOrder
import com.amwolfstein.sistrum.smart.SmartRule
import com.amwolfstein.sistrum.smart.SmartRuleField
import com.amwolfstein.sistrum.smart.SmartRuleGroup
import com.amwolfstein.sistrum.smart.SmartRuleMatch
import com.amwolfstein.sistrum.smart.SmartRuleOperand
import com.amwolfstein.sistrum.smart.SmartRuleOperator
import java.time.Instant
import kotlin.math.roundToLong

/**
 * Desktop `SQLiteSmartRules` from the pinned
 * `Infrastructure/SQLite/SQLitePlaylists.swift` at e03ae81. Field and operator
 * names only select fixed SQL fragments here; values are always bound.
 */
internal object SmartPlaylistSql {
    fun whereClause(
        group: SmartRuleGroup,
        now: Instant,
    ): Pair<String, List<Any>> {
        val parts = mutableListOf<String>()
        val values = mutableListOf<Any>()
        for (rule in group.rules) {
            val (sql, bound) = fragment(rule, now)
            parts += sql
            values.addAll(bound)
        }
        for (child in group.groups) {
            val (sql, bound) = whereClause(child, now)
            parts += sql
            values.addAll(bound)
        }
        if (parts.isEmpty()) return "1=1" to emptyList()
        return "(" + parts.joinToString(if (group.match == SmartRuleMatch.All) " AND " else " OR ") + ")" to values
    }

    fun orderBy(order: SmartPlaylistOrder): String =
        when (order) {
            SmartPlaylistOrder.Title -> "t.sort_title"
            SmartPlaylistOrder.Random -> "RANDOM()"
            SmartPlaylistOrder.Album -> "a.title, t.disc_number, t.track_number"
            SmartPlaylistOrder.Artist -> "t.raw_artist_names"
            SmartPlaylistOrder.Genre -> "t.raw_genre_names"
            SmartPlaylistOrder.MostPlayed -> "t.play_count DESC"
        }

    /** Filter, order and truncation in the desktop order: WHERE, then ORDER BY, then LIMIT. */
    fun selectIdsSql(
        config: SmartPlaylistConfig,
        now: Instant,
        cap: Int?,
    ): Pair<String, List<Any>> {
        val (filter, values) = whereClause(config.root, now)
        var sql =
            """
            SELECT t.id FROM tracks t
            LEFT JOIN albums a ON a.id = t.album_id
            LEFT JOIN track_features tf ON tf.track_id = t.id
            WHERE $filter
            ORDER BY ${orderBy(config.order)}, t.id
        """.trimIndent()
        val bound = values.toMutableList()
        config.effectiveLimit(cap)?.let {
            sql += "\nLIMIT ?"
            bound += it.toLong()
        }
        return sql to bound
    }

    private fun fragment(
        rule: SmartRule,
        now: Instant,
    ): Pair<String, List<Any>> {
        val operand = rule.operand()
        return when (rule.field) {
            SmartRuleField.Genre -> {
                relation("track_genres", "genre_id", "genres", rule.op, operand)
            }

            SmartRuleField.Artist -> {
                relation("track_artists", "artist_id", "artists", rule.op, operand)
            }

            SmartRuleField.IsFavorite -> {
                val flag =
                    (operand as? SmartRuleOperand.Bool)?.value
                        ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
                "t.is_favorite = ?" to listOf(if (flag) 1L else 0L)
            }

            SmartRuleField.AddedAt -> {
                val days =
                    (operand as? SmartRuleOperand.Number)?.value
                        ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
                val cutoff = LocalLibraryTimestamp.format(now.minusMillis((days * 86_400_000.0).roundToLong()))
                // Sargable: compare the column to a precomputed cutoff (idx_tracks_created_at).
                "t.created_at >= ?" to listOf(cutoff)
            }

            SmartRuleField.Year -> {
                number("CAST(substr(t.release_date,1,4) AS INTEGER)", rule.op, operand)
            }

            SmartRuleField.Bpm -> {
                number("t.bpm", rule.op, operand)
            }

            SmartRuleField.PlayCount -> {
                number("t.play_count", rule.op, operand)
            }

            SmartRuleField.Duration -> {
                number("t.duration", rule.op, operand)
            }

            SmartRuleField.Bitrate -> {
                number("t.bitrate", rule.op, operand)
            }

            SmartRuleField.Energy -> {
                number("tf.energy", rule.op, operand)
            }

            SmartRuleField.Danceability -> {
                number("tf.danceability", rule.op, operand)
            }

            SmartRuleField.Brightness -> {
                number("tf.brightness", rule.op, operand)
            }
        }
    }

    private fun number(
        column: String,
        op: SmartRuleOperator,
        operand: SmartRuleOperand,
    ): Pair<String, List<Any>> {
        if (op == SmartRuleOperator.Between) {
            val range =
                operand as? SmartRuleOperand.Range
                    ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
            return "$column BETWEEN ? AND ?" to listOf(range.lower, range.upper)
        }
        val value =
            (operand as? SmartRuleOperand.Number)?.value
                ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
        return when (op) {
            SmartRuleOperator.Gt -> "$column > ?" to listOf(value)
            SmartRuleOperator.Lt -> "$column < ?" to listOf(value)
            SmartRuleOperator.Gte -> "$column >= ?" to listOf(value)
            SmartRuleOperator.Lte -> "$column <= ?" to listOf(value)
            else -> throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
        }
    }

    private fun relation(
        join: String,
        key: String,
        names: String,
        op: SmartRuleOperator,
        operand: SmartRuleOperand,
    ): Pair<String, List<Any>> {
        val text =
            (operand as? SmartRuleOperand.Text)?.value
                ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
        val subquery = "SELECT 1 FROM $join j JOIN $names n ON j.$key = n.id WHERE j.track_id = t.id AND"
        return when (op) {
            SmartRuleOperator.Is -> "EXISTS ($subquery n.name = ?)" to listOf(text)
            SmartRuleOperator.Contains -> "EXISTS ($subquery n.name LIKE ?)" to listOf("%$text%")
            SmartRuleOperator.IsNot -> "NOT EXISTS ($subquery n.name = ?)" to listOf(text)
            else -> throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
        }
    }
}
