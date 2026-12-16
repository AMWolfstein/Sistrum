package com.amwolfstein.sistrum.domain

import java.text.BreakIterator
import java.text.Normalizer

internal actual fun foldUnicode(value: String): String {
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
    return Normalizer.normalize(stripped, Normalizer.Form.NFC)
        .replace("đ", "d")
        .replace("Đ", "D")
}

internal actual fun stripLeadingPunctuationSymbols(value: String): String {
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

internal actual fun canonicalKey(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFC)

private fun allPunctuationSymbolsOrWhitespace(value: String, start: Int, end: Int): Boolean {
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
