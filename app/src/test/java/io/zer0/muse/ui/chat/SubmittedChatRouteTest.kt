package io.zer0.muse.ui.chat

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.common.AppJson
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubmittedChatRouteTest {
    private fun provider(id: String, model: String) = ProviderConfig(
        id = id,
        displayName = id,
        allowMissingApiKey = true,
        models = listOf(Model(model, providerId = id)),
    )

    @Test
    fun `restarted outbox resolves only the accepted route and settings`() {
        val accepted = provider("accepted", "shared")
        val replacement = provider("replacement", "shared")
        val route = SubmittedChatRoute(
            accepted.id,
            "shared",
            taskRouted = true,
            parameters = SubmittedChatParameters(0.4f, 0.8f, 500, ReasoningLevel.LOW),
        )
        val encoded = AppJson.encodeToString(ChatOutboxPayload(route = route))
        val recovered = requireNotNull(AppJson.decodeFromString<ChatOutboxPayload>(encoded).route)

        assertEquals(route, recovered)
        assertEquals(accepted.id, recovered.resolve(listOf(replacement, accepted))?.second?.id)
        assertNull(recovered.resolve(listOf(replacement)))
        assertNull(recovered.resolve(listOf(replacement, accepted.copy(enabled = false))))
        assertNull(recovered.resolve(listOf(replacement, provider("accepted", "different"))))
    }

    @Test
    fun `legacy attachments payload remains readable`() {
        assertNull(AppJson.decodeFromString<ChatOutboxPayload>("""{"attachments":[]}""").route)
    }
}
