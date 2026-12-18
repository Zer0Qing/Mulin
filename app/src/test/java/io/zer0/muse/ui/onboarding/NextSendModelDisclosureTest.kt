package io.zer0.muse.ui.onboarding

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextSendModelDisclosureTest {
    private val provider = ProviderConfig("p1", "Provider One", baseUrl = "https://provider.invalid/v1", apiKey = "fixture")
    private val model = Model(id = "chat", name = "Chat One", providerId = "p1")
    private val configured = provider.copy(models = listOf(model))

    @Test
    fun `ready setup stays collapsed when nothing changed`() {
        val setup = resolveOnboardingFirstChatModelSetup(listOf(configured), false, provider.id, model.id)
        val disclosure = resolveNextSendModelDisclosure(setup)
        assertEquals(FirstChatModelStatus.READY, setup.status)
        assertFalse(disclosure.expanded)
        assertTrue(disclosure.ready)
        assertEquals("Chat One", disclosure.modelName)
        assertEquals("Provider One", disclosure.providerName)
        assertNull(disclosure.repairMessage)
    }

    @Test
    fun `first use or selection change expands the target`() {
        val setup = resolveOnboardingFirstChatModelSetup(listOf(configured), false, provider.id, model.id)
        assertTrue(resolveNextSendModelDisclosure(setup, firstUse = true).expanded)
        assertTrue(resolveNextSendModelDisclosure(setup, selectionChanged = true).expanded)
    }

    @Test
    fun `missing model has a repair entry and expands`() {
        val setup = resolveOnboardingFirstChatModelSetup(listOf(configured), false, provider.id, null)
        val disclosure = resolveNextSendModelDisclosure(setup)
        assertEquals(FirstChatModelStatus.MODEL_NOT_SELECTED, setup.status)
        assertTrue(disclosure.expanded)
        assertFalse(disclosure.ready)
        assertNull(disclosure.modelName)
        assertEquals(FirstChatModelStatus.MODEL_NOT_SELECTED.firstChatSetupMessage, disclosure.repairMessage)
    }

    @Test
    fun `revoked workspace permission surfaces its own repair entry`() {
        val setup = resolveOnboardingFirstChatModelSetup(listOf(configured), false, provider.id, model.id)
        val disclosure = resolveNextSendModelDisclosure(setup, workspacePermissionMissing = true)
        assertTrue(disclosure.expanded)
        assertEquals(R.string.audit11_next_send_workspace_revoked, disclosure.repairMessage)
    }
}
