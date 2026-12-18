package com.amwolfstein.sistrum.settings

import java.util.Locale

/**
 * Desktop `AppLanguage` (pinned e03ae81): twelve languages in the same order,
 * with English as the desktop default. Codes match Android's `values-*` folders.
 */
enum class AppLanguage(
    val code: String,
    val title: String,
) {
    English("en", "English"),
    Chinese("zh", "中文"),
    Vietnamese("vi", "Tiếng Việt"),
    Japanese("ja", "日本語"),
    Korean("ko", "한국어"),
    German("de", "Deutsch"),
    French("fr", "Français"),
    Spanish("es", "Español"),
    Portuguese("pt", "Português"),
    Italian("it", "Italiano"),
    Russian("ru", "Русский"),
    Thai("th", "ไทย"),
    ;

    val locale: Locale get() = Locale.forLanguageTag(code)

    companion object {
        fun fromStorage(value: String?): AppLanguage =
            entries.firstOrNull { it.code.equals(value, ignoreCase = true) } ?: SettingsDefaults.Language
    }
}
