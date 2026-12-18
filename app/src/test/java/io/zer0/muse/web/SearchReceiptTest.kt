package io.zer0.muse.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchReceiptTest {
    @Test fun countsActualItemsAndAcceptsBothReceiptFormats() {
        val result = """
            搜索结果（5 条）
            [1] 第一项
                URL: https://www.example.org/a?x=1
                摘要: 旧摘要
            [2] 另一项
                URL: https://second.example.org/b
                来源: 仅搜索摘要（未读原网页）
                摘要: 新摘要
            搜索来源：example
        """.trimIndent()
        val items = SearchReceipt.parse(result)
        assertEquals(2, items.size)
        assertEquals("example.org", items.first().domain)
        assertEquals("https://www.example.org/a?x=1", items.first().url)
        assertEquals(listOf("旧摘要", "新摘要"), items.map { it.snippet })
    }

    @Test fun longAddressesStayOnTheirOwnSourceAndReceiptsDoNotShareResults() {
        val url = "https://www.example.org/" + "a".repeat(2048)
        val first = SearchReceipt.parse("[1] First\n URL: $url\n Snippet: first preview").single()
        val second = SearchReceipt.parse("[1] Second\n URL: https://another.example.org\n Summary: second preview").single()
        assertEquals("example.org", first.domain)
        assertEquals(url, first.url)
        assertEquals("another.example.org", second.domain)
        assertEquals("second preview", second.snippet)
    }

    @Test fun fallsBackToOriginalOnUnsafeOrIncompleteItems() {
        val first = "[1] A\n URL: https://example.org\n 摘要: text\n"
        for (url in listOf("javascript:alert(1)", "file:///tmp", "https://example.org@evil.invalid", "http://bad host", "")) {
            assertTrue(SearchReceipt.parse(first + "[2] B\n URL: $url").isEmpty())
        }
        assertTrue(SearchReceipt.parse(first + "[3] gap\n URL: https://example.org").isEmpty())
        assertTrue(SearchReceipt.parse(first + "x".repeat(131072)).isEmpty())
        assertTrue(SearchReceipt.parse("No results").isEmpty())
    }
}
