package com.amwolfstein.sistrum.parity.browse

import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.scan.LibraryPhase
import com.amwolfstein.sistrum.ui.components.SistrumDialogDismissPolicy
import com.amwolfstein.sistrum.ui.screens.LibraryScanProgressDismissPolicy
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsUiState
import com.amwolfstein.sistrum.ui.screens.delimiterValidationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySettingsStateTest {
    @Test
    fun library_settings_state_separates_scan_locking_from_a_settings_save() {
        val idle = LibrarySettingsUiState(isLoaded = true)
        assertFalse(idle.busy)
        assertFalse(idle.locked)
        assertFalse(idle.showsProgress)

        val scanning = idle.copy(snapshotBusy = true, phase = LibraryPhase.Scanning, current = 3, total = 10)
        assertTrue(scanning.locked)
        assertTrue(scanning.showsProgress)
        val backgroundScan = scanning.copy(background = true)
        assertTrue("background scans still lock the library", backgroundScan.locked)
        assertFalse("background scans do not open the progress modal", backgroundScan.showsProgress)

        val saving =
            idle.copy(
                pending = true,
                pendingSettingsSave = true,
                snapshotBusy = true,
                phase = LibraryPhase.Idle,
            )
        assertTrue(saving.busy)
        assertFalse("a settings save only blocks input, it does not lock the page", saving.locked)
        assertFalse(saving.showsProgress)

        val pendingScan = idle.copy(pending = true)
        assertTrue(pendingScan.locked)
        assertTrue("a pending scan has no service phase yet", !pendingScan.showsProgress)
    }

    @Test
    fun U_SET_05_library_controls_lock_busy_and_optimize_search_is_enabled() {
        val idle =
            LibrarySettingsUiState(
                isLoaded = true,
                folders = listOf(WatchedFolder("root", "/Music")),
            )
        assertFalse(idle.controlsLocked)
        assertTrue("T013 owns the index and enables the real rebuild action", idle.optimizeSearchAvailable)
        assertFalse("without folders there is nothing to index", idle.copy(folders = emptyList()).optimizeSearchAvailable)

        val saving = idle.copy(pending = true, pendingSettingsSave = true)
        assertFalse("a settings save keeps the page visible", saving.locked)
        assertTrue("but every picker and interval control is locked", saving.controlsLocked)
        assertTrue("the action remains available after the save", saving.optimizeSearchAvailable)

        val scanning = idle.copy(snapshotBusy = true, phase = LibraryPhase.Scanning)
        assertTrue(scanning.controlsLocked)
    }

    @Test
    fun U_SET_05_scan_progress_dialog_disables_back_and_outside_dismissal() {
        assertEquals(
            SistrumDialogDismissPolicy(dismissOnBackPress = false, dismissOnClickOutside = false),
            LibraryScanProgressDismissPolicy,
        )
    }

    @Test
    fun U_SET_07_delimiter_duplicate_check_uses_canonical_equivalence() {
        assertEquals(
            R.string.library_delimiter_error_duplicate,
            delimiterValidationError("e\u0301", listOf("\u00e9")),
        )
        // Canonical equivalence is not case-folded: the shared validator keeps
        // distinct spellings distinct, and so does the inline editor check.
        assertNull(delimiterValidationError("A", listOf("a")))
    }

    @Test
    fun library_delimiter_validation_matches_the_desktop_limits() {
        assertNull(delimiterValidationError("|", listOf(";")))
        assertEquals(R.string.library_delimiter_error_empty, delimiterValidationError("", emptyList()))
        assertEquals(R.string.library_delimiter_error_duplicate, delimiterValidationError(";", listOf(";")))
        assertEquals(R.string.library_delimiter_error_too_long, delimiterValidationError("123456", emptyList()))
        assertNull(delimiterValidationError("12345", emptyList()))
        // Unicode scalar count, not UTF-16 code units.
        assertNull(delimiterValidationError("\uD83C\uDFB5\uD83C\uDFB5", emptyList()))
    }
}
