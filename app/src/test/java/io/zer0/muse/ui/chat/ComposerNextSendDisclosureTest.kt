package io.zer0.muse.ui.chat

import io.zer0.ai.core.ModelReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerNextSendDisclosureTest {
    private val next = ModelReference("p1", "new")
    private val actual = ModelReference("p1", "old")

    @Test
    fun `composer target stays hidden when actual model already matches next send`() {
        val resolution = LastAssistantModelResolution.Resolved(actual)
        assertFalse(
            shouldShowComposerSendTarget(actual, resolution, missingModel = false, workspaceRevoked = false, firstUse = false),
        )
    }

    @Test
    fun `composer target expands on first use missing model selection change or unknown actual`() {
        val resolved = LastAssistantModelResolution.Resolved(actual)
        assertTrue(shouldShowComposerSendTarget(next, resolved, false, false, firstUse = true))
        assertTrue(shouldShowComposerSendTarget(next, resolved, missingModel = true, workspaceRevoked = false, firstUse = false))
        assertTrue(shouldShowComposerSendTarget(next, resolved, missingModel = false, workspaceRevoked = true, firstUse = false))
        assertTrue(shouldShowComposerSendTarget(next, resolved, false, false, firstUse = false))
        assertTrue(
            shouldShowComposerSendTarget(
                next,
                LastAssistantModelResolution.Unknown("new", "AMBIGUOUS_PROVIDER"),
                missingModel = false,
                workspaceRevoked = false,
                firstUse = false,
            ),
        )
        assertFalse(
            shouldShowComposerSendTarget(next, LastAssistantModelResolution.NoReply, false, false, firstUse = false),
        )
        assertFalse(
            shouldShowComposerSendTarget(
                next,
                resolved,
                missingModel = false,
                workspaceRevoked = false,
                firstUse = true,
                showDisclosure = false,
            ),
        )
        assertTrue(
            shouldShowComposerSendTarget(
                next,
                resolved,
                missingModel = true,
                workspaceRevoked = false,
                firstUse = false,
                showDisclosure = false,
            ),
        )
        assertTrue(
            shouldShowComposerSendTarget(
                next, LastAssistantModelResolution.Resolved(next), false, false, firstUse = false, auxiliaryPending = true,
            ),
        )
    }

    @Test
    fun `private attachment blocks auxiliary vision while other auxiliary services remain visible`() {
        val blocked = resolveComposerAuxiliaryPlan(
            mainSupportsVision = false,
            hasPendingImages = true,
            visionHelperEnabled = true,
            privateAttachmentBlocksAuxiliary = true,
            webSearchEnabled = true,
            speechConfigured = true,
        )
        assertFalse(blocked.visionHelperPlanned)
        assertTrue(blocked.visionHelperBlockedByPrivacy)
        assertTrue(blocked.webSearchPlanned)
        assertTrue(blocked.speechPlanned)

        val planned = resolveComposerAuxiliaryPlan(
            mainSupportsVision = false,
            hasPendingImages = true,
            visionHelperEnabled = true,
            privateAttachmentBlocksAuxiliary = false,
            webSearchEnabled = false,
            speechConfigured = false,
        )
        assertTrue(planned.visionHelperPlanned)
        assertFalse(planned.visionHelperBlockedByPrivacy)
    }

    @Test
    fun `no image helper is planned when the main model sees images or helper is off`() {
        val directVision = resolveComposerAuxiliaryPlan(
            mainSupportsVision = true,
            hasPendingImages = true,
            visionHelperEnabled = true,
            privateAttachmentBlocksAuxiliary = false,
            webSearchEnabled = false,
            speechConfigured = false,
        )
        assertFalse(directVision.visionHelperPlanned)

        val helperOff = resolveComposerAuxiliaryPlan(
            mainSupportsVision = false,
            hasPendingImages = true,
            visionHelperEnabled = false,
            privateAttachmentBlocksAuxiliary = false,
            webSearchEnabled = false,
            speechConfigured = false,
        )
        assertFalse(helperOff.visionHelperPlanned)
        assertFalse(helperOff.visionHelperBlockedByPrivacy)
        assertEquals(plannedCount(directVision), plannedCount(helperOff))
    }

    private fun plannedCount(plan: ComposerAuxiliaryPlan): Int =
        listOf(plan.visionHelperPlanned, plan.webSearchPlanned, plan.speechPlanned).count { it }
}
