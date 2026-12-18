package io.zer0.muse.tools.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.ReminderNotificationAccess
import io.zer0.muse.notification.reminderNotificationAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 提醒存储的基本读写与**损坏文件处理**。
 *
 * 顺序契约（先落盘移除、再补发通知）已由 `ReminderCatchUpOrderTest` 守着，这里不重复；
 * 这个类此前只有那 1 例，而它是一份 JSON 文件当唯一真源的存储 ——
 * "读不出来时怎么办"恰恰是最需要钉的一段（与 `:memory` 的矛盾清单同一形状：
 * 静默把坏文件当空表覆盖，用户的数据就没了）。
 *
 * 只碰文件，不碰通知通道（那条路径在单测环境会撞 native crash，见
 * `ReminderCatchUpOrderTest` 的说明）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReminderStoreTest {

    private val remindersFile: File
        get() = File(ApplicationProvider.getApplicationContext<Context>().filesDir, "reminders/reminders.json")

    private fun wipe() {
        val dir = remindersFile.parentFile
        dir?.listFiles()?.forEach { it.delete() }
    }

    @Test
    fun taskReminderRejectsEarlyOrUnscheduledDeliveryAndOnlyRetriesFailedNotifications() {
        wipe()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val manager = context.getSystemService(NotificationManager::class.java)
            org.robolectric.Shadows.shadowOf(manager).setNotificationsEnabled(false)
            val store = ReminderStore(context)
            val id = "quick-task-retry-fixture"
            val at = 1_000L
            store.add("Reminder fixture", "", at, id = id)
            store.markScheduleFailed(id, "fixture")
            assertFalse(store.deliverScheduled(id, at, now = at))
            assertEquals(0, store.rescheduleAll(at).catchUpNotified)
            assertEquals(0L, store.get(id)?.lastTriggerAtMillis)

            store.markScheduled(id, true, atMillis = 200L)
            assertFalse(store.deliverScheduled(id, at, now = at - 1))
            assertFalse(store.deliverScheduled(id, at, now = at, retryFailedOnly = true))
            assertEquals(0L, store.get(id)?.lastTriggerAtMillis)
            assertFalse(store.deliverScheduled(id, at, now = at))
            assertTrue(store.get(id)?.deliveryFailed == true)
        } finally {
            wipe()
        }
    }

    @Test
    fun duplicateReminderSurvivesReopeningAsOneMissedOccurrence() {
        wipe()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val at = 1_000L
            val store = ReminderStore(context)
            val id = store.add("fixture", "same reminder", at)
            val reopened = ReminderStore(context)
            assertEquals(id, reopened.add("fixture", "same reminder", at))
            assertEquals(listOf(id), reopened.list().map { it.id })
            assertFalse(reopened.deliverScheduled(id, at, now = at - 1))
            val rebootAt = at + 16 * 60_000L
            assertEquals(0, reopened.rescheduleAll(rebootAt).catchUpNotified)
            val restored = ReminderStore(context)
            assertTrue(restored.get(id)?.missedWindow == true)
            assertFalse(restored.deliverScheduled(id, at, now = rebootAt))
            assertEquals(rebootAt, restored.get(id)?.lastTriggerAtMillis)
        } finally {
            wipe()
        }
    }

    @Test
    fun blockedReminderChannelIsDistinguishedFromAppPermission() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(manager)
        shadow.setNotificationsEnabled(true)
        val id = MuseNotificationManager.CHANNEL_PROACTIVE_MESSAGE
        manager.createNotificationChannel(NotificationChannel(id, "Fixture", NotificationManager.IMPORTANCE_NONE))
        assertEquals(ReminderNotificationAccess.CHANNEL_BLOCKED, reminderNotificationAccess(context))
        shadow.setNotificationsEnabled(false)
        assertEquals(ReminderNotificationAccess.APP_BLOCKED, reminderNotificationAccess(context))
    }

    @Test
    fun `all failed overdue deliveries survive reopening`() {
        wipe()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        org.robolectric.Shadows.shadowOf(notifications).setNotificationsEnabled(false)
        val store = ReminderStore(context)
        store.add("first", "fixture", 100L, id = "first")
        store.add("second", "fixture", 200L, id = "second")
        assertEquals(0, store.rescheduleAll(300L).delivered)
        val restored = ReminderStore(context).list()
        assertEquals(listOf("first", "second"), restored.map { it.id })
        assertTrue(restored.all { it.deliveryFailed })
        assertEquals(0, store.rescheduleAll(400L).delivered)
        assertEquals(2, ReminderStore(context).list().size)
        wipe()
    }

    @Test
    fun `增删查与排期状态字段如实记录`() {
        wipe()
        val store = ReminderStore(ApplicationProvider.getApplicationContext())
        val at = System.currentTimeMillis() + 3_600_000L

        val id = store.add(title = "喝水", message = "该补水了", triggerAtMillis = at)

        assertEquals("喝水", store.get(id)?.title)
        assertEquals(at, store.get(id)?.triggerAtMillis)
        assertTrue("写盘文件必须真的落在提醒目录下", remindersFile.exists())
        // 尚未排期：alarmLive 必须为 false，否则 `list_reminders` 会谎报"已排上"
        assertFalse("新提醒还没排上闹钟，不能报成有效", store.get(id)!!.alarmLive)

        store.markScheduled(id, exact = true, atMillis = at)
        assertEquals(at, store.get(id)?.alarmScheduledAt)
        assertEquals(true, store.get(id)?.scheduledExact)
        assertTrue("排上之后 alarmLive 要为真", store.get(id)!!.alarmLive)

        store.markScheduleFailed(id, "精确闹钟未授权")
        assertEquals("精确闹钟未授权", store.get(id)?.scheduleError)
        assertFalse("记下失败后 alarmLive 要如实为 false（用户该看到「可能不会响」）", store.get(id)!!.alarmLive)

        assertTrue(store.remove(id))
        assertNull(store.get(id))
        assertFalse("重复删除要如实返回 false，不假装成功", store.remove(id))
    }

    @Test
    fun `投递失败会记录到条目并保留待处理状态`() {
        wipe()
        val store = ReminderStore(ApplicationProvider.getApplicationContext())
        val id = store.add(title = "喝水", message = "该补水了", triggerAtMillis = System.currentTimeMillis() + 3_600_000L)

        assertTrue(store.markDelivery(id, delivered = false, atMillis = 1_234L))
        val failed = store.get(id)
        assertNotNull(failed)
        assertTrue("投递失败必须留下可处理的条目", failed!!.deliveryFailed)
        assertEquals(1_234L, failed.lastTriggerAtMillis)

        assertTrue(store.markDelivery(id, delivered = true, atMillis = 2_345L))
        assertEquals(false, store.get(id)?.deliveryFailed)
        wipe()
    }

    @Test
    fun `损坏的提醒文件被备份留证而不是当空表覆盖`() {
        wipe()
        remindersFile.parentFile?.mkdirs()
        remindersFile.writeText("{ 这不是合法 JSON ")

        val store = ReminderStore(ApplicationProvider.getApplicationContext())

        // 读不出内容时按空表处理（不能崩），但必须留下可找回的证据
        assertEquals(0, store.list().size)
        val notice = store.consumeError()
        assertNotNull("损坏要给出一次可展示的提示，实际为 null", notice)
        assertTrue("提示要说明发生了什么：$notice", notice!!.contains("损坏"))
        assertNull("一次性消费：第二次取必须为空，否则横幅反复弹", store.consumeError())

        val dir = remindersFile.parentFile!!
        // 断言的是"留了证据文件"这件事，不锁具体命名（这里用的是 `.bak-<时间戳>`，
        // 而 `:memory` 的矛盾清单用 `.corrupt-<时间戳>` —— 锁名字会让守卫脆得像测试自己写的格式约定）
        val evidence = dir.listFiles { f -> f.name != remindersFile.name }
        assertTrue(
            "原文件必须被改名留证（直接覆盖就等于把用户的提醒抹了）：${dir.list().joinToString()}",
            evidence != null && evidence.isNotEmpty(),
        )
        wipe()
    }
}
