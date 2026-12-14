package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.ChatBackgroundSelection
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.ChatBackgroundUpdate
import io.zer0.muse.data.ReasoningSource
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.decodeReplyReasoningReceipt
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.assistant.reasoningLevelLabelRes
import io.zer0.muse.ui.chat.Feedback81LoopbackModel.Response
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.feedback.MuseToastHost
import io.zer0.muse.ui.settings.ChatSettingsPage
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

@RunWith(AndroidJUnit4::class)
class Feedback81ConversationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val koin get() = GlobalContext.get()
    private val settings get() = koin.get<SettingsRepository>()
    private val database get() = koin.get<MuseDb>()
    private val sessions get() = koin.get<SessionRepository>()
    private val manager get() = koin.get<ChatGenerationManager>()
    private lateinit var viewModel: ChatViewModel
    private val chat = FixtureChat("Paper samples")
    private val otherChat = FixtureChat("Separate paper notes")
    private val providerId = UUID.randomUUID().toString()
    private val live = Model("feedback81-live", "Fixture Live", providerId, userEdited = true)
    private val firstModel = Model("feedback81-history-a", "Fixture Archive A", providerId, userEdited = true)
    private val secondModel = Model("feedback81-history-b", "Fixture Archive B", providerId, userEdited = true)
    private val models = listOf(live, firstModel, secondModel)
    private val settingsOpen = mutableStateOf(false)
    private val saveFailures = CopyOnWriteArrayList<String>()
    private val saveFailureText by lazy {
        val detail = "__feedback81_detail__"
        val formats = listOf(R.string.err_chat_msg_save_failed, R.string.err_chat_reply_save_failed)
        listOf(string(R.string.common_save_failed)) + formats.map { string(it, detail).substringBefore(detail).trim() }
    }

    @Test
    fun firstFrameRetryTwiceKeepsOriginalQuestionAndPreviousVersions() {
        exerciseRetry(streaming = true, failures = 2, failureResponse = Response.rateLimited)
    }

    @Test
    fun emptyCompletionRetryUsesTheSavedQuestion() {
        exerciseEmptyCompletion(automaticReplyIsEmpty = true)
    }

    @Test
    fun emptyCompletionAutomaticallyAnswersTheSavedQuestionOnce() {
        exerciseEmptyCompletion(automaticReplyIsEmpty = false)
    }

    private fun exerciseEmptyCompletion(automaticReplyIsEmpty: Boolean) {
        val expectedRequests = if (automaticReplyIsEmpty) 3 else 2
        Feedback81LoopbackModel { index ->
            when {
                index < expectedRequests - 1 -> Response.emptyCompletion
                index == expectedRequests - 1 -> Response.completion(ANSWER)
                else -> Response.unexpected
            }
        }.use { server ->
            withChat(server, streaming = false, wallpaper = automaticReplyIsEmpty) { history ->
                assertVersion(history, 1)
                val wallpaper = compose.onNodeWithContentDescription(
                    string(R.string.chat_background_cd),
                    useUnmergedTree = true,
                )
                if (automaticReplyIsEmpty) assertCustomBackground() else wallpaper.assertDoesNotExist()
                send(QUESTION)
                var originalBeforeRetry: MessageEntity? = null
                val replyId = if (automaticReplyIsEmpty) {
                    val status = string(R.string.chat_reply_missing)
                    waitForTurn(server, 2) { transcript().any { it.content == MessageMarkers.NO_VISIBLE_REPLY } }
                    assertEquals(2, server.requests.size)
                    val question = transcript().single { it.role == MessageRole.USER && it.content == QUESTION }
                    val saved = savedQuestion(question)
                    originalBeforeRetry = saved
                    val reply = transcript().single { it.parentGroupId == question.id.toString() }
                    assertEquals(MessageMarkers.NO_VISIBLE_REPLY, reply.content)
                    assertEquals("", InternalMarkupSanitizer.exportContent(reply.content))
                    assertEquals(0, reply.variantIndex)
                    assertEquals(1, reply.variantCount)
                    assertEquals((history.replies.map { it.id } + reply.id).toSet(), persistedReplyIds())
                    assertOriginalQuestion(saved)
                    assertNoSaveFailure()
                    assertChatText(status)
                    compose.onNode(hasText(MessageMarkers.NO_VISIBLE_REPLY, substring = true)).assertDoesNotExist()
                    captureFeedback81Screenshot(context, "empty-wallpaper-on")
                    compose.onNodeWithText(string(R.string.chat_reply_missing_retry)).assertIsDisplayed().performClick()
                    reply.id
                } else {
                    null
                }
                waitForSuccess(server, expectedRequests, ANSWER)
                val original = transcript().single { it.role == MessageRole.USER && it.content == QUESTION }
                val saved = originalBeforeRetry ?: savedQuestion(original)
                val recovered = transcript().single { it.content == ANSWER }
                if (replyId != null) assertEquals(replyId, recovered.id)
                assertRecoveredTurn(history, original)
                assertChatText(ANSWER)
                if (!automaticReplyIsEmpty) captureFeedback81Screenshot(context, "empty-wallpaper-off")
                openFromChatPicker(otherChat)
                assertChatText(OTHER_TEXT)
                compose.onNode(hasText(ANSWER, substring = true)).assertDoesNotExist()
                openFromChatPicker(chat)
                assertVersion(history, 1)
                assertChatText(ANSWER)
                assertEquals(recovered.id, transcript().single { it.content == ANSWER }.id)
                assertRecoveredTurn(history, original)
                assertOriginalQuestion(saved)
                if (automaticReplyIsEmpty) captureFeedback81Screenshot(context, "empty-reopened")
                assertVersionSwitch(history, 0)
                assertVersionSwitch(history, 1)
                assertNoSaveFailure()
                assertEquals(expectedRequests, server.requests.size)
                server.requests.forEach { assertRequest(it, streaming = false, history) }
                assertTrue(server.requests[1]["tools"] in listOf(null, JsonNull, JsonArray(emptyList())))
                assertTrue(
                    server.requests[1].getValue("messages").jsonArray.none { message ->
                        val body = message.jsonObject
                        body["role"] == JsonPrimitive("tool") || body["tool_calls"] !in listOf(null, JsonNull)
                    },
                )
                assertTrue(runBlocking { PendingToolCallStore.getForChat(chat.id) }.isEmpty())
            }
        }
    }

    private fun exerciseRetry(streaming: Boolean, failures: Int, failureResponse: Response) {
        Feedback81LoopbackModel { index ->
            when {
                index < failures -> failureResponse
                index == failures -> if (streaming) Response.stream(ANSWER) else Response.completion(ANSWER)
                else -> Response.unexpected
            }
        }.use { server ->
            withChat(server, streaming) { history ->
                assertVersion(history, 1)
                assertCustomBackground()
                send(QUESTION)
                var error = waitForProviderFailure(server, expectedRequests = 1)
                val original = transcript().single { it.role == MessageRole.USER && it.content == QUESTION }
                val saved = savedQuestion(original)
                assertEquals(
                    listOf(history.question.content, QUESTION),
                    transcript().filter { it.role == MessageRole.USER }.map { it.content },
                )
                assertEquals(history.replies.map { it.id }.toSet(), persistedReplyIds())
                repeat(failures) { retryIndex ->
                    assertEquals(original.id, error.retryTarget?.questionId)
                    assertChatText(QUESTION)
                    assertOriginalQuestion(saved)
                    val previousError = error.id
                    errorRetry(error).assertIsDisplayed().performClick()
                    val expectedRequests = retryIndex + 2
                    if (expectedRequests <= failures) {
                        error = waitForProviderFailure(server, expectedRequests, previousError)
                        assertEquals(history.replies.map { it.id }.toSet(), persistedReplyIds())
                    } else {
                        waitForSuccess(server, expectedRequests, ANSWER)
                    }
                    assertNoSaveFailure()
                    assertOriginalQuestion(saved)
                    assertEquals(expectedRequests, server.requests.size)
                }
                assertEquals(failures + 1, server.requests.size)
                server.requests.forEach { assertRequest(it, streaming, history) }
                assertChatText(ANSWER)
                assertRecoveredTurn(history, original)

                openFromChatPicker(otherChat)
                assertChatText(OTHER_TEXT)
                compose.onNode(hasText(ANSWER, substring = true)).assertDoesNotExist()
                openFromChatPicker(chat)
                assertCustomBackground()
                assertVersion(history, 1)
                assertChatText(QUESTION)
                assertChatText(ANSWER)
                assertRecoveredTurn(history, original)
                assertOriginalQuestion(saved)
                if (streaming) captureFeedback81Screenshot(context, "retry-reopened")
                assertVersionSwitch(history, 0)
                assertVersionSwitch(history, 1)
                assertNoSaveFailure()
                assertEquals(failures + 1, server.requests.size)
            }
        }
    }

    @Test
    fun modelNameSwitchUpdatesHistoryLiveReplyAndRequestReceipt() {
        val finishStream = CountDownLatch(1)
        Feedback81LoopbackModel { index ->
            if (index == 0) Response.stream(LIVE_PREFIX, LIVE_SUFFIX, finishStream) else Response.unexpected
        }.use { server ->
            withChat(server, streaming = true) { history ->
                assertVersion(history, 1)
                assertChatText(secondModel.name)
                setShowModelName(false)
                assertVersion(history, 1)
                assertRoleName()
                assertNoModelIdentity()
                assertVersionSwitch(history, 0)
                assertRoleName()
                assertNoModelIdentity()
                assertVersionSwitch(history, 1)
                assertNoModelIdentity()

                try {
                    send(QUESTION)
                    compose.waitUntil(TIMEOUT) {
                        chat.id in manager.activeGenerations.value &&
                            compose.onNode(hasText(LIVE_PREFIX, substring = true)).isDisplayed()
                    }
                    assertChatText(LIVE_PREFIX, substring = true)
                    assertRoleName()
                    assertNoModelIdentity()
                    assertEquals(1, server.requests.size)
                } finally {
                    finishStream.countDown()
                }
                val answer = LIVE_PREFIX + LIVE_SUFFIX
                waitForSuccess(server, 1, answer)
                assertChatText(answer, substring = true)
                assertRequest(server.requests.single(), streaming = true, history)
                val reply = transcript().single { it.content == answer }
                val receipt = requireNotNull(reply.reasoningReceiptJson?.let(::decodeReplyReasoningReceipt))
                assertEquals(live.id, receipt.request.modelId)
                assertEquals(live.providerId, receipt.request.providerId)
                val source = when (receipt.selection.source) {
                    ReasoningSource.GLOBAL -> R.string.thinking_source_global
                    ReasoningSource.CONVERSATION -> R.string.thinking_source_conversation
                    ReasoningSource.ASSISTANT -> R.string.thinking_source_assistant
                    ReasoningSource.DEFAULT -> R.string.thinking_source_default
                }
                val receiptDetail = string(
                    R.string.chat_reasoning_receipt_detail,
                    receipt.request.reasoningParameters.values.distinct().joinToString(" / ")
                        .ifBlank { string(R.string.thinking_value_not_sent) },
                    string(reasoningLevelLabelRes(receipt.selection.requested)),
                    string(source),
                )
                assertChatText(receiptDetail, substring = true)
                assertNoModelIdentity()
                captureFeedback81Screenshot(context, "model-hidden")

                setShowModelName(true)
                assertChatText(answer, substring = true)
                assertVisible(hasText(live.id, substring = true) or hasText(live.name, substring = true))
                captureFeedback81Screenshot(context, "model-visible")
                assertChatText(receiptDetail, substring = true)
                assertVersion(history, 1)
                assertChatText(secondModel.name)
                assertVersionSwitch(history, 0)
                assertChatText(firstModel.name)
                assertRoleName()
                assertVersionSwitch(history, 1)
                assertChatText(secondModel.name)
                assertEquals(reply.id, transcript().single { it.content == answer }.id)
                assertEquals(1, server.requests.size)
            }
        }
    }

    private fun withChat(server: Feedback81LoopbackModel, streaming: Boolean, wallpaper: Boolean = true, test: (History) -> Unit) {
        val assistants = koin.get<AssistantRepository>()
        val assistant = AssistantEntity(
            id = UUID.randomUUID().toString(),
            name = ROLE_NAME,
            providerId = providerId,
            modelId = live.id,
            toolModelId = live.id,
            memoryEnabled = false,
            enablePinnedInjection = false,
            enableRecentChatsReference = false,
        )
        val previousSession = runBlocking { settings.getViewedSessionId() }
        val previousPreferences = runBlocking { settings.getChatPreferences() }
        val previousRag = runBlocking { settings.getRagConfig() }
        val background = if (wallpaper) syntheticBackground() else null
        val backgroundTarget = ChatBackgroundTarget.Conversation(chat.id)
        val mounted = mutableStateOf(false)
        try {
            val history = runBlocking {
                settings.upsertProvider(
                    ProviderConfig(
                        id = providerId,
                        displayName = "Offline paper fixture",
                        type = ProviderType.OPENAI,
                        baseUrl = server.baseUrl,
                        apiKey = "fixture",
                        models = models,
                    ),
                )
                settings.saveRagConfig(previousRag.copy(enabled = false))
                settings.updateChatPreferences {
                    it.copy(
                        streamResponse = streaming, showModelName = true, showReasoningReceipt = true,
                        showAssistantName = true, showTimestamp = false, forceReasoning = false,
                        autoScrollToBottom = true, carryOverEnabled = false, fastReplyMode = true,
                    )
                }
                assistants.upsert(assistant)
                val now = System.currentTimeMillis()
                listOf(chat, otherChat).forEach { fixture ->
                    database.sessionDao().insert(
                        SessionEntity(fixture.id, fixture.title, now, now, assistantId = assistant.id, ignoreMemory = true),
                    )
                    settings.saveSessionProviderOverride(fixture.id, providerId)
                    settings.saveSessionModelOverride(fixture.id, live.id)
                }
                if (background != null) {
                    check(
                        settings.updateChatBackground(
                            ChatBackgroundSelection(backgroundTarget, null, ProcessWriteGate.generation),
                            background,
                        ) is ChatBackgroundUpdate.Applied,
                    )
                }
                sessions.appendMessage(otherChat.id, UIMessage(role = MessageRole.USER, content = OTHER_TEXT))
                seedHistory()
            }
            viewModel = compose.runOnIdle { koin.get<ChatViewModel>() }
            compose.setContent {
                MuseTheme {
                    if (mounted.value) {
                        if (settingsOpen.value) {
                            ChatSettingsPage(onBack = { settingsOpen.value = false })
                        } else {
                            Box(Modifier.safeDrawingPadding()) {
                                ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel)
                            }
                        }
                        MuseToastHost()
                        LaunchedEffect(viewModel) {
                            viewModel.state.collect { state ->
                                if (state.currentSessionId == chat.id) {
                                    state.errors.map { it.message }.filter(::isSaveFailure).forEach(saveFailures::add)
                                }
                            }
                        }
                        LaunchedEffect(Unit) {
                            MuseToast.message.collect { toast ->
                                if (viewModel.snapshot.currentSessionId == chat.id && toast != null && isSaveFailure(toast.text)) {
                                    saveFailures.add(toast.text)
                                }
                            }
                        }
                    }
                }
            }
            compose.runOnIdle { mounted.value = true }
            openFromChatPicker(chat)
            compose.waitUntil(TIMEOUT) {
                val prefs = viewModel.snapshot.chatPreferences
                prefs.streamResponse == streaming && prefs.showModelName && prefs.showReasoningReceipt &&
                    prefs.showAssistantName && !prefs.showTimestamp
            }
            test(history)
        } finally {
            compose.runOnIdle { mounted.value = false }
            runBlocking {
                listOf(chat, otherChat).forEach { fixture ->
                    manager.stopAndAwait(fixture.id)
                    sessions.deleteSession(fixture.id)
                    settings.saveSessionModelOverride(fixture.id, null)
                    settings.saveSessionProviderOverride(fixture.id, null)
                }
                if (background != null) {
                    settings.updateChatBackground(ChatBackgroundSelection(backgroundTarget, background, ProcessWriteGate.generation), null)
                }
                settings.saveViewedSessionId(previousSession)
                settings.updateChatPreferences { previousPreferences }
                settings.saveRagConfig(previousRag)
                settings.deleteProvider(providerId)
                assistants.delete(assistant.id)
            }
        }
    }

    private suspend fun seedHistory(): History {
        val question = UIMessage(role = MessageRole.USER, content = "Which paper was in the first sample?")
        val first = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "The first sample used plain paper.",
            createdAt = question.createdAt + 1,
            parentGroupId = question.id.toString(),
            variantCount = 2,
            modelId = firstModel.id,
        )
        val groupId = first.id.toString()
        val replies = listOf(
            first.copy(variantGroupId = groupId),
            first.copy(
                id = kotlin.uuid.Uuid.random(),
                content = "The first sample used recycled paper.",
                createdAt = question.createdAt + 2,
                variantGroupId = groupId,
                variantIndex = 1,
                modelId = secondModel.id,
            ),
        )
        (listOf(question) + replies).forEach { sessions.appendMessage(chat.id, it) }
        return History(question, replies)
    }

    private fun openFromChatPicker(fixture: FixtureChat) {
        val picker = compose.onNode(pickerMatcher())
        compose.waitUntil(TIMEOUT) { picker.isDisplayed() && viewModel.snapshot.sessions.any { it.id == fixture.id } }
        picker.performClick()
        val row = compose.onNode(hasText(fixture.title) and hasAnyAncestor(isDialog()))
        compose.waitUntil(TIMEOUT) { row.isDisplayed() }
        row.performClick()
        compose.waitUntil(TIMEOUT) {
            val state = viewModel.snapshot
            !state.isSwitchingSession && !state.isAgentMode && state.currentSessionId == fixture.id &&
                state.activeProviderId == providerId && state.selectedModelId == live.id &&
                state.providers.any { it.id == providerId && it.models.any { model -> model.id == live.id } } &&
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun pickerMatcher(): SemanticsMatcher {
        val label = string(R.string.chat_switch_session_title)
        return SemanticsMatcher("conversation picker action") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == label
        }
    }

    private fun setShowModelName(enabled: Boolean) {
        compose.runOnIdle { settingsOpen.value = true }
        val matcher = hasText(string(R.string.settings_chat_show_model))
        val toggle = compose.onNode(matcher)
        if (!toggle.isDisplayed()) compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        if (enabled) toggle.assertIsOff() else toggle.assertIsOn()
        toggle.assertIsDisplayed().performClick()
        compose.waitUntil(TIMEOUT) {
            viewModel.snapshot.chatPreferences.showModelName == enabled &&
                runBlocking { settings.getChatPreferences().showModelName } == enabled
        }
        if (enabled) toggle.assertIsOn() else toggle.assertIsOff()
        compose.onNodeWithContentDescription(string(R.string.action_back)).assertIsDisplayed().performClick()
        compose.waitUntil(TIMEOUT) { compose.onNode(pickerMatcher()).isDisplayed() }
    }

    private fun send(question: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(question)
        compose.onNodeWithContentDescription(string(R.string.action_send)).assertIsDisplayed().performClick()
    }

    private fun waitForProviderFailure(
        server: Feedback81LoopbackModel,
        expectedRequests: Int,
        previousErrorId: String? = null,
    ): ChatError {
        waitForTurn(server, expectedRequests) {
            viewModel.snapshot.errors.any { it.id != previousErrorId && it.retryTarget != null }
        }
        val error = viewModel.snapshot.errors.single { it.id != previousErrorId && it.retryTarget != null }
        assertTrue(error.isRecoverable)
        compose.waitUntil(TIMEOUT) { errorRetry(error).isDisplayed() }
        return error
    }

    private fun waitForSuccess(server: Feedback81LoopbackModel, expectedRequests: Int, text: String) {
        waitForTurn(server, expectedRequests) { transcript().any { it.role == MessageRole.ASSISTANT && it.content == text } }
        compose.onNode(hasText(string(R.string.common_retry))).assertDoesNotExist()
    }

    private fun waitForTurn(server: Feedback81LoopbackModel, expectedRequests: Int, finished: () -> Boolean) {
        try {
            compose.waitUntil(TIMEOUT) {
                saveFailures.isNotEmpty() || viewModel.snapshot.errors.any { isSaveFailure(it.message) } ||
                    (
                        server.requests.size >= expectedRequests && chat.id !in manager.activeGenerations.value &&
                            !viewModel.snapshot.isStreaming &&
                            chat.id !in runBlocking { viewModel.busyOutboxSessions.first() } && finished()
                        )
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError(
                "Expected $expectedRequests model requests and a settled turn. Got ${server.requests.size}, " +
                    "phase=${viewModel.snapshot.streamState.phase}, errors=${viewModel.snapshot.errors.map { it.type }}",
                timeout,
            )
        }
        assertNoSaveFailure()
        assertEquals(expectedRequests, server.requests.size)
    }

    private fun errorRetry(error: ChatError) = compose.onNode(
        hasText(string(R.string.common_retry)) and
            hasAnyAncestor(hasContentDescription(string(R.string.chat_error_cd, error.message))),
    )

    private fun assertNoSaveFailure() {
        assertTrue("Save failure reached the error bar or toast: $saveFailures", saveFailures.isEmpty())
        assertFalse(viewModel.snapshot.errors.any { isSaveFailure(it.message) })
        saveFailureText.forEach { compose.onNode(hasText(it, substring = true)).assertDoesNotExist() }
    }

    private fun isSaveFailure(message: String) = saveFailureText.any { message.contains(it, ignoreCase = true) }

    private fun assertVersion(history: History, index: Int) {
        val reply = history.replies[index]
        compose.waitUntil(TIMEOUT) { viewModel.conversationTree.value.displayMessages.any { it.id == reply.id } }
        assertChatText(reply.content, substring = true)
        assertChatText("${index + 1}/2")
    }

    private fun assertVersionSwitch(history: History, index: Int) {
        val direction = if (index == 0) R.string.branch_previous else R.string.branch_next
        assertChatText(if (index == 0) "2/2" else "1/2")
        compose.onNodeWithContentDescription(string(direction)).assertIsDisplayed().performClick()
        assertVersion(history, index)
    }

    private fun assertRoleName() {
        val labels = compose.onAllNodes(hasText(ROLE_NAME) and !hasAnyAncestor(pickerMatcher()))
        assertTrue("The role name should remain visible", labels.fetchSemanticsNodes().indices.any { labels[it].isDisplayed() })
    }

    private fun assertNoModelIdentity() {
        models.flatMap { listOf(it.id, it.name) }.forEach { identifier ->
            val match = hasText(identifier, substring = true) or hasContentDescription(identifier, substring = true)
            compose.onNode(match, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    private fun assertCustomBackground() {
        val image = compose.onNodeWithContentDescription(string(R.string.chat_background_cd), useUnmergedTree = true)
        compose.waitUntil(TIMEOUT) { image.isDisplayed() }
        image.assertIsDisplayed()
    }

    private fun assertChatText(text: String, substring: Boolean = false) = assertVisible(hasText(text, substring = substring))

    private fun assertVisible(matcher: SemanticsMatcher) {
        val node = compose.onNode(matcher)
        if (!node.isDisplayed()) compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        node.assertIsDisplayed()
    }

    private fun assertRequest(request: JsonObject, streaming: Boolean, history: History) {
        assertEquals(live.id, request.getValue("model").jsonPrimitive.content)
        assertEquals(streaming, request["stream"]?.jsonPrimitive?.booleanOrNull ?: false)
        val messages = request.getValue("messages").jsonArray.map { it.jsonObject }
        val users = messages.filter { it.getValue("role").jsonPrimitive.content == "user" }.map(::messageText)
        val replies = messages.filter { it.getValue("role").jsonPrimitive.content == "assistant" }.map(::messageText)
        assertEquals(QUESTION, users.last())
        assertEquals(1, users.count { it == QUESTION })
        assertTrue(users.contains(history.question.content))
        assertTrue(replies.contains(history.replies.last().content))
        assertFalse(replies.contains(history.replies.first().content))
    }

    private fun messageText(message: JsonObject): String = when (val content = message["content"]) {
        is JsonPrimitive -> content.content
        is JsonArray -> content.map { it.jsonObject }.mapNotNull { it["text"]?.jsonPrimitive?.content }.joinToString("")
        else -> error("Expected a text message in the fixture request")
    }

    private fun assertRecoveredTurn(history: History, question: UIMessage) {
        val stored = transcript()
        assertEquals(listOf(history.question.id, question.id), stored.filter { it.role == MessageRole.USER }.map { it.id })
        val replies = stored.filter { it.role == MessageRole.ASSISTANT }
        val recovered = replies.single { it.parentGroupId == question.id.toString() }
        assertEquals(ANSWER, recovered.content)
        assertEquals(0, recovered.variantIndex)
        assertEquals(1, recovered.variantCount)
        val expectedReplies = (history.replies.map { it.id } + recovered.id).toSet()
        assertEquals(expectedReplies, replies.map { it.id }.toSet())
        val treeReplies = viewModel.conversationTree.value.allFlatMessages.filter { it.role == MessageRole.ASSISTANT }
        assertEquals(expectedReplies, treeReplies.map { it.id }.toSet())
        assertEquals(expectedReplies.size, treeReplies.size)
        assertTrue(treeReplies.none { it.content.isBlank() })
        assertTrue(runBlocking { sessions.getPendingOutbox(chat.id) }.isEmpty())
    }

    private fun assertOriginalQuestion(saved: MessageEntity) {
        val current = transcript().single { it.role == MessageRole.USER && it.content == QUESTION }
        assertEquals(saved, savedQuestion(current))
        compose.onNode(hasSetTextAction() and hasText(QUESTION)).assertDoesNotExist()
    }

    private fun savedQuestion(question: UIMessage): MessageEntity = runBlocking {
        requireNotNull(database.messageDao().getById(chat.id, question.id.toString())).also { row ->
            assertNull(row.deletedAt)
        }
    }

    private fun persistedReplyIds() = transcript().filter { it.role == MessageRole.ASSISTANT }.map { it.id }.toSet()
    private fun transcript() = runBlocking { sessions.getRecentMessages(chat.id, 20) }
    private fun string(id: Int, vararg args: String) = context.getString(id, *args)

    private fun syntheticBackground(): String {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.rgb(27, 42, 59))
            val bytes = ByteArrayOutputStream().use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                stream.toByteArray()
            }
            "data:image/png;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}"
        } finally {
            bitmap.recycle()
        }
    }

    private data class FixtureChat(val title: String, val id: String = UUID.randomUUID().toString())
    private data class History(val question: UIMessage, val replies: List<UIMessage>)

    private companion object {
        const val TIMEOUT = 20_000L
        const val ROLE_NAME = "Paper Archivist"
        const val OTHER_TEXT = "This separate conversation contains a sample note."
        const val QUESTION = "Which paper is in the next sample?"
        const val ANSWER = "The next sample uses textured paper."
        const val LIVE_PREFIX = "The next paper sample"
        const val LIVE_SUFFIX = " is ready to inspect."
    }
}

internal fun captureFeedback81Screenshot(context: Context, name: String) {
    if (InstrumentationRegistry.getArguments().getString("feedback81Evidence") != "yes") return
    val screenshot = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    try {
        java.io.File(context.cacheDir, "feedback81-$name.png").outputStream().use { stream ->
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
    } finally {
        screenshot.recycle()
    }
}
