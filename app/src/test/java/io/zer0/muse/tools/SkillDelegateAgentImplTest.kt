package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.DelegationCallState
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SkillDelegateAgentImplTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun teamMembersReceiveTheirOwnPersonaAndUserGoalAlongsideTheAssignment() = runBlocking {
        val providerA =
            ProviderConfig(
                "provider-research",
                "Research provider",
                models = listOf(Model("research-v1", providerId = "provider-research")),
            )
        val providerB =
            ProviderConfig("provider-review", "Review provider", models = listOf(Model("review-v1", providerId = "provider-review")))
        val research = AssistantEntity(
            "research",
            "Research",
            personaDefinition = "ROLE-A research and extraction",
            providerId = providerA.id,
            modelId = providerA.models.single().id,
        )
        val review = AssistantEntity(
            "review",
            "Review",
            personaDefinition = "ROLE-B review and validation",
            providerId = providerB.id,
            modelId = providerB.models.single().id,
        )
        val repository = mockk<AssistantRepository>()
        coEvery { repository.getById(research.id) } returns research
        coEvery { repository.getById(review.id) } returns review
        coEvery { repository.getAll() } returns listOf(research, review)
        val captured = mutableListOf<List<UIMessage>>()
        val models = mutableListOf<Model>()
        val providers = mutableListOf<ProviderConfig>()
        val chat = mockk<ChatService>()
        coEvery {
            chat.completeText(
                messages = capture(captured),
                model = capture(models),
                providerConfig = capture(providers),
                temperature = any(),
                maxTokens = any(),
                tools = any(),
                reasoningLevel = any(),
                mode = ChatRequestMode.CHAT,
                beforeDispatch = matchNullable { true },
            )
        } coAnswers {
            arg<(suspend () -> Unit)?>(13)?.invoke()
            ChatCompletion(text = if (captured.size == 1) "A:S17:42" else "B:S17:confirmed")
        }
        val team = AgentTeam(
            memberIds = listOf(research.id, review.id),
            workflow = DelegationContract.TeamWorkflow(
                listOf(
                    DelegationContract.TeamWorkflowNode("research", research.id, taskTemplate = "Extract the facts"),
                    DelegationContract.TeamWorkflowNode(
                        "review",
                        review.id,
                        taskTemplate = "Check the facts",
                        dependsOn = listOf("research"),
                    ),
                ),
            ),
        )
        val config = MultiAgentConfig(enabled = true, teams = listOf(team))
        val settings = mockk<SettingsRepository>()
        every { settings.providersFlow } returns flowOf(listOf(providerA, providerB))
        every { settings.activeProviderIdFlow } returns flowOf(providerA.id)
        every { settings.selectedModelIdFlow } returns flowOf(providerA.models.single().id)
        every { settings.defaultChatBindingFlow } returns flowOf(null)
        every { settings.multiAgentConfigFlow } returns flowOf(config)
        coEvery { settings.getChatPreferences() } returns ChatPreferences()
        val impl = SkillDelegateAgentImpl(
            context = context,
            chatService = chat,
            settings = settings,
            assistantRepository = repository,
            multiAgentConfigProvider = { config },
            llmAggregator = null,
            pauseManager = null,
            delegationChainTracker = null,
            agentDmRepository = null,
            deferredResultStore = null,
            subagentThreadStore = null,
            agentConcurrencyLimiter = AgentConcurrencyLimiter(),
            journal = null,
        )

        val result = impl.delegateAgent(
            DelegationContract.DelegationRequest(
                requestId = "team-role-probe",
                task = "GOAL-S17 Check the shipment",
                targetType = DelegationContract.DelegationRequest.TargetType.TEAM,
                targetId = team.id,
            ),
        )
        assertTrue(result.error.orEmpty(), result.success)
        assertEquals(2, captured.size)
        assertEquals(listOf(providerA.id, providerB.id), providers.map { it.id })
        assertEquals(listOf(research.modelId, review.modelId), models.map { it.id })
        for ((index, role) in listOf(research, review).withIndex()) {
            val other = if (index == 0) review else research
            val system = captured[index].filter { it.role == MessageRole.SYSTEM }
            assertTrue(
                "Own persona must be in its own system message for ${role.name}",
                system.any {
                    role.personaDefinition in it.content && other.personaDefinition !in it.content
                },
            )
            assertTrue(system.any { other.personaDefinition in it.content && role.personaDefinition !in it.content })
            assertTrue("The assignment must carry the user goal for ${role.name}", "GOAL-S17" in captured[index].last().content)
        }
        assertTrue("Extract the facts" in captured.first().last().content)
        assertTrue("Check the facts" in captured.last().last().content)
        assertTrue("A:S17:42" in captured.last().last().content)
    }

    @Test
    fun cancelledRequest_returnsErrorWithoutRunningAssistant() = runBlocking {
        val pauseManager = mockk<DelegationPauseManager>()
        every { pauseManager.isCancelled("req-cancelled") } returns true

        val impl = SkillDelegateAgentImpl(
            context = context,
            chatService = mockk<ChatService>(relaxed = true),
            assistantRepository = mockk<AssistantRepository>(relaxed = true),
            multiAgentConfigProvider = { MultiAgentConfig() },
            llmAggregator = null,
            pauseManager = pauseManager,
            delegationChainTracker = null,
            agentDmRepository = null,
            deferredResultStore = null,
            subagentThreadStore = null,
            agentConcurrencyLimiter = AgentConcurrencyLimiter(),
            journal = null,
        )

        val result = impl.delegateAgent(
            DelegationContract.DelegationRequest(
                requestId = "req-cancelled",
                task = "do something",
                targetType = DelegationContract.DelegationRequest.TargetType.ASSISTANT,
                targetId = "assistant-a",
            ),
        )

        assertFalse(result.success)
        assertEquals(context.getString(R.string.delegation_reply_cancelled), result.error)
        assertEquals(DelegationCallState.CANCELLED, result.metadata.terminalState)
        assertEquals("req-cancelled", result.requestId)
    }
}
