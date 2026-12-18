package io.zer0.muse.ui.groupchat

import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupMessageTextTest {
    @Test
    fun `text keeps authored markup and omits assistant controls and empty messages`() {
        val user = message("user", "Literal <think>example</think> [[sticker:sample]]", senderType = "user")
        val media = message("media", "[[sticker:wave]]")
        val reply = message("reply", "Answer\n\n<think>Hidden marker</think>\n\n```a2ui\n{}\n```")
        val unselected = message("other", "Other reply")

        assertEquals(user.body, groupMessageText(user))
        assertEquals("", groupMessageText(media))
        assertEquals(
            "user: ${user.body}\n\nreply: Answer",
            selectedGroupMessageText(listOf(user, media, reply, unselected), setOf(reply.id, user.id, media.id), "Private"),
        )
    }

    @Test
    fun `folded rounds count only their middle and keep other rounds folded`() {
        val lead = message("lead", "Question", senderType = "user")
        val round = (1..5).map { message("reply-$it", "Reply $it") }
        val summary = message("summary", "Summary", type = "summary")
        val second = (6..9).map { message("reply-$it", "Reply $it") }
        val messages = listOf(lead) + round + summary + second

        val collapsed = groupRoundFolds(messages, emptySet())
        assertEquals(setOf(3, 4, 9), collapsed.byHiddenIndex.keys)
        assertEquals(mapOf(2 to 2, 8 to 1), collapsed.byAnchor.mapValues { it.value.hiddenCount })

        val expanded = groupRoundFolds(listOf(lead.copy(id = "older")) + messages, setOf(round[2].id))
        assertEquals(setOf(10), expanded.byHiddenIndex.keys)
        assertEquals(setOf(3), expanded.byAnchor.filterValues { it.expanded }.keys)
    }

    @Test
    fun mixedExportsLabelWhispersAndFavoriteCopiesExcludeThem() {
        val user = message("user", "Question", "user").copy(whisperTargetId = "reviewer")
        val reply = message("reviewer", "Answer").copy(whisperTargetId = "local_user")
        val public = message("host", "Agenda")
        val selected = listOf(user, reply, public)
        assertEquals(
            "[Private] user: Question\n\n[Private] reviewer: Answer\n\nhost: Agenda",
            selectedGroupMessageText(selected, selected.map { it.id }.toSet(), "Private"),
        )
        assertEquals(mapOf(public.id to "host: Agenda"), groupFavoriteTexts(selected))
    }

    private fun message(id: String, body: String, senderType: String = "assistant", type: String = "normal") =
        GroupChatMessageEntity(id, "group", senderType, id, id, body, timestamp = 1L, messageType = type)
}
