package io.zer0.muse.data.miniphone

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniPhoneChatBindingTest {
    private val model = Model(id = "x", providerId = "p")
    private val provider = ProviderConfig(id = "p", displayName = "Test", models = listOf(model), allowMissingApiKey = true)

    @Test
    fun replacementWithSameIdsChangesIdentity() {
        val original = checkNotNull(provider.chatBinding("x"))
        assertNotEquals(original, provider.copy(baseUrl = "https://example.invalid").chatBinding("x"))
        assertNotEquals(original, provider.copy(models = listOf(model.copy(name = "new"))).chatBinding("x"))
    }

    @Test
    fun missingHiddenDisabledOrUnauthorizedModelHasNoRoute() {
        assertNull(provider.copy(enabled = false).chatBinding("x"))
        assertNull(provider.copy(models = emptyList()).chatBinding("x"))
        assertNull(provider.copy(hiddenModelIds = setOf("x")).chatBinding("x"))
        assertNull(provider.copy(allowMissingApiKey = false).chatBinding("x"))
        assertNull(provider.copy(models = listOf(model, model)).chatBinding("x"))
        assertNull(provider.copy(models = listOf(model.copy(providerId = "q"))).chatBinding("x"))
    }
}
