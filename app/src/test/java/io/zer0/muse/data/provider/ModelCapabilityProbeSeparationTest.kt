package io.zer0.muse.data.provider

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.data.routing.ModelCallHealth
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.vision.VISION_IMAGE_REFUSED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCapabilityProbeSeparationTest {
    private val model = Model(
        id = "chat-model",
        name = "Chat Model",
        providerId = "p1",
        supportsStreaming = true,
        supportsVision = false,
        inputModalities = setOf("text"),
        outputModalities = setOf("text"),
    )
    private val provider = ProviderConfig(
        id = "p1",
        displayName = "P1",
        type = ProviderType.OPENAI,
        baseUrl = "https://api.example.test/v1",
        apiKey = "fixture",
        models = listOf(model),
    )

    @Test
    fun `model can be listed but cannot reply is not treated as reachable for text`() {
        val snapshot = buildModelAvailabilityFromProbes(
            model = model,
            endpointLocality = ModelEndpointLocality.CLOUD,
            catalogResult = ProviderProbeResult.Listed(count = 5, containsRequestedModel = true),
            replyResult = ProviderProbeResult.Failed(ProviderProbeFailure.MODEL),
        )
        assertEquals(CapabilityAxisStatus.Supported, snapshot.catalogVisible)
        assertEquals(
            CapabilityAxisStatus.ProbeFailed(ModelProbeStage.TEXT_REPLY, "MODEL"),
            snapshot.textReply,
        )
        assertFalse(snapshot.isReachableForText)
        assertNotNull(snapshot.selectionBlockingFailure())
    }

    @Test
    fun `model can reply text but vision failure stays a separate axis`() {
        val snapshot = buildModelAvailabilityFromProbes(
            model = model,
            endpointLocality = ModelEndpointLocality.CLOUD,
            catalogResult = ProviderProbeResult.Listed(count = 5, containsRequestedModel = true),
            replyResult = ProviderProbeResult.Replied("chat-model"),
            imageInputProbe = CapabilityAxisStatus.ProbeFailed(ModelProbeStage.IMAGE_INPUT, VISION_IMAGE_REFUSED),
        )
        assertEquals(CapabilityAxisStatus.Supported, snapshot.textReply)
        assertEquals(
            CapabilityAxisStatus.ProbeFailed(ModelProbeStage.IMAGE_INPUT, VISION_IMAGE_REFUSED),
            snapshot.imageInput,
        )
        assertTrue(snapshot.isReachableForText)
        assertNull(snapshot.selectionBlockingFailure())
    }

    @Test
    fun `model missing from catalog is unsupported listing not failed model`() {
        val snapshot = buildModelAvailabilityFromProbes(
            model = model,
            endpointLocality = ModelEndpointLocality.CLOUD,
            catalogResult = ProviderProbeResult.Listed(count = 3, containsRequestedModel = false),
        )
        assertEquals(CapabilityAxisStatus.Unsupported, snapshot.catalogVisible)
        assertEquals(CapabilityAxisStatus.Unknown, snapshot.textReply)
        assertNull(snapshot.selectionBlockingFailure())
    }

    @Test
    fun `tool probe receipt is separate from text and streaming receipts`() {
        val snapshot = modelProbeSnapshot(
            provider = provider,
            model = model,
            entries = listOf(
                ModelCallHealth(
                    providerId = "p1",
                    modelId = "chat-model",
                    role = ModelCallRole.PROVIDER_TEST.name,
                    lastSuccessAt = 500L,
                    lastCheckKind = CHECK_TOOLS,
                ),
                ModelCallHealth(
                    providerId = "p1",
                    modelId = "chat-model",
                    role = ModelCallRole.CHAT.name,
                    lastFailureAt = 600L,
                    lastErrorKind = "RATE_LIMIT",
                ),
            ),
            now = 1_000L,
        )
        assertEquals(CapabilityAxisStatus.Supported, snapshot.toolCalling)
        assertEquals(500L, snapshot.observedAt[ModelProbeStage.TOOLS])
        assertEquals(
            CapabilityAxisStatus.ProbeFailed(ModelProbeStage.TEXT_REPLY, "RATE_LIMIT"),
            snapshot.textReply,
        )
        assertEquals(600L, snapshot.observedAt[ModelProbeStage.TEXT_REPLY])
    }

    @Test
    fun `only needed and probeable stages are offered with cost flags`() {
        assertTrue(canProbeModelStage(provider, model, ModelProbeStage.CATALOG_LIST))
        assertTrue(canProbeModelStage(provider, model, ModelProbeStage.TEXT_REPLY))
        assertTrue(canProbeModelStage(provider, model, ModelProbeStage.STREAMING))
        assertFalse(canProbeModelStage(provider, model, ModelProbeStage.TOOLS))
        assertFalse(canProbeModelStage(provider, model, ModelProbeStage.IMAGE_INPUT))
        assertFalse(canProbeModelStage(provider, model, ModelProbeStage.AUDIO_INPUT))
        assertFalse(modelProbeCostsTokens(ModelProbeStage.CATALOG_LIST))
        assertTrue(modelProbeCostsTokens(ModelProbeStage.TEXT_REPLY))
        assertTrue(modelProbeCostsTokens(ModelProbeStage.STREAMING))
        assertTrue(modelProbeCostsTokens(ModelProbeStage.TOOLS))
    }

    @Test
    fun `declared-only axes never read as verified and unknown axes carry no evidence`() {
        val declaredModel = model.copy(
            supportsVision = true,
            inputModalities = setOf("text", "image"),
            catalogSource = model,
        )
        val snapshot = buildModelAvailabilityFromProbes(
            model = declaredModel,
            endpointLocality = ModelEndpointLocality.CLOUD,
        )
        assertEquals(CapabilityEvidence.DECLARED, snapshot.evidenceFor(ModelProbeStage.IMAGE_INPUT))
        assertEquals(CapabilityEvidence.DECLARED, snapshot.evidenceFor(ModelProbeStage.TOOLS))
        assertEquals(CapabilityEvidence.NONE, snapshot.evidenceFor(ModelProbeStage.TEXT_REPLY))
        assertEquals(CapabilityEvidence.NONE, snapshot.evidenceFor(ModelProbeStage.CATALOG_LIST))

        val observed = buildModelAvailabilityFromProbes(
            model = model,
            endpointLocality = ModelEndpointLocality.CLOUD,
            catalogResult = ProviderProbeResult.Listed(count = 5, containsRequestedModel = true),
            replyResult = ProviderProbeResult.Replied("chat-model"),
        )
        assertEquals(CapabilityEvidence.OBSERVED, observed.evidenceFor(ModelProbeStage.CATALOG_LIST))
        assertEquals(CapabilityEvidence.OBSERVED, observed.evidenceFor(ModelProbeStage.TEXT_REPLY))
    }

    @Test
    fun `tools receipt failure is shown as tool axis failure not as reply failure`() {
        val snapshot = modelProbeSnapshot(
            provider = provider,
            model = model,
            entries = listOf(
                ModelCallHealth(
                    providerId = "p1",
                    modelId = "chat-model",
                    role = ModelCallRole.PROVIDER_TEST.name,
                    lastFailureAt = 700L,
                    lastErrorKind = "MODEL",
                    lastCheckKind = CHECK_TOOLS,
                ),
                ModelCallHealth(
                    providerId = "p1",
                    modelId = "chat-model",
                    role = ModelCallRole.CHAT.name,
                    lastSuccessAt = 800L,
                ),
            ),
            now = 1_000L,
        )
        assertEquals(
            CapabilityAxisStatus.ProbeFailed(ModelProbeStage.TOOLS, "MODEL"),
            snapshot.toolCalling,
        )
        assertEquals(CapabilityAxisStatus.Supported, snapshot.textReply)
        assertNull(snapshot.selectionBlockingFailure())
    }

    @Test
    fun `streaming probe is skipped when the provider forbids stream probing`() {
        val streamless = model.copy(supportsStreaming = false)
        val config = provider.copy(models = listOf(streamless))
        assertTrue(canProbeModelStage(config, streamless, ModelProbeStage.TEXT_REPLY))
        assertFalse(canProbeModelStage(config, streamless, ModelProbeStage.STREAMING))
    }
}
