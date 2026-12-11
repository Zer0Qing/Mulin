package io.zer0.ai.core

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatServiceProviderGuardTest {
    @Test
    fun `model only routing respects its provider after the active selection changes`() = runTest {
        val bound = ProviderConfig("bound-fixture", "Bound fixture", enabled = false)
        val current = ProviderConfig("active-fixture", "Active fixture")
        val service = ChatService(object : ProviderConfigStore {
            override suspend fun get() = current
            override suspend fun getAllProviders() = listOf(current, bound)
        })
        val error = runCatching {
            service.streamChat(
                messages = listOf(UIMessage(role = MessageRole.USER, content = "Scoped memory input")),
                model = Model("model", providerId = bound.id),
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message?.contains("disabled") == true)
    }

    @Test
    fun `a captured route cannot send after the provider is disabled`() = runTest {
        val provider = ProviderConfig("disabled-fixture", "Fixture")
        val model = Model("model", providerId = provider.id)
        val service = ChatService(object : ProviderConfigStore {
            override suspend fun get() = provider
            override suspend fun getAllProviders() = listOf(provider.copy(enabled = false))
        })

        val error = runCatching {
            service.streamChat(
                messages = listOf(UIMessage(role = MessageRole.USER, content = "private request")),
                model = model,
                providerConfig = provider,
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message?.contains("disabled") == true)
    }
}
