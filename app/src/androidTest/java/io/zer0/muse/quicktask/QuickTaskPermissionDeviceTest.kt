package io.zer0.muse.quicktask

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.tools.reminder.ReminderStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class QuickTaskPermissionDeviceTest {
    @Test
    fun preservesReceiptAndRetriesAcrossNotificationPermissionChanges() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("notificationPhase")
        assumeTrue("Run granted, revoked, restored and cleanup with the same notificationReceipt", phase != null)
        val id = UUID.fromString(
            requireNotNull(args.getString("notificationReceipt")) {
                "Pass a dedicated notificationReceipt UUID for the four notificationPhase runs"
            },
        ).toString()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = QuickTaskStore(context)
        val reminders = ReminderStore(context)
        val platform = QuickTaskPlatform(context)
        val notificationId = "quick-task-$id".hashCode()
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))

        fun assertPermission(expected: Boolean) {
            assertEquals(expected, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
            assertEquals(expected, NotificationManagerCompat.from(context).areNotificationsEnabled())
        }

        when (phase) {
            "granted" -> {
                assertPermission(true)
                val at = System.currentTimeMillis() + 86_400_000L
                val receipt = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, "Permission fixture", Clock.systemUTC(), null)
                    .copy(id = id, reminderAt = at)
                check(store.library.first().receipts.none { it.id == id }) { "Use a fresh notificationReceipt UUID" }
                store.add(receipt)
                assertTrue(platform.scheduleReminder(receipt, at))
                assertEquals(at, reminders.get("quick-task-$id")?.triggerAtMillis)
            }
            "revoked" -> {
                assertPermission(false)
                val receipt = store.library.first().receipts.single { it.id == id }
                val at = checkNotNull(receipt.reminderAt)
                val ignoredId = "$id-while-revoked"
                assertFalse(platform.scheduleReminder(receipt.copy(id = ignoredId), at))
                assertNull(reminders.get("quick-task-$ignoredId"))
                assertFalse(reminders.deliverScheduled("quick-task-$id", at, now = at))
                val failed = checkNotNull(reminders.get("quick-task-$id"))
                assertTrue(failed.deliveryFailed)
                assertFalse(failed.retainedDelivery)
                assertEquals(receipt, store.library.first().receipts.single { it.id == id })
                assertFalse(manager.activeNotifications.any { it.id == notificationId })
            }
            "restored" -> {
                assertPermission(true)
                val receipt = store.library.first().receipts.single { it.id == id }
                val at = checkNotNull(receipt.reminderAt)
                assertTrue(checkNotNull(reminders.get("quick-task-$id")).deliveryFailed)
                assertTrue(reminders.deliverScheduled("quick-task-$id", at, now = at))
                assertFalse(reminders.deliverScheduled("quick-task-$id", at, now = at))
                assertTrue(checkNotNull(reminders.get("quick-task-$id")).retainedDelivery)
                assertEquals(receipt, store.library.first().receipts.single { it.id == id })
                withTimeout(5_000L) {
                    while (manager.activeNotifications.none { it.id == notificationId }) delay(50L)
                }
                assertEquals(1, manager.activeNotifications.count { it.id == notificationId })
            }
            "cleanup" -> {
                manager.cancel(notificationId)
                platform.cancelReminder(id)
                platform.cancelReminder("$id-while-revoked")
                store.remove(id)
                assertTrue(store.library.first().receipts.none { it.id == id })
                assertNull(reminders.get("quick-task-$id"))
                assertNull(reminders.get("quick-task-$id-while-revoked"))
            }
            else -> error("Unknown permission fixture phase")
        }
    }
}
