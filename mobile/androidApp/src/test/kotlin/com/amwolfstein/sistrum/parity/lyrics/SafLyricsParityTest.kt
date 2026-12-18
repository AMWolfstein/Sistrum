package com.amwolfstein.sistrum.parity.lyrics

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.amwolfstein.sistrum.lyrics.LocalLyricsSettings
import com.amwolfstein.sistrum.lyrics.Lyric
import com.amwolfstein.sistrum.lyrics.LyricsFolder
import com.amwolfstein.sistrum.lyrics.LyricsFormat
import com.amwolfstein.sistrum.lyrics.SafLocalLyricsFiles
import com.amwolfstein.sistrum.lyrics.writeCreatedSidecar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** A documents provider that allows a read but reports `COLUMN_SIZE` as unknown. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class SafLyricsParityTest {
    @Test
    fun D_LYR_04_G_25_saf_reads_a_lyric_with_unknown_size_through_the_capped_reader() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val provider = Robolectric.buildContentProvider(UnknownSizeProvider::class.java).create(AUTHORITY).get()
            provider.payload = File(app.cacheDir, "Song.lrc").apply { writeText("[00:01.00]line") }
            val folder =
                LyricsFolder(
                    path = "/storage/emulated/0/Music",
                    uri = "content://$AUTHORITY/tree/primary%3AMusic",
                )
            val lyric =
                SafLocalLyricsFiles(app).read(
                    path = "/storage/emulated/0/Music/Song.flac",
                    libraryFolder = folder,
                    settings = LocalLyricsSettings(),
                    formats = listOf(LyricsFormat.LRC),
                )
            assertEquals("local-lrc", lyric?.source)
            assertEquals("[00:01.00]line", lyric?.content)
        }

    @Test
    fun D_LPL_27_a_failed_saf_write_deletes_the_document_it_created() {
        val created = Uri.parse("content://$AUTHORITY/document/created.lrc")
        val deleted = mutableListOf<Uri>()
        assertThrows(java.io.IOException::class.java) {
            writeCreatedSidecar(
                created = created,
                open = { null },
                delete = { deleted.add(it) },
                content = "[00:01.00]line".encodeToByteArray(),
                failureMessage = "Could not write",
            )
        }
        assertEquals(listOf(created), deleted)
    }

    @Test
    fun D_LPL_27_a_failed_export_removes_the_partial_file_through_a_real_documents_provider(): Unit =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val info =
                android.content.pm.ProviderInfo().apply {
                    authority = AUTHORITY
                    exported = true
                    grantUriPermissions = true
                    readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                    writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
                }
            val provider = Robolectric.buildContentProvider(FailingWriteProvider::class.java).create(info).get()
            val folder = LyricsFolder("/storage/emulated/0/Music", "content://$AUTHORITY/tree/primary%3AMusic")

            // Robolectric does not route output streams to the provider, so the failing write is here.
            val tree = Uri.parse(folder.uri)
            org.robolectric.Shadows.shadowOf(app.contentResolver).registerOutputStream(
                DocumentsContract.buildDocumentUriUsingTree(tree, "primary:Music/Song.lrc"),
                object : java.io.OutputStream() {
                    override fun write(value: Int) = throw java.io.IOException("disk full")
                },
            )

            assertThrows(java.io.IOException::class.java) {
                runBlocking {
                    SafLocalLyricsFiles(app).writeSidecar(
                        Lyric("[00:01.00]line", "custom", LyricsFormat.LRC),
                        "/storage/emulated/0/Music/Song.flac",
                        folder,
                        LyricsFormat.LRC,
                    )
                }
            }

            assertEquals(listOf("primary:Music/Song.lrc"), provider.created)
            assertEquals(provider.created, provider.deleted)
        }

    /** A real documents provider: it rejects ContentResolver.delete, as devices do. */
    class FailingWriteProvider : android.provider.DocumentsProvider() {
        val created = mutableListOf<String>()
        val deleted = mutableListOf<String>()

        override fun onCreate(): Boolean = true

        override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf("root_id"))

        override fun queryDocument(
            documentId: String,
            projection: Array<out String>?,
        ): Cursor = MatrixCursor(arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID))

        override fun queryChildDocuments(
            parentDocumentId: String,
            projection: Array<out String>?,
            sortOrder: String?,
        ): Cursor =
            MatrixCursor(
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                ),
            )

        override fun isChildDocument(
            parentDocumentId: String,
            documentId: String,
        ): Boolean = documentId.startsWith(parentDocumentId)

        override fun createDocument(
            parentDocumentId: String,
            mimeType: String,
            displayName: String,
        ): String = "$parentDocumentId/$displayName".also { created += it }

        override fun deleteDocument(documentId: String) {
            deleted += documentId
        }

        override fun openDocument(
            documentId: String,
            mode: String,
            signal: android.os.CancellationSignal?,
        ): ParcelFileDescriptor = throw java.io.FileNotFoundException(documentId)
    }

    class UnknownSizeProvider : ContentProvider() {
        lateinit var payload: File

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor =
            MatrixCursor(
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                ),
            ).apply {
                addRow(arrayOf("primary:Music/Song.lrc", "Song.lrc", "text/plain", null))
            }

        override fun getType(uri: Uri): String? = "text/plain"

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor = ParcelFileDescriptor.open(payload, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
    }
}
