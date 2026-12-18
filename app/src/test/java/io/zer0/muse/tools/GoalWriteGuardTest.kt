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
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderHttpSupport
import io.zer0.ai.core.ToolPkgProviderReference
import io.zer0.ai.core.UIMessage
import io.zer0.ai.decorator.CheckedDispatch
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.plugin.ToolPkgProviderFailure
import io.zer0.muse.data.plugin.ToolPkgProviderIssue
import io.zer0.muse.data.plugin.ToolPkgProviderService
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.jvm.isAccessible

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GoalWriteGuardTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val model = Model("fixture", providerId = "offline")
    private val config = ProviderConfig("offline", "Offline", models = listOf(model), apiKey = "synthetic")
    private val chat = ChatService(object : ProviderConfigStore {
        override suspend fun get() = config
        override suspend fun getAllProviders() = listOf(config)
    })
    private val messages = listOf(UIMessage(role = MessageRole.USER, content = "fixture"))

    @Test fun conditionCannotRewriteAfterRevocation() = checkGoal(false)
    @Test fun reviewerCannotRewriteAfterRevocation() = checkGoal(true)

    @Test fun regrantDuringSlowReviewerVerificationDoesNotReviveTheRequest() = checkGoal(true, true)

    private fun checkGoal(review: Boolean, regrant: Boolean = false) = runBlocking {
        val settings = mockk<SettingsRepository>()
        every { settings.activeProviderIdFlow } returns flowOf(config.id)
        every { settings.providersFlow } returns flowOf(listOf(config))
        every { settings.selectedModelIdFlow } returns flowOf(model.id)
        val assistants = mockk<AssistantRepository>()
        val user = AssistantEntity("chosen", "Same", providerId = config.id, modelId = model.id)
        coEvery { assistants.getById(user.id) } returns user
        val limiter = AgentConcurrencyLimiter()
        var allowed = true
        val arrived = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var checking = false
        val gate = BotGoalDispatchGate({ true }, { allowed })
        val goal = BotGoalTeamExecution(
            BotGoalPlan("goal", 1, "test", listOf("task"), "source"), "attempt", user.id, emptyList(),
            gate, { true }, { null }, { _, _ -> true }, { _, _, _, _ -> true }, { emptyList() }, { false }, "summary",
        )
        val impl = SkillDelegateAgentImpl(context, chat, assistants, { MultiAgentConfig() }, null, null, null,
            null, null, null, limiter, null, settings = settings)
        val bodyBytes = Buffer()
        var rejected = false
        val local = object : ProviderHttpSupport(config) {
            override val id = "offline"
            override val displayName = id
            override fun streamChat(request: ChatRequest) = emptyFlow<ChatStreamEvent>()
            override suspend fun completeText(request: ChatRequest): ChatCompletion {
                val body = generationBody(request, "payload".toRequestBody())
                body.writeTo(bodyBytes)
                if (regrant) checking = true else allowed = false
                rejected = runCatching { body.writeTo(bodyBytes) }.exceptionOrNull() is IllegalStateException
                return ChatCompletion(text = "ok")
            }
        }
        val method = SkillDelegateAgentImpl::class.declaredMemberFunctions.single {
            it.name == if (review) "completeGoalReview" else "completeGoalCondition"
        }.apply { isAccessible = true }
        val authorized: suspend (String?) -> Boolean = {
            if (checking) {
                arrived.complete(Unit)
                release.await()
            }
            it == user.id
        }
        val change = kotlinx.coroutines.CoroutineScope(coroutineContext).async {
            if (regrant) {
                val store = io.zer0.muse.workspace.WorkspaceSessionBindingStore(context)
                try {
                    kotlinx.coroutines.withTimeout(6000) { arrived.await() }
                    check(store.replaceScope("fixture", emptySet()))
                    check(store.replaceScope("fixture", null))
                } finally {
                    release.complete(Unit)
                }
            }
        }
        mockkObject(ProviderRegistry)
        try {
            every { ProviderRegistry.create(any()) } returns local
            gate.run(limiter) {
                if (review) {
                    method.callSuspend(impl, goal, user.id, botGoalReviewRouteKey(user.id, config, model.id), "task", authorized)
                } else {
                    method.callSuspend(impl, goal, user.id, messages, authorized)
                }
                true
            }
            change.await()
            assertEquals("payload", bodyBytes.readUtf8())
            assertTrue(rejected)
        } finally {
            unmockkObject(ProviderRegistry)
        }
    }

    @Test fun packageWithoutBodyHookMustRejectGuardedContentBeforePluginAccess() = runBlocking {
        val ref = ToolPkgProviderReference("pkg", "publisher", "test", "https://fixture.invalid", "synthetic")
        val id = ToolPkgProviderReference.routeId(ref.packageId, ref.publisherFingerprint, ref.registrationId)
        val selected = model.copy(providerId = id)
        val pkg = config.copy(id = id, models = listOf(selected), toolPkg = ref)
        val service = ToolPkgProviderService(context, mockk(), mockk())
        val adapter = service.provider(pkg)
        mockkObject(ProviderRegistry)
        try {
            every { ProviderRegistry.create(any()) } returns adapter
            val request = ChatService(object : ProviderConfigStore {
                override suspend fun get() = pkg
                override suspend fun getAllProviders() = listOf(pkg)
            })
            val failure = runCatching {
                request.completeText(messages, selected, providerConfig = pkg, mode = ChatRequestMode.CHAT,
                    sessionId = "source", beforeDispatch = CheckedDispatch { })
            }.exceptionOrNull()
            assertEquals(ToolPkgProviderIssue.UNSUPPORTED, (failure as? ToolPkgProviderFailure)?.issue)
            val ordinary = runCatching {
                request.completeText(messages, selected, providerConfig = pkg, mode = ChatRequestMode.CHAT, sessionId = "source")
            }.exceptionOrNull()
            assertEquals(ToolPkgProviderIssue.CONSENT, (ordinary as? ToolPkgProviderFailure)?.issue)
        } finally {
            unmockkObject(ProviderRegistry)
        }
    }
}
