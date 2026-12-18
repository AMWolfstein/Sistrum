package com.amwolfstein.sistrum.library.search

import java.text.Normalizer
import java.util.Locale

private val SearchIndexMarks = Regex("\\p{M}+")
private val SearchIndexTokens = Regex("[\\p{L}\\p{N}]+")

internal fun searchFtsMatch(query: String): String? =
    SearchIndexTokens
        .findAll(searchIndexText(query))
        .map { "${it.value}*" }
        .joinToString(" AND ")
        .takeIf(String::isNotEmpty)

private fun searchIndexText(value: String): String =
    Normalizer
        .normalize(value, Normalizer.Form.NFD)
        .replace(SearchIndexMarks, "")
        .lowercase(Locale.ROOT)
        .replace('đ', 'd')
