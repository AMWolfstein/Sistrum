package com.amwolfstein.sistrum.domain

import java.text.BreakIterator
import java.text.Normalizer

/**
 * Canonical decomposition, combining-mark removal and recomposition. Android
 * uses the platform Unicode normalization tables.
 */
internal fun foldUnicode(value: String): String {
    val decomposed = Normalizer.normalize(value, Normalizer.Form.NFD)
    val stripped = StringBuilder(decomposed.length)
    var index = 0
    while (index < decomposed.length) {
        val codePoint = decomposed.codePointAt(index)
        if (Character.getType(codePoint) != Character.NON_SPACING_MARK.toInt()) {
            stripped.appendCodePoint(codePoint)
        }
        index += Character.charCount(codePoint)
    }
    return Normalizer
        .normalize(stripped, Normalizer.Form.NFC)
        .replace("đ", "d")
        .replace("Đ", "D")
}

/**
 * Removes leading characters whose Unicode scalars are all punctuation,
 * symbols or whitespace, matching Swift's `String.drop(while:)` over
 * `Character`s. Working on a UTF-16 `Char` would leave a surrogate half of an
 * emoji behind and would miss quote punctuation.
 */
internal fun stripLeadingPunctuationSymbols(value: String): String {
    if (value.isEmpty()) return value
    // BreakIterator groups surrogate pairs and combining sequences into the
    // same clusters that Swift calls Characters.
    val boundaries = BreakIterator.getCharacterInstance().apply { setText(value) }
    var start = boundaries.first()
    while (true) {
        val end = boundaries.next()
        if (end == BreakIterator.DONE) return ""
        if (!allPunctuationSymbolsOrWhitespace(value, start, end)) return value.substring(start)
        start = end
    }
}

/** Canonical form used only for equality, so precomposed and decomposed spellings compare equal. */
internal fun canonicalKey(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)

private fun allPunctuationSymbolsOrWhitespace(
    value: String,
    start: Int,
    end: Int,
): Boolean {
    var index = start
    while (index < end) {
        val codePoint = value.codePointAt(index)
        if (!isPunctuationSymbolOrWhitespace(codePoint)) return false
        index += Character.charCount(codePoint)
    }
    return true
}

private fun isPunctuationSymbolOrWhitespace(codePoint: Int): Boolean {
    if (codePoint <= 0xFFFF && codePoint.toChar().isUnicodeWhitespace()) return true
    val type = Character.getType(codePoint)
    return type in Character.DASH_PUNCTUATION.toInt()..Character.OTHER_PUNCTUATION.toInt() ||
        type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
        type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
        type in Character.MATH_SYMBOL.toInt()..Character.OTHER_SYMBOL.toInt()
}

/** Swift `String ==` semantics for user text: compare canonical Unicode forms. */
internal fun canonicalEquals(
    left: String,
    right: String,
): Boolean = canonicalKey(left) == canonicalKey(right)

/**
 * Swift `Character.isWhitespace` / `whitespacesAndNewlines` semantics. Kotlin's
 * `Char.isWhitespace()` on the host omits non-breaking spaces (U+00A0 and
 * U+202F), so use the explicit Unicode White_Space set for every policy trim,
 * split and collapse instead of the platform helper.
 */
internal fun Char.isUnicodeWhitespace(): Boolean =
    when (this) {
        '\u0009', '\u000A', '\u000B', '\u000C', '\u000D', '\u0020', '\u0085',
        '\u00A0', '\u1680', '\u2028', '\u2029', '\u202F', '\u205F', '\u3000',
        -> true

        else -> this in '\u2000'..'\u200A'
    }

internal fun String.trimUnicodeWhitespace(): String = trim { it.isUnicodeWhitespace() }

internal fun String.collapseUnicodeWhitespace(): String {
    val result = StringBuilder(length)
    var pendingSpace = false
    for (character in this) {
        if (character.isUnicodeWhitespace()) {
            if (result.isNotEmpty()) pendingSpace = true
        } else {
            if (pendingSpace) {
                result.append(' ')
                pendingSpace = false
            }
            result.append(character)
        }
    }
    return result.toString()
}
