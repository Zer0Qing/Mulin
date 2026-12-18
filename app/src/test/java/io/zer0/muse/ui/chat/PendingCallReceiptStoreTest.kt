package io.zer0.muse.ui.chat

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.CallOutput
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallReceiptStatus
import io.zer0.ai.core.CallSpeaker
import io.zer0.ai.core.CallTranscriptTurn
import io.zer0.common.AppJson
import io.zer0.muse.data.session.cardSourceKey
import io.zer0.muse.data.session.toCardContent
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class PendingCallReceiptStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val origin = VoiceConversationOrigin("chat", "owner", 7L)

    @Test
    fun interruptedCallKeepsItsReceiptAfterProcessRestart() {
        val receipt = sample()
        val first = PendingCallReceiptStore(context)
        assertTrue(first.remember(origin, receipt))
        assertTrue(first.remember(origin, receipt))

        // 模拟进程重启：新实例只从磁盘读，旧写入代次不再有效。
        val restarted = PendingCallReceiptStore(context)
        assertEquals(listOf(receipt), restarted.load().map { it.receipt })
        val restored = restarted.loadFor("chat", generation = 42L)
        assertEquals(1, restored.size)
        assertEquals(receipt, restored.single().receipt)
        assertEquals(42L, restored.single().origin.restoreGeneration)
        assertEquals("owner", restored.single().origin.assistantId)
        assertTrue(restarted.loadFor("other", generation = 42L).isEmpty())
    }

    @Test
    fun failedWriteStaysPendingAndSuccessClearsIt() = runTest {
        val store = PendingCallReceiptStore(context)
        val queue = CallReceiptRetries(store)
        val receipt = sample()
        val item = PendingCallReceipt(origin, receipt)
        assertFalse(queue.save(item) { false })
        assertEquals(listOf(receipt), store.load().map { it.receipt })
        assertEquals(listOf(item), queue.pending.value)

        // 重开后待重试列表从磁盘补回，代次换成当前代次。
        val reopened = CallReceiptRetries(PendingCallReceiptStore(context))
        val restored = reopened.restorePending("chat", generation = 99L)
        assertEquals(listOf(receipt), restored.map { it.receipt })
        assertEquals(99L, restored.single().origin.restoreGeneration)
        assertEquals(1, reopened.pending.value.size)
        // 重复补回不会多一份。
        reopened.restorePending("chat", generation = 99L)
        assertEquals(1, reopened.pending.value.size)

        assertTrue(reopened.save(restored.single()) { true })
        assertTrue(reopened.pending.value.isEmpty())
        assertTrue(PendingCallReceiptStore(context).load().isEmpty())
    }

    @Test
    fun pendingReceiptCarriesItsOwnContentNotTheMessageText() {
        val receipt = sample()
        val record = PendingCallReceiptStore(context).also { it.remember(origin, receipt) }.load().single()
        assertEquals(receipt.callId, record.receipt.callId)
        assertEquals(receipt.outputs, record.receipt.outputs)
        assertEquals(receipt.turns, record.receipt.turns)
        // 只存回执，不存任何原始录音字段。
        val raw = AppJson.encodeToString(PendingCallReceiptRecord.serializer(), record)
        assertFalse(raw.contains("audio", ignoreCase = true))
        assertFalse(raw.contains("pcm", ignoreCase = true))
        assertTrue(raw.contains("Packing"))
    }

    @Test
    fun deletingSessionForgetsOnlyItsPendingReceipts() {
        val store = PendingCallReceiptStore(context)
        val chat = sample()
        val other = sample()
        store.remember(origin, chat)
        store.remember(origin.copy(sessionId = "other"), other)
        assertTrue(store.forgetSession("chat"))
        assertEquals(listOf(other), store.load().map { it.receipt })
        assertTrue(store.remove(other.callId))
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun savedCardUsesSameSourceIdAsInConversationSaveSoNoDuplicate() {
        val receipt = sample()
        val output = receipt.outputs.single()
        val content = output.toCardContent()
        // 会话内直接存卡用 messageId(=callId) 作来源；卡片库路径用 cardSourceKey，两者必须一致。
        val inConversation = io.zer0.muse.ui.artifact.RichCardArtifacts.id(
            receipt.callId.toString(),
            "markdown",
            content,
        )
        val viaLibrary = io.zer0.muse.ui.artifact.RichCardArtifacts.id(
            output.cardSourceKey(receipt),
            "markdown",
            content,
        )
        assertEquals(inConversation, viaLibrary)
    }

    private fun sample() = CallReceipt(
        callId = Uuid.random(),
        startedAt = 2_000,
        endedAt = 67_000,
        status = CallReceiptStatus.INTERRUPTED,
        turns = listOf(CallTranscriptTurn(CallSpeaker.USER, "Make a checklist")),
        outputs = listOf(CallOutput("saved", "Packing", listOf("Passport"))),
    )
}
