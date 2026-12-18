package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.routing.ModelCallHealth
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.ui.assistant.ChatModelPickerSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionModelSwitchReceiptTest {
    private val provider = ProviderConfig(
        id = "p1",
        displayName = "P1",
        baseUrl = "https://api.example.test/v1",
        models = listOf(
            Model(id = "old", name = "Old", providerId = "p1"),
            Model(id = "new", name = "New", providerId = "p1"),
        ),
    )
    private val oldRef = ModelReference("p1", "old")
    private val newRef = ModelReference("p1", "new")

    private fun chat(
        providerId: String = "p1",
        modelId: String,
        success: Long? = null,
        failure: Long? = null,
        reason: String? = null,
    ) = ModelCallHealth(
        providerId = providerId,
        modelId = modelId,
        role = ModelCallRole.CHAT.name,
        lastSuccessAt = success,
        lastFailureAt = failure,
        lastErrorKind = reason,
    )

    @Test
    fun `saved pending model does not replace the last actual model`() {
        val receipt = resolveNextSendModelReceipt(newRef, listOf(chat(modelId = "old", success = 100L)))
        assertEquals(newRef, receipt.nextTurn)
        assertEquals(oldRef, receipt.lastActual)
        assertEquals(100L, receipt.lastActualAt)
        assertFalse(receipt.lastActualFailed)
    }

    @Test
    fun `offline failure of the pending model does not let the old model impersonate it`() {
        val receipt = resolveNextSendModelReceipt(
            newRef,
            listOf(
                chat(modelId = "old", success = 100L),
                chat(modelId = "new", failure = 200L, reason = "NETWORK"),
            ),
        )
        assertEquals(newRef, receipt.nextTurn)
        assertEquals(newRef, receipt.lastActual)
        assertTrue(receipt.lastActualFailed)
        assertEquals(200L, receipt.lastActualAt)
    }

    @Test
    fun `successful reply of the pending model becomes the actual model`() {
        val receipt = resolveNextSendModelReceipt(
            newRef,
            listOf(chat(modelId = "old", success = 100L), chat(modelId = "new", success = 300L)),
        )
        assertEquals(newRef, receipt.lastActual)
        assertFalse(receipt.lastActualFailed)
        assertEquals(300L, receipt.lastActualAt)
    }

    @Test
    fun `no chat receipt leaves actual unknown`() {
        val receipt = resolveNextSendModelReceipt(newRef, emptyList())
        assertEquals(newRef, receipt.nextTurn)
        assertNull(receipt.lastActual)
    }

    @Test
    fun `picker labels mark actual model and pending target separately`() {
        val selection = ChatModelPickerSelection(
            globalDefault = null,
            current = newRef,
            hasSessionOverride = true,
            actual = oldRef,
        )
        assertEquals(
            listOf(R.string.audit11_model_current_actual_label),
            selection.labels("p1", "old"),
        )
        assertEquals(
            listOf(R.string.model_switch_chat_override, R.string.audit11_model_pending_label),
            selection.labels("p1", "new"),
        )
    }

    @Test
    fun `last assistant reply resolves its provider without guessing across providers`() {
        val messages = listOf(
            UIMessage(role = MessageRole.USER, content = "hi"),
            UIMessage(role = MessageRole.ASSISTANT, content = "ok", modelId = "old"),
        )
        assertEquals(oldRef, resolveLastAssistantModel(messages, listOf(provider)))
        assertNull(resolveLastAssistantModel(messages, emptyList()))
    }

    @Test
    fun `duplicate model ids across providers are reported unknown instead of first match`() {
        val messages = listOf(UIMessage(role = MessageRole.ASSISTANT, content = "ok", modelId = "old"))
        val another = ProviderConfig(
            id = "p2",
            displayName = "P2",
            baseUrl = "https://api2.example.test/v1",
            models = listOf(Model(id = "old", name = "Old", providerId = "p2")),
        )
        val ambiguous = resolveLastAssistantModelResolution(messages, listOf(provider, another))
        assertTrue(ambiguous is LastAssistantModelResolution.Unknown)
        assertEquals("AMBIGUOUS_PROVIDER", (ambiguous as LastAssistantModelResolution.Unknown).reason)
        assertNull(resolveLastAssistantModel(messages, listOf(provider, another)))
        assertEquals(
            LastAssistantModelResolution.NoReply,
            resolveLastAssistantModelResolution(listOf(UIMessage(role = MessageRole.USER, content = "hi")), listOf(provider)),
        )
    }
}
