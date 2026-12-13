package me.misa198.airmedy.parity.lyrics

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import kotlinx.coroutines.runBlocking
import me.misa198.airmedy.lyrics.LocalLyricsSettings
import me.misa198.airmedy.lyrics.LyricsFolder
import me.misa198.airmedy.lyrics.LyricsFormat
import me.misa198.airmedy.lyrics.SafLocalLyricsFiles
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A documents provider that allows a read but reports `COLUMN_SIZE` as unknown. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class SafLyricsParityTest {
    @Test
    fun D_LYR_04_G_25_saf_reads_a_lyric_with_unknown_size_through_the_capped_reader() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val provider = Robolectric.buildContentProvider(UnknownSizeProvider::class.java).create(AUTHORITY).get()
        provider.payload = File(app.cacheDir, "Song.lrc").apply { writeText("[00:01.00]line") }
        val folder = LyricsFolder(
            path = "/storage/emulated/0/Music",
            uri = "content://$AUTHORITY/tree/primary%3AMusic",
        )
        val lyric = SafLocalLyricsFiles(app).read(
            path = "/storage/emulated/0/Music/Song.flac",
            libraryFolder = folder,
            settings = LocalLyricsSettings(),
            formats = listOf(LyricsFormat.LRC),
        )
        assertEquals("local-lrc", lyric?.source)
        assertEquals("[00:01.00]line", lyric?.content)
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
        ): Cursor = MatrixCursor(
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

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(payload, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
    }
}
