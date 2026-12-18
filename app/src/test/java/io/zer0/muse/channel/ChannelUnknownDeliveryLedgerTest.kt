package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * H78：未知送达台账只落哈希，不含原文、收件人或账号；并发占位防重；成功只清对应键。
 */
class ChannelUnknownDeliveryLedgerTest {

    @get:Rule
    val directory = TemporaryFolder()

    private fun digest(text: String, target: String = "group:target-a") =
        ChannelUnknownDeliveryLedger.deliveryDigest(
            platform = ChannelPlatform.QQ,
            channelId = "channel-1",
            accountId = "fixture-bot-account",
            target = target,
            text = text,
        )

    @Test
    fun `persisted ledger stores hashes only and survives reload`() {
        val file = File(directory.root, "unknown.json")
        val ledger = ChannelUnknownDeliveryLedger(file) { 1_000L }
        val key = digest("这条原文不能落盘")

        assertEquals(UnknownDeliveryClaim.Accepted, ledger.tryBeginAutomatic(key))
        ledger.settle(key, resultUnknown = true, resultOk = false)

        val stored = file.readText()
        assertTrue("落盘只有哈希", stored.contains(key))
        assertFalse("不能写消息原文", stored.contains("这条原文不能落盘"))
        assertFalse("不能写收件人", stored.contains("target-a"))
        assertFalse("不能写账号", stored.contains("fixture-bot-account"))

        val reloaded = ChannelUnknownDeliveryLedger(file) { 2_000L }
        assertTrue("重启后仍记得未知结果", reloaded.isUnknown(key))
        assertEquals(UnknownDeliveryClaim.BlockedUnknown, reloaded.tryBeginAutomatic(key))
    }

    @Test
    fun `concurrent automatic claim only lets one send start`() {
        val ledger = ChannelUnknownDeliveryLedger(File(directory.root, "inflight.json")) { 1_000L }
        val key = digest("并发同内容")

        assertEquals(UnknownDeliveryClaim.Accepted, ledger.tryBeginAutomatic(key))
        assertEquals("同内容在途时第二个自动发送被拒", UnknownDeliveryClaim.BlockedInFlight, ledger.tryBeginAutomatic(key))

        ledger.releaseInFlight(key)
        assertEquals("释放占位后可再次尝试", UnknownDeliveryClaim.Accepted, ledger.tryBeginAutomatic(key))
    }

    @Test
    fun `success only clears its own key`() {
        val file = File(directory.root, "clear.json")
        val ledger = ChannelUnknownDeliveryLedger(file) { 1_000L }
        val first = digest("第一条")
        val second = digest("第二条")

        ledger.settle(first, resultUnknown = true, resultOk = false)
        ledger.settle(second, resultUnknown = true, resultOk = false)
        assertTrue(ledger.isUnknown(first) && ledger.isUnknown(second))

        ledger.settle(first, resultUnknown = false, resultOk = true)

        assertFalse("成功只清对应键", ledger.isUnknown(first))
        assertTrue("其他键不受影响", ledger.isUnknown(second))
        val records = AppJson.decodeFromString(ListSerializer(UnknownDeliveryRecord.serializer()), file.readText())
        assertEquals(listOf(second), records.map { it.digest })
    }
}
