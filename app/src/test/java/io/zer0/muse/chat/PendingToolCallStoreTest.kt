package io.zer0.muse.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.plugin.market.PluginCatalogEntry
import io.zer0.muse.data.session.ConversationTurnEntity
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.session.ToolRoundEntity
import io.zer0.muse.ui.chat.ChatStateAccessor
import io.zer0.muse.ui.chat.ChatStateStore
import io.zer0.muse.ui.chat.ChatToolApprovalHostBridge
import io.zer0.muse.ui.chat.ChatToolRecoveryBatch
import io.zer0.muse.ui.chat.ChatToolResumeCoordinator
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.RecoveredChatTools
import io.zer0.muse.ui.chat.RestartRecoveryDecision
import io.zer0.muse.ui.chat.loadChatToolRecovery
import io.zer0.muse.ui.chat.recoveryDecision
import io.zer0.muse.ui.chat.refreshChatToolRecovery
import io.zer0.muse.ui.chat.restartRecoveryTarget
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pending 工具调用的审批阶段必须持久化且可更新。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PendingToolCallStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val cipher = object : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String = "enc_test:${plain.reversed()}"

        override suspend fun decrypt(stored: String): String = stored.removePrefix("enc_test:").reversed()

        override suspend fun decryptOrNull(stored: String): String? =
            if (stored.startsWith("enc_test:")) stored.removePrefix("enc_test:").reversed() else stored
    }

    @Before
    fun setUp() {
        PendingToolCallStore.persistenceCipher = cipher
        PendingToolCallStore.init(context)
    }

    @After
    fun tearDown() {
        PendingToolCallStore.persistenceCipher = io.zer0.muse.data.SecureKeyStore
    }

    @Test
    fun restartingContinuesFromReceiptsWithoutInvokingTheToolsAgain() = runBlocking {
        val chat = "recovery-chat"
        val question = UIMessage(role = MessageRole.USER, content = "Set up a schedule")
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Saved.",
            reasoningReceiptJson = MessageMarkers.markRestartInterrupted(
                null, true, "in-flight", "test-space", "default", question.id.toString(), "selected-generation",
            ),
            parentGroupId = question.id.toString(),
        )
        val first = PendingToolCallStore.PendingToolCall(
            chat, "finished", "scheduled_task_create", "{}", 1,
            turnId = "selected-turn", generationId = "selected-generation",
            assistantMessageId = reply.id.toString(), questionMessageId = question.id.toString(),
        )
        val second = first.copy(toolCallId = "in-flight", createdAt = 2)
        val stale = first.copy(
            toolCallId = "earlier",
            turnId = "earlier-turn",
            generationId = "earlier-generation",
            assistantMessageId = UIMessage(role = MessageRole.ASSISTANT, content = "").id.toString(),
        )
        PendingToolCallStore.saveAll(listOf(first, second, stale))
        PendingToolCallStore.recordResult(chat, first.toolCallId, "saved receipt")
        PendingToolCallStore.recordResult(chat, stale.toolCallId, "older branch receipt")
        val state = ChatStateStore()
        state.messages.value = listOf(question, reply)
        val accessor = mockk<ChatStateAccessor>(relaxed = true)
        val recovered = mutableListOf<RecoveredChatTools>()
        val scope = this
        val bridge = mockk<ChatToolApprovalHostBridge>(relaxed = true) {
            every { stateAccessor } returns accessor
            every { stateStore } returns state
            every { coroutineScope } returns scope
            every { currentSessionIdForApproval() } returns chat
            coEvery { sessionRepository.getSessionById(chat) } returns SessionEntity(chat, "Recovery", 1L, 1L)
            coEvery { sessionRepository.getMessageAsUiMessage(chat, reply.id.toString()) } returns reply
            every { launchRecoveredToolReply(any(), chat, capture(recovered)) } returns true
        }
        val coordinator = ChatToolResumeCoordinator(bridge)
        val target = requireNotNull(io.zer0.muse.ui.chat.restartRecoveryTarget(state.messages.value))
        coordinator.resume(chat, target, { true }, { true }, { true }, {})
        coroutineContext[Job]?.children?.toList()?.joinAll()
        assertTrue(recovered.isEmpty())
        PendingToolCallStore.recordResult(chat, second.toolCallId, "verified result")
        coordinator.resume(chat, target, { true }, { true }, { true }, {})
        coroutineContext[Job]?.children?.toList()?.joinAll()

        val report = recovered.single()
        assertEquals(first.recoveryKey, report.key)
        assertTrue(report.context.contains("saved receipt"))
        assertTrue(report.context.contains("verified result"))
        assertFalse(report.context.contains("older branch receipt"))
        coVerify(exactly = 0) { bridge.recheckApprovalForResume(any(), any()) }
        verify(exactly = 0) { bridge.routeGuard }
        assertEquals(3, PendingToolCallStore.getForChat(chat).size)
        PendingToolCallStore.clearForChat(chat)
    }

    @Test
    fun restartingRejectsTheOnlyOldResultOrInstallForTheSameQuestionAndReply() = runBlocking {
        val chat = "stale-recovery-chat"
        val question = UIMessage(role = MessageRole.USER, content = "Synthetic request")
        val questionId = question.id.toString()
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Saved body", parentGroupId = questionId)
        val old = PendingToolCallStore.PendingToolCall(
            chat, "previous", "read_file", "{}", 1, executionState = PendingToolCallStore.COMPLETED,
            turnId = "old-turn", generationId = "old-generation", result = "previous result",
            assistantMessageId = reply.id.toString(), questionMessageId = questionId,
        )
        val oldInstall = old.copy(
            toolName = "plugin_market_install", executionState = PendingToolCallStore.APPROVAL_PENDING, result = null,
            pluginEntry = PluginCatalogEntry(id = "fixture", version = "1", artifactSha256 = "fixture"),
        )
        val state = ChatStateStore()
        val scope = this
        val bridge = mockk<ChatToolApprovalHostBridge>(relaxed = true) {
            every { stateStore } returns state
            every { coroutineScope } returns scope
        }
        val coordinator = ChatToolResumeCoordinator(bridge)
        try {
            for ((generation, calls) in listOf(
                "current" to listOf(old),
                "current" to listOf(oldInstall),
                null to listOf(old),
                "current" to listOf(old.copy(generationId = null)),
                "old-generation" to listOf(old, old.copy(toolCallId = "duplicate", turnId = "other-turn")),
                "current" to listOf(old.copy(result = null, executionState = PendingToolCallStore.EXECUTING,
                    assistantMessageId = "other-reply")),
                "current" to listOf(old, old.copy(toolCallId = "current", turnId = "current-turn", generationId = "current")),
                "current" to listOf(old.copy(generationId = "current", assistantMessageId = "other-reply")),
                "current" to listOf(old.copy(generationId = "current", questionMessageId = "other-question")),
            )) {
                val restored = reply.copy(reasoningReceiptJson = MessageMarkers.markRestartInterrupted(
                    null, false, spaceId = "test-space", assistantId = "default", questionId = questionId, generationId = generation,
                ))
                coEvery { bridge.sessionRepository.getMessageAsUiMessage(chat, reply.id.toString()) } returns restored
                PendingToolCallStore.saveAll(calls)
                state.messages.value = listOf(question, restored)
                val target = requireNotNull(io.zer0.muse.ui.chat.restartRecoveryTarget(state.messages.value))
                coordinator.resume(chat, target, { true }, { true }, { true }, {})
                coroutineContext[Job]?.children?.toList()?.joinAll()
                assertEquals(calls, PendingToolCallStore.getForChat(chat))
                assertEquals("Saved body", state.messages.value.last().content)
                PendingToolCallStore.clearForChat(chat)
            }
            coVerify(exactly = 0) { bridge.recheckApprovalForResume(any(), any()) }
            verify(exactly = 0) { bridge.launchRecoveredToolReply(any(), any(), any()) }
            verify(exactly = 0) { bridge.routeGuard }
        } finally {
            PendingToolCallStore.clearForChat(chat)
        }
    }

    @Test
    fun restartingWithAMissingOrDifferentGenerationNeverLaunchesAReply() = runBlocking {
        val chat = "unmatched-generation-recovery"
        val question = UIMessage(role = MessageRole.USER, content = "Synthetic request")
        val questionId = question.id.toString()
        val state = ChatStateStore()
        val accessor = mockk<ChatStateAccessor> {
            every { snapshot } answers { state.state.value }
            every { update(any()) } answers {
                state.state.value = firstArg<(ChatUiState) -> ChatUiState>()(state.state.value)
            }
        }
        val repository = mockk<SessionRepository>()
        val scope = this
        val bridge = mockk<ChatToolApprovalHostBridge>(relaxUnitFun = true) {
            every { appContext } returns context
            every { stateAccessor } returns accessor
            every { stateStore } returns state
            every { coroutineScope } returns scope
            every { sessionRepository } returns repository
        }
        val coordinator = ChatToolResumeCoordinator(bridge)
        try {
            for ((replyGeneration, receiptGeneration) in listOf(
                null to "generation",
                "generation" to null,
                "generation" to "previous-generation",
            )) {
                val reply = UIMessage(
                    role = MessageRole.ASSISTANT,
                    content = "Saved body",
                    parentGroupId = questionId,
                    reasoningReceiptJson = MessageMarkers.markRestartInterrupted(
                        null, true, "tool", "test-space", "default", questionId, replyGeneration,
                    ),
                )
                val receipt = PendingToolCallStore.PendingToolCall(
                    chat, "tool", "fixture_tool", "{}", 1L, executionState = PendingToolCallStore.COMPLETED,
                    generationId = receiptGeneration, result = "Saved result",
                    assistantMessageId = reply.id.toString(), questionMessageId = questionId,
                )
                coEvery { repository.getMessageAsUiMessage(chat, reply.id.toString()) } returns reply
                PendingToolCallStore.saveAll(listOf(receipt))
                state.state.value = ChatUiState()
                state.messages.value = listOf(question, reply)
                val target = requireNotNull(restartRecoveryTarget(state.messages.value))
                coordinator.resume(chat, target, { true }, { true }, { true }) { error("Unexpected reply launch") }
                coroutineContext[Job]?.children?.toList()?.joinAll()

                assertEquals(context.getString(R.string.chat_restart_verify_result), state.state.value.toast)
                assertEquals(listOf(question, reply), state.messages.value)
                assertEquals(listOf(receipt), PendingToolCallStore.getForChat(chat))
                PendingToolCallStore.clearForChat(chat)
            }
            verify(exactly = 0) { bridge.launchRecoveredToolReply(any(), any(), any()) }
        } finally {
            PendingToolCallStore.clearForChat(chat)
        }
    }

    @Test
    fun noToolReplyContinuesOnlyWithoutAnUnattributedToolBatch() {
        val question = UIMessage(role = MessageRole.USER, content = "Synthetic request")
        val questionId = question.id.toString()
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Saved body", parentGroupId = questionId)
        val legacy = reply.copy(reasoningReceiptJson = MessageMarkers.markRestartInterrupted(
            null, false, spaceId = "test-space", assistantId = "default", questionId = questionId,
        ))
        val target = requireNotNull(restartRecoveryTarget(listOf(question, legacy)))
        assertEquals(RestartRecoveryDecision.Continue(null), target.recoveryDecision(emptyList()))

        val old = PendingToolCallStore.PendingToolCall(
            "stale-recovery-chat", "previous", "read_file", "{}", 1,
            executionState = PendingToolCallStore.COMPLETED, turnId = "old-turn", generationId = "old-generation",
            result = "previous result", assistantMessageId = reply.id.toString(), questionMessageId = questionId,
        )
        assertEquals(
            RestartRecoveryDecision.VerifyResult,
            target.recoveryDecision(listOf(ChatToolRecoveryBatch(listOf(old), reply.id.toString(), questionId).summary)),
        )
        val otherReply = ChatToolRecoveryBatch(listOf(old.copy(assistantMessageId = "other-reply")), "other-reply", questionId)
        assertEquals(RestartRecoveryDecision.Continue(null), target.recoveryDecision(listOf(otherReply.summary)))
    }

    @Test
    fun pluginApprovalRetainsTheOriginalEntryAndCanOnlyBeClaimedOnce() = runTest {
        val session = "plugin-original-chat"
        val other = "plugin-other-chat"
        val call = PendingToolCallStore.PendingToolCall(
            session,
            "same-provider-call",
            "plugin_market_install",
            """{"plugin_id":"demo"}""",
            10L,
            PendingToolCallStore.APPROVAL_PENDING,
            turnId = "original-turn",
        )
        val entry = PluginCatalogEntry(id = "demo", version = "1", artifactSha256 = "old")
        PendingToolCallStore.saveAll(listOf(call, call.copy(chatId = other)))
        assertTrue(PendingToolCallStore.bindPluginApproval(session, call.toolCallId, entry))
        assertFalse(PendingToolCallStore.bindPluginApproval(session, call.toolCallId, entry.copy(artifactSha256 = "new")))
        PendingToolCallStore.init(context)
        assertEquals(entry, PendingToolCallStore.getForChat(session).single().pluginEntry)
        assertFalse(PendingToolCallStore.claimPluginApproval(other, call.toolCallId))
        assertTrue(PendingToolCallStore.claimPluginApproval(session, call.toolCallId))
        assertFalse(PendingToolCallStore.claimPluginApproval(session, call.toolCallId))

        PendingToolCallStore.recordResult(session, call.toolCallId, "installed")
        assertFalse(PendingToolCallStore.updateState(call.toolCallId, PendingToolCallStore.ABORTED, chatId = session))
        assertEquals("installed", PendingToolCallStore.getForChat(session).single().result)
        PendingToolCallStore.clearTurn(session, "original-turn")
        assertTrue(PendingToolCallStore.getForChat(session).isEmpty())
        assertEquals(call.copy(chatId = other), PendingToolCallStore.getForChat(other).single())
        PendingToolCallStore.clearForChat(other)
    }

    @Test
    fun corruptedPendingFileIsQuarantined() = runTest {
        val pendingFile = java.io.File(context.filesDir, "pending_tool_calls.json")
        pendingFile.writeText("{not-json")

        assertTrue(PendingToolCallStore.getAllPending().isEmpty())
        assertTrue(!pendingFile.exists())
        assertTrue(
            pendingFile.parentFile?.listFiles()?.any {
                it.name.startsWith("pending_tool_calls.json.corrupt-")
            } == true,
        )
    }

    @Test
    fun approvalStateAndGenerationIdentitySurviveRoundTrip() = runTest {
        val pending = PendingToolCallStore.PendingToolCall(
            chatId = "session-approval",
            toolCallId = "call-1",
            toolName = "workspace_delete",
            arguments = "{}",
            createdAt = 1L,
            generationId = "generation-1",
            turnId = "turn-1",
        )
        PendingToolCallStore.clearForChat(pending.chatId)
        PendingToolCallStore.save(pending)

        assertTrue(
            PendingToolCallStore.updateState(
                pending.toolCallId,
                PendingToolCallStore.APPROVAL_PENDING,
            ),
        )
        val stored = PendingToolCallStore.getForChat(pending.chatId).single()
        assertEquals("APPROVAL_PENDING", stored.executionState)
        assertEquals("generation-1", stored.generationId)
        assertEquals("turn-1", stored.turnId)

        assertTrue(
            PendingToolCallStore.updateState(
                pending.toolCallId,
                PendingToolCallStore.ABORTED,
                "user_denied",
            ),
        )
        assertEquals(
            PendingToolCallStore.ABORTED,
            PendingToolCallStore.getForChat(pending.chatId).single().executionState,
        )
        assertEquals(
            "user_denied",
            PendingToolCallStore.getForChat(pending.chatId).single().abortReason,
        )
        PendingToolCallStore.clearForChat(pending.chatId)
    }

    @Test
    fun pendingArgumentsAreEncryptedOnDiskButRemainRecoverable() = runTest {
        val secret = "super-secret-password"
        val pending = PendingToolCallStore.PendingToolCall(
            chatId = "encrypted-session",
            toolCallId = "call-secret",
            toolName = "browser_type",
            arguments = """{"text":"$secret"}""",
            createdAt = 2L,
        )

        PendingToolCallStore.clearForChat(pending.chatId)
        PendingToolCallStore.save(pending)

        val file = java.io.File(context.filesDir, "pending_tool_calls.json")
        assertTrue(file.readText().startsWith("enc_test:"))
        assertTrue(!file.readText().contains(secret))
        assertEquals(pending.arguments, PendingToolCallStore.getForChat(pending.chatId).single().arguments)
        PendingToolCallStore.clearForChat(pending.chatId)
    }

    @Test
    fun receiptCleanupPreservesFailedWritesAndIgnoresLateSuccessAfterSwitch() = runBlocking {
        val chat = "discard-session"
        val call = PendingToolCallStore.PendingToolCall(chat, "failed", "read_file", "{}", 1)
        PendingToolCallStore.save(call)
        val state = ChatStateStore()
        state.state.value = state.state.value.copy(currentSessionId = chat)
        val accessor = mockk<ChatStateAccessor>()
        every { accessor.snapshot } answers { state.state.value }
        every { accessor.update(any()) } answers {
            state.state.value = firstArg<(ChatUiState) -> ChatUiState>()(state.state.value)
        }
        val repository = mockk<SessionRepository>()
        refreshChatToolRecovery(accessor, repository, chat) { true }
        assertEquals(1, state.state.value.pendingToolCallCount)
        assertEquals(call.recoveryKey, state.state.value.streamState.toolRecovery.single().key)
        PendingToolCallStore.persistenceCipher = object : SecureKeyCipher by cipher {
            override suspend fun encrypt(plain: String): String = error("failed write")
        }
        assertTrue(runCatching { PendingToolCallStore.clearRecovery(chat, call.recoveryKey) }.isFailure)
        refreshChatToolRecovery(accessor, repository, chat) { true }
        assertEquals(1, state.state.value.pendingToolCallCount)
        assertEquals(listOf(call), PendingToolCallStore.getForChat(chat))
        var sameGeneration = true
        PendingToolCallStore.persistenceCipher = object : SecureKeyCipher by cipher {
            override suspend fun encrypt(plain: String): String {
                state.state.value = state.state.value.copy(currentSessionId = "other", pendingToolCallCount = 3)
                sameGeneration = false
                return cipher.encrypt(plain)
            }
        }
        PendingToolCallStore.clearRecovery(chat, call.recoveryKey)
        refreshChatToolRecovery(accessor, repository, chat) { sameGeneration }
        assertEquals(3, state.state.value.pendingToolCallCount)
        assertTrue(PendingToolCallStore.getForChat(chat).isEmpty())
        PendingToolCallStore.persistenceCipher = cipher
        PendingToolCallStore.save(call)
        state.state.value = state.state.value.copy(currentSessionId = chat, pendingToolCallCount = 1)
        PendingToolCallStore.persistenceCipher = object : SecureKeyCipher by cipher {
            override suspend fun encrypt(plain: String): String {
                sameGeneration = false
                return cipher.encrypt(plain)
            }
        }
        sameGeneration = true
        PendingToolCallStore.clearRecovery(chat, call.recoveryKey)
        refreshChatToolRecovery(accessor, repository, chat) { sameGeneration }
        assertEquals(1, state.state.value.pendingToolCallCount)
        PendingToolCallStore.persistenceCipher = cipher
        PendingToolCallStore.save(call)
        PendingToolCallStore.clearRecovery(chat, call.recoveryKey)
        refreshChatToolRecovery(accessor, repository, chat) { true }
        assertEquals(0, state.state.value.pendingToolCallCount)
    }

    @Test
    fun duplicateCallsAreRejectedBeforeWritingAndOtherChatsRemainIndependent() = runBlocking {
        val first = PendingToolCallStore.PendingToolCall("a", "shared", "calculator", "{}", 1)
        val second = first.copy(chatId = "b")
        PendingToolCallStore.saveAll(listOf(first, second))
        assertTrue(runCatching { PendingToolCallStore.saveAll(listOf(first, first.copy(toolName = "echo"))) }.isFailure)
        PendingToolCallStore.recordResult("a", "shared", "ok")
        assertEquals("ok", PendingToolCallStore.getForChat("a").single { it.toolCallId == "shared" }.result)
        assertEquals(second, PendingToolCallStore.getForChat("b").single { it.toolCallId == "shared" })
    }

    @Test
    fun savedReceiptCannotBeReplacedByAnotherGenerationOrLateCancellation() = runTest {
        val call = PendingToolCallStore.PendingToolCall("session", "call", "scheduled_task_create", "{}", 5, generationId = "owner")
        PendingToolCallStore.save(call)
        PendingToolCallStore.recordResult(call.chatId, call.toolCallId, "wrong generation", generationId = "other")
        assertEquals(call, PendingToolCallStore.getForChat(call.chatId).single())
        PendingToolCallStore.recordResult(call.chatId, call.toolCallId, "created", generationId = "owner")
        assertFalse(PendingToolCallStore.updateState(call.toolCallId, PendingToolCallStore.ABORTED, chatId = call.chatId))
        assertTrue(runCatching { PendingToolCallStore.saveAll(listOf(call)) }.isFailure)
        assertEquals("created", PendingToolCallStore.getForChat(call.chatId).single().result)
    }

    @Test
    fun recoveredBatchUsesDurableReceiptsAndClearsOnlyAnAlreadyCommittedReply() = runTest {
        val chat = "session"
        val repository = mockk<SessionRepository>()
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Finished")
        val question = UIMessage(role = MessageRole.USER, content = "Set up a schedule")
        val turn = ConversationTurnEntity("turn", chat, question.id.toString(), reply.id.toString(), "FAILED", startedAt = 1, updatedAt = 3)
        val call = PendingToolCallStore.PendingToolCall(chat, "call", "scheduled_task_create", "{}", 2, turnId = turn.turnId)
        val waiting = call.copy(toolCallId = "waiting", executionState = PendingToolCallStore.APPROVAL_PENDING)
        val other = call.copy(chatId = "other")
        PendingToolCallStore.saveAll(listOf(call, waiting, other))
        coEvery { repository.getToolRecoveryTurn(chat, turn.turnId) } returns turn
        coEvery { repository.getToolRecoveryReceipts(turn) } returns listOf(
            ToolRoundEntity("round", turn.turnId, 1, call.toolCallId, call.toolName, "{}", "created", "SUCCESS", 2, 3),
        )
        coEvery { repository.hasCompletedToolRecoveryReply(chat, reply.id.toString(), 2) } returns false
        val pending = loadChatToolRecovery(repository, chat, reconcile = true).single()
        assertEquals(2, pending.summary.recordCount)
        assertEquals(1, pending.summary.savedResults)
        assertEquals(0, pending.summary.unknownResults)
        assertFalse(pending.summary.pendingInstall)
        assertEquals("created", pending.calls.first().result)

        coEvery { repository.hasCompletedToolRecoveryReply(chat, reply.id.toString(), 2) } returns true
        coEvery { repository.getMessageAsUiMessage(chat, reply.id.toString()) } returnsMany listOf(
            reply.copy(content = reply.content + MessageMarkers.truncatedSuffix),
            reply,
        )
        assertEquals(1, loadChatToolRecovery(repository, chat, reconcile = true).size)
        assertTrue(loadChatToolRecovery(repository, chat, reconcile = true).isEmpty())
        assertEquals(other, PendingToolCallStore.getForChat(other.chatId).single())
    }

    @Test
    fun discardingOneReplyLeavesOtherBranchesAndSessions() = runTest {
        val call = PendingToolCallStore.PendingToolCall("session", "call", "scheduled_task_create", "{}", 5, turnId = "first")
        val otherBranch = call.copy(toolCallId = "other-branch", turnId = "second")
        val otherSession = call.copy(chatId = "other-session")
        PendingToolCallStore.saveAll(listOf(call, otherBranch, otherSession))
        PendingToolCallStore.recordResult(call.chatId, call.toolCallId, "created")
        PendingToolCallStore.clearRecovery(call.chatId, call.recoveryKey)
        assertEquals(listOf(otherBranch), PendingToolCallStore.getForChat(call.chatId))
        assertEquals(listOf(otherSession), PendingToolCallStore.getForChat(otherSession.chatId))
    }
}
