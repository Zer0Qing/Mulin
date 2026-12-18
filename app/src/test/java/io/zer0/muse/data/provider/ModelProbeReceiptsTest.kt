package io.zer0.muse.data.provider

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.data.routing.ModelCallHealth
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.vision.VISION_IMAGE_REFUSED
import io.zer0.muse.data.routing.ModelCallRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelProbeReceiptsTest {
    private val model = Model(id = "shared", name = "Same Name", providerId = "vendor-a")
    private val provider = ProviderConfig(
        id = "vendor-a", displayName = "Vendor A", type = ProviderType.OPENAI, baseUrl = "http://127.1.2.3",
    )

    @Test
    fun successfulDirectoryDoesNotOverrideExactModelReplyFailure() {
        val snapshot = modelProbeSnapshot(
            provider, model, listOf(
                health(ModelCallRole.MODEL_CATALOG_PROBE, lastSuccess = 800L),
                health(ModelCallRole.CHAT, providerId = "vendor-b", lastSuccess = 999L),
                health(ModelCallRole.CHAT, lastFailure = 900L, reason = "NETWORK"),
                health(ModelCallRole.PROVIDER_TEST, lastSuccess = 998L, checkKind = "LIST"),
            ), now = 1_000L,
        )
        assertEquals(ModelEndpointLocality.LOCAL, snapshot.endpointLocality)
        assertEquals(CapabilityAxisStatus.Supported, snapshot.catalogVisible)
        assertEquals("NETWORK", snapshot.selectionBlockingFailure()?.reason)
        assertEquals(CapabilityAxisStatus.Unknown, snapshot.streaming)
    }

    @Test
    fun explicitReplySuccessRecoversSelectionAndLeavesStreamFailureVisible() {
        val snapshot = modelProbeSnapshot(
            provider, model, listOf(
                health(ModelCallRole.CHAT, lastFailure = 500L, reason = "AUTH"),
                health(ModelCallRole.PROVIDER_TEST, lastSuccess = 600L, checkKind = "CHAT"),
                health(ModelCallRole.MODEL_STREAM_PROBE, lastFailure = 650L, reason = "STREAM_UNCONFIRMED"),
            ), now = 700L,
        )
        assertEquals(CapabilityAxisStatus.Supported, snapshot.textReply)
        assertNull(snapshot.selectionBlockingFailure())
        assertEquals(listOf(ModelProbeStage.STREAMING), snapshot.failedStages.map { it.stage })
    }

    @Test
    fun modelMissingFromCatalogRemainsDistinctFromFailedProbe() {
        val snapshot = buildModelAvailabilityFromProbes(
            model, ModelEndpointLocality.CLOUD,
            catalogResult = ProviderProbeResult.Listed(4, containsRequestedModel = false),
        )
        assertEquals(CapabilityAxisStatus.Unsupported, snapshot.catalogVisible)
        assertEquals(CapabilityAxisStatus.Unknown, snapshot.textReply)
        assertEquals(ModelEndpointLocality.CLOUD, classifyEndpointLocality("https://fcloud.example.test"))
    }

    @Test
    fun observedVisionFailureDoesNotBecomeAReplyFailureOrEraseTheManualCapability() {
        val declared = model.copy(
            supportsVision = true,
            inputModalities = setOf("text", "image"),
            userEdited = true,
            editedFields = setOf(ModelEditField.VISION),
        )
        val receipts = listOf(
            health(ModelCallRole.VISION, lastSuccess = 997L),
            health(ModelCallRole.VISION, lastSuccess = 999L, providerId = "other", checkKind = ModelCallHealthStore.CHECK_VISIBLE_VISION),
            health(ModelCallRole.VISION, lastFailure = 800L, reason = VISION_IMAGE_REFUSED, checkKind = ModelCallHealthStore.CHECK_VISIBLE_VISION),
            health(ModelCallRole.MODEL_CATALOG_PROBE, lastSuccess = 900L),
            health(ModelCallRole.CHAT, lastSuccess = 901L),
        )
        val evidence = modelProbeSnapshot(provider, declared, receipts, now = 1000L)

        assertEquals(CapabilityAxisStatus.ProbeFailed(ModelProbeStage.IMAGE_INPUT, VISION_IMAGE_REFUSED), evidence.imageInput)
        assertEquals(800L, evidence.observedAt[ModelProbeStage.IMAGE_INPUT])
        assertEquals(CapabilityAxisStatus.Supported, evidence.catalogVisible)
        assertEquals(CapabilityAxisStatus.Supported, evidence.textReply)
        assertNull(evidence.selectionBlockingFailure())
        val old = modelProbeSnapshot(provider, declared, receipts.take(1), now = 1000L)
        assertEquals(CapabilityAxisStatus.Supported, old.imageInput)
        assertNull(old.observedAt[ModelProbeStage.IMAGE_INPUT])

        val refreshed = mergeDiscoveredModels(
            provider.copy(models = listOf(declared)),
            listOf(model.copy(supportsVision = false), Model(id = "added", providerId = "other")),
        )
        assertEquals(declared, refreshed.first())
        assertEquals("added", refreshed.last().id)
        assertEquals(provider.id, refreshed.last().providerId)
    }

    @Test
    fun replyReceiptIsNotCatalogEvidence() {
        val reference = ModelReference(provider.id, model.id)
        ModelCallHealthStore.resetForTests()
        try {
            recordModelCatalogProbe(reference, ProviderProbeResult.Replied(model.id))
            assertNull(ModelCallHealthStore.lastFor(provider.id, model.id, ModelCallRole.MODEL_CATALOG_PROBE))
            val snapshot = buildModelAvailabilityFromProbes(
                model, ModelEndpointLocality.LOCAL, catalogResult = ProviderProbeResult.Replied(model.id),
            )
            assertEquals(CapabilityAxisStatus.Unknown, snapshot.catalogVisible)
        } finally {
            ModelCallHealthStore.resetForTests()
        }
    }

    @Test
    fun explicitlyDisabledVisionWinsOverTheSameModelHistoricalSuccess() {
        val enabled = model.copy(supportsVision = true, inputModalities = setOf("text", "image"))
        val disabled = enabled.copy(
            supportsVision = false,
            inputModalities = setOf("text"),
            userEdited = true,
            editedFields = setOf(ModelEditField.VISION),
        )
        val entries = listOf(
            health(ModelCallRole.VISION, lastSuccess = 600L, checkKind = ModelCallHealthStore.CHECK_VISIBLE_VISION),
            health(ModelCallRole.CHAT, lastSuccess = 700L),
        )

        val active = modelProbeSnapshot(provider, enabled, entries, now = 800L)
        assertEquals(CapabilityAxisStatus.Supported, active.imageInput)
        assertEquals(600L, active.observedAt[ModelProbeStage.IMAGE_INPUT])

        val edited = modelProbeSnapshot(provider, disabled, entries, now = 800L)
        assertEquals(CapabilityAxisStatus.Unsupported, edited.imageInput)
        assertNull(edited.observedAt[ModelProbeStage.IMAGE_INPUT])
        assertEquals(CapabilityAxisStatus.Supported, edited.textReply)
        assertEquals(700L, edited.observedAt[ModelProbeStage.TEXT_REPLY])
    }

    private fun health(
        role: ModelCallRole,
        providerId: String = provider.id,
        lastSuccess: Long? = null,
        lastFailure: Long? = null,
        reason: String? = null,
        checkKind: String? = null,
    ) = ModelCallHealth(
        providerId = providerId, modelId = model.id, role = role.name,
        lastSuccessAt = lastSuccess, lastFailureAt = lastFailure, lastErrorKind = reason, lastCheckKind = checkKind,
    )
}
