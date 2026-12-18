package io.zer0.muse.tools.reminder

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ReminderAgreementRevokeTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        File(context.filesDir, "reminders/reminders.json").delete()
        val manager = context.getSystemService(NotificationManager::class.java)
        org.robolectric.Shadows.shadowOf(manager).setNotificationsEnabled(true)
    }

    @After fun wipe() {
        File(context.filesDir, "reminders/reminders.json").delete()
    }

    private fun store() = ReminderStore(
        context,
        originResolver = ReminderOriginResolver { ReminderOriginRead.Missing },
        scheduleAgreementAlarm = { ReminderAlarmScheduler.ScheduleResult(true, true, false) },
    )

    private fun recorded(result: ReminderStore.AgreementSchedule): ReminderEntry {
        require(result is ReminderStore.AgreementSchedule.Recorded)
        return result.entry
    }

    @Test
    fun `revoking one agreement keeps the stored record and leaves other reminders untouched`() = runBlocking {
        val store = store()
        val first = recorded(store.armAgreement("first", "one", 1_000, null, "key-1", now = 1))
        val second = recorded(store.armAgreement("second", "two", 1_000, null, "key-2", now = 1))
        val plain = store.add("plain", "body", 1_000, id = "plain-fixture")

        assertTrue(store.revokeAgreement(first.id))
        assertFalse("重复撤销不能假装成功", store.revokeAgreement(first.id))
        assertFalse("普通提醒不是约定，不能被此入口撤销", store.revokeAgreement(plain))

        val revoked = store.get(first.id)
        assertTrue(revoked?.cancelled == true)
        assertFalse(revoked?.alarmLive == true)
        assertTrue(revoked?.agreement == true)
        assertFalse(store.get(second.id)?.cancelled == true)
        assertTrue(store.get(second.id)?.alarmLive == true)
        assertEquals(second.id, store.list().single { it.agreement }.id)
        assertEquals(second.id, store.observeAgreementHistory().first().getOrThrow().single { it.agreement }.id)
        // 重新打开后仍保留被撤销的那一条记录（只标记已撤销，不删除用户数据）。
        val reopened = store().get(first.id)
        assertTrue(reopened?.cancelled == true)
    }
}
