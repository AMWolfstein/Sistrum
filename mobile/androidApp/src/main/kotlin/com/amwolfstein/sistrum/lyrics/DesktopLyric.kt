package com.amwolfstein.sistrum.lyrics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A legacy lyric document (`content`, `source`, `format`, `meta.credit`). An empty or unknown
 * `format` stays untagged. Kept for reading converted legacy rows.
 */
internal fun desktopLyric(rawJson: String): Lyric? =
    runCatching {
        val document = Json.parseToJsonElement(rawJson).jsonObject
        val content = document["content"]?.jsonPrimitive?.contentOrNull ?: return@runCatching null
        val format = document["format"]?.jsonPrimitive?.contentOrNull?.let { name -> LyricsFormat.entries.firstOrNull { it.name == name } }
        Lyric(
            content = content,
            source = document["source"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            format = format,
            credit =
                (document["meta"] as? JsonObject)
                    ?.get("credit")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty(),
        )
    }.getOrNull()
