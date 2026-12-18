package io.zer0.muse.channel

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * H78：ChannelManager 发送前核对绑定接管；送达结果未知时禁止自动重发同一内容（含重启后）。
 * 自动回复仍由用户原有设置（autoReply / 接管暂停）决定，这里不改用户设置；成功只清对应键。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelUnknownDeliveryResendTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        ChannelContactMetaStore.resetForTest()
        ChannelContactMetaStore.attach(context)
        // 每个用例从干净的未知台账开始，避免用例互相影响。
        java.io.File(context.filesDir, "channel_unknown_deliveries.json").delete()
    }

    private class FlakySender(private val failuresBeforeSuccess: Int) : ChannelSender {
        var calls = 0

        override suspend fun sendText(config: ChannelConfig, text: String, targetOverride: String?): Result<Unit> {
            calls++
            return if (calls <= failuresBeforeSuccess) {
                Result.failure(IOException("socket reset after write"))
            } else {
                Result.success(Unit)
            }
        }
    }

    private fun manualOptions() = ChannelSendOptions(
        targetOverride = "group:target-a",
        sourceEventIdOverride = "event-1",
        sourceEventSequenceOverride = 1,
        manualReply = true,
    )

    private fun automaticOptions() = ChannelSendOptions(
        targetOverride = "group:target-a",
        sourceEventIdOverride = "event-1",
        sourceEventSequenceOverride = 1,
        automaticReply = true,
    )

    @Test
    fun `automatic resend of an unknown delivery result is blocked and survives restart`() = runBlocking {
        val sender = FlakySender(failuresBeforeSuccess = 1)
        val manager = ChannelManager(context, mapOf(ChannelPlatform.QQ to sender))
        manager.upsert(
            ChannelConfig(
                id = "unknown-delivery",
                platform = ChannelPlatform.QQ,
                autoReply = true,
                assistantId = "fixture-bot",
            ),
        )
        val config = manager.channels.value.single { it.id == "unknown-delivery" }

        val first = manager.sendTextWithOptions(config.id, "同一条回复", automaticOptions())
        assertFalse(first.ok)
        assertTrue("第一次送达结果未知", first.deliveryUncertain)
        assertEquals(1, sender.calls)

        val second = manager.sendTextWithOptions(config.id, "同一条回复", automaticOptions())
        assertFalse(second.ok)
        assertTrue("未知结果不得自动重发", second.deliveryUncertain)
        assertEquals("自动重发没有触发送出", 1, sender.calls)

        val restartedSender = FlakySender(failuresBeforeSuccess = 0)
        val restarted = ChannelManager(context, mapOf(ChannelPlatform.QQ to restartedSender))
        restarted.refresh()
        val afterRestart = restarted.sendTextWithOptions(config.id, "同一条回复", automaticOptions())
        assertFalse("重启后仍不得自动重发", afterRestart.ok)
        assertTrue(afterRestart.deliveryUncertain)
        assertEquals(0, restartedSender.calls)

        val otherManual = manager.sendTextWithOptions(config.id, "另一条回复", manualOptions())
        assertTrue("人工发另一条内容允许", otherManual.ok)
        assertEquals(2, sender.calls)
        val stillBlocked = manager.sendTextWithOptions(config.id, "同一条回复", automaticOptions())
        assertFalse("成功只清对应键，不清别的未知记录", stillBlocked.ok)
        assertEquals(2, sender.calls)

        val sameManual = manager.sendTextWithOptions(config.id, "同一条回复", manualOptions())
        assertTrue("人工核对后发送同内容成功", sameManual.ok)
        assertEquals(3, sender.calls)

        val afterManual = manager.sendTextWithOptions(config.id, "同一条回复", automaticOptions())
        assertTrue("人工发送成功后对应未知键被清掉", afterManual.ok)
    }
}
