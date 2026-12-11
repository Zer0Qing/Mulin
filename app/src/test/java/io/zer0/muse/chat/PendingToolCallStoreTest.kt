package io.zer0.muse.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.plugin.market.PluginCatalogEntry
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.ui.chat.ChatStateAccessor
import io.zer0.muse.ui.chat.ChatStateStore
import io.zer0.muse.ui.chat.ChatToolApprovalHostBridge
import io.zer0.muse.ui.chat.ChatToolResumeCoordinator
import io.zer0.muse.ui.chat.RecoveredChatTools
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
        val first = PendingToolCallStore.PendingToolCall(chat, "finished", "read_file", "{}", 1)
        val second = first.copy(toolCallId = "in-flight", toolName = "send_message", createdAt = 2)
        PendingToolCallStore.saveAll(listOf(first, second))
        PendingToolCallStore.recordResult(chat, first.toolCallId, "saved receipt")
        val state = ChatStateStore()
        val accessor = mockk<ChatStateAccessor>(relaxed = true)
        val recovered = mutableListOf<RecoveredChatTools>()
        val scope = this
        val bridge = mockk<ChatToolApprovalHostBridge>(relaxed = true) {
            every { stateAccessor } returns accessor
            every { stateStore } returns state
            every { coroutineScope } returns scope
            every { currentSessionIdForApproval() } returns chat
            coEvery { sessionRepository.getSessionById(chat) } returns SessionEntity(chat, "Recovery", 1L, 1L)
            coEvery { sessionRepository.getMessageAsUiMessage(any()) } returns null
            every { launchRecoveredToolReply(any(), chat, capture(recovered)) } returns Unit
        }
        ChatToolResumeCoordinator(bridge).resumePendingToolCalls(chat)
        coroutineContext[Job]?.children?.toList()?.joinAll()

        val report = recovered.single()
        assertEquals(setOf("finished", "in-flight"), report.callIds)
        assertTrue(report.context.contains("saved receipt"))
        assertTrue(report.context.contains("Result unknown"))
        coVerify(exactly = 0) { bridge.recheckApprovalForResume(any(), any()) }
        verify(exactly = 0) { bridge.routeGuard }
        assertEquals(2, PendingToolCallStore.getForChat(chat).size)
        PendingToolCallStore.clearForChat(chat)
    }

    @Test
    fun pluginApprovalRetainsTheOriginalEntryAndCanOnlyBeClaimedOnce() = runTest {
        val session = "plugin-original-chat"
        val other = "plugin-other-chat"
        val call = PendingToolCallStore.PendingToolCall(
            session, "same-provider-call", "plugin_market_install", """{"plugin_id":"demo"}""", 10L,
            PendingToolCallStore.APPROVAL_PENDING, turnId = "original-turn",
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
}
