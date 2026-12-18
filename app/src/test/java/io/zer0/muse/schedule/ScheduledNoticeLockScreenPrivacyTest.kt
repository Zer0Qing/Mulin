package io.zer0.muse.schedule

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.AutomationConfig.Action
import io.zer0.muse.data.schedule.PendingMessageManager
import io.zer0.muse.data.schedule.ScheduledMessageDelivery
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.ScheduledTaskToolsImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScheduledNoticeLockScreenPrivacyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun completionNoticeShowsOnlyGenericPublicCopyAndKeepsUnlockedContentAndDeepLink() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val resolved = ScheduledTaskToolsImpl.resolveAction(
                mapOf(
                    "action_type" to Action.NOTIFY,
                    "notify_title" to "Secret task title",
                    "notify_message" to "Confidential body with token=abc123",
                ),
                "Secret task name",
                "Secret prompt parameter",
                existing = null,
            )
            val task = ScheduledTaskEntity(
                id = "task-secret",
                name = "Secret task name",
                prompt = "Secret prompt parameter",
                interval = "once",
                nextRunAt = 1,
                actionType = resolved.type,
                actionConfigJson = resolved.json,
            )
            db.scheduledTaskDao().upsert(task)
            val runner = runner(context, db, readScheduleEnabled = { true })
            runner.tickOnceForWorker()
            val execution = db.scheduledTaskExecutionDao().queryByTaskId(task.id).single()
            assertEquals("success", execution.status)

            val manager = context.getSystemService(NotificationManager::class.java)
            val posted = manager.activeNotifications.single { it.id == ScheduledTaskRunner.NOTIFICATION_ID_BASE }
            assertEquals("scheduled:${execution.id}", posted.tag)
            val notice = posted.notification
            assertEquals(Notification.VISIBILITY_PRIVATE, notice.visibility)
            assertEquals("Secret task title", notice.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("Confidential body with token=abc123", notice.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())

            val publicVersion = checkNotNull(notice.publicVersion)
            assertEquals(Notification.VISIBILITY_PUBLIC, publicVersion.visibility)
            assertEquals(
                context.getString(R.string.scheduled_notice_public_title),
                publicVersion.extras.getString(Notification.EXTRA_TITLE),
            )
            assertNull(publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNull(publicVersion.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            val publicCopy = publicVersion.extras.keySet().joinToString(" ") { key ->
                publicVersion.extras.get(key)?.toString().orEmpty()
            }
            listOf("Secret", "Confidential", "token=abc123", task.id, execution.id).forEach { secret ->
                assertTrue("public version leaked $secret", !publicCopy.contains(secret))
            }
            assertEquals(notice.contentIntent, publicVersion.contentIntent)
            val deepLink = shadowOf(notice.contentIntent).savedIntent.data
            assertEquals(
                Uri.parse("muse://scheduled-task/task-secret").buildUpon()
                    .appendQueryParameter("executionId", execution.id).build(),
                deepLink,
            )
            assertEquals(deepLink, shadowOf(publicVersion.contentIntent).savedIntent.data)
        } finally {
            db.close()
        }
    }

    @Test
    fun scheduledMessageNoticeAlsoUsesGenericPublicCopy() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        val storeJob = SupervisorJob()
        try {
            val store = PendingMessageManager(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storeJob)) {
                    folder.root.resolve("pending_messages.preferences_pb")
                },
            )
            val sessions = mockk<SessionRepository>()
            coEvery { sessions.appendScheduledMessage(any(), any(), any()) } returns ScheduledMessageDelivery.DELIVERED
            val runner = runner(
                context = context,
                db = db,
                sessions = sessions,
                pendingMessages = store,
                readScheduleEnabled = { true },
            )
            val pending = store.scheduleMessage("Private scheduled message body", "chat-secret", "default", System.currentTimeMillis() + 1_000L)
            runner.deliverPendingMessages(System.currentTimeMillis() + 5_000L)

            val platform = context.getSystemService(NotificationManager::class.java)
            val posted = platform.activeNotifications.single { it.id == ScheduledTaskRunner.NOTIFICATION_ID_BASE }
            assertEquals(pending.id, posted.tag)
            val notice = posted.notification
            assertEquals(Notification.VISIBILITY_PRIVATE, notice.visibility)
            assertEquals(
                "Private scheduled message body",
                notice.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            val publicVersion = checkNotNull(notice.publicVersion)
            assertEquals(Notification.VISIBILITY_PUBLIC, publicVersion.visibility)
            assertEquals(
                context.getString(R.string.scheduled_notice_public_title),
                publicVersion.extras.getString(Notification.EXTRA_TITLE),
            )
            assertNull(publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNull(publicVersion.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            assertTrue(
                publicVersion.extras.keySet().none {
                    publicVersion.extras.get(it)?.toString().orEmpty().contains("Private")
                },
            )
            assertEquals(notice.contentIntent, publicVersion.contentIntent)
            assertEquals(
                Uri.parse("muse://session/chat-secret"),
                shadowOf(notice.contentIntent).savedIntent.data,
            )
            assertEquals(
                Uri.parse("muse://session/chat-secret"),
                shadowOf(publicVersion.contentIntent).savedIntent.data,
            )
        } finally {
            storeJob.cancelAndJoin()
            db.close()
        }
    }

    private fun runner(
        context: Context,
        db: MuseDb,
        sessions: SessionRepository = mockk(),
        pendingMessages: PendingMessageManager? = null,
        readScheduleEnabled: suspend () -> Boolean,
    ): ScheduledTaskRunner = ScheduledTaskRunner(
        dao = db.scheduledTaskDao(),
        chatService = mockk(),
        sessionRepository = sessions,
        assistantRepository = mockk<AssistantRepository>(),
        context = context,
        database = db,
        appScope = CoroutineScope(SupervisorJob()),
        pendingMessageManager = pendingMessages,
        configStore = mockk(),
        readScheduleEnabled = readScheduleEnabled,
    )
}
