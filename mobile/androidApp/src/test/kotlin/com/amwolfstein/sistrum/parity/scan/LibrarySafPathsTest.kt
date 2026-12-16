package com.amwolfstein.sistrum.parity.scan

import android.app.Application
import android.net.Uri
import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.library.scan.SafPaths
import com.amwolfstein.sistrum.library.scan.scanWorkPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibrarySafPathsTest {
    @Test
    fun D_DEP_23_saf_tree_ids_map_to_primary_and_removable_volume_paths() {
        assertEquals(
            "/storage/emulated/0",
            SafPaths.canonicalPath(
                Uri.parse("content://com.android.externalstorage.documents/tree/primary%3A"),
                "/storage/emulated/0",
            ),
        )
        assertEquals(
            "/storage/emulated/0/Music/My Folder/one.mp3",
            SafPaths.canonicalPath(
                Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMusic%2FMy%20Folder"),
                "/storage/emulated/0",
            ) + "/one.mp3",
        )
        assertEquals(
            "/storage/1234-ABCD/Music",
            SafPaths.canonicalPath(
                Uri.parse("content://com.android.externalstorage.documents/tree/1234-ABCD%3AMusic"),
                "/storage/emulated/0",
            ),
        )
        assertEquals(
            "/storage/emulated/0/Music/one.mp3",
            SafPaths.documentPath("primary:Music/one.mp3", "/storage/emulated/0"),
        )
    }

    @Test
    fun D_DEP_23_unsafe_or_unmappable_document_ids_are_refused() {
        for (documentId in listOf("", "primary", ":Music", "primary:..", "primary:Music/../Other")) {
            try {
                SafPaths.documentPath(documentId, "/storage/emulated/0")
                fail("Expected refusal for $documentId")
            } catch (expected: LibraryException) {
                assertEquals(LibraryError.UnavailableFolder, expected.error)
            }
        }
        try {
            SafPaths.canonicalPath(Uri.parse("content://com.example.cloud/tree/root"), "/storage/emulated/0")
            fail("A provider without path identity must be refused")
        } catch (expected: LibraryException) {
            assertEquals(LibraryError.UnavailableFolder, expected.error)
        }
    }

    @Test
    fun D_LIB_01_path_containment_does_not_match_sibling_prefixes() {
        assertTrue(LibraryPolicy.contains("/Music", "/Music/one.mp3"))
        assertTrue(LibraryPolicy.contains("/Music", "/Music"))
        assertTrue(LibraryPolicy.contains("/", "/Music/one.mp3"))
        assertFalse(LibraryPolicy.contains("/Music", "/Music2/one.mp3"))
        assertFalse(LibraryPolicy.contains("/Music", "/music/one.mp3"))
    }

    @Test
    fun D_13_work_policy_has_no_periodic_work_for_launch_or_manual() {
        assertEquals(15L, scanWorkPolicy("15m").periodicMinutes)
        assertEquals(30L, scanWorkPolicy("30m").periodicMinutes)
        assertEquals(60L, scanWorkPolicy("1h").periodicMinutes)
        assertEquals(null, scanWorkPolicy("launch").periodicMinutes)
        assertEquals(null, scanWorkPolicy("manual").periodicMinutes)
        assertEquals(null, scanWorkPolicy("15s").periodicMinutes)
    }
}
