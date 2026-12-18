package io.zer0.muse.workspace

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class SafWorkspaceDeleteTest {
    @Test
    fun duplicateNamesAreDeletedByTheSelectedDocumentId() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authority = "io.zer0.muse.test.saf-identities"
        var removedId: String? = null
        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun getType(uri: Uri): String = "text/plain"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
                throw UnsupportedOperationException()

            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): Cursor {
                val columns = requireNotNull(projection)
                val ids = if (uri.lastPathSegment == "children") listOf("first", "second") else listOf(DocumentsContract.getDocumentId(uri))
                return MatrixCursor(columns).apply {
                    for (id in ids) {
                        addRow(
                            columns.map { column ->
                                when (column) {
                                    DocumentsContract.Document.COLUMN_DOCUMENT_ID -> id
                                    DocumentsContract.Document.COLUMN_DISPLAY_NAME -> "note.txt"
                                    DocumentsContract.Document.COLUMN_MIME_TYPE ->
                                        if (id == "root") DocumentsContract.Document.MIME_TYPE_DIR else "text/plain"
                                    else -> 0
                                }
                            },
                        )
                    }
                }
            }

            override fun call(method: String, arg: String?, extras: Bundle?): Bundle =
                throw FileNotFoundException("Use the provider delete entry point")

            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                removedId = DocumentsContract.getDocumentId(uri)
                return 1
            }
        }
        registerProvider(context, authority, provider)
        val filesystem = SafWorkspaceFs(context, DocumentsContract.buildTreeDocumentUri(authority, "root"))
        val selected = filesystem.list("").last()

        assertTrue(runCatching { filesystem.delete("note.txt") }.isFailure)
        filesystem.delete(selected.relativePath, selected.identity)

        assertEquals("second", removedId)
    }

    @Test
    fun zeroRowsFromFallbackDeleteDoesNotReportSuccess() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authority = "io.zer0.muse.test.saf-delete"
        val fallbackCalled = AtomicBoolean()
        val provider = object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun getType(uri: Uri): String = "text/plain"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
                throw UnsupportedOperationException()

            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): Cursor {
                val columns = requireNotNull(projection)
                return MatrixCursor(columns).apply {
                    addRow(
                        columns.map { column ->
                            when (column) {
                                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> "entry"
                                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> "note.txt"
                                else -> null
                            }
                        },
                    )
                }
            }

            override fun call(method: String, arg: String?, extras: Bundle?): Bundle =
                throw FileNotFoundException("Provider rejected document deletion")

            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                fallbackCalled.set(true)
                return 0
            }
        }
        registerProvider(context, authority, provider)
        val filesystem = SafWorkspaceFs(context, DocumentsContract.buildTreeDocumentUri(authority, "root"))

        val outcome = runCatching { filesystem.delete("note.txt") }

        assertTrue(fallbackCalled.get())
        assertTrue(outcome.exceptionOrNull() is WorkspaceIoException)
    }

    private fun registerProvider(context: Context, authority: String, provider: ContentProvider) {
        provider.attachInfo(
            context,
            ProviderInfo().apply {
                applicationInfo = context.applicationInfo
                packageName = context.packageName
                name = provider.javaClass.name
                this.authority = authority
                exported = true
            },
        )
        ShadowContentResolver.registerProviderInternal(authority, provider)
    }
}
