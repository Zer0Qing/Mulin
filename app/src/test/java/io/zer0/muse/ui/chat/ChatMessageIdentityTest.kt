package io.zer0.muse.ui.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.ToolProcessEvidence
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.perf.ChatMessageWindow
import io.zer0.muse.ui.common.chat.LocalChatThinkingInHeader
import io.zer0.muse.ui.common.chat.ReplyProcessEntry
import io.zer0.muse.ui.common.chat.ReplyProcessTags
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w360dp-h640dp-mdpi")
class ChatMessageIdentityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val assistant = AssistantEntity(id = "local", name = "Synthetic assistant")
    private val owner = UIMessage(role = MessageRole.ASSISTANT, content = "")
    private fun receipt(status: String, thought: String? = null) = UIMessage(
        role = MessageRole.ASSISTANT, content = "", parentMessageId = owner.id.toString(),
        toolCallInfo = ToolCallInfo(
            "find_tools", "{}", if (status == "CANCELLED") "" else "result", status == "SUCCESS",
            processEvidence = ToolProcessEvidence("call", "round", status, null, null, thought),
        ),
    )

    private fun verifyHeader() {
        compose.onAllNodesWithText(assistant.name).assertCountEquals(1)
        val identity = compose.onNodeWithText(assistant.name).fetchSemanticsNode().boundsInRoot
        val summary = compose.onNodeWithTag(ReplyProcessTags.HEADER).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("identity=$identity summary=$summary", summary.top - identity.bottom in 0f..24f)
    }

    @Test
    fun ordinaryContinuationButtonDispatchesOnceBehindAReferenceTail() {
        val question = UIMessage(role = MessageRole.USER, content = "Question")
        val reply = owner.copy(content = "Visible body" + MessageMarkers.truncatedSuffix)
        val reference = owner.copy(id = kotlin.uuid.Uuid.random(), citationUrls = listOf("https://example.invalid/source"))
        val history = mutableStateOf(listOf(question, reply, reference))
        val clicked = mutableListOf<kotlin.uuid.Uuid>()
        val continueReply: () -> Unit = { clicked.add(reply.id) }
        val preferences = ChatPreferences()
        compose.setContent {
            MuseTheme {
                val latest = latestActionableAssistantReply(history.value, preferences)?.id
                MessageBubble(
                    msg = reply,
                    assistant = assistant,
                    isStreaming = false,
                    isLastAssistant = true,
                    isTranslating = false,
                    onEdit = null,
                    onQuote = {},
                    onRegenerate = null,
                    onContinue = continueReply.takeIf { latest == reply.id },
                    onTranslate = {},
                )
            }
        }
        val action = compose.activity.getString(R.string.chat_tool_resume_action)
        compose.onNodeWithText(action).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(reply.id), clicked)
            history.value = history.value + reference.copy(id = kotlin.uuid.Uuid.random(), content = "New complete reply")
        }
        compose.onNodeWithText(action).assertDoesNotExist()
    }

    @Test
    fun citationMetadataDoesNotConsumeAPageSlotOrTheFirstReplyIdentity() {
        val citation = owner.copy(citationUrls = listOf("https://example.invalid/source"))
        val question = UIMessage(role = MessageRole.USER, content = "Question")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Real body")
        val trailingCitation = citation.copy(id = kotlin.uuid.Uuid.random())
        val prefs = ChatPreferences()
        val messages = listOf(question, citation, reply, trailingCitation)
        val trace = buildChatReplyTraceIndex(messages, true, true)
        val window = ChatMessageWindow.project(messages, pageSize = 2, isRenderable = { message ->
            isRenderableChatWindowMessage(message, true, true, emptySet(), trace, emptySet(), false) {
                isRenderableChatMessage(message, true, prefs)
            }
        })
        assertEquals(listOf(question, reply), window.visible)
        assertEquals(2, window.allRenderableCount)
        val longReply = reply.copy(content = "Paragraph of the answer.\n\n".repeat(600))
        val rows = ChatMessageRenderRows.project(longReply, isStreaming = false, hasRichContent = false, messageIndex = 1)
        val header = rows.single { it.kind == ChatMessageRenderRowKind.Header }
        assertTrue(startsChatMessageGroup(window.visible[header.messageIndex - 1], longReply))
        assertTrue(isRenderableChatMessage(reply.copy(citationUrls = citation.citationUrls), true, prefs))
        compose.setContent {
            MuseTheme {
                Column {
                    window.visible.forEachIndexed { index, message ->
                        MessageBubble(
                            msg = message, assistant = assistant, isStreaming = false, isLastAssistant = index == window.visible.lastIndex,
                            isTranslating = false, showAvatar = startsChatMessageGroup(window.visible.getOrNull(index - 1), message),
                            onEdit = null, onQuote = {}, onRegenerate = null, onTranslate = {},
                        )
                    }
                }
            }
        }
        compose.onNodeWithText(reply.content).assertIsDisplayed()
        compose.onAllNodesWithText(assistant.name).assertCountEquals(1)
        val avatar = compose.activity.getString(R.string.common_avatar_cd, assistant.name)
        compose.onAllNodesWithContentDescription(avatar, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun identityBeforeLiveReasoningAndTraceRemainsOnceThroughPublicationAndFailure() {
        val live = mutableStateOf(true)
        val trace = mutableStateOf<ChatReplyTrace?>(null)
        val message = mutableStateOf(owner.copy(reasoning = "Synthetic reasoning"))
        val expanded = mutableStateOf(true)
        compose.setContent {
            MuseTheme {
                MuseMotion.WithAnimatorScale(0f) {
                    CompositionLocalProvider(LocalChatThinkingInHeader provides true) {
                        Column(Modifier.testTag("row").chatMessageGap()) {
                            MessageBubble(
                                msg = message.value,
                                assistant = assistant,
                                isStreaming = live.value,
                                isThinkingActive = live.value,
                                isReasoningExpanded = expanded.value,
                                replyTrace = trace.value,
                                isLastAssistant = true,
                                isTranslating = false,
                                onEdit = null,
                                onQuote = {},
                                onRegenerate = null,
                                onTranslate = {},
                            )
                        }
                    }
                }
            }
        }
        verifyHeader()
        compose.onNodeWithText(compose.activity.getString(R.string.chat_thinking_active), useUnmergedTree = true)
            .assertDoesNotExist()
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { trace.value = ChatReplyTrace(emptyList(), true, false, null) }
        verifyHeader()
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle {
            expanded.value = false
            live.value = false
            message.value = owner
            trace.value = ChatReplyTrace(listOf(receipt("FAILED")), false, false, null)
        }
        verifyHeader()
        compose.runOnIdle { message.value = owner.copy(content = "Follow-up reply") }
        verifyHeader()
        compose.onNodeWithText("Follow-up reply", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            message.value = owner
            trace.value = ChatReplyTrace(listOf(receipt("CANCELLED")), false, false, null)
        }
        compose.onNodeWithText(assistant.name).assertDoesNotExist()
        compose.onNodeWithTag(ReplyProcessTags.HEADER).assertDoesNotExist()
        assertEquals(0f, compose.onNodeWithTag("row").fetchSemanticsNode().boundsInRoot.height, 0f)
    }

    @Test
    fun independentFailureCardHasOneOwnerAndSilentOrEmptyRepliesHaveNoHeight() {
        val message = mutableStateOf(receipt("FAILED"))
        compose.setContent {
            MuseTheme {
                Column(Modifier.testTag("row").chatMessageGap()) {
                    MessageBubble(
                        msg = message.value, assistant = assistant, isStreaming = true,
                        isLastAssistant = true, isTranslating = false, onEdit = null, onQuote = {},
                        onRegenerate = null, onTranslate = {},
                    )
                }
            }
        }
        compose.onAllNodesWithText(assistant.name).assertCountEquals(1)
        val name = compose.onNodeWithText(assistant.name).fetchSemanticsNode().boundsInRoot
        val row = compose.onNodeWithTag("row").fetchSemanticsNode().boundsInRoot
        assertTrue(name.top - row.top < 24f && row.bottom - name.bottom > 24f)
        for (empty in listOf(owner, owner.copy(toolCallInfo = ToolCallInfo("list_stickers", "{}", "", true)))) {
            compose.runOnIdle { message.value = empty }
            compose.onNodeWithText(assistant.name).assertDoesNotExist()
            assertEquals(0f, compose.onNodeWithTag("row").fetchSemanticsNode().boundsInRoot.height, 0f)
        }
    }

    @Test
    fun fourVisibilityCombinationsKeepTheRightRoundWithoutEmptyOwnersOrLostActions() {
        val previous = UIMessage(role = MessageRole.ASSISTANT, content = "Earlier")
        val question = UIMessage(role = MessageRole.USER, content = "Next")
        val success = receipt("SUCCESS", "Thought")
        val messages = listOf(previous, question, owner, success)
        for (operations in listOf(false, true)) for (reasoning in listOf(false, true)) {
            val prefs = ChatPreferences(showToolCallDetails = operations, showReasoning = reasoning)
            val index = buildChatReplyTraceIndex(messages, operations, reasoning)
            fun visible(message: UIMessage) = isRenderableChatWindowMessage(
                message, operations, prefs.showProcess, emptySet(), index, emptySet(), false,
            ) { isRenderableChatMessage(it, operations || it.needsToolCard(prefs.showProcess), prefs) }
            assertEquals(operations || reasoning, visible(owner))
            assertFalse(visible(success))
            assertFalse(index.receiptsByOwner.containsKey(previous.id.toString()))
            assertEquals(if (operations || reasoning) listOf(success) else emptyList(),
                index.receiptsByOwner[owner.id.toString()].orEmpty())
            val projection = projectChatReplyTrace(
                owner, ChatReplyTrace(index.receiptsByOwner[owner.id.toString()].orEmpty(), false, false, null,
                    showOperations = operations), emptyList(), reasoning, null, false,
            )
            assertEquals(if (operations) 1 else 0, projection.process.operations.size)
            assertEquals(if (reasoning) 1 else 0, projection.process.entries.filterIsInstance<ReplyProcessEntry.Reasoning>().size)
            assertTrue(visible(receipt("FAILED")))
            assertTrue(visible(receipt("APPROVAL_PENDING")))
            assertTrue(visible(owner.copy(toolCallInfo = ToolCallInfo("show_card", "{}", "{}", true))))
            assertFalse(visible(receipt("CANCELLED")))
            assertEquals(reasoning, visible(UIMessage(role = MessageRole.ASSISTANT, content = "", reasoning = "Thought")))
        }
        assertTrue(startsChatMessageGroup(question, owner))
        assertFalse(startsChatMessageGroup(owner, success))
        assertTrue(startsChatMessageGroup(success, question))
    }
}
