package io.zer0.muse.tools.reminder

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.MuseNotificationTarget
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ReminderOriginStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val notificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val owners = mutableMapOf("chat-one" to "assistant", "chat-two" to "assistant")
    private val alarms = mutableListOf<ReminderEntry>()
    private val posts = mutableListOf<Pair<String, MuseNotificationTarget>>()
    private val resolver = ReminderOriginResolver { id ->
        owners[id]?.let { ReminderOriginRead.Found(ReminderChatOwner(it, canOpen = true)) } ?: ReminderOriginRead.Missing
    }

    @Before fun setUp() {
        wipe()
        shadowOf(notificationManager).setNotificationsEnabled(true)
        notificationManager.createNotificationChannel(
            NotificationChannel(MuseNotificationManager.CHANNEL_PROACTIVE_MESSAGE, "fixture", NotificationManager.IMPORTANCE_HIGH),
        )
    }

    @After fun wipe() {
        File(context.filesDir, "reminders/reminders.json").delete()
    }

    private fun store() = ReminderStore(
        context,
        originResolver = resolver,
        scheduleAgreementAlarm = {
            alarms.add(it)
            ReminderAlarmScheduler.ScheduleResult(true, true, false)
        },
        notifyAgreement = { entry, target -> posts.add(entry.id to target) },
    )

    @Test fun twoChatsKeepSeparateIdsAndSameSourceReplayAfterReopenDoesNotRearm() = runBlocking {
        val initial = store()
        val firstOrigin = initial.captureOrigin("chat-one", "assistant")
        val secondOrigin = initial.captureOrigin("chat-two", "assistant")
        val first = recorded(initial.armAgreement("drink", "water", 1000, firstOrigin, "same-key", now = 1))
        val second = recorded(initial.armAgreement("drink", "water", 1000, secondOrigin, "same-key", now = 1))
        assertNotEquals(first.id, second.id)
        assertEquals(2, alarms.size)
        val replay = recorded(store().armAgreement("drink", "water", 2000, firstOrigin, "same-key", now = 5))
        assertEquals(first.id, replay.id)
        assertEquals(1000L, replay.triggerAtMillis)
        assertEquals(2, alarms.size)
        assertTrue(store().deliverScheduled(first.id, 1000, now = 1000))
        assertFalse(store().deliverScheduled(first.id, 1000, now = 1000))
        assertEquals(first.id, recorded(store().armAgreement("drink", "water", 1000, firstOrigin, "same-key", now = 1500)).id)
        assertEquals(2, alarms.size)
        assertEquals(listOf(first.id to MuseNotificationTarget.ReminderOccurrence(first.id)), posts)
        assertEquals("chat-one", store().resolveNotificationOrigin(first.id)?.sessionId)
        assertEquals("chat-two", store().resolveNotificationOrigin(second.id)?.sessionId)
        assertFalse(store().cancelAgreement(second.id, firstOrigin))
        assertTrue(store().cancelAgreement(second.id, secondOrigin))
        assertNull(store().resolveNotificationOrigin(second.id))
        assertEquals(second.id, recorded(store().armAgreement("drink", "water", 1000, secondOrigin, "same-key", now = 10)).id)
        assertEquals(2, alarms.size)
    }

    @Test fun clickCarriesOnlyTheLedgerIdAndAlarmIdentityDoesNotDependOnRequestCodeHash() = runBlocking {
        val handler = io.zer0.muse.intent.ShareIntentHandler(context)
        val notice = MuseNotificationTarget.ReminderOccurrence("record-1")
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, notice.deepLink)
        assertEquals(io.zer0.muse.intent.ShareIntentHandler.ShareResult.OpenReminder("record-1"), handler.handle(intent))
        val forged = notice.deepLink.buildUpon().appendQueryParameter("sessionId", "chat-two").build()
        assertEquals(
            io.zer0.muse.intent.ShareIntentHandler.ShareResult.None,
            handler.handle(android.content.Intent(android.content.Intent.ACTION_VIEW, forged)),
        )
        assertEquals("Aa".hashCode(), "BB".hashCode())
        assertNotEquals(ReminderAlarmScheduler.chatAlarmIdentity("Aa"), ReminderAlarmScheduler.chatAlarmIdentity("BB"))
    }

    @Test fun deletedOrReassignedOriginsFallBackAndRestartKeepsTheRecord() = runBlocking {
        val store = store()
        val first = recorded(store.armAgreement("first", "one", 1000, store.captureOrigin("chat-one", null), null, now = 1))
        val second = recorded(store.armAgreement("second", "two", 1000, store.captureOrigin("chat-two", null), null, now = 1))
        assertEquals("chat-one", store.resolveNotificationOrigin(first.id)?.sessionId)
        owners.remove("chat-one")
        owners["chat-two"] = "another-assistant"
        val restored = this@ReminderOriginStoreTest.store()
        assertEquals(2, restored.rescheduleAll(1001).delivered)
        assertNull(restored.resolveNotificationOrigin(first.id))
        assertNull(restored.resolveNotificationOrigin(second.id))
        assertEquals(setOf(first.id, second.id), restored.observeAgreementHistory().first().getOrThrow().map { it.id }.toSet())
        assertEquals(0, restored.rescheduleAll(1002).delivered)
        assertEquals(2, posts.size)
    }

    @Test fun blockedPermissionAndMissedWindowRemainReadableAndLegacyRemindersStillLoad() = runBlocking {
        val legacy = store().add("legacy fixture", "body", 10_000, id = "legacy")
        val new = recorded(store().armAgreement("new", "body", 1000, store().captureOrigin("chat-one", null), null, now = 1))
        val restored = store()
        shadowOf(notificationManager).setNotificationsEnabled(false)
        assertFalse(restored.deliverScheduled(new.id, 1000, now = 1001))
        assertTrue(restored.get(new.id)?.deliveryFailed == true)
        assertEquals(0, posts.size)
        restored.rescheduleAll(1_000_000)
        assertTrue(restored.get(new.id)?.missedWindow == true)
        assertNull(restored.get(legacy)?.origin)
        assertFalse(restored.get(legacy)?.agreement == true)
        assertTrue(restored.observeAgreementHistory().first().getOrThrow().any { it.id == new.id })
    }

    private fun recorded(result: ReminderStore.AgreementSchedule): ReminderEntry {
        require(result is ReminderStore.AgreementSchedule.Recorded)
        return result.entry
    }
}
