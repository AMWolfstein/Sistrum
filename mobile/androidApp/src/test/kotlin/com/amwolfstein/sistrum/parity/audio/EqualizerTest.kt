package com.amwolfstein.sistrum.parity.audio

import androidx.datastore.preferences.core.edit
import com.amwolfstein.sistrum.parity.storage.StartupGateApplication
import com.amwolfstein.sistrum.player.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = StartupGateApplication::class, manifest = Config.NONE)
class EqualizerTest {
    @org.junit.Before
    fun resetPreferences() {
        runBlocking { RuntimeEnvironment.getApplication().playbackPreferencesDataStore.edit { it.clear() } }
    }

    @Test
    fun D_PLAY_27_all_pinned_curves_and_selection_enables_EQ() =
        runBlocking {
            val expected =
                javaClass.getResourceAsStream("/parity/audio/presets.tsv")!!.bufferedReader().useLines { rows ->
                    rows
                        .map { line ->
                            val (key, name, gains) = line.split('\t')
                            EqualizerPreset(key, name, gains.split(',').map(String::toFloat))
                        }.toList()
                }
            assertEquals(31, expected.size)
            assertEquals(expected, EqualizerPresets)
            assertEquals(listOf(32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000), EqualizerFrequenciesHz)
            val prefs = EqualizerPreferences(RuntimeEnvironment.getApplication())
            prefs.setEnabled(false)
            prefs.selectPreset("rock")
            assertArrayEquals(
                expected.single { it.key == "rock" }.gainsDb.toFloatArray(),
                equalizerDspConfig(prefs.settings.first()).eqBandGainsDb,
                0f,
            )
        }

    @Test
    fun D_PLAY_28_reject_malformed_curves_without_rounding_valid_saved_values() {
        fun decode(gains: String) = parseUserProfiles("""[{"key":"user_a","name":"A","gains":[$gains]}]""")
        val nine = List(9) { "1" }.joinToString(",")
        for (bad in listOf(nine, "$nine,2,3", "$nine,13", "$nine,-12.01", "$nine,\"NaN\"", "$nine,null,1")) {
            assertTrue(bad, decode(bad).isEmpty())
        }
        assertEquals(1.25f, decode("$nine,1.25").single().gainsDb.last(), 0f)
    }

    @Test
    fun D_PLAY_28_D_PLAY_31_edit_rename_protect_and_disable() =
        runBlocking {
            val prefs = EqualizerPreferences(RuntimeEnvironment.getApplication())
            prefs.createProfile("a".repeat(81))
            assertTrue(
                prefs.settings
                    .first()
                    .userProfiles
                    .isEmpty(),
            )
            prefs.createProfile(" Test ")
            val original = prefs.settings.first()
            assertTrue(original.enabled)
            prefs.renameProfile(original.presetKey, " Updated ")
            prefs.setBand(original, 0, -1.25f)
            prefs.setBand(original, 1, 1.25f)
            prefs.setBand(original, 0, Float.NaN)
            prefs.setWidth(300f)
            prefs.setPreamp(15f)
            val saved = prefs.settings.first()
            assertEquals("Updated", saved.selectedProfile.name)
            assertEquals(listOf(-1.5f, 1.5f), saved.gainsDb.take(2))
            assertEquals(12f, equalizerDspConfig(saved).preampGainDb, 0f)
            assertEquals(2f, equalizerDspConfig(saved).stereoWidth, 0f)
            prefs.setEnabled(false)
            val bypass = equalizerDspConfig(prefs.settings.first())
            assertEquals(1f, bypass.stereoWidth, 0f)
            assertEquals(0f, bypass.preampGainDb, 0f)
            assertArrayEquals(FloatArray(10), bypass.eqBandGainsDb, 0f)
            prefs.deleteProfile(saved.presetKey)
            prefs.renameProfile("flat", "Oops")
            prefs.deleteProfile("flat")
            prefs.selectPreset(saved.presetKey)
            assertEquals(
                "Flat",
                prefs.settings
                    .first()
                    .selectedProfile.name,
            )
            assertFalse(prefs.settings.first().enabled)
        }

    @Test
    fun D_PLAY_28_invalid_saved_override_rejects_the_entire_EQ_snapshot() =
        runBlocking {
            val context = RuntimeEnvironment.getApplication()
            val prefs = EqualizerPreferences(context)
            prefs.selectPreset("rock")
            context.playbackPreferencesDataStore.edit {
                it[
                    androidx.datastore.preferences.core
                        .stringPreferencesKey("equalizer_profile_edits"),
                ] =
                    "flat=1,2,3,4,5,6,7,8,9,10;bad=1,2,3,4,5,6,7,8,9,10"
            }
            val settings = prefs.settings.first()
            assertFalse(settings.enabled)
            assertTrue(settings.editedGainsDb.isEmpty())
            assertEquals("flat", settings.presetKey)
        }
}
