package io.zer0.muse.backup

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AUD-DATA-B34: 备份导入对账不能只看“解析行数”。
 *
 * B-34 原实现只比对 meta 声明数与解析数；解析通过但缓冲 flush 的 upsert 若丢记录，
 * 对账看不出来 → “导入成功但数据半缺失”。现增加入库后真实行数核对。
 */
class BackupImportReconcileTest {

    private fun source(): String = java.io.File("src/main/java/io/zer0/muse/backup/BackupService.kt").readText()

    /** 取 verifyInsertedCounts 的完整函数体（到同级缩进的收尾括号为止），不靠魔法字符数截断。 */
    private fun verifyInsertedCountsBody(): String {
        val src = source()
        val start = src.indexOf("private suspend fun verifyInsertedCounts")
        require(start >= 0) { "未找到 verifyInsertedCounts" }
        val end = src.indexOf("\n    }", start)
        require(end > start) { "未找到 verifyInsertedCounts 函数体结尾" }
        return src.substring(start, end)
    }

    @Test
    fun `import reconciles inserted row counts after flush`() {
        val src = source()
        val flush = src.indexOf("importer.flushAllRemaining()")
        val retained = src.indexOf("val retainedCounts = expectedCounts.mapValues", flush)
        val reconcile = src.indexOf("verifyInsertedCounts(retainedCounts, skippedSessionCount = importer.skippedMiniPhoneSessions)", retained)
        assertTrue("flush 之后必须按实际应写入的记录数对账", flush >= 0 && retained > flush && reconcile > retained)
        assertTrue("仅扣除明确跳过的上下文记录", src.substring(retained, reconcile).contains("count - skippedContextCounts.getOrDefault(key, 0)"))
    }

    @Test
    fun `reconcile compares against real table rows`() {
        val body = verifyInsertedCountsBody()
        assertTrue(
            "对账应读取真实表行数(如 sessionDao().observeAll())",
            body.contains("db.sessionDao().observeAll().first().size"),
        )
        assertTrue(
            "入库数不足应触发回滚",
            body.contains("备份入库数不一致"),
        )
    }

    @Test
    fun `reconcile failure does not block import on counting errors`() {
        val body = verifyInsertedCountsBody()
        assertTrue(
            "取数失败只记日志,不应阻断导入",
            body.contains("入库对账取数失败"),
        )
    }
}
