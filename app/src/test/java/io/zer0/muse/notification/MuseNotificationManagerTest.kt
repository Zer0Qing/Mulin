package io.zer0.muse.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.rag.ReindexAllWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class MuseNotificationManagerTest {

    @Test
    fun `approval reminder only offers opening the owning request and hides lock screen content`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val platform = context.getSystemService(NotificationManager::class.java)
        val notifications = MuseNotificationManager(context)
        notifications.ensureChannels()
        val first = MuseNotificationTarget.ToolApproval("fixture-a", "request-a")
        val second = MuseNotificationTarget.ToolApproval("fixture-b", "request-b")
        assertTrue(notifications.notifyChatPendingApproval(first))
        assertTrue(notifications.notifyChatPendingApproval(second))
        val entries = platform.activeNotifications.associateBy { it.tag }
        assertEquals(setOf(first.requestKey, second.requestKey), entries.keys)
        val notice = entries.getValue(first.requestKey).notification
        assertEquals(Notification.VISIBILITY_SECRET, notice.visibility)
        assertEquals(context.getString(R.string.notif_chat_pending_approval_title), notice.extras.getString(Notification.EXTRA_TITLE))
        assertNull(notice.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertTrue(notice.actions.isNullOrEmpty())
        assertTrue(entries.getValue(second.requestKey).notification.contentIntent != notice.contentIntent)
        notifications.cancelChatPendingApproval(first)
        assertEquals(setOf(second.requestKey), platform.activeNotifications.map { it.tag }.toSet())
    }

    @Test
    fun `chat completion and reminder notices hide body on lock screen but keep the same deep link`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val platform = context.getSystemService(NotificationManager::class.java)
        val notifications = MuseNotificationManager(context)
        notifications.ensureChannels()

        notifications.notifyChatCompleted("Secret session", "Confidential reply body")
        val completed = platform.activeNotifications.single { it.id == 1001 }.notification
        assertEquals(Notification.VISIBILITY_PRIVATE, completed.visibility)
        assertEquals(
            "Confidential reply body",
            completed.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertPublicVersionHidesBody(context, completed, listOf("Secret session", "Confidential"))

        notifications.notifyReminder("Secret reminder", "Private reminder body", 4321)
        val reminder = platform.activeNotifications.single { it.id == 4321 }.notification
        assertEquals(Notification.VISIBILITY_PRIVATE, reminder.visibility)
        assertPublicVersionHidesBody(context, reminder, listOf("Secret reminder", "Private reminder body"))
    }

    private fun assertPublicVersionHidesBody(context: Context, notice: Notification, secrets: List<String>) {
        val publicVersion = checkNotNull(notice.publicVersion) { "锁屏公开版缺失" }
        assertEquals(Notification.VISIBILITY_PUBLIC, publicVersion.visibility)
        assertEquals(
            context.getString(R.string.finish_j_notification_public_title),
            publicVersion.extras.getString(Notification.EXTRA_TITLE),
        )
        assertNull(publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(publicVersion.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        val copy = publicVersion.extras.keySet().joinToString(" ") { key ->
            publicVersion.extras.get(key)?.toString().orEmpty()
        }
        secrets.forEach { secret -> assertFalse("public version leaked $secret", copy.contains(secret)) }
        assertEquals(notice.contentIntent, publicVersion.contentIntent)
    }

    @Test
    fun `reindex notification ids do not collide with chat approval or backup ids`() {
        val reindexId = privateConstantInt(ReindexAllWorker::class.java, "NOTIF_ID_REINDEX")
        val resultId = privateConstantInt(ReindexAllWorker::class.java, "NOTIF_ID_REINDEX_RESULT")
        val reserved = setOf(1001, 1002, 1003, 1004, 1005, 1006)

        assertFalse(reindexId in reserved)
        assertFalse(resultId in reserved)
        assertFalse(reindexId == resultId)
    }

    @Test
    fun `cancelAll removes proactive notification range and legacy id only`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val platformManager = context.getSystemService(NotificationManager::class.java)
        val channelId = "notification-cleanup-test"
        platformManager.createNotificationChannel(
            NotificationChannel(channelId, channelId, NotificationManager.IMPORTANCE_LOW),
        )
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        val museIds = setOf(0x1000_0001, 0x1000_0002, 1004)
        val unrelatedId = 9000
        (museIds + unrelatedId).forEach { platformManager.notify(it, notification) }

        MuseNotificationManager(context).cancelAll()

        assertEquals(setOf(unrelatedId), platformManager.activeNotifications.map { it.id }.toSet())
    }

    private fun privateConstantInt(type: Class<*>, name: String): Int {
        val field = sequenceOf(type, *type.declaredClasses)
            .mapNotNull { candidate -> runCatching { candidate.getDeclaredField(name) }.getOrNull() }
            .first()
            .apply { isAccessible = true }
        return field.get(null) as Int
    }
}
