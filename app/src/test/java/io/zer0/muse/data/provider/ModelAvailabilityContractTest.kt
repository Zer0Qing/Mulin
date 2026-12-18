package io.zer0.muse.data.provider

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ReasoningLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelAvailabilityContractTest {

    @Test
    fun `five axis snapshot preserves independent probe failure stages without fabricating support`() {
        val model = Model(
            id = "demo-chat",
            name = "Demo Chat",
            providerId = "provider-a",
            supportsStreaming = true,
            supportsVision = false,
        )

        val snapshot = buildModelAvailabilityFromProbes(
            model = model,
            endpointLocality = ModelEndpointLocality.CLOUD,
            catalogResult = ProviderProbeResult.Listed(count = 5),
            replyResult = ProviderProbeResult.Failed(ProviderProbeFailure.RATE_LIMIT),
            streamResult = ProviderStreamProbeResult.Failed(ProviderProbeFailure.TIMEOUT),
            imageInputProbe = CapabilityAxisStatus.ProbeFailed(
                stage = ModelProbeStage.IMAGE_INPUT,
                reason = "UNSUPPORTED_IMAGE_PART",
            ),
            audioInputProbe = null,
        )

        assertEquals(CapabilityAxisStatus.Supported, snapshot.catalogVisible)
        assertEquals(
            CapabilityAxisStatus.ProbeFailed(ModelProbeStage.TEXT_REPLY, "RATE_LIMIT"),
            snapshot.textReply,
        )
        assertEquals(
            CapabilityAxisStatus.ProbeFailed(ModelProbeStage.STREAMING, "TIMEOUT"),
            snapshot.streaming,
        )
        assertEquals(
            CapabilityAxisStatus.ProbeFailed(ModelProbeStage.IMAGE_INPUT, "UNSUPPORTED_IMAGE_PART"),
            snapshot.imageInput,
        )
        assertEquals(CapabilityAxisStatus.Unknown, snapshot.audioInput)
        assertFalse(snapshot.isReachableForText)
        assertEquals(3, snapshot.failedStages.size)
        assertEquals(6, snapshot.toProbeSummary().size)
    }

    @Test
    fun `five axis snapshot respects manual vision edit without runtime probe`() {
        val manuallyDisabledVision = Model(
            id = "vision-override",
            providerId = "provider-a",
            supportsVision = false,
            inputModalities = setOf("text"),
            userEdited = true,
            editedFields = setOf(ModelEditField.VISION),
        )

        val snapshot = buildModelAvailabilityFromProbes(
            model = manuallyDisabledVision,
            endpointLocality = ModelEndpointLocality.CLOUD,
            catalogResult = ProviderProbeResult.Listed(count = 1),
            replyResult = ProviderProbeResult.Replied("vision-override"),
            streamResult = ProviderStreamProbeResult.Verified,
        )

        assertTrue(snapshot.isReachableForText)
        assertEquals(CapabilityAxisStatus.Supported, snapshot.streaming)
        assertEquals(CapabilityAxisStatus.Unsupported, snapshot.imageInput)
        assertEquals(CapabilityAxisStatus.Unknown, snapshot.audioInput)
    }

    @Test
    fun `catalog merge preserves manual overrides and surfaces pending diffs`() {
        val existingEdited = Model(
            id = "gpt-test",
            name = "GPT Test",
            providerId = "provider-1",
            contextWindow = 128_000,
            supportsVision = true,
            supportsStreaming = true,
            inputModalities = setOf("text", "image"),
            userEdited = true,
            editedFields = setOf(ModelEditField.VISION, ModelEditField.CONTEXT),
        )
        val userAddedOffline = Model(
            id = "custom-local-model",
            name = "Custom Local",
            providerId = "provider-1",
            userAdded = true,
        )
        val staleCatalogModel = Model(
            id = "deprecated-model",
            name = "Deprecated",
            providerId = "provider-1",
        )

        val refreshedIncoming = Model(
            id = "gpt-test",
            name = "GPT Test",
            providerId = "provider-1",
            contextWindow = 64_000,
            supportsVision = false,
            supportsStreaming = false,
            inputModalities = setOf("text"),
        )
        val brandNewIncoming = Model(
            id = "gpt-new",
            name = "GPT New",
            providerId = "provider-1",
        )

        val result = mergeCatalogPreservingManualOverrides(
            existingModels = listOf(existingEdited, userAddedOffline, staleCatalogModel),
            refreshedCatalog = listOf(refreshedIncoming, brandNewIncoming),
        )

        val mergedTest = result.mergedModels.first { it.id == "gpt-test" }
        assertTrue(mergedTest.supportsVisionInput())
        assertEquals(128_000, mergedTest.contextWindow)
        assertFalse(mergedTest.supportsStreaming)

        assertTrue(result.mergedModels.any { it.id == "custom-local-model" })
        assertFalse(result.mergedModels.any { it.id == "deprecated-model" })
        assertEquals(listOf("gpt-new"), result.addedModelIds)
        assertEquals(listOf("custom-local-model", "deprecated-model"), result.removedFromCatalogIds)

        val diffForTest = result.pendingDiffs.single { it.modelId == "gpt-test" }
        val visionDiff = diffForTest.fieldDiffs.single { it.field == ModelEditField.VISION }
        val contextDiff = diffForTest.fieldDiffs.single { it.field == ModelEditField.CONTEXT }
        val streamDiff = diffForTest.fieldDiffs.single { it.field == ModelEditField.STREAMING }

        assertTrue(visionDiff.preservedManualOverride)
        assertTrue(contextDiff.preservedManualOverride)
        assertFalse(streamDiff.preservedManualOverride)
    }

    @Test
    fun `endpoint locality classifies local lan and cloud addresses accurately`() {
        assertEquals(ModelEndpointLocality.LOCAL, classifyEndpointLocality("http://127.0.0.1:11434/v1"))
        assertEquals(ModelEndpointLocality.LOCAL, classifyEndpointLocality("http://localhost:8080"))
        assertEquals(ModelEndpointLocality.LOCAL, classifyEndpointLocality("http://[::1]:11434/v1"))
        assertEquals(ModelEndpointLocality.LOCAL, classifyEndpointLocality("http://10.0.2.2:11434"))

        assertEquals(ModelEndpointLocality.LAN, classifyEndpointLocality("http://192.168.1.42:11434/v1"))
        assertEquals(ModelEndpointLocality.LAN, classifyEndpointLocality("http://10.20.30.40:8000/v1"))
        assertEquals(ModelEndpointLocality.LAN, classifyEndpointLocality("http://172.16.0.9:8080"))
        assertEquals(ModelEndpointLocality.LAN, classifyEndpointLocality("http://studio.local:11434"))

        assertEquals(ModelEndpointLocality.CLOUD, classifyEndpointLocality("https://api.openai.com/v1"))
        assertEquals(ModelEndpointLocality.CLOUD, classifyEndpointLocality("https://172.32.0.1/v1"))
        assertEquals(ModelEndpointLocality.CLOUD, classifyEndpointLocality(""))
    }

    @Test
    fun `model switch receipt applies on next turn and reports thinking fallback only when tier changes`() {
        val current = Model(
            id = "reasoner-pro",
            name = "Reasoner Pro",
            providerId = "cloud-1",
            abilities = setOf(ModelAbility.REASONING),
        )
        val targetLowerReasoning = Model(
            id = "reasoner-lite",
            name = "Reasoner Lite",
            providerId = "cloud-1",
            abilities = setOf(ModelAbility.REASONING),
        )

        val fallbackReceipt = evaluateModelSwitch(
            ModelSwitchRequest(
                currentModel = current,
                targetModel = targetLowerReasoning,
                targetLocality = ModelEndpointLocality.CLOUD,
                targetReachable = true,
                targetSupportedThinkingLevels = setOf(ReasoningLevel.OFF, ReasoningLevel.LOW, ReasoningLevel.MEDIUM),
                activeThinkingLevel = ReasoningLevel.HIGH,
                isStreamingInProgress = true,
                hasDraftText = true,
                pendingAttachmentCount = 2,
                switchedAtEpochMs = 1_700_000_000_000L,
            ),
        )

        assertEquals(ModelSwitchOutcome.APPLIED_NEXT_TURN, fallbackReceipt.outcome)
        assertEquals("下一条消息使用 Reasoner Lite", fallbackReceipt.receiptLabel)
        assertTrue(fallbackReceipt.appliesOnNextTurn)
        assertTrue(fallbackReceipt.deferredUntilStreamEnds)
        assertTrue(fallbackReceipt.preservesDraftAndAttachments)
        assertFalse(fallbackReceipt.silentlySwappedToCloud)
        val fallback = fallbackReceipt.thinkingFallback
        assertNotNull(fallback)
        assertEquals(ReasoningLevel.HIGH, fallback?.requested)
        assertEquals(ReasoningLevel.MEDIUM, fallback?.effective)

        val plainModel = Model(
            id = "plain-chat",
            name = "Plain Chat",
            providerId = "cloud-1",
            abilities = emptySet(),
        )
        val noChangeReceipt = evaluateModelSwitch(
            ModelSwitchRequest(
                currentModel = current,
                targetModel = plainModel,
                targetLocality = ModelEndpointLocality.CLOUD,
                targetReachable = true,
                targetSupportedThinkingLevels = setOf(ReasoningLevel.OFF),
                activeThinkingLevel = ReasoningLevel.OFF,
                isStreamingInProgress = false,
                hasDraftText = false,
                pendingAttachmentCount = 0,
                switchedAtEpochMs = 1_700_000_001_000L,
            ),
        )

        assertEquals(ModelSwitchOutcome.APPLIED_NEXT_TURN, noChangeReceipt.outcome)
        assertNull(noChangeReceipt.thinkingFallback)
    }

    @Test
    fun `unreachable lan model never swaps silently to cloud and preserves draft`() {
        val currentCloud = Model(id = "cloud-a", name = "Cloud A", providerId = "cloud")
        val targetLan = Model(id = "ollama-qwen", name = "Qwen Local LAN", providerId = "lan")

        val receipt = evaluateModelSwitch(
            ModelSwitchRequest(
                currentModel = currentCloud,
                targetModel = targetLan,
                targetLocality = ModelEndpointLocality.LAN,
                targetReachable = false,
                targetSupportedThinkingLevels = setOf(ReasoningLevel.OFF),
                activeThinkingLevel = ReasoningLevel.OFF,
                isStreamingInProgress = false,
                hasDraftText = true,
                pendingAttachmentCount = 1,
                switchedAtEpochMs = 1_700_000_002_000L,
            ),
        )

        assertEquals(ModelSwitchOutcome.FAILED_ENDPOINT_UNREACHABLE, receipt.outcome)
        assertEquals("cloud-a", receipt.effectiveModelId)
        assertFalse(receipt.appliesOnNextTurn)
        assertTrue(receipt.preservesDraftAndAttachments)
        assertTrue(receipt.offersConnectionTest)
        assertFalse(receipt.silentlySwappedToCloud)
        assertNotNull(receipt.failureReason)
    }

    @Test
    fun `offline remote save target fails explicitly without modifying local config`() {
        val localOnly = evaluateConfigSaveTarget(
            crossDeviceAvailable = false,
            selectedTarget = ConfigSaveTarget.REMOTE_BRIDGE,
            remoteOnline = false,
        )
        assertFalse(localOnly.showTargetSelector)
        assertEquals(ConfigSaveTarget.LOCAL_DEVICE, localOnly.effectiveTarget)
        assertTrue(localOnly.allowSave)
        assertTrue(localOnly.modifiesLocalConfig)

        val remoteOffline = evaluateConfigSaveTarget(
            crossDeviceAvailable = true,
            selectedTarget = ConfigSaveTarget.REMOTE_BRIDGE,
            remoteOnline = false,
        )
        assertTrue(remoteOffline.showTargetSelector)
        assertFalse(remoteOffline.allowSave)
        assertFalse(remoteOffline.modifiesLocalConfig)
        assertNotNull(remoteOffline.failureReason)
    }
}
