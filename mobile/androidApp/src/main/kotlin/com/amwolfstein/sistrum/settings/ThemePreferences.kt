package com.amwolfstein.sistrum.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

private val Context.themeDataStore by preferencesDataStore(name = "appearance")
private val ThemeKey = stringPreferencesKey(AppearanceKeys.Theme)
private val LegacyThemeKey = stringPreferencesKey(AppearanceKeys.LegacyTheme)
private val AccentKey = stringPreferencesKey(AppearanceKeys.Accent)
private val ReduceTransparencyKey = booleanPreferencesKey(AppearanceKeys.ReduceTransparency)
private val LanguageKey = stringPreferencesKey(AppearanceKeys.Language)
private val PlatformLocaleInitializedKey = booleanPreferencesKey("appearance.platformLocaleInitialized")

enum class ThemeMode(
    val storageValue: String,
    val labelRes: Int,
) {
    System("system", com.amwolfstein.sistrum.R.string.theme_system),
    Light("light", com.amwolfstein.sistrum.R.string.theme_light),
    Dark("dark", com.amwolfstein.sistrum.R.string.theme_dark),
    Oled("oled", com.amwolfstein.sistrum.R.string.theme_oled),
    ;

    companion object {
        fun fromStorage(value: String?): ThemeMode =
            when (value?.trim()?.lowercase()) {
                // Desktop stores the fourth theme as `black`; Android has always stored `oled`.
                "black" -> Oled

                else -> entries.firstOrNull { it.storageValue == value } ?: SettingsDefaults.Theme
            }
    }
}

/** Settings reads and writes shared by the shell and its host ViewModels. */
interface ThemeModeStore {
    val themeMode: Flow<ThemeMode>
    val reduceTransparency: Flow<Boolean>
    val accentColor: Flow<String>
    val language: Flow<AppLanguage>

    suspend fun setThemeMode(themeMode: ThemeMode)

    suspend fun setReduceTransparency(enabled: Boolean)

    suspend fun setAccentColor(hex: String)

    suspend fun setLanguage(language: AppLanguage)
}

class ThemePreferences(
    private val context: Context,
) : ThemeModeStore {
    internal val dataStore = context.themeDataStore
    private val data = dataStore.data.emptyOnReadFailure()

    override val themeMode: Flow<ThemeMode> =
        data.map { preferences: Preferences ->
            ThemeMode.fromStorage(
                preferences[ThemeKey] ?: preferences[LegacyThemeKey],
            )
        }
    override val reduceTransparency: Flow<Boolean> =
        data.map { preferences: Preferences ->
            preferences[ReduceTransparencyKey] ?: SettingsDefaults.ReduceTransparency
        }
    override val accentColor: Flow<String> =
        data.map { preferences: Preferences ->
            AccentColor.normalize(preferences[AccentKey])
        }
    override val language: Flow<AppLanguage> =
        if (AppLocale.usesPlatformLocale) {
            flow {
                var previous: AppLanguage? = null
                while (true) {
                    val current = AppLocale.currentLanguage(context)
                    if (current != previous) {
                        previous = current
                        emit(current)
                    }
                    delay(500)
                }
            }
        } else {
            data.map { preferences -> AppLanguage.fromStorage(preferences[LanguageKey]) }
        }

    override suspend fun setThemeMode(themeMode: ThemeMode) {
        savePreference {
            dataStore.edit { preferences ->
                preferences[ThemeKey] = themeMode.storageValue
                // Keep one source of truth after the first write through this key.
                preferences.remove(LegacyThemeKey)
            }
        }
    }

    override suspend fun setReduceTransparency(enabled: Boolean) {
        savePreference { dataStore.edit { it[ReduceTransparencyKey] = enabled } }
    }

    override suspend fun setAccentColor(hex: String) {
        val normalized =
            AccentColor.parse(hex)?.hex
                ?: throw IllegalArgumentException("Accent colors use #RRGGBB")
        savePreference { dataStore.edit { it[AccentKey] = normalized } }
    }

    override suspend fun setLanguage(language: AppLanguage) {
        // Kept for API 31/32 and migration; API 33+ reads LocaleManager.
        val saved =
            savePreference {
                dataStore.edit { preferences ->
                    preferences[LanguageKey] = language.code
                    if (AppLocale.usesPlatformLocale) preferences[PlatformLocaleInitializedKey] = true
                }
            }
        // On API 33+ the platform keeps the choice even when this file cannot.
        if (saved || AppLocale.usesPlatformLocale) AppLocale.apply(context, language)
    }

    /**
     * Once per install on API 33+: the language saved on API 31/32, or the
     * desktop default (English), becomes the platform app locale unless one is
     * already set. Afterwards an empty platform locale is the user's "system
     * default" and is left alone.
     */
    suspend fun initializePlatformLocale() {
        if (!AppLocale.usesPlatformLocale) return
        dataStore.edit { preferences ->
            if (preferences[PlatformLocaleInitializedKey] == true) return@edit
            if (AppLocale.platformLanguage(context) == null) {
                AppLocale.apply(context, AppLanguage.fromStorage(preferences[LanguageKey]))
            }
            preferences[PlatformLocaleInitializedKey] = true
        }
    }
}
