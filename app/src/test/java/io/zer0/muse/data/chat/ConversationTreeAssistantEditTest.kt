package io.zer0.muse.data.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * v2.5.3 (P3-1): 编辑助手消息 = 新增版本节点，旧版本永久保留。
 */
class ConversationTreeAssistantEditTest {

    private fun userAndReply(): Triple<ConversationTree, UIMessage, UIMessage> {
        val userId = Uuid.random()
        val replyGroup = "asg_reply"
        val user =
            UIMessage(
                id = userId,
                role = MessageRole.USER,
                content = "你好",
                createdAt = 100L,
                variantGroupId = "usg_1",
            )
        val reply =
            UIMessage(
                id = Uuid.random(),
                role = MessageRole.ASSISTANT,
                content = "原始回复",
                createdAt = 101L,
                variantGroupId = replyGroup,
                parentGroupId = userId.toString(),
            )
        val tree =
            ConversationTree.build(
                listOf(
                    user,
                    reply.copy(variantGroupId = replyGroup, variantIndex = 0, variantCount = 1),
                ),
            )
        return Triple(tree, user, reply)
    }

    @Test
    fun `editing assistant appends a new variant and keeps the old one`() {
        val (tree, _, reply) = userAndReply()
        val update = tree.editAssistantMessage(reply.id, "编辑后的回复")
        assertTrue("编辑应返回新树", update?.newMessage != null)
        val newMsg = update!!.newMessage!!
        assertNotEquals("新版本必须用新 id，不能覆盖旧版本", reply.id, newMsg.id)
        assertEquals("编辑后的回复", newMsg.content)
        // 旧版本仍在树里
        val allAssistantContents =
            update.tree.userNodes
                .flatMap { it.variants }
                .flatMap { it.assistantNodes }
                .flatMap { it.variants }
                .map { it.content }
        assertTrue("旧版本应保留: $allAssistantContents", allAssistantContents.contains("原始回复"))
        assertTrue("新版本应存在: $allAssistantContents", allAssistantContents.contains("编辑后的回复"))
    }

    @Test
    fun `editing selects the new variant as current`() {
        val (tree, _, reply) = userAndReply()
        val update = tree.editAssistantMessage(reply.id, "编辑后的回复")!!
        val displayContents = update.tree.displayMessages.map { it.content }
        assertTrue("当前显示应为新版本: $displayContents", displayContents.contains("编辑后的回复"))
    }

    @Test
    fun `editing unknown message returns null`() {
        val (tree, _, _) = userAndReply()
        assertNull(tree.editAssistantMessage(Uuid.random(), "x"))
    }

    @Test
    fun `editing an earlier legacy reply preserves both turns and its original metadata`() {
        val question = UIMessage(role = MessageRole.USER, content = "Earlier question", seq = 1)
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Original reply",
            seq = 2,
            modelId = "fixture-model",
            reasoning = "Original thinking",
            thinkingSignature = "fixture-signature",
            translations = mapOf("en" to "Old translation"),
            imageUrls = listOf("https://example.test/image.png"),
        )
        val laterQuestion = UIMessage(role = MessageRole.USER, content = "Later question", seq = 3)
        val laterReply = UIMessage(role = MessageRole.ASSISTANT, content = "Later reply", seq = 4)
        val tree = ConversationTree.build(listOf(question, reply, laterQuestion, laterReply))

        val edit = requireNotNull(tree.editAssistantMessage(reply.id, "Edited reply"))
        val edited = requireNotNull(edit.newMessage)
        val rebuilt = ConversationTree.build(edit.tree.allFlatMessages, edit.tree)
        assertEquals(listOf(question.id, edited.id), rebuilt.displayMessages.map { it.id })
        val oldBranch = requireNotNull(rebuilt.selectMessageVersion(reply.id))
        assertEquals(listOf(question.id, reply.id, laterQuestion.id, laterReply.id), oldBranch.displayMessages.map { it.id })
        assertEquals(reply.id.toString(), edited.variantGroupId)
        assertEquals(question.id.toString(), edited.parentGroupId)
        assertEquals(reply.imageUrls, edited.imageUrls)
        assertNull(edited.modelId)
        assertNull(edited.thinkingSignature)
        assertTrue(edited.translations.isEmpty())
        val original = rebuilt.allFlatMessages.single { it.id == reply.id }
        assertEquals(reply.content, original.content)
        assertEquals(reply.reasoning, original.reasoning)
        assertEquals(reply.thinkingSignature, original.thinkingSignature)
    }

    @Test
    fun `each edited text within a tool turn can switch back to its original`() {
        val (_, question, reply) = userAndReply()
        val followingReply = UIMessage(role = MessageRole.ASSISTANT, content = "Final answer", parentGroupId = question.id.toString())
        val tree = ConversationTree.build(listOf(question, reply, followingReply))
        val edit = requireNotNull(tree.editAssistantMessage(reply.id, "Edited preliminary answer"))
        val edited = requireNotNull(edit.newMessage)
        val branch = requireNotNull(edit.tree.buildBranchInfoIndex()[edited.id.toString()])

        assertEquals(2, branch.branchCount)
        val original = edit.tree.selectAssistantVariant(question.id.toString(), branch.groupId, 0)
        assertEquals(listOf(question.id, reply.id, followingReply.id), original.displayMessages.map { it.id })
    }
}
