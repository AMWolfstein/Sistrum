package com.amwolfstein.sistrum.settings

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * API 33+ uses the platform per-app locale as the single source of truth.
 * API 31/32 have no LocaleManager, so a non-blocking in-memory wrapper applies
 * the language loaded from DataStore. Nothing reads storage in attach.
 */
internal object AppLocale {
    @Volatile
    private var cached: AppLanguage? = null

    val usesPlatformLocale: Boolean
        get() = Build.VERSION.SDK_INT >= 33

    fun wrap(context: Context): Context {
        // The platform applies the app locale; an empty one is "system default".
        if (usesPlatformLocale) return context
        val language = cached ?: SettingsDefaults.Language
        Locale.setDefault(language.locale)
        val configuration =
            Configuration(context.resources.configuration).apply {
                setLocales(LocaleList(language.locale))
                setLayoutDirection(language.locale)
            }
        return context.createConfigurationContext(configuration)
    }

    fun currentLanguage(context: Context): AppLanguage =
        if (usesPlatformLocale) {
            platformLanguage(context) ?: systemLanguage()
        } else {
            cached ?: SettingsDefaults.Language
        }

    /** The language the resources resolve to while the app follows the system. */
    private fun systemLanguage(): AppLanguage {
        val locales = Resources.getSystem().configuration.locales
        return (0 until locales.size()).firstNotNullOfOrNull { index ->
            AppLanguage.entries.firstOrNull { it.code == locales[index].language }
        } ?: SettingsDefaults.Language
    }

    /** Null means the platform has no explicit app locale. */
    fun platformLanguage(context: Context): AppLanguage? {
        if (!usesPlatformLocale) return null
        val locales =
            runCatching {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
            }.getOrNull() ?: return null
        if (locales.isEmpty) return null
        return AppLanguage.fromStorage(locales[0].language)
    }

    fun apply(
        context: Context,
        language: AppLanguage,
    ) {
        remember(language)
        if (usesPlatformLocale) {
            runCatching {
                context
                    .getSystemService(LocaleManager::class.java)
                    ?.applicationLocales = LocaleList(language.locale)
            }
        }
    }

    fun remember(language: AppLanguage) {
        cached = language
        Locale.setDefault(language.locale)
    }

    fun currentLocaleMatches(
        context: Context,
        language: AppLanguage,
    ): Boolean = currentLanguage(context) == language

    fun resetForTest(context: Context? = null) {
        cached = null
        Locale.setDefault(Locale.ENGLISH)
        if (context != null && usesPlatformLocale) {
            runCatching {
                context
                    .getSystemService(LocaleManager::class.java)
                    ?.applicationLocales = LocaleList.getEmptyLocaleList()
            }
        }
    }
}
