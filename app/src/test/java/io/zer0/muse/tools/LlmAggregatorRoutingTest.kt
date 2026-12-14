package io.zer0.muse.tools

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.TeamReviewSettings
import io.zer0.muse.data.resolveTeamReviewSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LlmAggregatorRoutingTest {
    private val first = provider("first")
    private val second = provider("second")
    private val candidates = listOf(AgentResultAggregator.Candidate(source = "Assistant", content = "A reply"))
    private val replies = listOf(TeamReplyExcerpt("one", "A", "one"), TeamReplyExcerpt("two", "B", "two"))

    @Test
    fun automaticReviewSendsDuplicateModelIdOnlyToTheExplicitProvider() = runTest {
        val chat = mockk<ChatService>()
        val aggregator = aggregator(chat, MutableStateFlow(resolve(listOf(first, second), second.id)))
        coEvery {
            chat.completeText(
                messages = any(),
                model = second.models.single(),
                temperature = 0.3f,
                maxTokens = 2000,
                providerConfig = second,
                reasoningLevel = ReasoningLevel.OFF,
                mode = ChatRequestMode.UTILITY,
                utilityPurpose = io.zer0.ai.core.UtilityPurpose.TOOL,
            )
        } returns ChatCompletion("reviewed")

        assertEquals("reviewed", aggregator.review(candidates, "Task"))
        coVerify(exactly = 1) {
            chat.completeText(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), utilityPurpose = io.zer0.ai.core.UtilityPurpose.TOOL)
        }
    }

    @Test
    fun legacySelectionMustIdentifyOneEnabledProvider() {
        assertEquals(ModelReference(second.id, "shared"), resolve(listOf(second)).target?.reference)
        assertNull(resolve(listOf(first, second)).target)
        assertNull(resolve(listOf(first.copy(enabled = false), second)).target)
        assertNull(resolve(listOf(second.copy(enabled = false)), second.id).target)
        assertNull(resolve(listOf(first), second.id).target)
    }

    @Test
    fun imageOutputModelCannotReviewAndCannotAppearInPicker() {
        val image = first.copy(models = listOf(first.models.single().copy(outputModalities = setOf("image"))))
        val review = resolve(listOf(image, second), image.id)
        assertEquals(listOf(second.id), review.choices.map { it.id })
        assertNull(review.target)
        assertNull(review.mainModel)
    }

    @Test
    fun changedEndpointOrProviderAndDisabledReviewNeverSendTheDisplayedReplies() = runTest {
        val settings = MutableStateFlow(resolve(listOf(first, second), first.id))
        val displayed = requireNotNull(settings.value.target)
        val chat = mockk<ChatService>()
        val aggregator = aggregator(chat, settings)

        settings.value = resolve(listOf(first.copy(baseUrl = "https://new.example.invalid/v1"), second), first.id)
        assertNull(aggregator.compareTeamReplies(replies, "Task", displayed))
        settings.value = resolve(listOf(first, second), second.id)
        assertNull(aggregator.compareTeamReplies(replies, "Task", displayed))
        settings.value = resolve(listOf(first, second), first.id).copy(enabled = false)
        assertNull(aggregator.compareTeamReplies(replies, "Task", displayed))
        coVerify(exactly = 0) {
            chat.completeText(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), utilityPurpose = io.zer0.ai.core.UtilityPurpose.TOOL)
        }
    }

    private fun provider(id: String) = ProviderConfig(
        id = id,
        displayName = id,
        baseUrl = "https://$id.example.invalid/v1",
        models = listOf(Model(id = "shared", providerId = id)),
    )

    private fun resolve(providers: List<ProviderConfig>, provider: String? = null) =
        resolveTeamReviewSettings(providers, first.id, null, provider, "shared", enabled = true)

    private fun aggregator(chat: ChatService, routing: MutableStateFlow<TeamReviewSettings>): LlmAggregator {
        val repository = mockk<SettingsRepository>()
        every { repository.teamReviewSettingsFlow } returns routing
        return LlmAggregator(chat, repository)
    }
}
