package io.zer0.muse.data.groupchat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlobalGroupSearchDeviceTest {
    @Test
    fun globalHistoryReadsOnlyPublicMessagesAndRechecksTheirGroupAndAvailability() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val groups = database.groupChatDao()
            val messages = database.groupChatMessageDao()
            groups.insert(GroupChatEntity("active", "Active", memberIdsJson = "[]"))
            groups.insert(GroupChatEntity("archived", "Archived", memberIdsJson = "[]", isArchived = true))
            val historical = GroupChatMessageEntity(
                id = "original",
                chatId = "active",
                senderType = "user",
                senderId = "user",
                senderName = "Reader",
                body = "Historical progress: 50%_done",
                timestamp = 1L,
            )
            messages.insertAll(listOf(
                historical,
                historical.copy(id = "latest", body = "A newer unrelated message", timestamp = 9L),
                historical.copy(id = "private", whisperTargetId = "assistant"),
                historical.copy(id = "archived", chatId = "archived"),
                historical.copy(id = "missing", messageType = GROUP_MISSING_REPLY),
                historical.copy(id = "wildcards", body = "Historical progress: 509xdone"),
            ))

            val matches = messages.observePublicSearchMatches("50%_DONE").first()
            assertEquals(listOf("original"), matches.map { it.id })
            assertEquals("Active", matches.single().groupName)
            assertFalse(messages.isPublicSearchResult("archived", historical.id))
            assertFalse(messages.isPublicSearchResult("active", "private"))
            assertTrue(messages.isPublicSearchResult("active", historical.id))

            groups.setArchived("active", true)
            assertTrue(messages.observePublicSearchMatches("50%_DONE").first().isEmpty())
            assertFalse(messages.isPublicSearchResult("active", historical.id))
            groups.setArchived("active", false)
            messages.deleteById(historical.id)
            assertFalse(messages.isPublicSearchResult("active", historical.id))
        } finally {
            database.close()
        }
    }
}
