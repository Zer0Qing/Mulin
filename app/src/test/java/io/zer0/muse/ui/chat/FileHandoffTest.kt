package io.zer0.muse.ui.chat

import io.zer0.muse.data.export.ExportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileHandoffTest {
    @Test
    fun onlyExplicitDownloadReceiptsYieldAnAttachment() {
        val old = "[成功] 文件已保存到 Download 目录\n文件名: report.csv\n子目录: group/archive.txt\n大小: 2 字符"
        assertNull(resolveDirectOutput("create_download", "", old))
        val prefix = old + "\n下载项: "
        val uri = "content://media/external/downloads/185"
        assertEquals(DirectOutput.File(listOf(uri), "report.csv"), resolveDirectOutput("create_download", "", prefix + uri))
        assertNull(parseDownloadReceipt(prefix + "content://other/item/2"))
        assertNull(parseDownloadReceipt(prefix + uri + "/extra"))
    }

    @Test
    fun preferenceSelectsPlainOrHtmlWithoutChangingTheFallback() {
        assertEquals(ExportFormat.PLAIN_TEXT, preferredShareFormat("plain_text"))
        assertEquals(ExportFormat.HTML, preferredShareFormat("html"))
        assertEquals(ExportFormat.MARKDOWN, preferredShareFormat("markdown"))
        assertEquals(ExportFormat.MARKDOWN, preferredShareFormat("unsupported"))
    }
}
