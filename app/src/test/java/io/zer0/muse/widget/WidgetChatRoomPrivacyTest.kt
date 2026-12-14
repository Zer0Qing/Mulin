package io.zer0.muse.widget

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.intent.ShareIntentHandler
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class WidgetChatRoomPrivacyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun existingBindingKeepsIdentityAndStartsPrivate() {
        val slot = WidgetAssistantSlot.CHAT
        slot.save(context, 11, "first")
        assertEquals(WidgetChatConfig("first", WidgetChatPreviewMode.NAME_ONLY), slot.readChatConfig(context, 11))
        val explicit = WidgetChatConfig("first", WidgetChatPreviewMode.RECENT_REPLY)
        slot.saveChatConfig(context, 11, explicit)
        slot.saveChatConfig(context, 12, WidgetChatConfig("second", WidgetChatPreviewMode.NAME_ONLY))
        assertEquals(explicit, slot.readChatConfig(context, 11))
        assertEquals(WidgetChatConfig("second", WidgetChatPreviewMode.NAME_ONLY), slot.readChatConfig(context, 12))
        assertEquals("default", WidgetAssistantSlot.QUICK.read(context, 11))
        slot.clear(context, 11)
        assertEquals(WidgetChatConfig("default", WidgetChatPreviewMode.NAME_ONLY), slot.readChatConfig(context, 11))
    }

    @Test
    fun legacyPreviewCannotOpenWithoutItsAssistantBinding() {
        val legacy = Intent().putExtra(ShareIntentHandler.EXTRA_WIDGET_ACTION, ShareIntentHandler.WIDGET_ACTION_OPEN_SESSION)
            .putExtra(ShareIntentHandler.EXTRA_WIDGET_SESSION_ID, "legacy-session")
        val blocked = checkNotNull(WidgetChatRequest.parse(legacy))
        assertNull(blocked.assistantId)
        assertNull(blocked.reply)
        assertNull(
            WidgetChatRequest.parse(
                Intent().putExtra(
                    ShareIntentHandler.EXTRA_WIDGET_ACTION,
                    ShareIntentHandler.WIDGET_ACTION_NEW_SESSION,
                ),
            ),
        )
    }

    @Test
    fun visibleReplyAndFallbackListExcludeUnavailableSessions(): Unit = runBlocking {
        withDatabase { db ->
            db.assistantDao().insertAll(listOf(AssistantEntity("a", "First"), AssistantEntity("b", "Second")))
            val visible = SessionEntity("visible", "Same title", 1, 1, assistantId = "a")
            val unavailable = listOf(
                visible.copy(id = "archived", archived = true),
                visible.copy(id = "deleted", deletedAt = 100),
                visible.copy(id = "external", externalA2aSession = true),
                visible.copy(id = "small-phone", isMiniPhone = true),
                visible.copy(id = "hidden", folderId = CARD_FAVORITE_SESSION_MARKER),
                visible.copy(id = "another-assistant", assistantId = "b"),
            )
            (listOf(visible) + unavailable).forEachIndexed { index, session ->
                db.sessionDao().insert(session)
                db.messageDao().upsert(MessageEntity("reply-${session.id}", session.id, "ASSISTANT", "Hello", createdAt = index.toLong()))
            }
            val messages = db.messageDao()
            messages.upsert(MessageEntity("deleted-reply", visible.id, "ASSISTANT", "Hidden", createdAt = 100, deletedAt = 200))
            messages.upsert(MessageEntity("user-message", visible.id, "USER", "User text", createdAt = 101))
            assertEquals("Hel", messages.observeWidgetReply("a", 3).first()?.preview)
            assertEquals(listOf(visible.id), messages.observeWidgetConversations("a").first().map { it.id })
            assertEquals(visible.id, messages.getWidgetConversation("a", visible.id, "reply-visible")?.id)
            assertNull(messages.getWidgetConversation("a", visible.id, "deleted-reply"))
            assertNull(messages.getWidgetConversation("a", visible.id, "user-message"))
            unavailable.forEach { assertNull(messages.getWidgetConversation("a", it.id, null)) }
        }
    }

    @Test
    fun archiveAndUnarchiveInvalidateLivePreviewAndClick(): Unit = runBlocking {
        withDatabase { db ->
            db.assistantDao().upsert(AssistantEntity("a", "First"))
            db.sessionDao().insert(SessionEntity("session", "Chat", 1, 1, assistantId = "a"))
            db.messageDao().upsert(MessageEntity("reply", "session", "ASSISTANT", "A reply", createdAt = 1))
            val updates = Channel<String?>(Channel.UNLIMITED)
            val observer = launch {
                db.messageDao().observeWidgetReply("a", 100).distinctUntilChanged().collect { updates.send(it?.messageId) }
            }
            try {
                withTimeout(5_000) {
                    assertEquals("reply", updates.receive())
                    db.sessionDao().setArchived("session", true)
                    assertNull(updates.receive())
                    assertNull(db.messageDao().getWidgetConversation("a", "session", "reply"))
                    db.sessionDao().setArchived("session", false)
                    assertEquals("reply", updates.receive())
                }
            } finally {
                observer.cancelAndJoin()
            }
        }
    }

    private suspend fun withDatabase(block: suspend (MuseDb) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }
}
