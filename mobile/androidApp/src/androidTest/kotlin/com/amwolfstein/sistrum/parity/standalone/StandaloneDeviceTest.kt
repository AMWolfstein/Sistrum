package com.amwolfstein.sistrum.parity.standalone

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.analysis.AnalysisProgress
import com.amwolfstein.sistrum.library.analysis.AnalysisSettings
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.components.AnchoredPopupMenuHost
import com.amwolfstein.sistrum.ui.screens.AnalysisSettingsUiState
import com.amwolfstein.sistrum.ui.screens.LibraryAnalysisActions
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsContent
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsUiState
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.ZipFile

/**
 * Phone-side T023 standalone checks: the local library analysis UI survives
 * sync removal and the installed dev APK has no sync/pairing/camera/LAN
 * permissions, components or dex classes.
 */
@RunWith(AndroidJUnit4::class)
class StandaloneDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun label(id: Int) = context.getString(id)

    private fun analysisState(
        enabled: Boolean,
        progress: AnalysisProgress = AnalysisProgress(),
        error: String? = null,
    ) = AnalysisSettingsUiState(
        settings =
            AnalysisSettings(
                enabled = enabled,
                workers = 2,
                moodVersion = 2,
                formulaVersion = 2,
                generation = 4,
                percentileGeneration = 4,
            ),
        maxWorkers = 4,
        isLoaded = true,
        workerChoice = 2,
        progress = progress,
        error = error,
    )

    // Replacement for SyncContentTest#syncShowsActiveLibraryAnalysisPercentage.
    @Test
    fun standaloneShowsActiveLibraryAnalysisPercentage() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                AnchoredPopupMenuHost(hazeState = null) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        LibrarySettingsContent(
                            state = LibrarySettingsUiState(isLoaded = true, folders = listOf(WatchedFolder("root", "/Music"))),
                            analysis =
                                analysisState(
                                    enabled = true,
                                    progress =
                                        AnalysisProgress(
                                            done = 2,
                                            total = 3,
                                            libraryDone = 2,
                                            libraryTotal = 3,
                                            state = AnalysisProgress.State.Analyzing,
                                        ),
                                ),
                        )
                    }
                }
            }
        }
        compose.onNodeWithText(label(R.string.library_analysis_title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.library_analysis_progress_title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("analysis.progress").assertTextContains("2/3", substring = true)
        compose.onNodeWithTag("analysis.progress").assertTextContains("66%", substring = true)
    }

    // Replacement for SyncContentTest#syncHidesLibraryAnalysisWhenDisabled.
    @Test
    fun standaloneHidesLibraryAnalysisWhenDisabled() {
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                AnchoredPopupMenuHost(hazeState = null) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        LibrarySettingsContent(
                            state = LibrarySettingsUiState(isLoaded = true, folders = listOf(WatchedFolder("root", "/Music"))),
                            analysis =
                                analysisState(
                                    enabled = false,
                                    progress = AnalysisProgress(libraryDone = 2, libraryTotal = 3),
                                ),
                        )
                    }
                }
            }
        }
        compose.onNodeWithText(label(R.string.library_analysis_title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("analysis.progress").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.library_analysis_progress_title)).assertDoesNotExist()
        compose.onNodeWithText("66%").assertDoesNotExist()
    }

    // Replacement for AppNavigationTest#insufficientStorageAlertIsGlobalAndDismissible.
    @Test
    fun localLibraryAnalysisErrorDialogIsShownAndDismissed() {
        var dismissed = 0
        var analysis by mutableStateOf(analysisState(enabled = true, error = "Analysis needs attention"))
        compose.setContent {
            SistrumTheme(themeMode = ThemeMode.Light) {
                AnchoredPopupMenuHost(hazeState = null) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        LibrarySettingsContent(
                            state = LibrarySettingsUiState(isLoaded = true, folders = listOf(WatchedFolder("root", "/Music"))),
                            analysis = analysis,
                            analysisActions =
                                LibraryAnalysisActions(
                                    onErrorDismissed = {
                                        dismissed++
                                        analysis = analysis.copy(error = null)
                                    },
                                ),
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Analysis needs attention").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.ok)).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, dismissed) }
        compose.onNodeWithText("Analysis needs attention").assertDoesNotExist()
    }

    @Test
    fun standaloneInstalledDevAppHasNoSyncPairingPermissionsComponentsOrDexClasses() {
        val packageName = context.packageName
        assertTrue(
            "device test must target the dev package: $packageName",
            packageName == "com.amwolfstein.sistrum.dev" || packageName.endsWith(".dev"),
        )
        val info =
            context.packageManager
                .getPackageInfo(
                    packageName,
                    PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
                        PackageManager.GET_RECEIVERS,
                )
        val requested = info.requestedPermissions.orEmpty().toSet()
        val forbidden =
            setOf(
                "android.permission.CAMERA",
                "android.permission.ACCESS_LOCAL_NETWORK",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.CHANGE_WIFI_MULTICAST_STATE",
                "android.permission.RECORD_AUDIO",
                "android.permission.READ_CONTACTS",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.ACCESS_COARSE_LOCATION",
                "android.permission.ACCESS_BACKGROUND_LOCATION",
            )
        val leaked = requested.intersect(forbidden)
        assertTrue("installed app still requests $leaked", leaked.isEmpty())
        assertTrue(requested.contains("android.permission.INTERNET"))

        val components =
            buildList {
                info.activities?.forEach { add(it.name) }
                info.services?.forEach { add(it.name) }
                info.receivers?.forEach { add(it.name) }
            }
        assertTrue(
            "installed app still has sync/pairing components: ${components.filter { it.contains(".sync.") || it.contains(".pairing.") }}",
            components.none { it.contains(".sync.") || it.contains(".pairing.") || it.endsWith("LibrarySyncService") },
        )

        val sourceDir = context.applicationInfo.sourceDir
        val dex = StringBuilder()
        ZipFile(sourceDir).use { zip ->
            val entries =
                zip
                    .entries()
                    .asSequence()
                    .filter { it.name.matches(Regex("classes\\d*\\.dex")) }
                    .toList()
            assertFalse("installed APK has no dex", entries.isEmpty())
            for (entry in entries) {
                dex.append(String(zip.getInputStream(entry).use { it.readBytes() }, Charsets.ISO_8859_1))
            }
        }
        val text = dex.toString()
        assertFalse("installed dex has sync package", text.contains("Lcom/amwolfstein/sistrum/sync/"))
        assertFalse("installed dex has pairing package", text.contains("Lcom/amwolfstein/sistrum/pairing/"))
        listOf("SyncContent", "SyncViewModel", "LibrarySyncService", "HiveMq", "MQTT").forEach { name ->
            assertFalse("installed dex still has $name", text.contains(name))
        }
    }
}
