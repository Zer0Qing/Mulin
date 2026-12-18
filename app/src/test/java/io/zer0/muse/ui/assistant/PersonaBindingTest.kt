package io.zer0.muse.ui.assistant

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.chat.resolveRequestedModelBinding
import io.zer0.muse.worldbook.WorldBookEntryEntity
import io.zer0.muse.worldbook.WorldBookRepository
import io.zer0.muse.worldbook.activationIssue
import io.zer0.muse.worldbook.withEditedTriggers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaBindingTest {
    @Test
    fun duplicateModelIdsResolveWithinTheSelectedProvider() {
        val providers = listOf("A", "B").map { id ->
            ProviderConfig(
                id, id, baseUrl = "https://fixture.invalid/v1", allowMissingApiKey = true,
                models = listOf(Model("model", "display-$id", id)),
            )
        }
        val assistant = AssistantEntity("one", "One", providerId = "B", modelId = "model")
        assertEquals("B", assistant.exclusiveProvider(providers)?.id)
        assertEquals("display-B", assistant.exclusiveModelName(providers))
        val remaining = providers.take(1)
        assertNull(assistant.exclusiveProvider(remaining))
        assertNull(assistant.exclusiveModelName(remaining))
        assertTrue(resolveRequestedModelBinding(remaining, assistant.providerId, assistant.modelId).providerMissing)
        assertEquals("model", assistant.modelId)
        assertEquals("display-A", assistant.copy(providerId = null).exclusiveModelName(providers))
    }

    @Test
    fun permanentWorldBookEntryRetainsEditedRegexAndDepthWhenReopened() {
        val item = WorldBookEntryEntity("id", "book", content = "entry", keywordsJson = """["old"]""")
        val saved = item.withEditedTriggers("a{1,3}", regex = true, depth = 7, always = true)
        assertEquals(listOf("a{1,3}"), WorldBookRepository.parseKeywords(saved.keywordsJson))
        assertEquals(7, saved.scanDepth)
        assertEquals(true, saved.isRegex)
        assertEquals(true, saved.alwaysActive)
        assertNull(saved.copy(alwaysActive = false).activationIssue())
    }

    @Test
    fun immediateBackSeesTheLatestDraftEvenBeforeRecomposition() {
        val row = AssistantEntity("fixture", "Initial")
        val editor = AssistantTextDraft(row, AssistantTextSection.BASIC)
        val field = io.zer0.muse.data.assistant.AssistantTextField.NAME
        editor.edit(field, "Updated")
        editor.refreshCleanFields(row)
        assertEquals(true, editor.dirty)
        assertEquals("Updated", editor.text(field))
        editor.discard(row)
        assertEquals(false, editor.dirty)
    }
}
