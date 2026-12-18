package com.amwolfstein.sistrum.smart

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * Port of the pinned desktop `Domain/Playlists/SmartPlaylist*.swift` at
 * e03ae81. Raw values are the persisted JSON names; unknown names are
 * rejected rather than reaching storage queries.
 */
enum class SmartRuleField(
    val raw: String,
    val valueKind: SmartRuleValueKind,
) {
    Genre("genre", SmartRuleValueKind.Text),
    Artist("artist", SmartRuleValueKind.Text),
    Year("year", SmartRuleValueKind.Number),
    Bpm("bpm", SmartRuleValueKind.Number),
    PlayCount("play_count", SmartRuleValueKind.Number),
    Duration("duration", SmartRuleValueKind.Number),
    Bitrate("bitrate", SmartRuleValueKind.Number),
    Energy("energy", SmartRuleValueKind.Number),
    Danceability("danceability", SmartRuleValueKind.Number),
    Brightness("brightness", SmartRuleValueKind.Number),
    IsFavorite("is_favorite", SmartRuleValueKind.Bool),
    AddedAt("added_at", SmartRuleValueKind.Number),
    ;

    val operators: Set<SmartRuleOperator>
        get() =
            when (this) {
                Genre, Artist -> {
                    setOf(SmartRuleOperator.Is, SmartRuleOperator.IsNot, SmartRuleOperator.Contains)
                }

                IsFavorite -> {
                    setOf(SmartRuleOperator.Is)
                }

                AddedAt -> {
                    setOf(SmartRuleOperator.InLastDays)
                }

                else -> {
                    setOf(
                        SmartRuleOperator.Gt,
                        SmartRuleOperator.Lt,
                        SmartRuleOperator.Gte,
                        SmartRuleOperator.Lte,
                        SmartRuleOperator.Between,
                    )
                }
            }

    companion object {
        fun fromRaw(raw: String): SmartRuleField? = entries.firstOrNull { it.raw == raw }
    }
}

enum class SmartRuleValueKind { Text, Number, Bool }

enum class SmartRuleOperator(
    val raw: String,
) {
    Is("is"),
    Contains("contains"),
    Gt("gt"),
    Lt("lt"),
    Gte("gte"),
    Lte("lte"),
    Between("between"),
    IsNot("is_not"),
    InLastDays("in_last_days"),
    ;

    companion object {
        fun fromRaw(raw: String): SmartRuleOperator? = entries.firstOrNull { it.raw == raw }
    }
}

/** JSON rule value: a string, number, bool, or `[min, max]` list. */
sealed interface SmartRuleValue {
    data class Text(
        val value: String,
    ) : SmartRuleValue

    data class Number(
        val value: Double,
    ) : SmartRuleValue

    data class Bool(
        val value: Boolean,
    ) : SmartRuleValue

    data class ListValue(
        val values: List<SmartRuleValue>,
    ) : SmartRuleValue

    /** Desktop `toFloat`: numbers, or numeric strings from form input. */
    val number: Double?
        get() =
            when (this) {
                is Number -> value.takeIf(Double::isFinite)
                is Text -> value.toDoubleOrNull()?.takeIf(Double::isFinite)
                else -> null
            }
}

/** A rule checked against the allowlist and its value shape. */
sealed interface SmartRuleOperand {
    data class Text(
        val value: String,
    ) : SmartRuleOperand

    data class Number(
        val value: Double,
    ) : SmartRuleOperand

    data class Range(
        val lower: Double,
        val upper: Double,
    ) : SmartRuleOperand

    data class Bool(
        val value: Boolean,
    ) : SmartRuleOperand
}

data class SmartRule(
    val field: SmartRuleField,
    val op: SmartRuleOperator,
    val value: SmartRuleValue,
) {
    fun operand(): SmartRuleOperand {
        if (op !in field.operators) throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
        return when (field.valueKind) {
            SmartRuleValueKind.Text -> {
                val text =
                    (value as? SmartRuleValue.Text)?.value
                        ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
                SmartRuleOperand.Text(text)
            }

            SmartRuleValueKind.Bool -> {
                val flag =
                    (value as? SmartRuleValue.Bool)?.value
                        ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
                SmartRuleOperand.Bool(flag)
            }

            SmartRuleValueKind.Number -> {
                if (op == SmartRuleOperator.Between) {
                    val list = (value as? SmartRuleValue.ListValue)?.values
                    if (list == null || list.size != 2) throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
                    val lower = list[0].number ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
                    val upper = list[1].number ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
                    SmartRuleOperand.Range(lower, upper)
                } else {
                    val number = value.number ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
                    SmartRuleOperand.Number(number)
                }
            }
        }
    }

    /** Creation's editor checks, separate from decoding and evaluating saved rules. */
    val isValidInFilterEditor: Boolean
        get() =
            when (val operand = runCatching { operand() }.getOrNull()) {
                null -> false
                is SmartRuleOperand.Text -> operand.value.trim().isNotEmpty()
                is SmartRuleOperand.Range -> operand.lower <= operand.upper
                is SmartRuleOperand.Number, is SmartRuleOperand.Bool -> true
            }
}

enum class SmartRuleMatch(
    val raw: String,
) {
    All("all"),
    Any("any"),
    ;

    companion object {
        fun fromRaw(raw: String): SmartRuleMatch? = entries.firstOrNull { it.raw == raw }
    }
}

/** One rule-tree node: its rules and child groups all combine through [match]. */
data class SmartRuleGroup(
    val match: SmartRuleMatch = SmartRuleMatch.All,
    val rules: List<SmartRule> = emptyList(),
    val groups: List<SmartRuleGroup> = emptyList(),
) {
    val ruleCount: Int get() = rules.size + groups.sumOf(SmartRuleGroup::ruleCount)

    val containsFavoriteRule: Boolean
        get() = rules.any { it.field == SmartRuleField.IsFavorite } || groups.any(SmartRuleGroup::containsFavoriteRule)
}

enum class SmartPlaylistOrder(
    val raw: String,
) {
    Random("random"),
    Album("album"),
    Artist("artist"),
    Genre("genre"),
    Title("title"),
    MostPlayed("most_played"),
    ;

    companion object {
        fun fromRaw(raw: String): SmartPlaylistOrder? = entries.firstOrNull { it.raw == raw }
    }
}

data class SmartPlaylistLimit(
    val enabled: Boolean = false,
    /** Desktop `Int` is 64-bit; SQLite accepts the full signed range as a LIMIT. */
    val count: Long = 25,
    val by: SmartPlaylistOrder = SmartPlaylistOrder.Random,
)

data class SmartPlaylistConfig(
    val root: SmartRuleGroup = SmartRuleGroup(),
    val limit: SmartPlaylistLimit = SmartPlaylistLimit(),
    /** True recomputes on every read; false serves the snapshot taken when rules were saved. */
    val liveUpdating: Boolean = false,
) {
    /** Desktop `marshalRules`: allowlist and value shape, 1...16 rules, positive enabled limit. */
    fun validate() {
        fun check(group: SmartRuleGroup) {
            for (rule in group.rules) rule.operand()
            for (child in group.groups) check(child)
        }
        check(root)
        when {
            root.ruleCount == 0 -> throw SmartPlaylistException(SmartPlaylistError.NoRules)
            root.ruleCount > MaxRules -> throw SmartPlaylistException(SmartPlaylistError.TooManyRules)
            limit.enabled && limit.count <= 0 -> throw SmartPlaylistException(SmartPlaylistError.InvalidLimit)
        }
    }

    /** Live playlists reading `is_favorite` must refresh when a favorite changes. */
    val dependsOnFavorites: Boolean get() = liveUpdating && root.containsFavoriteRule

    /** Configured limit (when enabled) bounded by an optional preview cap; null means unlimited. */
    fun effectiveLimit(cap: Int?): Long? {
        val configured = if (limit.enabled && limit.count > 0) limit.count else null
        if (cap == null || cap <= 0) return configured
        return minOf(configured ?: cap.toLong(), cap.toLong())
    }

    /** Order applied before truncation; unlimited matches use the desktop default (title). */
    val order: SmartPlaylistOrder get() = if (limit.enabled) limit.by else SmartPlaylistOrder.Title

    companion object {
        const val MaxRules = 16

        /** Favorites as a live rule, so it shares the bounded rule query (desktop preview path). */
        val Favorites =
            SmartPlaylistConfig(
                root = SmartRuleGroup(rules = listOf(SmartRule(SmartRuleField.IsFavorite, SmartRuleOperator.Is, SmartRuleValue.Bool(true)))),
                liveUpdating = true,
            )
    }
}

enum class SmartPlaylistError(
    val raw: String,
) {
    InvalidRule("invalidRule"),
    NoRules("noRules"),
    TooManyRules("tooManyRules"),
    InvalidLimit("invalidLimit"),
}

class SmartPlaylistException(
    val error: SmartPlaylistError,
) : Exception(error.raw)

/** Port of the pinned desktop Codable shape; unknown keys are tolerated, unknown names are not. */
object SmartPlaylistJson {
    private val json = Json { ignoreUnknownKeys = true }
    private val JsonNumber = Regex("""(-?)(\d+)(?:\.(\d+))?(?:[eE]([+-]?\d+))?""")

    fun decode(text: String): SmartPlaylistConfig {
        val root =
            runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
                ?: throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
        return decodeConfig(root)
    }

    fun encode(config: SmartPlaylistConfig): String = encodeConfig(config).toString()

    private fun decodeConfig(value: JsonObject): SmartPlaylistConfig {
        // Swift `decodeIfPresent` treats both a missing key and JSON null as absent.
        val root = value.objectOrNull("root")?.let(::decodeGroup) ?: SmartRuleGroup()
        val limit =
            value.objectOrNull("limit")?.let(::decodeLimit)
                ?: SmartPlaylistLimit(enabled = false, count = 0, by = SmartPlaylistOrder.Title)
        val live = value.boolOrNull("live_updating") ?: false
        return SmartPlaylistConfig(root = root, limit = limit, liveUpdating = live)
    }

    private fun decodeGroup(value: JsonObject): SmartRuleGroup {
        val match =
            value.stringOrNull("match")?.let { raw ->
                if (raw.isEmpty()) {
                    SmartRuleMatch.All
                } else {
                    SmartRuleMatch.fromRaw(raw) ?: invalid()
                }
            } ?: SmartRuleMatch.All
        // A wrong-typed collection is a malformed rule tree, never an empty one.
        val rules = value.arrayOrNull("rules")?.map { decodeRule(it as? JsonObject ?: invalid()) } ?: emptyList()
        val groups = value.arrayOrNull("groups")?.map { decodeGroup(it as? JsonObject ?: invalid()) } ?: emptyList()
        return SmartRuleGroup(match = match, rules = rules, groups = groups)
    }

    private fun decodeRule(value: JsonObject): SmartRule {
        val field = SmartRuleField.fromRaw(value.stringOrNull("field") ?: invalid()) ?: invalid()
        val op = SmartRuleOperator.fromRaw(value.stringOrNull("op") ?: invalid()) ?: invalid()
        val ruleValue = decodeValue(value["value"] ?: invalid())
        return SmartRule(field = field, op = op, value = ruleValue)
    }

    private fun decodeLimit(value: JsonObject): SmartPlaylistLimit {
        val enabled = value.boolOrNull("enabled") ?: false
        val count = value.longOrNull("count") ?: 0L
        val by =
            value.stringOrNull("by")?.let { raw ->
                if (raw.isEmpty()) {
                    SmartPlaylistOrder.Title
                } else {
                    SmartPlaylistOrder.fromRaw(raw) ?: throw SmartPlaylistException(SmartPlaylistError.InvalidLimit)
                }
            } ?: SmartPlaylistOrder.Title
        return SmartPlaylistLimit(enabled = enabled, count = count, by = by)
    }

    private fun decodeValue(element: JsonElement): SmartRuleValue =
        when (element) {
            is JsonObject -> {
                invalid()
            }

            is JsonArray -> {
                SmartRuleValue.ListValue(element.map(::decodeValue))
            }

            is JsonNull -> {
                invalid()
            }

            is JsonPrimitive -> {
                when {
                    !element.isString && element.content == "true" -> SmartRuleValue.Bool(true)
                    !element.isString && element.content == "false" -> SmartRuleValue.Bool(false)
                    !element.isString -> element.doubleOrNull?.let(SmartRuleValue::Number) ?: invalid()
                    else -> SmartRuleValue.Text(element.content)
                }
            }
        }

    private fun JsonObject.objectOrNull(key: String): JsonObject? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return element as? JsonObject ?: invalid()
    }

    private fun JsonObject.arrayOrNull(key: String): JsonArray? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return element as? JsonArray ?: invalid()
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: invalid()
    }

    private fun JsonObject.boolOrNull(key: String): Boolean? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive ?: invalid()
        if (primitive.isString) invalid()
        return when (primitive.content) {
            "true" -> true
            "false" -> false
            else -> invalid()
        }
    }

    private fun JsonObject.longOrNull(key: String): Long? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive ?: invalid()
        if (primitive.isString) invalid()
        // Swift JSONDecoder Int is 64-bit. Parse the digits exactly: going
        // through Double would round an out-of-range value back into range.
        return exactLong(primitive.content) ?: invalid()
    }

    /** The exact value of an integral JSON number such as `25`, `25.0` or `2.5e1`, else null. */
    private fun exactLong(literal: String): Long? {
        val match = JsonNumber.matchEntire(literal) ?: return null
        val (sign, whole, fraction, exponentText) = match.destructured
        val exponent = if (exponentText.isEmpty()) 0 else exponentText.toIntOrNull() ?: return null
        var digits = (whole + fraction).trimStart('0')
        if (digits.isEmpty()) return 0L
        val shift = exponent.toLong() - fraction.length
        if (shift < 0) {
            val drop = -shift
            if (drop >= digits.length || digits.takeLast(drop.toInt()).any { it != '0' }) return null
            digits = digits.dropLast(drop.toInt())
        } else {
            if (digits.length + shift > 19) return null
            digits += "0".repeat(shift.toInt())
        }
        return (sign + digits).toLongOrNull()
    }

    private fun encodeConfig(config: SmartPlaylistConfig): JsonObject =
        buildJsonObject {
            put("root", encodeGroup(config.root))
            put(
                "limit",
                buildJsonObject {
                    put("enabled", config.limit.enabled)
                    put("count", config.limit.count)
                    put("by", config.limit.by.raw)
                },
            )
            put("live_updating", config.liveUpdating)
        }

    private fun encodeGroup(group: SmartRuleGroup): JsonObject =
        buildJsonObject {
            put("match", group.match.raw)
            put("rules", buildJsonArray { for (rule in group.rules) add(encodeRule(rule)) })
            put("groups", buildJsonArray { for (child in group.groups) add(encodeGroup(child)) })
        }

    private fun encodeRule(rule: SmartRule): JsonObject =
        buildJsonObject {
            put("field", rule.field.raw)
            put("op", rule.op.raw)
            put("value", encodeValue(rule.value))
        }

    private fun encodeValue(value: SmartRuleValue): JsonElement =
        when (value) {
            is SmartRuleValue.Text -> JsonPrimitive(value.value)
            is SmartRuleValue.Number -> number(value.value)
            is SmartRuleValue.Bool -> JsonPrimitive(value.value)
            is SmartRuleValue.ListValue -> buildJsonArray { for (item in value.values) add(encodeValue(item)) }
        }

    private fun number(value: Double): JsonPrimitive =
        if (value.isFinite() && value % 1.0 == 0.0 && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
            JsonPrimitive(value.toLong())
        } else {
            JsonPrimitive(value)
        }

    private fun invalid(): Nothing = throw SmartPlaylistException(SmartPlaylistError.InvalidRule)
}

/** Desktop `MoodDensityGrid`: 32 x 32 buckets indexed by danceability, then energy. */
data class MoodDensityGrid(
    val counts: List<List<Int>>,
    val analyzedCount: Int,
    val totalCount: Int,
) {
    companion object {
        const val Size = 32

        fun empty(totalCount: Int = 0): MoodDensityGrid =
            MoodDensityGrid(List(Size) { List(Size) { 0 } }, analyzedCount = 0, totalCount = totalCount)
    }
}

/**
 * Port of desktop `MoodPlaylistSelection`: a mood playlist is represented as
 * ordinary constrained feature rules so the saved playlist stays editable.
 */
data class MoodPlaylistSelection(
    val energy: Bounds = Bounds(0.25, 0.75),
    val danceability: Bounds = Bounds(0.25, 0.75),
    val brightness: Bounds = Bounds(0.0, 1.0),
) {
    data class Bounds(
        val lower: Double,
        val upper: Double,
    ) {
        val isValid: Boolean get() = lower >= 0.0 && lower < upper && upper <= 1.0
    }

    companion object {
        fun from(config: SmartPlaylistConfig): MoodPlaylistSelection? {
            val root = config.root
            if (root.match != SmartRuleMatch.All || root.groups.isNotEmpty()) return null
            if (root.rules.size !in 2..3) return null

            fun bounds(field: SmartRuleField): Bounds? {
                val rule = root.rules.firstOrNull { it.field == field && it.op == SmartRuleOperator.Between } ?: return null
                val range = runCatching { rule.operand() }.getOrNull() as? SmartRuleOperand.Range ?: return null
                return Bounds(range.lower, range.upper)
            }
            val energy = bounds(SmartRuleField.Energy) ?: return null
            val danceability = bounds(SmartRuleField.Danceability) ?: return null
            var brightness = Bounds(0.0, 1.0)
            if (root.rules.size == 3) brightness = bounds(SmartRuleField.Brightness) ?: return null
            return MoodPlaylistSelection(energy, danceability, brightness).takeIf(MoodPlaylistSelection::isValid)
        }
    }

    val isValid: Boolean get() = energy.isValid && danceability.isValid && brightness.isValid

    fun config(
        limit: SmartPlaylistLimit,
        liveUpdating: Boolean,
    ): SmartPlaylistConfig {
        if (!isValid) throw SmartPlaylistException(SmartPlaylistError.InvalidRule)

        fun rule(
            field: SmartRuleField,
            bounds: Bounds,
        ) = SmartRule(
            field,
            SmartRuleOperator.Between,
            SmartRuleValue.ListValue(listOf(SmartRuleValue.Number(bounds.lower), SmartRuleValue.Number(bounds.upper))),
        )
        val rules = mutableListOf(rule(SmartRuleField.Energy, energy), rule(SmartRuleField.Danceability, danceability))
        if (brightness != Bounds(0.0, 1.0)) rules += rule(SmartRuleField.Brightness, brightness)
        val config =
            SmartPlaylistConfig(
                root = SmartRuleGroup(rules = rules),
                limit = limit,
                liveUpdating = liveUpdating,
            )
        config.validate()
        return config
    }
}
