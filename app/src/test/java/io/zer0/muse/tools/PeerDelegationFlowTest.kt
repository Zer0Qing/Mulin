package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.agentdm.AgentMessageEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PeerDelegationFlowTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class Harness(
        val impl: SkillDelegateAgentImpl,
        val captured: MutableList<List<UIMessage>>,
        val capturedTools: MutableList<List<ToolDefinition>?>,
    )

    private fun harness(
        spaceId: String = "space-a",
        dm: AgentDmRepository? = null,
        respond: (lastUser: String, callIndex: Int) -> ChatCompletion,
    ): Harness {
        val provider = ProviderConfig(
            "provider-peer",
            "Peer provider",
            models = listOf(Model("model-peer", providerId = "provider-peer")),
        )
        val modelId = provider.models.single().id
        val alpha = AssistantEntity(
            "alpha",
            "Alpha",
            personaDefinition = "ROLE-ALPHA",
            providerId = provider.id,
            modelId = modelId,
        )
        val beta = AssistantEntity(
            "beta",
            "Beta",
            personaDefinition = "ROLE-BETA",
            providerId = provider.id,
            modelId = modelId,
        )
        val gamma = AssistantEntity(
            "gamma",
            "Gamma",
            personaDefinition = "ROLE-GAMMA",
            providerId = provider.id,
            modelId = modelId,
        )
        val assistants = listOf(alpha, beta, gamma)
        val assistantRepository = mockk<AssistantRepository>()
        coEvery { assistantRepository.getById(alpha.id) } returns alpha
        coEvery { assistantRepository.getById(beta.id) } returns beta
        coEvery { assistantRepository.getById(gamma.id) } returns gamma
        coEvery { assistantRepository.getAll() } returns assistants

        val captured = mutableListOf<List<UIMessage>>()
        val capturedTools = mutableListOf<List<ToolDefinition>?>()
        val chat = mockk<ChatService>()
        coEvery {
            chat.completeText(
                messages = any(),
                model = any(),
                providerConfig = any(),
                temperature = any(),
                maxTokens = any(),
                tools = matchNullable { true },
                reasoningLevel = any(),
                mode = ChatRequestMode.CHAT,
                beforeDispatch = matchNullable { true },
            )
        } coAnswers {
            val messages = firstArg<List<UIMessage>>()
            val tools = arg<List<ToolDefinition>?>(4)
            val index = synchronized(captured) {
                captured.add(messages)
                capturedTools.add(tools)
                captured.lastIndex
            }
            respond(messages.last().content, index)
        }

        val settings = mockk<SettingsRepository>()
        every { settings.providersFlow } returns flowOf(listOf(provider))
        every { settings.activeProviderIdFlow } returns flowOf(provider.id)
        every { settings.selectedModelIdFlow } returns flowOf(modelId)
        every { settings.defaultChatBindingFlow } returns flowOf(null)
        every { settings.multiAgentConfigFlow } returns flowOf(MultiAgentConfig())
        every { settings.currentSpaceIdFlow } returns flowOf(spaceId)
        coEvery { settings.getChatPreferences() } returns ChatPreferences()

        val impl = SkillDelegateAgentImpl(
            context = context,
            chatService = chat,
            assistantRepository = assistantRepository,
            multiAgentConfigProvider = { MultiAgentConfig() },
            llmAggregator = null,
            pauseManager = null,
            delegationChainTracker = null,
            agentDmRepository = dm,
            deferredResultStore = null,
            subagentThreadStore = null,
            agentConcurrencyLimiter = AgentConcurrencyLimiter(),
            journal = null,
            settings = settings,
        )
        return Harness(impl, captured, capturedTools)
    }

    private fun request(
        spaceId: String? = "space-a",
        surface: DelegationOrigin.Surface = DelegationOrigin.Surface.CHAT,
        originBotId: String? = null,
        callerAssistantId: String? = null,
        ancestors: List<String> = emptyList(),
    ) = DelegationContract.DelegationRequest(
        requestId = "req-peer",
        task = "Handle the request",
        targetType = DelegationContract.DelegationRequest.TargetType.ASSISTANT,
        targetId = "alpha",
        parentSessionId = "session-1",
        timeoutSec = 20,
        callerAssistantId = callerAssistantId,
        origin = DelegationOrigin(
            surface = surface,
            sessionId = "session-1",
            assistantId = "main",
            turnId = "turn-1",
            anchorMessageId = "anchor-1",
            runId = "run-1",
        ),
        metadata = DelegationContract.DelegationRequest.RequestMetadata(
            originBotId = originBotId,
            originSpaceId = spaceId,
            ancestorAssistantIds = ancestors,
        ),
    )

    private fun askCall(id: String, target: String, question: String, mode: String = "ask") =
        ToolCall(id, "delegate_agent", """{"assistantId":"$target","mode":"$mode","task":"$question"}""")

    @Test
    fun parallelAsksAllRunAndOriginalAssistantMergesOnce() = runBlocking {
        val env = harness { last, _ ->
            when {
                "这些结果" in last -> ChatCompletion(text = "merged final")
                "Question B" in last -> ChatCompletion(text = "answer-B")
                "Question C" in last -> ChatCompletion(text = "answer-C")
                else -> ChatCompletion(
                    text = "",
                    toolCalls = listOf(
                        askCall("call-1", "beta", "Question B"),
                        askCall("call-2", "gamma", "Question C"),
                    ),
                )
            }
        }

        val result = env.impl.delegateAgent(request())

        assertTrue(result.error.orEmpty(), result.success)
        assertEquals("merged final", result.resultText)
        assertEquals(2, result.subResults.size)
        assertTrue(result.subResults.all { it.success })
        assertEquals(4, env.captured.size)

        val askBeta = env.captured.first { it.last().content == "Question B" }
        assertTrue(askBeta.any { it.content.contains("ROLE-BETA") })
        assertFalse("ask must not carry the caller task or session history", askBeta.any { it.content.contains("Handle the request") })
        val askGamma = env.captured.first { it.last().content == "Question C" }
        assertTrue(askGamma.any { it.content.contains("ROLE-GAMMA") })
        assertFalse("peer answer must not leak into another peer", askGamma.any { it.content.contains("answer-B") })
        assertFalse(askGamma.any { it.content.contains("Handle the request") })

        val mergeCall = env.captured.last()
        assertTrue(mergeCall.last().content.contains("answer-B"))
        assertTrue(mergeCall.last().content.contains("answer-C"))
        assertNull("merge round must not offer tools again", env.capturedTools.last())
    }

    @Test
    fun asksToSelfOrAncestorAreRefusedAndNeverReportedAsSuccess() = runBlocking {
        val env = harness { last, _ ->
            when {
                "这些结果" in last -> ChatCompletion(text = "could not reach peers")
                else -> ChatCompletion(
                    text = "",
                    toolCalls = listOf(
                        askCall("call-1", "alpha", "ask self"),
                        askCall("call-2", "root", "ask ancestor"),
                    ),
                )
            }
        }

        val result = env.impl.delegateAgent(
            request(callerAssistantId = "root", ancestors = listOf("root")),
        )

        assertFalse(result.success)
        assertTrue(result.error.orEmpty().contains("alpha"))
        assertTrue(result.error.orEmpty().contains("root"))
        assertEquals("could not reach peers", result.resultText)
        // 只有 alpha 的首轮与它唯一一次汇总；被拒绝的同伴没有被调用。
        assertEquals(2, env.captured.size)
        assertTrue(env.captured.all { messages -> messages.any { it.content.contains("ROLE-ALPHA") } })
    }

    @Test
    fun noteWritesOneDeduplicatedMessageWithoutWakingPeer() = runBlocking {
        val dm = mockk<AgentDmRepository>()
        val keys = mutableListOf<String>()
        coEvery { dm.sendMessageOnce(any(), any(), any(), any(), any(), null) } coAnswers {
            keys += arg<String>(3)
            AgentMessageEntity(
                id = "note-1",
                fromAgentId = arg(0),
                toAgentId = arg(1),
                content = arg(2),
            )
        }
        val env = harness(dm = dm) { _, _ ->
            ChatCompletion(
                text = "",
                toolCalls = listOf(askCall("call-1", "beta", "Please review later", mode = "note")),
            )
        }

        val result = env.impl.delegateAgent(request())

        assertTrue(result.error.orEmpty(), result.success)
        assertTrue(result.resultText.contains("Beta"))
        assertEquals(1, keys.size)
        assertTrue(keys.single().startsWith("peer-note:"))
        // 只有 alpha 的首轮模型调用；留言不唤醒对方，也不额外跑一轮汇总。
        assertEquals(1, env.captured.size)
        assertEquals(1, result.subResults.size)
        assertTrue(result.subResults.single().success)
        assertFalse(
            "note must not wake the peer model",
            env.captured.any { messages ->
                messages.any { it.content == "【当前执行者的角色设定】\nROLE-BETA" }
            },
        )
        coVerify(exactly = 1) {
            dm.sendMessageOnce("alpha", "beta", "Please review later", keys.single(), "", null)
        }
    }

    @Test
    fun noteIsRefusedWhenSpaceScopeCannotBeProven() = runBlocking {
        val dm = mockk<AgentDmRepository>(relaxed = true)
        val env = harness(dm = dm) { _, _ ->
            ChatCompletion(
                text = "",
                toolCalls = listOf(askCall("call-1", "beta", "Please review later", mode = "note")),
            )
        }

        val result = env.impl.delegateAgent(request(spaceId = "other-space"))

        assertFalse(result.success)
        assertTrue(result.error.orEmpty().contains("Beta"))
        coVerify(exactly = 0) { dm.sendMessageOnce(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun legacySingleDelegateCallKeepsExistingSemantics() = runBlocking {
        val env = harness { last, _ ->
            when {
                "Do subtask" in last -> ChatCompletion(text = "sub result")
                else -> ChatCompletion(
                    text = "",
                    toolCalls = listOf(
                        ToolCall("call-1", "delegate_agent", """{"assistantId":"beta","task":"Do subtask"}"""),
                    ),
                )
            }
        }

        val result = env.impl.delegateAgent(request())

        assertTrue(result.error.orEmpty(), result.success)
        assertEquals("sub result", result.resultText)
        assertEquals(1, result.subResults.size)
        assertEquals("sub result", result.subResults.single().resultText)
        assertEquals(2, env.captured.size)
        assertTrue(env.captured.last().any { it.content.contains("ROLE-BETA") })
    }

    @Test
    fun mergeThatReturnsNothingFailsInsteadOfFakingSuccess() = runBlocking {
        val env = harness { last, _ ->
            when {
                "这些结果" in last -> ChatCompletion(text = "")
                "Question B" in last -> ChatCompletion(text = "answer-B")
                else -> ChatCompletion(
                    text = "",
                    toolCalls = listOf(askCall("call-1", "beta", "Question B")),
                )
            }
        }

        val result = env.impl.delegateAgent(request())

        assertFalse(result.success)
        assertEquals(context.getString(R.string.peer_delegation_merge_empty), result.error)
        assertEquals(3, env.captured.size)
    }

    @Test
    fun taskOriginStillForbidsPeerAsks() = runBlocking {
        val env = harness { _, _ ->
            ChatCompletion(
                text = "",
                toolCalls = listOf(askCall("call-1", "beta", "Question B")),
            )
        }

        val result = env.impl.delegateAgent(request(originBotId = "bot-1"))

        assertFalse(result.success)
        assertEquals(1, env.captured.size)
        assertEquals(context.getString(R.string.skill_delegate_empty, "Alpha"), result.error)
    }

    @Test
    fun groupSurfaceStillForbidsPeerAsks() = runBlocking {
        val env = harness { _, _ ->
            ChatCompletion(
                text = "",
                toolCalls = listOf(askCall("call-1", "beta", "Question B")),
            )
        }

        val result = env.impl.delegateAgent(request(surface = DelegationOrigin.Surface.GROUP))

        assertFalse(result.success)
        assertEquals(1, env.captured.size)
        assertEquals(context.getString(R.string.skill_delegate_empty, "Alpha"), result.error)
    }
}
