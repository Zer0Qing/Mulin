package io.zer0.muse.tools

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.ProviderRegistry
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.Provider
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderRequestPolicy
import io.zer0.ai.core.UIMessage
import io.zer0.ai.decorator.RateLimitDecorator
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.assistant.AssistantDao
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class QueuedDelegationTest {
    private enum class Change { NONE, REVOKE, REGRANT, REPLACE, RETRY, BODY }

    @Test fun sameNameDoesNotChangeTheSelectedMember() = exercise(Change.NONE)
    @Test fun queuedRevocationPreventsDispatch() = exercise(Change.REVOKE)
    @Test fun queuedRegrantCannotAuthorizeOldRequest() = exercise(Change.REGRANT)
    @Test fun replacingIdentityUnderSameNamePreventsDispatch() = exercise(Change.REPLACE)
    @Test fun retryAfterRegrantStopsBeforeSecondProviderCall() = exercise(Change.RETRY)
    @Test fun regrantAfterConnectionWaitPreventsBodyWrite() = exercise(Change.BODY)

    private fun exercise(change: Change) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val model = Model("fixture", providerId = "offline")
        val config = ProviderConfig("offline", "Offline", models = listOf(model), apiKey = "synthetic",
            requestPolicy = ProviderRequestPolicy(retryCount = 1))
        val chat = ChatService(object : ProviderConfigStore {
            override suspend fun get() = config
            override suspend fun getAllProviders() = listOf(config)
        })
        var member = AssistantEntity("second", "Same", personaDefinition = "SECOND_ONLY")
        val other = member.copy(id = "first", personaDefinition = "FIRST_ONLY")
        val dao = mockk<AssistantDao>()
        every { dao.observeAll() } returns kotlinx.coroutines.flow.flowOf(listOf(other, member))
        coEvery { dao.getById("second") } coAnswers { member }
        coEvery { dao.getAll() } coAnswers { listOf(other, member) }
        coEvery { dao.setEnabled("second", any()) } coAnswers { member = member.copy(enabled = secondArg()) }
        val assistants = AssistantRepository(dao, context)
        val worker = SkillDelegateAgentImpl(context, chat, assistants, { MultiAgentConfig() }, null, null,
            null, null, null, null, AgentConcurrencyLimiter(), null)
        val occupied = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val queued = CompletableDeferred<Unit>()
        val firstAttempt = CompletableDeferred<Unit>()
        val resumeAttempt = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        var attempts = 0
        val provider = RateLimitDecorator(object : Provider {
            override val id = "offline"
            override val displayName = id
            override fun streamChat(request: ChatRequest) = emptyFlow<ChatStreamEvent>()
            override suspend fun completeText(request: ChatRequest): ChatCompletion {
                if (request.messages.singleOrNull()?.content == "hold") {
                    occupied.complete(Unit)
                    release.await()
                } else {
                    attempts++
                    if (attempts == 1 && (change == Change.RETRY || change == Change.BODY)) {
                        firstAttempt.complete(Unit)
                        resumeAttempt.await()
                        if (change == Change.RETRY) throw java.net.SocketTimeoutException("fixture")
                    }
                    val guard = ChatRequest::class.java.getDeclaredField("authorizeBodyWrite")
                        .apply { isAccessible = true }.get(request) as? Function0<*>
                    guard?.invoke()
                    sent += request.messages.joinToString { it.content }
                }
                return ChatCompletion(text = "done")
            }
        }, 0, 1)
        mockkObject(ProviderRegistry)
        try {
            every { ProviderRegistry.create(any()) } answers { queued.complete(Unit); provider }
            withTimeout(15000) {
                val hold = async { provider.completeText(ChatRequest(listOf(UIMessage(role = MessageRole.USER, content = "hold")), model)) }
                occupied.await()
                val work = async {
                    worker.delegateAgent(DelegationContract.DelegationRequest("turn", "private question",
                        DelegationContract.DelegationRequest.TargetType.ASSISTANT, "second",
                        metadata = DelegationContract.DelegationRequest.RequestMetadata(originBotId = "author")))
                }
                queued.await()
                if (change == Change.RETRY || change == Change.BODY) {
                    release.complete(Unit)
                    firstAttempt.await()
                }
                when (change) {
                    Change.NONE -> Unit
                    Change.REVOKE -> assistants.setEnabled("second", false)
                    Change.REGRANT, Change.RETRY, Change.BODY -> {
                        assistants.setEnabled("second", false)
                        assistants.setEnabled("second", true)
                    }
                    Change.REPLACE -> member = other
                }
                release.complete(Unit)
                resumeAttempt.complete(Unit)
                hold.await()
                val result = work.await()
                if (change == Change.NONE) {
                    assertTrue(result.error, result.success)
                    assertTrue(sent.single().contains("SECOND_ONLY"))
                    assertFalse(sent.single().contains("FIRST_ONLY"))
                } else {
                    assertEquals(0, sent.size)
                    assertEquals(if (change == Change.RETRY || change == Change.BODY) 1 else 0, attempts)
                    assertFalse(result.success)
                }
            }
        } finally {
            unmockkObject(ProviderRegistry)
        }
    }
}
