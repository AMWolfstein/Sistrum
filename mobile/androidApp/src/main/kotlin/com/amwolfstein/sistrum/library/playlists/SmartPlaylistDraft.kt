package com.amwolfstein.sistrum.library.playlists

import com.amwolfstein.sistrum.smart.SmartPlaylistConfig
import com.amwolfstein.sistrum.smart.SmartPlaylistException
import com.amwolfstein.sistrum.smart.SmartPlaylistLimit
import com.amwolfstein.sistrum.smart.SmartPlaylistOrder
import com.amwolfstein.sistrum.smart.SmartRule
import com.amwolfstein.sistrum.smart.SmartRuleField
import com.amwolfstein.sistrum.smart.SmartRuleGroup
import com.amwolfstein.sistrum.smart.SmartRuleMatch
import com.amwolfstein.sistrum.smart.SmartRuleOperand
import com.amwolfstein.sistrum.smart.SmartRuleOperator
import com.amwolfstein.sistrum.smart.SmartRuleValue
import com.amwolfstein.sistrum.smart.SmartRuleValueKind
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.text.ParsePosition
import java.util.Locale

/** Desktop `SmartPlaylistNumberInput`: parse a whole localized number, empty means zero. */
internal object SmartPlaylistNumberInput {
    fun parse(
        input: String,
        locale: Locale,
    ): Double? {
        val text = input.trim()
        if (text.isEmpty()) return 0.0
        val format = NumberFormat.getNumberInstance(locale)
        val position = ParsePosition(0)
        val value = format.parse(text, position) ?: return null
        if (position.index != text.length) return null
        return value.toDouble().takeIf(Double::isFinite)
    }

    fun limitCount(
        input: String,
        locale: Locale,
    ): Long? {
        val text = input.trim()
        if (text.isEmpty()) return 1L
        val format = NumberFormat.getNumberInstance(locale)
        val position = ParsePosition(0)
        val parsed = format.parse(text, position) ?: return null
        if (position.index != text.length) return null
        val number = parsed.toDouble()
        if (!number.isFinite()) return null
        if (number <= 1.0) return 1L
        // NumberFormat returns a Long for integral values; BigDecimal keeps the
        // exact 64-bit limit Swift's Int accepts instead of saturating.
        val exact = runCatching { BigDecimal(parsed.toString()) }.getOrNull() ?: return null
        if (exact.stripTrailingZeros().scale() > 0) return null
        return runCatching { exact.longValueExact() }.getOrNull()
    }

    fun format(
        number: Double,
        locale: Locale,
    ): String {
        val plain = BigDecimal.valueOf(number).stripTrailingZeros().toPlainString()
        val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        return plain.replace('.', separator)
    }
}

/**
 * Port of desktop `SmartPlaylistFilterDraft`. Groups flatten one level, empty
 * groups are dropped on save, and the editor refuses trees it cannot show
 * without changing how mixed All/Any branches match.
 */
internal data class SmartPlaylistDraft(
    val match: SmartRuleMatch = SmartRuleMatch.All,
    val groups: List<Group> = emptyList(),
) {
    data class Rule(
        val field: SmartRuleField = SmartRuleField.Genre,
        val op: SmartRuleOperator = SmartRuleOperator.Is,
        val value: String = "",
        val upper: String = "0",
        val flag: Boolean = true,
    ) {
        val operators: List<SmartRuleOperator>
            get() =
                OperatorOrder.filter {
                    it in this.field.operators && (this.field != SmartRuleField.PlayCount || it != SmartRuleOperator.Between)
                }

        fun selectField(field: SmartRuleField): Rule {
            val next = if (field.valueKind == SmartRuleValueKind.Number) "0" else ""
            return Rule(field = field, op = operatorsFor(field).first(), value = next, upper = "0", flag = true)
        }

        fun selectOperator(op: SmartRuleOperator): Rule =
            if (op == SmartRuleOperator.Between && this.op != SmartRuleOperator.Between) {
                copy(op = op, value = "0", upper = "0")
            } else {
                copy(op = op)
            }

        fun rule(locale: Locale): SmartRule {
            fun number(text: String): SmartRuleValue =
                SmartPlaylistNumberInput.parse(text, locale)?.let(SmartRuleValue::Number) ?: SmartRuleValue.Text("")
            val operand =
                when (field.valueKind) {
                    SmartRuleValueKind.Text -> {
                        SmartRuleValue.Text(value)
                    }

                    SmartRuleValueKind.Bool -> {
                        SmartRuleValue.Bool(flag)
                    }

                    SmartRuleValueKind.Number -> {
                        if (op == SmartRuleOperator.Between) {
                            SmartRuleValue.ListValue(listOf(number(value), number(upper)))
                        } else {
                            number(value)
                        }
                    }
                }
            return SmartRule(field, op, operand)
        }

        private fun operatorsFor(field: SmartRuleField): List<SmartRuleOperator> =
            OperatorOrder.filter {
                it in field.operators && (field != SmartRuleField.PlayCount || it != SmartRuleOperator.Between)
            }

        private companion object {
            val OperatorOrder =
                listOf(
                    SmartRuleOperator.Is,
                    SmartRuleOperator.IsNot,
                    SmartRuleOperator.Contains,
                    SmartRuleOperator.Gt,
                    SmartRuleOperator.Lt,
                    SmartRuleOperator.Gte,
                    SmartRuleOperator.Lte,
                    SmartRuleOperator.Between,
                    SmartRuleOperator.InLastDays,
                )
        }
    }

    data class Group(
        val match: SmartRuleMatch = SmartRuleMatch.All,
        val rules: List<Rule> = emptyList(),
    )

    val ruleCount: Int get() = groups.sumOf { it.rules.size }

    fun config(
        locale: Locale,
        limit: SmartPlaylistLimit,
        liveUpdating: Boolean,
    ): SmartPlaylistConfig {
        val children =
            groups.filter { it.rules.isNotEmpty() }.map { group ->
                SmartRuleGroup(match = group.match, rules = group.rules.map { it.rule(locale) })
            }
        val config =
            SmartPlaylistConfig(
                root = SmartRuleGroup(match = match, groups = children),
                limit = limit,
                liveUpdating = liveUpdating,
            )
        config.validate()
        if (children.any { child -> child.rules.any { !it.isValidInFilterEditor } }) {
            throw SmartPlaylistException(com.amwolfstein.sistrum.smart.SmartPlaylistError.InvalidRule)
        }
        return config
    }

    companion object {
        fun from(
            root: SmartRuleGroup,
            locale: Locale,
        ): SmartPlaylistDraft? {
            // Flattening a deeper tree can change how mixed All/Any groups match tracks.
            if (!root.groups.all { it.groups.isEmpty() }) return null
            if (root.ruleCount > SmartPlaylistConfig.MaxRules) return null
            // The editor skips empty groups on save, which would narrow a match-any branch.
            if (root.match == SmartRuleMatch.Any && root.groups.any { it.rules.isEmpty() }) return null
            val leaves = root.groups.toMutableList()
            if (root.rules.isNotEmpty()) {
                leaves.add(0, SmartRuleGroup(match = root.match, rules = root.rules))
            }
            val groups = mutableListOf<Group>()
            for (leaf in leaves) {
                val rules = mutableListOf<Rule>()
                for (stored in leaf.rules) {
                    if (stored.field !in SmartRuleField.entries) return null
                    val operand = runCatching { stored.operand() }.getOrNull() ?: return null
                    var rule = Rule().selectField(stored.field)
                    if (stored.op !in rule.operators) return null
                    rule = rule.selectOperator(stored.op)
                    rule =
                        when (operand) {
                            is SmartRuleOperand.Text -> {
                                rule.copy(value = operand.value)
                            }

                            is SmartRuleOperand.Bool -> {
                                rule.copy(flag = operand.value)
                            }

                            is SmartRuleOperand.Number -> {
                                rule.copy(value = SmartPlaylistNumberInput.format(operand.value, locale))
                            }

                            is SmartRuleOperand.Range -> {
                                rule.copy(
                                    value = SmartPlaylistNumberInput.format(operand.lower, locale),
                                    upper = SmartPlaylistNumberInput.format(operand.upper, locale),
                                )
                            }
                        }
                    rules += rule
                }
                groups += Group(leaf.match, rules)
            }
            return SmartPlaylistDraft(root.match, groups)
        }

        fun empty(): SmartPlaylistDraft = SmartPlaylistDraft(groups = listOf(Group(rules = listOf(Rule()))))
    }

    /** Draft-only settings form; limit count parsing stays with the editor. */
    data class Settings(
        val limit: SmartPlaylistLimit = SmartPlaylistLimit(),
        val limitCount: String = "25",
        val liveUpdating: Boolean = true,
        val by: SmartPlaylistOrder = SmartPlaylistOrder.Random,
    )
}
