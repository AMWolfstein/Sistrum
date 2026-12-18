package com.amwolfstein.sistrum.parity.settings

import com.amwolfstein.sistrum.parity.support.TestReference
import com.amwolfstein.sistrum.parity.support.repoRoot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** D-09: every visible T019 label exists in all 11 non-English resources. */
class SettingsTranslationParityTest {
    private val newKeys =
        listOf(
            "appearance_language_title",
            "appearance_language_desc",
            "appearance_theme_desc",
            "appearance_accent_title",
            "appearance_accent_desc",
            "appearance_accent_custom",
            "appearance_accent_apply",
            "appearance_accent_invalid",
            "settings_general",
            "general_title",
            "general_behavior_title",
            "playback_max_queue_size",
            "playback_max_queue_size_desc",
            "general_updates_title",
            "general_auto_updates",
            "general_check_updates",
            "general_updates_manual",
            "about_taglib_license",
            "about_lua_license",
            "about_license_load_failed",
            "about_open_data_folder",
            "about_data_usage",
            "about_storage_settings",
            "about_data_folder_unavailable",
            "settings_save_failed",
        )

    @Test
    fun U_SET_03_D_09_T019_new_settings_have_all_eleven_translations() {
        val root = File(repoRoot(), "mobile/androidApp/src/main/res")
        val directories = root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("values-") && it.name != "values-en" }
        assertEquals(11, directories.size)
        for (directory in directories) {
            val values = parseValues(File(directory, "strings.xml"))
            val missing = newKeys.filterNot(values::containsKey)
            assertTrue("${directory.name} missing $missing", missing.isEmpty())
        }
    }

    @Test
    fun U_SET_03_D_09_T019_distinct_actions_have_distinct_labels_in_every_language() {
        val root = File(repoRoot(), "mobile/androidApp/src/main/res")
        val directories = root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("values-") && it.name != "values-en" }
        val catalog =
            Json
                .parseToJsonElement(
                    TestReference.text("Airmedy/Resources/Localizable.xcstrings"),
                ).jsonObject
                .getValue("strings")
                .jsonObject
        // Android resources cannot use the dotted desktop key names; this map
        // keeps the visible label equal to the desktop source it was ported from.
        val desktopLabels =
            mapOf(
                "metadata_save" to "common.save",
                "metadata_retry" to "storage.retry",
                "playlist_import_confirm" to "sidebar.import",
                "artist_artwork_preview" to "lyrics.find.preview_mode",
                "artist_artwork_remove" to "settings.delimiters.remove",
                "remove" to "settings.delimiters.remove",
                "library_remove_folder" to "settings.folders.remove_folder",
                "library_remove_folder_title" to "settings.folders.remove_folder_title",
                "library_phase_indexing" to "settings.sync.optimizing_search",
                "metadata_export_artwork" to "metadata.export_artwork",
                "metadata_export_failed" to "metadata.export_failed",
            )
        for (directory in directories) {
            val locale = directory.name.removePrefix("values-")
            val values = parseValues(File(directory, "strings.xml"))
            assertNotEquals("${directory.name}: choose/clear folder", values["lyrics_choose_folder"], values["lyrics_clear_folder"])
            assertNotEquals(
                "${directory.name}: selected folder is not a choose action",
                values["lyrics_choose_folder"],
                values["lyrics_selected_folder"],
            )
            assertNotEquals(
                "${directory.name}: selected folder is not a clear action",
                values["lyrics_clear_folder"],
                values["lyrics_selected_folder"],
            )
            assertFalse(
                "${directory.name}: Finder wording",
                values["track_info_open_file"].orEmpty().contains("Finder") || values["track_info_open_file"].orEmpty().contains("访达"),
            )
            assertNotEquals("${directory.name}: import action", values["playlist_import_confirm"], values["mobile_sync_replace_title"])
            assertNotEquals("${directory.name}: pin action", values["playlist_pin"], values["playlist_unpin"])
            assertNotEquals(
                "${directory.name}: pin action is not a section title",
                values["playlist_pin"],
                values["playlist_pinned_section"],
            )
            assertNotEquals(
                "${directory.name}: unpin action is not a section title",
                values["playlist_unpin"],
                values["playlist_pinned_section"],
            )
            assertNotEquals(
                "${directory.name}: local lyrics is not a select action",
                values["lyrics_local_title"],
                values["find_lyrics_select"],
            )
            assertNotEquals("${directory.name}: resume is not retry", values["library_analysis_resume"], values["library_analysis_retry"])
            assertNotEquals(
                "${directory.name}: paused is not an error",
                values["library_analysis_paused"],
                values["library_analysis_error"],
            )
            assertNotEquals(
                "${directory.name}: loading is not a search hint",
                values["library_search_loading_title"],
                values["library_search_placeholder"],
            )
            assertNotEquals(
                "${directory.name}: loading is not an error hint",
                values["library_search_loading_description"],
                values["library_search_error_description"],
            )
            assertNotEquals(
                "${directory.name}: scan complete is not a sync phase",
                values["library_scan_notification_complete"],
                values["library_phase_complete"],
            )
            for ((androidKey, desktopKey) in desktopLabels) {
                val expected = desktopValue(catalog, desktopKey, locale)
                assertTrue("${directory.name}: missing desktop $desktopKey", expected != null)
                assertEquals(
                    "${directory.name}: $androidKey must match $desktopKey",
                    normalize(expected.orEmpty()),
                    normalize(values[androidKey].orEmpty()),
                )
            }
        }
    }

    private fun desktopValue(
        strings: kotlinx.serialization.json.JsonObject,
        key: String,
        locale: String,
    ): String? =
        strings[key]
            ?.jsonObject
            ?.get("localizations")
            ?.jsonObject
            ?.get(locale)
            ?.jsonObject
            ?.get("stringUnit")
            ?.jsonObject
            ?.get("value")
            ?.jsonPrimitive
            ?.contentOrNull

    private fun normalize(value: String): String =
        value
            .replace("\\'", "'")
            .replace('’', '\'')
            .replace("…", "...")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun parseValues(file: File): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("string")
        return buildMap {
            for (index in 0 until nodes.length) {
                val node = nodes.item(index)
                val name = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
                put(name, node.textContent)
            }
        }
    }
}
