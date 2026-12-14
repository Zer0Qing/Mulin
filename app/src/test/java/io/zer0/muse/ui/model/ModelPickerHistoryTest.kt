package io.zer0.muse.ui.model

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.AppJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPickerHistoryTest {
    private val a = ModelReference("provider/a", "same/model")
    private val b = ModelReference("provider/b", "same/model")

    @Test
    fun storesIndependentPairsAndMakesRepeatedFavoriteWritesIdempotent() {
        val history = ModelPickerHistory().setFavorite(a, true).setFavorite(b, true).setFavorite(a, true)
        val decoded = AppJson.decodeFromString(
            ModelPickerHistory.serializer(),
            AppJson.encodeToString(ModelPickerHistory.serializer(), history),
        )
        assertEquals(setOf(a, b), decoded.favorites.map { it.reference() }.toSet())
        assertEquals(setOf(b), decoded.setFavorite(a, false).favorites.map { it.reference() }.toSet())
        assertTrue(decoded.recent.isEmpty())
    }

    @Test
    fun successfulSelectionsMoveToFrontWithoutMultiplyingEntries() {
        val history = ModelPickerHistory().recordApplied(a).recordApplied(b).recordApplied(a)
        assertEquals(listOf(a, b), history.recent.map { it.reference() })
        assertTrue(history.favorites.isEmpty())
        val filled = (1..30).fold(history) { state, n -> state.recordApplied(ModelReference("alpha", "model-$n")) }
        assertEquals(24, filled.recent.size)
        assertEquals(ModelReference("alpha", "model-30"), filled.recent.first().reference())
    }

    @Test
    fun deletingAProviderOrHidingItsModelRemovesOnlyTheExactSavedReference() {
        val history = ModelPickerHistory().setFavorite(a, true).setFavorite(b, true).recordApplied(a).recordApplied(b)
        val afterProviderRemoval = history.removeUnavailable(mapOf(a.providerId to emptySet()))
        assertEquals(listOf(a), afterProviderRemoval.recent.map { it.reference() })
        assertEquals(setOf(a), afterProviderRemoval.favorites.map { it.reference() }.toSet())
        val afterModelRemoval = afterProviderRemoval.removeUnavailable(mapOf(a.providerId to setOf(a.modelId)))
        assertTrue(afterModelRemoval.recent.isEmpty())
        assertTrue(afterModelRemoval.favorites.isEmpty())
    }

    @Test
    fun scopesOnlyChangeDraftRoutingWhenTheConversationInheritsTheTarget() {
        assertTrue(ChatModelScope.SESSION.affectsSession(hasSessionOverride = true, hasAssistantBinding = true))
        assertFalse(ChatModelScope.ASSISTANT.affectsSession(hasSessionOverride = true, hasAssistantBinding = false))
        assertTrue(ChatModelScope.ASSISTANT.affectsSession(hasSessionOverride = false, hasAssistantBinding = true))
        assertFalse(ChatModelScope.GLOBAL.affectsSession(hasSessionOverride = false, hasAssistantBinding = true))
        assertTrue(ChatModelScope.GLOBAL.affectsSession(hasSessionOverride = false, hasAssistantBinding = false))
    }

    @Test
    fun unavailableExactReferenceDoesNotFallThroughToAProviderWithTheSameModelId() {
        val modelA = Model(id = a.modelId, providerId = a.providerId)
        val providerA = ProviderConfig(a.providerId, "A", models = listOf(modelA), allowMissingApiKey = true)
        val modelB = Model(id = b.modelId, providerId = b.providerId)
        val providerB = ProviderConfig(b.providerId, "B", models = listOf(modelB), allowMissingApiKey = true)
        assertEquals(modelB, listOf(providerA, providerB).selectableChatModel(b))
        assertNull(listOf(providerA).selectableChatModel(b))
        assertNull(listOf(providerA, providerB.copy(enabled = false)).selectableChatModel(b))
        assertNull(listOf(providerA, providerB.copy(hiddenModelIds = setOf(b.modelId))).selectableChatModel(b))
        assertNull(listOf(providerB.copy(models = listOf(modelB.copy(catalogUnavailable = true)))).selectableChatModel(b))
    }
}
