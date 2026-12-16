package com.amwolfstein.sistrum.domain

/**
 * Canonical decomposition, combining-mark removal and recomposition. Android
 * uses the platform Unicode normalization tables; the frozen iOS target has a
 * simple fallback because M001 is Android-only.
 */
internal expect fun foldUnicode(value: String): String

/**
 * Removes leading characters whose Unicode scalars are all punctuation,
 * symbols or whitespace, matching Swift's `String.drop(while:)` over
 * `Character`s. Working on a UTF-16 `Char` would leave a surrogate half of an
 * emoji behind and would miss quote punctuation.
 */
internal expect fun stripLeadingPunctuationSymbols(value: String): String

/** Canonical form used only for equality, so precomposed and decomposed spellings compare equal. */
internal expect fun canonicalKey(value: String): String

/** Swift `String ==` semantics for user text: compare canonical Unicode forms. */
internal fun canonicalEquals(left: String, right: String): Boolean =
    canonicalKey(left) == canonicalKey(right)

/**
 * Swift `Character.isWhitespace` / `whitespacesAndNewlines` semantics. Kotlin's
 * `Char.isWhitespace()` on the host omits non-breaking spaces (U+00A0 and
 * U+202F), so use the explicit Unicode White_Space set for every policy trim,
 * split and collapse instead of the platform helper.
 */
internal fun Char.isUnicodeWhitespace(): Boolean = when (this) {
    '\u0009', '\u000A', '\u000B', '\u000C', '\u000D', '\u0020', '\u0085',
    '\u00A0', '\u1680', '\u2028', '\u2029', '\u202F', '\u205F', '\u3000' -> true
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
