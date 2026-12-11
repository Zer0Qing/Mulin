package io.zer0.muse.data.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.tools.DeferredResultStore
import io.zer0.muse.tools.DelegationOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DelegationReceiptBranchTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun receiptAppearsAfterItsOriginalReplyOnly() {
        val question = UIMessage(role = MessageRole.USER, content = "question", seq = 1)
        val first = UIMessage(role = MessageRole.ASSISTANT, content = "A", seq = 2, parentGroupId = question.id.toString())
            .copy(variantGroupId = "reply-family")
        val second = first.copy(id = kotlin.uuid.Uuid.random(), content = "B", seq = 3, variantIndex = 1)
        val receipt = UIMessage(role = MessageRole.ASSISTANT, content = "late receipt", seq = 4)
            .asDelegationReceipt(first.id.toString())
        val tree = ConversationTree.build(listOf(question, first, second, receipt))

        assertEquals(listOf(question.id, second.id), tree.displayMessages.map { it.id })
        val originalBranch = checkNotNull(tree.selectMessageVersion(first.id))
        assertEquals(listOf(question.id, first.id, receipt.id), originalBranch.displayMessages.map { it.id })
        val reloaded = ConversationTree.build(listOf(question, first, second, receipt), originalBranch)
        assertEquals(listOf(question.id, first.id, receipt.id), reloaded.displayMessages.map { it.id })
    }

    @Test
    fun restartedStoreKeepsOriginAndAcknowledgesOnlyTheCommittedReceipt() {
        val file = temp.root.resolve("deferred.json")
        val origin = DelegationOrigin(DelegationOrigin.Surface.CHAT, "chat-a", "assistant", "turn-a", "reply-a", "run")
        DeferredResultStore(file).apply {
            defer("task", "chat-a", null, null, "pending task", origin)
            resolve("task", "done")
        }
        val restarted = DeferredResultStore(file)
        assertTrue(restarted.pendingCompletions("chat-b").isEmpty())
        val receipt = restarted.pendingCompletions("chat-a").single()
        assertEquals(origin, receipt.origin)
        assertEquals("done", receipt.result)
        restarted.acknowledgeCompletion(receipt.taskId)
        assertTrue(DeferredResultStore(file).pendingCompletions("chat-a").isEmpty())
    }
}
