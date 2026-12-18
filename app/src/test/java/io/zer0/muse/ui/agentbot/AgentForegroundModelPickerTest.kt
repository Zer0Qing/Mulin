package io.zer0.muse.ui.agentbot

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.ui.model.ChatModelScope
import io.zer0.muse.ui.model.affectsSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentForegroundModelPickerTest {
    private val modelId = "shared-model"
    private val inherited = ModelReference("global", "default-model")
    private val providers = listOf("first", "second").map { id ->
        ProviderConfig(
            id, id, allowMissingApiKey = true,
            models = listOf(Model(id = modelId, providerId = id)),
        )
    }

    @Test
    fun persistedRouteKeepsItsExactProviderWhenModelIdsOverlap() {
        val binding = AgentModelRouter.Binding("second", modelId)
        assertEquals(ModelReference("second", modelId), binding.resolveForegroundReference(providers, inherited))
        assertNull(binding.resolveForegroundReference(providers.take(1), inherited))
    }

    @Test
    fun onlyAnInheritedRouteUsesTheDefaultSelectionMark() {
        val inheritedBinding: AgentModelRouter.Binding? = null
        assertEquals(inherited, inheritedBinding.resolveForegroundReference(providers, inherited))
        assertNull(AgentModelRouter.Binding(modelId = modelId).resolveForegroundReference(providers, inherited))
    }

    @Test
    fun defaultChangesOnlyAffectDraftsThatRouteThroughThem() {
        assertTrue(ChatModelScope.AGENT_FOREGROUND.affectsSession(hasSessionOverride = true, hasAssistantBinding = true))
        assertFalse(ChatModelScope.ASSISTANT.affectsSession(hasSessionOverride = true, hasAssistantBinding = false))
        assertTrue(ChatModelScope.ASSISTANT.affectsSession(hasSessionOverride = false, hasAssistantBinding = true))
        assertFalse(ChatModelScope.GLOBAL.affectsSession(hasSessionOverride = true, hasAssistantBinding = false))
        assertFalse(ChatModelScope.GLOBAL.affectsSession(hasSessionOverride = false, hasAssistantBinding = true))
        assertTrue(ChatModelScope.GLOBAL.affectsSession(hasSessionOverride = false, hasAssistantBinding = false))
    }
}
