package com.amwolfstein.sistrum.parity.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import com.amwolfstein.sistrum.update.AppUpdatePreferences
import com.amwolfstein.sistrum.update.startupUpdateCheck
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class AppUpdatePreferencesParityTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun U_SET_02_U_SET_19_automatic_update_checks_default_on_and_persist() =
        runBlocking {
            val preferences = AppUpdatePreferences(context)
            preferences.dataStore.edit { it.clear() }
            assertNull(preferences.automaticChecks.first())
            assertTrue(preferences.automaticChecks.first { it != null } == true)
            preferences.setAutomaticChecks(false)
            assertFalse(preferences.automaticChecks.first { it != null } == true)
            assertFalse(
                preferences.dataStore.data
                    .first()
                    .asMap()
                    .isEmpty(),
            )
        }

    @Test
    fun U_SET_02_U_SET_19_startup_check_waits_for_the_loaded_preference() =
        runBlocking {
            var checks = 0
            val waiting = MutableStateFlow<Boolean?>(null)
            val pending = async { startupUpdateCheck(waiting, production = true) { checks++ } }
            yield()
            assertEquals(0, checks)
            waiting.value = false
            assertFalse(pending.await())
            assertEquals(0, checks)

            val enabled = MutableStateFlow<Boolean?>(null)
            val triggered = async { startupUpdateCheck(enabled, production = true) { checks++ } }
            yield()
            assertEquals(0, checks)
            enabled.value = true
            assertTrue(triggered.await())
            assertEquals(1, checks)
        }

    @Test
    fun U_SET_02_U_SET_19_a_saved_disabled_preference_never_triggers_the_startup_check() =
        runBlocking {
            val preferences = AppUpdatePreferences(context)
            preferences.dataStore.edit { it.clear() }
            preferences.setAutomaticChecks(false)
            var checks = 0
            assertFalse(startupUpdateCheck(preferences.automaticChecks, production = true) { checks++ })
            assertEquals(0, checks)
            preferences.setAutomaticChecks(true)
            assertTrue(startupUpdateCheck(preferences.automaticChecks, production = true) { checks++ })
            assertEquals(1, checks)
        }

    @Test
    fun D_APP_19_T019_an_unreadable_preference_starts_no_automatic_check() =
        runBlocking {
            val preferences = AppUpdatePreferences(context, flow { throw IOException("unreadable") })
            var checks = 0
            assertFalse(startupUpdateCheck(preferences.automaticChecks, production = true) { checks++ })
            assertEquals(0, checks)
            assertEquals(listOf(null, false), preferences.automaticChecks.take(2).toList())
        }

    @Test
    fun D_APP_19_U_SET_19_T019_the_toggle_shows_the_saved_value_after_a_read_failure() =
        runBlocking {
            val stored = AppUpdatePreferences(context).dataStore
            AppUpdatePreferences(context).setAutomaticChecks(false)
            var failOnce = true
            val preferences =
                AppUpdatePreferences(
                    context,
                    flow {
                        if (failOnce) {
                            failOnce = false
                            throw IOException("unreadable")
                        }
                        emitAll(stored.data)
                    },
                )
            val shown = mutableListOf<Boolean?>()
            val screen = launch { preferences.automaticChecks.collect { shown += it } }
            withTimeout(5_000) { while (shown.lastOrNull() != false) yield() }
            assertTrue(preferences.setAutomaticChecks(true))
            withTimeout(5_000) { while (shown.lastOrNull() != true) delay(10) }
            screen.cancel()
        }
}
