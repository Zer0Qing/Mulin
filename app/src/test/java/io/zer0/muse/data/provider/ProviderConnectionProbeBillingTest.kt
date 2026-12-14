package io.zer0.muse.data.provider

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.Provider
import io.zer0.ai.core.ProviderConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderConnectionProbeBillingTest {

    private class FakeProvider : Provider {
        var listModelsCalls = 0
        var completeTextCalls = 0

        override val id: String = "p1"
        override val displayName: String = "Fake"

        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = emptyFlow()

        override suspend fun listModels(config: ProviderConfig): List<Model> {
            listModelsCalls += 1
            return listOf(Model(id = "m1", providerId = "p1"))
        }

        override suspend fun completeText(request: ChatRequest): ChatCompletion {
            completeTextCalls += 1
            throw UnsupportedOperationException("not implemented in fake")
        }
    }

    @Test
    fun disabledAndHiddenTargetsNeverReachDiagnostics() = runBlocking {
        val fake = FakeProvider()
        val probe = ProviderConnectionProbe { fake }
        val target = config.models.single()
        val disabled = config.copy(enabled = false)
        assertTrue(probe.checkLight(disabled) is ProviderProbeResult.Failed)
        assertTrue(probe.checkModel(disabled, target) is ProviderProbeResult.Failed)
        assertTrue(probe.checkModel(config.copy(hiddenModelIds = setOf(target.id)), target) is ProviderProbeResult.Failed)
        assertEquals(0, fake.completeTextCalls)
        assertEquals(0, fake.listModelsCalls)
    }

    private val config = ProviderConfig(
        id = "p1",
        displayName = "Fake",
        models = listOf(Model(id = "m1", providerId = "p1")),
    )

    @Test
    fun `light check reads the model list without sending a chat message`() = runBlocking {
        val fake = FakeProvider()
        val probe = ProviderConnectionProbe { fake }

        val result = probe.checkLight(config)

        assertTrue(result is ProviderProbeResult.Listed)
        assertEquals(1, (result as ProviderProbeResult.Listed).count)
        assertEquals(1, fake.listModelsCalls)
        assertEquals("轻量检查不能触发 completeText/healthCheck", 0, fake.completeTextCalls)
    }

    @Test
    fun `deep check still exercises the chat path for the explicit test button`() = runBlocking {
        val fake = FakeProvider()
        val probe = ProviderConnectionProbe { fake }

        val result = probe.checkModel(config, config.models.first())

        assertTrue(result is ProviderProbeResult.Failed)
        assertEquals("显式“发消息测试”应真实调用 chat", 1, fake.completeTextCalls)
        assertEquals(0, fake.listModelsCalls)
    }
}
