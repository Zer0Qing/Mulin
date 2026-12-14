package io.zer0.muse.ui.assistant

import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.UserPersona
import io.zer0.muse.data.assistant.UserPersonaStore
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class UserPersonaCardDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store: UserPersonaStore get() = GlobalContext.get().get()
    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    @Test
    fun choosingAProfileThenGlobalUpdatesOnlyTheCurrentAssistant() = withProfile { profile, assistantId ->
        val otherAssistant = "other-${profile.id}"
        runBlocking { store.select(otherAssistant, profile.id) }
        openPicker(assistantId)

        compose.onNodeWithText(context.getString(R.string.user_persona_picker_scope, ASSISTANT_NAME)).assertIsDisplayed()
        val global = label(R.string.user_persona_use_global)
        option(global).assertIsSelected()
        option(profile.name).performScrollTo().performClick()
        awaitSelected(profile.name)
        assertEquals(profile, runBlocking { store.selectedFor(assistantId) })

        option(global).performScrollTo().performClick()
        awaitSelected(global)
        assertNull(runBlocking { store.selectedFor(assistantId) })
        assertEquals(profile, runBlocking { store.selectedFor(otherAssistant) })
    }

    @Test
    fun cancelLeavesTheProfileAndConfirmingDeletionRestoresGlobalSelection() = withProfile { profile, assistantId ->
        runBlocking { store.select(assistantId, profile.id) }
        val unsaved = "Unsaved ${profile.id}"
        openPicker(assistantId)

        val nameField = compose.onNodeWithContentDescription(label(R.string.common_name))
        nameField.assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.user_persona_new)).performClick()
        nameField.performScrollTo().performTextReplacement(unsaved)
        compose.onNodeWithContentDescription(label(R.string.user_persona_picker_contents))
            .performScrollTo().performTextReplacement("Draft only")
        clickButton(R.string.common_cancel)
        nameField.assertDoesNotExist()
        option(unsaved).assertDoesNotExist()

        openProfileAction(profile, R.string.user_persona_picker_delete_action)
        compose.onNodeWithText(context.getString(R.string.common_confirm_delete_message, profile.name))
            .assertIsDisplayed()
        compose.onNodeWithText(label(R.string.user_persona_picker_delete_consequence)).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.common_cancel)) and hasClickAction()).performClick()
        option(profile.name).performScrollTo().assertIsSelected()
        assertEquals(profile, runBlocking { store.selectedFor(assistantId) })
        assertNull(runBlocking { store.personas().firstOrNull { it.name == unsaved } })

        openProfileAction(profile, R.string.user_persona_picker_delete_action)
        compose.onNode(hasText(label(R.string.common_delete)) and hasClickAction()).performClick()
        awaitSelected(label(R.string.user_persona_use_global))
        option(profile.name).assertDoesNotExist()
        assertNull(runBlocking { store.selectedFor(assistantId) })
    }

    @Test
    fun editingAnUnselectedProfilePreservesTheDraftWhenAnotherEditWins() = withProfile { profile, assistantId ->
        openPicker(assistantId)
        openProfileAction(profile, R.string.user_persona_picker_edit_action)
        val contents = compose.onNodeWithContentDescription(label(R.string.user_persona_picker_contents))
        val draft = "My change"
        contents.performScrollTo().performTextReplacement(draft)
        val external = profile.copy(text = "Saved elsewhere")
        runBlocking { check(store.updateIfCurrent(profile, external)) }

        clickButton(R.string.common_save)
        val error = label(R.string.user_persona_picker_conflict)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(error)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(error).performScrollTo().assertIsDisplayed()
        contents.assert(hasText(draft))
        compose.onNode(hasText(label(R.string.common_save)) and hasClickAction()).assertIsNotEnabled()
        clickButton(R.string.common_cancel)

        option(label(R.string.user_persona_use_global)).performScrollTo().assertIsSelected()
        assertEquals(external, runBlocking { store.personas().first { it.id == profile.id } })
        assertNull(runBlocking { store.selectedFor(assistantId) })
    }

    @Test
    fun confirmingDeletionAfterAnotherEditKeepsTheProfileAndBothAssistantBindings() = withProfile { profile, assistantId ->
        val otherAssistant = "other-${profile.id}"
        runBlocking {
            check(store.select(assistantId, profile.id))
            check(store.select(otherAssistant, profile.id))
        }
        openPicker(assistantId)
        openProfileAction(profile, R.string.user_persona_picker_delete_action)
        val updated = profile.copy(name = "Updated ${profile.id}", text = "Saved elsewhere")
        runBlocking { check(store.updateIfCurrent(profile, updated)) }

        val confirm = compose.onNode(hasText(label(R.string.common_delete)) and hasClickAction())
        confirm.performClick()
        val error = label(R.string.user_persona_picker_conflict)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(error)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(error).performScrollTo().assertIsDisplayed()
        confirm.assertIsNotEnabled()
        compose.onNode(hasText(label(R.string.common_cancel)) and hasClickAction()).performClick()

        awaitSelected(updated.name)
        assertEquals(updated, runBlocking { store.selectedFor(assistantId) })
        assertEquals(updated, runBlocking { store.selectedFor(otherAssistant) })
    }

    @Test
    fun tappingAProfileRemovedBeforeTheWriteShowsFeedbackAndKeepsTheCurrentSelection() = withProfile { profile, assistantId ->
        val removed = UserPersona("removed-${profile.id}", "Removed ${profile.id}", "Will disappear before selection")
        val repository = store
        runBlocking {
            repository.upsert(removed)
            check(repository.select(assistantId, profile.id))
        }
        try {
            val removingStore = object : UserPersonaStore by repository {
                override suspend fun select(assistantId: String, personaId: String?): Boolean {
                    if (personaId == removed.id) check(repository.deleteIfCurrent(removed))
                    return repository.select(assistantId, personaId)
                }
            }
            compose.setContent {
                MuseTheme { UserPersonaEditor(assistantId, ASSISTANT_NAME, onDismiss = {}, store = removingStore) }
            }

            option(removed.name).performScrollTo().performClick()

            val message = label(R.string.user_persona_picker_selection_unavailable)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(message)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(message).assertIsDisplayed()
            awaitSelected(profile.name)
            assertEquals(profile, runBlocking { repository.selectedFor(assistantId) })
        } finally {
            runBlocking { repository.delete(removed.id) }
        }
    }

    private fun label(id: Int) = context.getString(id)

    private fun option(name: String) = compose.onNode(radio and hasText(name))

    private fun awaitSelected(name: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(radio and hasText(name) and isSelected()).fetchSemanticsNodes().size == 1
        }
        option(name).assertIsSelected()
    }

    private fun clickButton(id: Int) {
        compose.onNode(hasText(label(id)) and hasClickAction()).performScrollTo().performClick()
    }

    private fun openPicker(assistantId: String) {
        compose.setContent { MuseTheme { UserPersonaCard(assistantId, ASSISTANT_NAME) } }
        compose.onNode(hasText(label(R.string.user_persona_section)) and hasClickAction()).performClick()
    }

    private fun openProfileAction(profile: UserPersona, action: Int) {
        compose.onNodeWithContentDescription(context.getString(R.string.user_persona_picker_actions, profile.name))
            .performScrollTo().performClick()
        compose.onNodeWithContentDescription(context.getString(action, profile.name)).performScrollTo().performClick()
    }

    private fun withProfile(test: (UserPersona, String) -> Unit) {
        val id = UUID.randomUUID().toString()
        val profile = UserPersona(id, "Verification profile ${id.take(8)}", "Verification background")
        runBlocking { store.upsert(profile) }
        try {
            test(profile, "profile-test-$id")
        } finally {
            runBlocking { store.delete(profile.id) }
        }
    }

    private companion object {
        const val ASSISTANT_NAME = "Verification assistant"
    }
}
