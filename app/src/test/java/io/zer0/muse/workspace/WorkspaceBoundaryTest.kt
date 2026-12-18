package io.zer0.muse.workspace

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.tools.SMALL_TOOL_RESULT_INLINE_CHARS
import io.zer0.muse.tools.TOOL_OUTPUT_READ_PAGE_CHARS
import io.zer0.muse.tools.WorkspaceTool
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

/**
 * M5.1: 工作区路径边界回归测试。
 *
 * 覆盖验收:越界路径被拒绝 —— `..` 穿越、绝对路径、越权前缀、
 * 正常相对路径仍可用;所有 IO 走公共 API(与生产路径一致)。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WorkspaceBoundaryTest {

    private lateinit var manager: WorkspaceManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        manager = WorkspaceManager(context)
    }

    @Test
    fun `normal relative paths work inside the workspace`() = runTest {
        val write = manager.writeFile("docs/notes.txt", "hello boundary")
        assertTrue("正常写入应成功: $write", write is WorkspaceManager.OpResult.Success)

        val read = manager.readFile("docs/notes.txt")
        assertTrue(read is WorkspaceManager.ReadResult.Success)
        assertTrue((read as WorkspaceManager.ReadResult.Success).content == "hello boundary")

        val list = manager.listDir("docs")
        assertTrue(list is WorkspaceManager.ListResult.Success)
    }

    @Test
    fun `workspace read pages oversized files without dropping later content`() = runTest {
        val content = "workspace output line\n".repeat(90_000)
        val path = java.io.File(manager.rootDir, "large-output.txt")
        try {
            assertTrue(manager.writeFile("large-output.txt", content) is WorkspaceManager.OpResult.Success)

            val first = manager.readFilePage("large-output.txt")
            val second = manager.readFilePage(
                "large-output.txt",
                offsetChars = TOOL_OUTPUT_READ_PAGE_CHARS,
                lengthChars = TOOL_OUTPUT_READ_PAGE_CHARS,
            )

            assertTrue(first is WorkspaceManager.ReadResult.Success)
            assertTrue(second is WorkspaceManager.ReadResult.Success)
            assertEquals(content.take(TOOL_OUTPUT_READ_PAGE_CHARS), (first as WorkspaceManager.ReadResult.Success).content)
            assertEquals(TOOL_OUTPUT_READ_PAGE_CHARS, first.nextOffsetChars)
            assertEquals(
                content.substring(TOOL_OUTPUT_READ_PAGE_CHARS, TOOL_OUTPUT_READ_PAGE_CHARS * 2),
                (second as WorkspaceManager.ReadResult.Success).content,
            )
        } finally {
            path.delete()
        }
    }

    @Test
    fun `workspace tool continuation reconstructs the original text inline`() = runTest {
        val path = "docs/paged-fixture.txt"
        val text = "甲😀\r\n乙\n".repeat(1800)
        assertTrue(manager.writeFile(path, text) is WorkspaceManager.OpResult.Success)
        val cursor = Regex("next_offset_chars=(\\d+)")
        val reconstruction = StringBuilder()
        var offset = 0
        while (true) {
            val page = WorkspaceTool.execute(
                WorkspaceTool.NAME_READ,
                mapOf("path" to path, "offset_chars" to offset.toString(), "length_chars" to TOOL_OUTPUT_READ_PAGE_CHARS.toString()),
                manager,
            )
            assertTrue(page.startsWith("--- $path |"))
            assertTrue(page.length <= SMALL_TOOL_RESULT_INLINE_CHARS)
            reconstruction.append(page.substringAfter('\n'))
            val next = cursor.find(page.substringBefore('\n'))?.groupValues?.get(1)?.toInt() ?: break
            assertTrue(next > offset)
            assertEquals(reconstruction.length, next)
            offset = next
        }
        assertEquals(text, reconstruction.toString())
    }

    @Test
    fun `local and Android document provider return identical pages`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(manager.rootDir, "note.txt")
        val text = "甲😀\r\n乙\n文"
        file.writeText(text)
        val authority = "io.zer0.muse.test.saf-pages"
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "text/plain"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
                throw UnsupportedOperationException()
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
                throw UnsupportedOperationException()

            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): Cursor {
                val columns = requireNotNull(projection)
                val id = if (uri.lastPathSegment == "children") "entry" else DocumentsContract.getDocumentId(uri)
                return MatrixCursor(columns).apply {
                    addRow(
                        columns.map { column ->
                            when (column) {
                                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> id
                                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> file.name
                                DocumentsContract.Document.COLUMN_MIME_TYPE ->
                                    if (id == "root") DocumentsContract.Document.MIME_TYPE_DIR else "text/plain"
                                else -> 0
                            }
                        },
                    )
                }
            }

            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                check(DocumentsContract.getDocumentId(uri) == "entry" && mode == "r")
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }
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
        val local = LocalWorkspaceFs(manager.rootDir)
        val saf = SafWorkspaceFs(context, DocumentsContract.buildTreeDocumentUri(authority, "root"))
        for (offset in 0..(text.length + 1)) {
            assertEquals(local.readTextRange(file.name, offset, 1), saf.readTextRange(file.name, offset, 1))
        }
    }

    @Test
    fun `dot dot traversal is rejected`() = runTest {
        val write = manager.writeFile("../escape.txt", "should not exist")
        assertTrue(write is WorkspaceManager.OpResult.Error)

        val read = manager.readFile("a/../../escape.txt")
        assertTrue(read is WorkspaceManager.ReadResult.Error)

        // 不应产生工作区外的文件
        val escaped = java.io.File(manager.rootDir.parentFile, "escape.txt")
        assertFalse("越权文件不得存在", escaped.exists())
    }

    @Test
    fun `absolute style paths never escape the root`() = runTest {
        // 前导 '/' 被 trim 后等价于相对路径,落点必须仍在工作区内(containment 语义)
        val write = manager.writeFile("/etc/hosts", "contained")
        assertTrue(write is WorkspaceManager.OpResult.Success)
        assertTrue(
            "落点必须在工作区根内",
            java.io.File(manager.rootDir, "etc/hosts").exists(),
        )
        // 带根前缀的完整路径:文件不存在 → 必须返回错误,不得静默成功
        val read = manager.readFile("/data/data/io.zer0.muse/files/workspace/docs/missing.txt")
        assertTrue(read is WorkspaceManager.ReadResult.Error)
    }

    @Test
    fun `deletion stays inside the root`() = runTest {
        manager.writeFile("keep/a.txt", "x")
        val delete = manager.delete("../outside-target")
        assertTrue(delete is WorkspaceManager.OpResult.Error)
        assertTrue("正常文件仍存在", manager.readFile("keep/a.txt") is WorkspaceManager.ReadResult.Success)
    }
}
