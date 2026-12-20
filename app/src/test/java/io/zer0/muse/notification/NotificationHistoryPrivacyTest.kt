package io.zer0.muse.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.notification.NotificationHistoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NotificationHistoryPrivacyTest {
    @Test
    fun challengesNeverEnterUnlockedHistoryOrExportsAndHandoffStopsCollection() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val component = ComponentName(context, MuseNotificationListenerService::class.java)
        shadowOf(manager).setNotificationListenerAccessGranted(component, true)
        val controller = Robolectric.buildService(MuseNotificationListenerService::class.java).create()
        val listener = MuseNotificationListenerService
        val pkg = "com.eg.android.AlipayGphone"
        val marker = "TEST-" + java.util.UUID.randomUUID()
        fun post(id: Int, title: String, text: String) {
            val notification = Notification.Builder(context, "test").setContentTitle(title).setContentText(text).build()
            controller.get().onNotificationPosted(
                StatusBarNotification(pkg, pkg, id, marker, 1000, 0, 0, notification, Process.myUserHandle(), System.currentTimeMillis()),
            )
        }
        try {
            assertEquals(true, listener.setPackageUnlocked(pkg, false))
            post(1, "OTP", marker)
            assertEquals(true, listener.setPackageUnlocked(pkg, true))
            post(2, "登录验证码", marker)
            post(3, "订单", "203144")
            assertFalse(listener.exportJson().contains(marker))
            assertEquals("203144", listener.recentNotifications.value.single { it.title == "订单" }.text)
            val before = listener.recentNotifications.value
            io.zer0.common.VerificationPrivacy.enter().use {
                post(4, "challenge", marker)
                assertEquals(null, listener.getRecent(context))
                assertEquals(null, listener.readAuthorizedHistory(context, 10))
                assertEquals(before, listener.recentNotifications.value)
            }
            assertFalse(listener.exportJson().contains(marker))
        } finally {
            controller.destroy()
            shadowOf(manager).setNotificationListenerAccessGranted(component, false)
            listener.initialize(context)
        }
    }

    @Test
    fun revokingPackageAccessHidesPreviouslyCapturedRecord() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val component = ComponentName(context, MuseNotificationListenerService::class.java)
        shadowOf(manager).setNotificationListenerAccessGranted(component, true)
        MuseNotificationListenerService.initialize(context)
        val packageName = "com.eg.android.AlipayGphone"
        val record = NotificationRecord(packageName, "private title", "private content", 1L)
        MuseNotificationListenerService.setPackageUnlocked(packageName, true)
        assertEquals(record, MuseNotificationListenerService.visibleRecord(record))

        MuseNotificationListenerService.setPackageUnlocked(packageName, false)

        val visible = MuseNotificationListenerService.visibleRecord(record)
        assertFalse(visible.title.contains("private title"))
        assertFalse(visible.text.contains("private content"))
        assertEquals("private content", record.text)
        shadowOf(manager).setNotificationListenerAccessGranted(component, false)
        MuseNotificationListenerService.initialize(context)
    }

    @Test
    fun deletionAndSourceRevocationAlsoCoverExportsAndPendingAppends() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val component = ComponentName(context, MuseNotificationListenerService::class.java)
        shadowOf(manager).setNotificationListenerAccessGranted(component, true)
        val controller = Robolectric.buildService(MuseNotificationListenerService::class.java).create()
        val listener = MuseNotificationListenerService
        val pkg = "com.eg.android.AlipayGphone"
        val now = System.currentTimeMillis()
        fun post(id: Int, title: String, at: Long) {
            val item = Notification.Builder(context, "test").setContentTitle(title).setContentText("body $id").build()
            controller.get().onNotificationPosted(
                StatusBarNotification(pkg, pkg, id, null, 1000, 0, 0, item, Process.myUserHandle(), at),
            )
        }
        try {
            assertEquals(true, listener.setPackageUnlocked(pkg, true))
            post(1, "old", now - 100)
            post(2, "other", now - 90)
            val record = listener.recentNotifications.value.single { it.title == "old" }
            val selected = setOf(listener.postId(record))
            assertFalse(listener.exportJson(selected).contains("other"))
            assertEquals(true, listener.delete(record))
            post(1, "old", now - 100)
            assertEquals("[]", listener.exportJson(selected))
            assertEquals(1, listener.recentNotifications.value.size)
            assertEquals(true, listener.setPackageUnlocked(pkg, false))
            assertFalse(listener.exportJson().contains("other"))
            assertFalse(listener.readAuthorizedHistory(context, 10).orEmpty().any { it.text.contains("body") })
            assertEquals(true, listener.clearAll())
            post(2, "other", now - 90)
            assertEquals("[]", listener.exportJson())
            post(1, "fresh", System.currentTimeMillis() + 10)
            assertEquals(1, listener.recentNotifications.value.size)
            shadowOf(manager).setNotificationListenerAccessGranted(component, false)
            assertEquals("[]", listener.exportJson())
            assertEquals(null, listener.readAuthorizedHistory(context, 10))
            assertEquals(emptySet<String>(), listener.unlockedPackagesFlow.value)
        } finally {
            controller.destroy()
            shadowOf(manager).setNotificationListenerAccessGranted(component, false)
        }
    }

    @Test
    fun sensitiveNotificationIsRecordedOnceWithoutItsBody() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val component = ComponentName(context, MuseNotificationListenerService::class.java)
        shadowOf(manager).setNotificationListenerAccessGranted(component, true)
        val file = File(context.filesDir, NotificationHistoryStore.FILE_NAME)
        val controller = Robolectric.buildService(MuseNotificationListenerService::class.java).create()
        val service = controller.get()
        val notification = Notification.Builder(context, "test")
            .setContentTitle("private title")
            .setContentText("private content")
            .build()
        val item = StatusBarNotification(
            "com.eg.android.AlipayGphone", "com.eg.android.AlipayGphone", 1, null, 1000, 0, 0,
            notification, Process.myUserHandle(), System.currentTimeMillis(),
        )
        MuseNotificationListenerService.setPackageUnlocked(item.packageName, false)
        service.onNotificationPosted(item)
        val ignored = StatusBarNotification(
            "com.android.systemui", "com.android.systemui", 2, null, 1000, 0, 0,
            notification, Process.myUserHandle(), System.currentTimeMillis(),
        )
        service.onNotificationPosted(ignored)
        val store = NotificationHistoryStore(file)
        repeat(100) {
            if (store.recent().isEmpty()) Thread.sleep(10)
        }
        val entries = store.recent()
        assertEquals(1, entries.size)
        assertFalse(entries.single().title.contains("private title"))
        assertFalse(entries.single().text.contains("private content"))
        controller.destroy()
        shadowOf(manager).setNotificationListenerAccessGranted(component, false)
    }
}
