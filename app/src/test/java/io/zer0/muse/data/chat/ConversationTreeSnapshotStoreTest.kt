package io.zer0.muse.data.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ConversationTreeSnapshotStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun user(content: String, group: String, index: Int, count: Int, at: Long) = UIMessage(
        id = Uuid.random(),
        role = MessageRole.USER,
        content = content,
        createdAt = at,
        variantGroupId = group,
        variantIndex = index,
        variantCount = count,
    )

    private fun assistant(content: String, group: String, parent: String?, index: Int, count: Int, at: Long) = UIMessage(
        id = Uuid.random(),
        role = MessageRole.ASSISTANT,
        content = content,
        createdAt = at,
        variantGroupId = group,
        variantIndex = index,
        variantCount = count,
        parentGroupId = parent,
    )

    @Test
    fun draftsReturnToTheirOwnBranchAcrossReopen() = runBlocking {
        val sessionId = Uuid.random().toString()
        val branchId = Uuid.random().toString()
        val store = ConversationTreeSnapshotStore(context)
        store.writeBranchDraft(sessionId, "", "original draft")
        store.writeBranchDraft(sessionId, branchId, "edited draft")
        val reopened = ConversationTreeSnapshotStore(context)
        assertEquals("original draft", reopened.readBranchDraft(sessionId, ""))
        assertEquals("edited draft", reopened.readBranchDraft(sessionId, branchId))
        assertEquals("", reopened.readBranchDraft(sessionId, Uuid.random().toString()))
    }

    @Test
    fun snapshot_preserves_the_selected_opening_before_any_question() = runBlocking {
        val store = ConversationTreeSnapshotStore(context)
        val earlier = assistant("Earlier opening", "intro", null, 0, 2, 100)
        val latest = assistant("Latest opening", "intro", null, 1, 2, 101)
        val messages = listOf(earlier, latest)
        val selection = requireNotNull(ConversationTree.build(messages).selectMessageVersion(earlier.id))
        store.save("standalone-reply", selection)

        val snapshot = requireNotNull(store.load("standalone-reply"))
        assertTrue(mergeRebuildMessages(snapshot, emptyList()).isEmpty())
        val restored = ConversationTree.build(messages, snapshot)
        assertEquals(earlier.id, restored.displayMessages.single().id)
        assertEquals(latest.id, restored.removeMessage(earlier.id).displayMessages.single().id)
    }

    @Test
    fun snapshot_roundTripsSelection() = runBlocking {
        val store = ConversationTreeSnapshotStore(context)
        val u1 = user("提问A", "ug1", 0, 2, 100)
        val a1a = assistant("回答1", "ag1", u1.id.toString(), 0, 2, 101)
        val a1b = assistant("回答2", "ag1", u1.id.toString(), 1, 2, 103)
        val u2 = user("提问A改", "ug1", 1, 2, 102)
        val messages = listOf(u1, a1a, a1b, u2)

        val initial = ConversationTree.build(messages)
        val selected = initial
            .selectUserVariant(initial.userNodes.first().userId, 0)
            .selectAssistantVariant(u1.id.toString(), "ag1", 0)
        store.save("session-test", selected)

        val loaded = store.load("session-test")
        assertNotNull(loaded)
        val rebuilt = ConversationTree.build(messages, loaded)

        assertEquals("提问A", rebuilt.selectedUserVariant?.content)
        assertEquals("回答1", rebuilt.displayMessages.last().content)
    }

    @Test
    fun snapshot_preserves_selected_user_and_assistant_variants_after_rebuild() = runBlocking {
        val store = ConversationTreeSnapshotStore(context)
        val u1 = user("提问A", "ug2", 0, 2, 100)
        val u2 = user("提问A改", "ug2", 1, 2, 102)
        val a1 = assistant("回答A1", "ag2", u1.id.toString(), 0, 2, 101)
        val a2 = assistant("回答A2", "ag2", u1.id.toString(), 1, 2, 103)
        val b1 = assistant("回答B1", "bg2", u2.id.toString(), 0, 2, 104)
        val b2 = assistant("回答B2", "bg2", u2.id.toString(), 1, 2, 105)
        val messages = listOf(u1, a1, a2, u2, b1, b2)

        val initial = ConversationTree.build(messages)
        val selected = initial
            .selectUserVariant(initial.userNodes.first().userId, 1)
            .selectAssistantVariant(u2.id.toString(), "bg2", 1)
        store.save("session-selected-variants", selected)

        val loaded = store.load("session-selected-variants")
        assertNotNull(loaded)
        val rebuilt = ConversationTree.build(messages, loaded)

        assertEquals("提问A改", rebuilt.selectedUserVariant?.content)
        assertEquals("回答B2", rebuilt.displayMessages.last().content)
        assertEquals(1, rebuilt.selectedUserNode?.selectIndex)
        assertEquals(
            1,
            rebuilt.selectedUserNode?.currentVariant?.assistantNodes?.firstOrNull()?.selectIndex,
        )
    }

    @Test
    fun snapshot_keeps_hidden_reply_selection_when_an_earlier_version_disappears() = runBlocking {
        val store = ConversationTreeSnapshotStore(context)
        val original = user("Original", "question", 0, 2, 100)
        val edited = user("Edited", "question", 1, 2, 110)
        val replies = List(3) { index -> assistant("Reply $index", "original-replies", original.id.toString(), index, 3, 101L + index) }
        val editedReply = assistant("Edited reply", "edited-reply", edited.id.toString(), 0, 1, 111)
        val messages = listOf(original, edited, editedReply) + replies
        val tree = ConversationTree.build(messages).let {
            it.selectUserVariant(it.userNodes.single().userId, 0)
                .selectAssistantVariant(original.id.toString(), "original-replies", 1)
                .selectUserVariant(it.userNodes.single().userId, 1)
        }
        store.save("hidden-reply-selection", tree)

        val rebuilt = ConversationTree.build(messages.filterNot { it.id == replies.first().id }, store.load("hidden-reply-selection"))
        assertEquals(editedReply.id, rebuilt.displayMessages.last().id)
        val backToOriginal = rebuilt.selectUserVariant(rebuilt.userNodes.single().userId, 0)
        assertEquals(replies[1].id, backToOriginal.displayMessages.last().id)
    }

    @Test
    fun longStraightSnapshotCanPageWithoutLosingTheFullRestorePath() = runBlocking {
        val store = ConversationTreeSnapshotStore(context)
        val messages = (1..100).flatMap { i ->
            val question = user("question", "q$i", 0, 1, i * 2L)
            listOf(question, assistant("answer", "a$i", question.id.toString(), 0, 1, i * 2L + 1))
        }
        val straight = ConversationTree.build(messages)
        val id = Uuid.random().toString()
        store.save(id, straight)
        assertEquals(200, straight.displayMessages.size)
        assertEquals(null, store.loadForWindow(id, 50))
        assertEquals(200, requireNotNull(store.load(id)).snapshotVisibleIds.size)

        val retry = assistant("retry", "a1", messages.first().id.toString(), 1, 2, 300)
        val branched = ConversationTree.build(messages + retry, straight)
        store.save(id, branched)
        val saved = requireNotNull(store.loadForWindow(id, 50))
        val restored = ConversationTree.build(messages + retry, saved)
        assertEquals(branched.displayMessages.map { it.id }, restored.displayMessages.map { it.id })
    }
}
