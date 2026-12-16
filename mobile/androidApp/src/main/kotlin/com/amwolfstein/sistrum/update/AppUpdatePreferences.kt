package com.amwolfstein.sistrum.update

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import com.amwolfstein.sistrum.settings.resumeAfterReadFailure
import com.amwolfstein.sistrum.settings.savePreference

private val Context.updateSettingsDataStore by preferencesDataStore(name = "update_settings")
private val AutomaticChecksKey = booleanPreferencesKey("updates.auto_check")

/** Desktop AppUpdates.automaticallyChecks defaults to on; Android persists it in DataStore. */
internal class AppUpdatePreferences(
    private val context: Context,
    private val source: Flow<Preferences>? = null,
) {
    internal val dataStore = context.updateSettingsDataStore
    /** The leading null is the explicit not-loaded state; it never starts a check. */
    val automaticChecks: Flow<Boolean?> = flow {
        emit(null)
        emitAll(
            (source ?: dataStore.data)
                .map<Preferences, Boolean?> { it[AutomaticChecksKey] ?: DefaultAutomaticChecks }
                // An unreadable choice may have been "off": do not check automatically.
                .resumeAfterReadFailure(false),
        )
    }

    suspend fun setAutomaticChecks(enabled: Boolean): Boolean =
        savePreference { dataStore.edit { it[AutomaticChecksKey] = enabled } }

    companion object {
        const val DefaultAutomaticChecks = true
        const val AutomaticChecksPreferenceKey = "updates.auto_check"
    }
}

/**
 * A startup action may run only after its persisted preference has loaded.
 * Null is the explicit not-loaded state, not the on/off default.
 */
internal suspend fun startupUpdateCheck(
    automaticChecks: Flow<Boolean?>,
    production: Boolean,
    check: () -> Unit,
): Boolean {
    val enabled = automaticChecks.first { it != null } ?: return false
    if (production && enabled) {
        check()
        return true
    }
    return false
}
