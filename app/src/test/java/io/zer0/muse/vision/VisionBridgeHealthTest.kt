package io.zer0.muse.vision

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderError
import io.zer0.ai.core.ProviderException
import io.zer0.ai.core.UtilityPurpose
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.data.routing.ModelCallState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VisionBridgeHealthTest {
    private val model = Model("same-id", providerId = "vision-fixture", supportsVision = true)
    private var config = ProviderConfig(
        id = model.providerId,
        displayName = "Fixture",
        apiKey = "fixture",
        baseUrl = "https://vision.example.invalid/v1",
        models = listOf(model),
    )
    private val service = mockk<ChatService>()
    private val settings = mockk<SettingsRepository> {
        every { visionEnabledFlow } returns flowOf(true)
        every { visionSelectionFlow } returns flowOf(config.id to model.id)
        coEvery { getAllProviders() } coAnswers { listOf(config) }
    }
    private val bridge = VisionBridge(service, settings, mockk(relaxed = true))

    @Before fun resetBefore() = ModelCallHealthStore.resetForTests()
    @After fun resetAfter() = ModelCallHealthStore.resetForTests()

    private fun state() = ModelCallHealthStore.stateFor(config.id, model.id, ModelCallRole.VISION)

    private fun complete(result: suspend () -> ChatCompletion) {
        val gate = slot<suspend () -> Unit>()
        coEvery {
            service.completeText(
                messages = any(),
                model = any(),
                providerConfig = any(),
                beforeDispatch = capture(gate),
                utilityPurpose = UtilityPurpose.VISION,
                singleAttempt = any(),
            )
        } coAnswers {
            gate.captured()
            result()
        }
    }

    @Test
    fun dispatchedVisibleReplyIsVerifiedAndOnlyReturnsBody() = runBlocking {
        complete { ChatCompletion(text = "<think>hidden</think>box", reasoningContent = "also hidden") }
        assertEquals("box", bridge.askWithImage("describe", "image-fixture"))
        assertTrue(state() is ModelCallState.Success)
    }

    @Test
    fun emptyReasoningOnlyAndRefusalsDoNotBecomeSuccessOrExposeReasoning() = runBlocking {
        for ((reply, kind) in listOf(
            ChatCompletion("") to ProviderProbeFailure.NO_VISIBLE_REPLY.name,
            ChatCompletion("", reasoningContent = "private reasoning fixture") to ProviderProbeFailure.NO_VISIBLE_REPLY.name,
            ChatCompletion("I can’t view the attached image.") to VISION_IMAGE_REFUSED,
            ChatCompletion("抱歉，我无法处理这张图片。请重新上传。") to VISION_IMAGE_REFUSED,
            ChatCompletion("Sorry, but I can't view the attached image, please upload it again.") to VISION_IMAGE_REFUSED,
            ChatCompletion("""{"visible_text":"normal text"}""", finishReason = "image_safety") to VISION_IMAGE_REFUSED,
        )) {
            complete { reply }
            val failure = runCatching { bridge.askWithImage("describe", "image-fixture") }.exceptionOrNull()
            assertTrue(failure is VisionAnalysisException)
            assertFalse(failure?.message.orEmpty().contains("private reasoning fixture"))
            val health = state() as? ModelCallState.Failed
            assertEquals(kind, health?.kind)
            assertNull(health?.message)
        }
    }

    @Test
    fun quotedOcrAndStructuredLabelsAreVisibleEvidenceWithoutAnotherRequest() = runBlocking {
        val texts = listOf(
            "屏幕显示：此模型不支持图片输入",
            "The screen says this model does not support image input.",
            "The banner reads “I can’t view the attached image.”",
            "I can’t see the image caption, but the screen shows a warning.",
            """{"label":"image input is not supported","visible_text":"I can't view the attached image."}""",
        )
        for (visible in texts) {
            complete {
                ChatCompletion(text = "<think>我无法处理这张图片</think>$visible", reasoningContent = "private fixture")
            }
            assertEquals(visible, bridge.askWithImage("transcribe", "image-fixture"))
            assertTrue(state() is ModelCallState.Success)
        }
        coVerify(exactly = texts.size) {
            service.completeText(
                messages = any(),
                model = any(),
                providerConfig = any(),
                beforeDispatch = any(),
                utilityPurpose = UtilityPurpose.VISION,
            )
        }
        coVerify(exactly = 0) {
            service.streamChat(messages = any(), model = any(), providerConfig = any(), beforeDispatch = any())
        }
    }

    @Test
    fun typedImageRejectionAndNetworkDiagnosticsKeepTheirOwnReasons() = runBlocking {
        for ((error, reason) in listOf(
            ProviderError.InvalidRequest(400, "Image input is not supported.") to VISION_IMAGE_REFUSED,
            ProviderError.Network("Network error near the label ‘image input is not supported’") to ProviderProbeFailure.NETWORK.name,
        )) {
            complete { throw ProviderException(error) }
            assertTrue(runCatching { bridge.askWithImage("describe", "image-fixture") }.isFailure)
            assertEquals(reason, (state() as? ModelCallState.Failed)?.kind)
        }
    }

    @Test
    fun undispatchedAndCancelledCallsLeaveNoReceipt() = runBlocking {
        complete { error("a blocked request must not get here") }
        val refused = runCatching {
            bridge.askWithImage("describe", "image-fixture", beforeDispatch = { throw IllegalStateException("not sent") })
        }.exceptionOrNull()
        assertEquals("not sent", refused?.message)
        assertEquals(ModelCallState.NotChecked, state())

        complete { throw CancellationException("cancelled fixture") }
        assertTrue(runCatching { bridge.askWithImage("describe", "image-fixture") }.exceptionOrNull() is CancellationException)
        assertEquals(ModelCallState.NotChecked, state())
    }

    @Test
    fun fallbackStreamRequiresCompletionAndNeverPromotesReasoningOrPartialText() = runBlocking {
        complete { throw UnsupportedOperationException("fixture non-streaming unsupported") }
        val gate = slot<suspend () -> Unit>()
        coEvery {
            service.streamChat(messages = any(), model = any(), providerConfig = any(), beforeDispatch = capture(gate))
        } coAnswers {
            val dispatch = gate.captured
            flow {
                dispatch()
                emit(ChatStreamEvent.ContentDelta("partial"))
                emit(ChatStreamEvent.StreamInterrupted("fixture disconnected"))
            }
        }
        assertTrue(runCatching { bridge.askWithImage("describe", "image-fixture") }.isFailure)
        assertEquals(ProviderProbeFailure.NETWORK.name, (state() as? ModelCallState.Failed)?.kind)

        coEvery {
            service.streamChat(messages = any(), model = any(), providerConfig = any(), beforeDispatch = capture(gate))
        } coAnswers {
            val dispatch = gate.captured
            flow {
                dispatch()
                emit(ChatStreamEvent.ReasoningDelta("private reasoning fixture"))
                emit(ChatStreamEvent.Done())
            }
        }
        assertTrue(runCatching { bridge.askWithImage("describe", "image-fixture") }.isFailure)
        assertEquals(ProviderProbeFailure.NO_VISIBLE_REPLY.name, (state() as? ModelCallState.Failed)?.kind)

        coEvery {
            service.streamChat(messages = any(), model = any(), providerConfig = any(), beforeDispatch = capture(gate))
        } coAnswers {
            gate.captured()
            flowOf(ChatStreamEvent.ContentDelta("visible"), ChatStreamEvent.Done())
        }
        assertEquals("visible", bridge.askWithImage("describe", "image-fixture"))
        assertTrue(state() is ModelCallState.Success)
    }

    @Test
    fun endpointChangeFencesOldReceiptsAndCacheIdentityIsProviderScoped() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val original = config
        complete {
            started.complete(Unit)
            release.await()
            ChatCompletion("old reply")
        }
        val call = async { bridge.askWithImage("describe", "image-fixture") }
        started.await()
        config = original.copy(baseUrl = "https://other.example.invalid/v1")
        ModelCallHealthStore.clearForProvider(config.id)
        release.complete(Unit)
        assertEquals("old reply", call.await())
        assertEquals(ModelCallState.NotChecked, state())
        assertNotEquals(visionCacheModelKey(original, model.id), visionCacheModelKey(config, model.id))
        assertNotEquals(visionCacheModelKey(config, model.id), visionCacheModelKey(config.copy(id = "other-id"), model.id))
    }

    @Test
    fun olderDispatchedResultCannotReplaceNewerEvidenceForTheSameModel() {
        val now = System.currentTimeMillis()
        ModelCallHealthStore.recordSuccess(config.id, model.id, ModelCallRole.VISION, at = now)
        assertEquals(ModelCallState.NotChecked, state())
        ModelCallHealthStore.recordVisionResult(config.id, model.id, now, VISION_IMAGE_REFUSED)
        ModelCallHealthStore.recordVisionResult(config.id, model.id, now - 10, reason = null)

        assertEquals(VISION_IMAGE_REFUSED, (state() as? ModelCallState.Failed)?.kind)
    }
}
