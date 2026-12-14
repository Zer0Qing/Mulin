package io.zer0.muse.ui.onboarding

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirstChatModelSetupTest {
    private val provider = ProviderConfig("test", "Test", baseUrl = "https://provider.invalid/v1", apiKey = "fixture")
    private val chat = Model(id = "chat", providerId = provider.id)

    @Test
    fun freshInstallOpensProviderSetup() {
        val result = setup(emptyList())
        assertEquals(FirstChatModelStatus.NO_PROVIDER, result.status)
        assertNull(result.providerToEdit)
        assertNull(result.providerWithChoices)
    }

    @Test
    fun savedProviderWithoutCredentialsStillNeedsSetup() {
        val incomplete = provider.copy(apiKey = "", models = listOf(chat))
        val result = setup(listOf(incomplete))
        assertEquals(FirstChatModelStatus.PROVIDER_NEEDS_SETUP, result.status)
        assertEquals(incomplete, result.providerToEdit)
        assertNull(result.providerWithChoices)
    }

    @Test
    fun configuredProviderWithoutModelsReopensItsEditor() {
        val result = setup(listOf(provider), provider.id)
        assertEquals(FirstChatModelStatus.NO_CHAT_MODELS, result.status)
        assertEquals(provider, result.providerToEdit)
        assertNull(result.providerWithChoices)
    }

    @Test
    fun discoveredChatModelStillRequiresSelectionInOnboarding() {
        val discovered = provider.copy(models = listOf(chat))
        val result = setup(listOf(discovered), provider.id)
        assertEquals(FirstChatModelStatus.MODEL_NOT_SELECTED, result.status)
        assertEquals(discovered, result.providerWithChoices)
        assertEquals(FirstChatModelStatus.READY, setup(listOf(discovered), provider.id, chat.id).status)
    }

    @Test
    fun disabledModelUsesReplacementProviderAndKeepsItsOwnStatus() {
        val disabledSelection = provider.copy(hiddenModelIds = setOf(chat.id))
        val alternate = provider.copy(id = "alternate", models = listOf(chat.copy(providerId = "alternate")))
        val result = setup(listOf(disabledSelection, alternate), provider.id, chat.id)
        assertEquals(FirstChatModelStatus.MODEL_DISABLED, result.status)
        assertEquals(alternate, result.providerWithChoices)
        assertEquals(disabledSelection, result.providerToEdit)
    }

    @Test
    fun disabledSelectedProviderIsDistinctFromMissingProvider() {
        val disabled = provider.copy(enabled = false, models = listOf(chat))
        assertEquals(FirstChatModelStatus.PROVIDER_DISABLED, setup(listOf(disabled), provider.id, chat.id).status)
        assertEquals(FirstChatModelStatus.MODEL_UNAVAILABLE, setup(emptyList(), provider.id, chat.id).status)
    }

    @Test
    fun unavailableAndNonChatModelsAreExcludedFromReplacementChoices() {
        val invalid = provider.copy(
            models = listOf(
                chat.copy(id = "vision", outputModalities = setOf("image")),
                chat.copy(id = "removed", catalogUnavailable = true),
                chat.copy(id = "hidden"),
                chat.copy(id = " "),
            ),
            hiddenModelIds = setOf("hidden"),
        )
        assertEquals(emptyList<Model>(), invalid.firstChatChoices())
        assertEquals(FirstChatModelStatus.NO_CHAT_MODELS, setup(listOf(invalid), provider.id).status)
        assertEquals(FirstChatModelStatus.MODEL_UNAVAILABLE, setup(listOf(invalid), provider.id, "removed").status)
    }

    @Test
    fun readyConversationBindingKeepsAnExistingRoute() {
        val result = resolveFirstChatModelSetup(listOf(provider), provider.id, chat.id, routeReady = true)
        assertEquals(FirstChatModelStatus.READY, result.status)
        assertNull(result.providerWithChoices)
        assertNull(result.providerToEdit)
    }

    @Test
    fun hiddenProviderIsNotOfferedToOnboardingEditor() {
        val hidden = provider.copy(hiddenFromSettings = true, models = listOf(chat))
        val result = setup(listOf(hidden))
        assertNull(result.providerWithChoices)
        assertNull(result.providerToEdit)
        assertEquals(FirstChatModelStatus.READY, setup(listOf(hidden), provider.id, chat.id).status)
    }

    @Test
    fun unreadableStorageIsDistinctFromEmptyStorage() {
        val result = resolveOnboardingFirstChatModelSetup(emptyList(), unreadable = true, providerId = null, modelId = null)
        assertEquals(FirstChatModelStatus.STORAGE_UNREADABLE, result.status)
        assertNull(result.providerToEdit)
    }

    private fun setup(providers: List<ProviderConfig>, providerId: String? = null, modelId: String? = null) =
        resolveOnboardingFirstChatModelSetup(providers, unreadable = false, providerId = providerId, modelId = modelId)
}
