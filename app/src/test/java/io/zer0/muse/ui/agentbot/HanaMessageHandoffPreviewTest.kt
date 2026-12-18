package io.zer0.muse.ui.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HanaMessageHandoffPreviewTest {
    private fun handoff(
        assistantId: String = "assistant-1",
        assistantName: String = "同名助手",
        sessionId: String = "session-1",
        sourceSessionId: String = "source-session-1",
        messageId: String = "message-1",
        variantGroupId: String? = "variant-1",
        variantIndex: Int = 0,
        variantCount: Int = 2,
        materialId: String = "material-1",
        materialName: String = "会议纪要.pdf",
        phase: HanaHandoffPhase = HanaHandoffPhase.READY,
    ) = HanaMessageHandoff(
        assistantId = assistantId,
        assistantName = assistantName,
        sessionId = sessionId,
        sourceSessionId = sourceSessionId,
        spaceId = "space-1",
        sourceMessageId = messageId,
        sourceVariantGroupId = variantGroupId,
        sourceVariantIndex = variantIndex,
        sourceVariantCount = variantCount,
        sourceSeq = 12L,
        sourceText = "整理成下周待办，标出负责人和截止日期。",
        materials = listOf(HanaHandoffMaterial(materialId, materialName, "attachments/$materialName")),
        images = emptyList(),
        generation = 7L,
        phase = phase,
    )

    @Test
    fun backgroundOffStillAllowsPlanPreviewAndPlanRequest() {
        val draft = handoff()

        assertFalse(HanaGoalExecutionState(backgroundEnabled = false).canExecute)
        assertTrue(HanaGoalExecutionState(backgroundEnabled = true).canExecute)
        assertTrue(draft.confirmAllowed(null))
        assertTrue(draft.loadingForConfirmation(null).phase == HanaHandoffPhase.SUBMITTING)
    }

    @Test
    fun backgroundWorkIsRequiredOnlyToExecuteAnOriginBoundHandoffPlan() {
        val off = HanaGoalExecutionState(backgroundEnabled = false)
        val on = HanaGoalExecutionState(backgroundEnabled = true, enabledEpoch = 7)

        assertTrue(handoff().confirmAllowed(null))
        assertFalse(goalPlanAdmissionAllowed(false, false, on))
        assertTrue(goalPlanAdmissionAllowed(true, false, off))
        assertFalse(goalPlanAdmissionAllowed(true, true, null))
        assertFalse(goalPlanAdmissionAllowed(true, true, off))
        assertTrue(goalPlanAdmissionAllowed(true, true, on))
        assertTrue(goalPlanAdmissionAllowed(true, true, on, 7))
        assertFalse(goalPlanAdmissionAllowed(true, true, on, 5))
    }

    @Test
    fun cancelHasNoSideEffectBeforeSubmitAndKeepsInFlightRequest() {
        val ready = handoff()
        val submitting = ready.copy(phase = HanaHandoffPhase.SUBMITTING)

        assertNull(ready.cancelled())
        assertEquals(submitting, submitting.cancelled())
        assertTrue(ready.confirmAllowed(null))
    }

    @Test
    fun doubleConfirmKeepsOneStableRequestAndBlocksDuplicateExecution() {
        val ready = handoff()
        val first = ready.loadingForConfirmation(null)
        val second = first.loadingForConfirmation(ready.key)

        assertEquals(first, second)
        assertFalse(first.confirmAllowed(ready.key))
        assertFalse(hanaGoalExecutionAllowed(accepted = false, materialsAvailable = true, inFlight = true))
    }

    @Test
    fun invalidMaterialBlocksExecutionWhilePlanRemainsViewable() {
        val context = HanaGoalPlanContext(
            targetAssistantName = "同名助手",
            sourceSeq = 12L,
            sourceText = "整理会议纪要",
            materials = listOf(HanaHandoffMaterial("material-1", "会议纪要.pdf", "attachments/会议纪要.pdf")),
            imageCount = 0,
            materialsAvailable = false,
        )

        assertFalse(context.materialsAvailable)
        assertFalse(hanaGoalExecutionAllowed(accepted = false, materialsAvailable = context.materialsAvailable, inFlight = false))
    }

    @Test
    fun sameDisplayNamesUseStableObjectIds() {
        val first = handoff()
        val anotherMessage = handoff(messageId = "message-2")
        val anotherAssistant = handoff(assistantId = "assistant-2")
        val anotherMaterial = handoff(materialId = "material-2")
        val anotherSourceSession = handoff(sourceSessionId = "source-session-2")
        val anotherVariant = handoff(variantIndex = 1)

        assertNotEquals(first.key, anotherMessage.key)
        assertNotEquals(first.key, anotherAssistant.key)
        assertNotEquals(first.key, anotherMaterial.key)
        assertNotEquals(first.key, anotherSourceSession.key)
        assertNotEquals(first.key, anotherVariant.key)
    }

    @Test
    fun acceptedPlanShowsProgressInsteadOfExecutingAgain() {
        assertFalse(hanaGoalExecutionAllowed(accepted = true, materialsAvailable = true, inFlight = false))
        assertTrue(hanaGoalExecutionAllowed(accepted = false, materialsAvailable = true, inFlight = false))
    }

    @Test
    fun unconfirmedSubmitReturnsToRetryablePreview() {
        val submitting = handoff(phase = HanaHandoffPhase.SUBMITTING)

        assertEquals(HanaHandoffPhase.READY, submitting.failed().phase)
        assertTrue(submitting.failed().confirmAllowed(null))
        assertEquals(handoff(), handoff().failed())
    }
}
