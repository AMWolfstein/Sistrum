package me.misa198.airmedy.domain

/** Frozen iOS target; M001's parity contract and tests are Android-only. */
internal actual fun foldUnicode(value: String): String =
    value.replace("đ", "d").replace("Đ", "D")

internal actual fun stripLeadingPunctuationSymbols(value: String): String =
    value.dropWhile { it.isWhitespace() || !it.isLetterOrDigit() }

internal actual fun canonicalKey(value: String): String = value
