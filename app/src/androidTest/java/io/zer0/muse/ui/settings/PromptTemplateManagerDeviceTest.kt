package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.data.prompttemplate.PromptTemplate
import io.zer0.muse.data.prompttemplate.PromptTemplateDraft
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class PromptTemplateManagerDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()
    private val templateKey = stringPreferencesKey("prompt_templates_json")
    private var saved: String? = null

    @Before
    fun captureSettings() {
        saved = rawTemplates()
    }

    @After
    fun restoreSettings() {
        setRawTemplates(saved)
    }

    @Test
    fun invalidInputAndFailedWriteKeepDraftForRetryAfterRecreation() {
        runBlocking { settings.savePromptTemplates(emptyList()) }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MuseTheme { PromptTemplateManagerPage(onBack = {}) } }

        await(R.string.prompt_template_manager_empty)
        click(R.string.prompt_template_manager_add)
        field(2).performTextReplacement("Summarize {?Topic}")
        click(R.string.common_save)
        await(R.string.prompt_template_manager_name_required)
        compose.onNode(hasSetTextAction() and hasText("Summarize {?Topic}")).assertIsDisplayed()
        assertTrue(templates().isEmpty())
        click(R.string.common_cancel)
        await(R.string.prompt_injection_unsaved_title)
        click(R.string.common_cancel)
        field(0).performTextReplacement("Briefing")

        val validFile = rawTemplates()
        setRawTemplates("invalid-template-fixture")
        click(R.string.common_save)
        await(R.string.prompt_template_manager_save_failed)
        assertEquals("invalid-template-fixture", rawTemplates())
        setRawTemplates(validFile)
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction() and hasText("Briefing")).assertIsDisplayed()
        click(R.string.common_save)
        awaitStored("Briefing")
        assertEquals("Summarize {?Topic}", templates().single().content)
    }

    @Test
    fun legacyTemplateCopyKeepsFieldsAndEditingCannotReplaceAConcurrentChange() {
        val original = PromptTemplate("bi_code_review", "Code review fixture", "Code", "Review {Code}")
        runBlocking { settings.savePromptTemplates(listOf(original)) }
        compose.setContent { MuseTheme { PromptTemplateManagerPage(onBack = {}) } }

        await(original.name)
        more(original.name)
        compose.onNode(hasClickAction() and hasText(label(R.string.common_delete))).assertDoesNotExist()
        click(R.string.prompt_template_manager_create_copy)
        click(R.string.common_save)
        val copyName = context.getString(R.string.prompt_template_manager_copy_name, original.name)
        awaitStored(copyName)
        val copy = templates().last()
        assertEquals(listOf("Code"), PromptTemplateDraft(copy).fields)
        assertFalse(copy.builtIn)
        assertTrue(templates().first().builtIn)
        assertEquals(original.content, templates().first().content)

        more(copyName)
        click(R.string.prompt_template_manager_move_up)
        compose.waitUntil(10_000) { templates().first().id == copy.id }
        compose.onNode(hasClickAction() and hasText(copyName)).performClick()
        field(2).performTextReplacement("My edit {?Topic}")
        runBlocking { settings.savePromptTemplates(listOf(copy.copy(content = "Saved elsewhere"), original)) }
        click(R.string.common_save)
        await(R.string.prompt_template_manager_changed_draft)
        field(0).performTextReplacement("Recovered template")
        click(R.string.prompt_template_manager_save_as_copy)
        awaitStored("Recovered template")
        assertEquals(listOf("Saved elsewhere", original.content, "My edit {?Topic}"), templates().map { it.content })

        more(copyName)
        click(R.string.common_delete)
        await(R.string.prompt_template_manager_delete_title)
        click(R.string.common_delete)
        compose.waitUntil(10_000) { templates().none { it.id == copy.id } }
        assertEquals(2, templates().size)
    }

    private fun label(resource: Int) = context.getString(resource)

    private fun await(resource: Int) = await(label(resource))

    private fun await(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitStored(name: String) {
        compose.waitUntil(10_000) { templates().any { it.name == name } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        await(name)
    }

    private fun click(resource: Int) = compose.onNode(hasClickAction() and hasText(label(resource))).performClick()

    private fun more(name: String) = compose
        .onNodeWithContentDescription(context.getString(R.string.prompt_template_manager_actions, name)).performClick()

    private fun field(index: Int) = compose.onAllNodes(hasSetTextAction())[index]

    private fun templates(): List<PromptTemplate> = runBlocking { settings.promptTemplatesFlow.first() }

    private fun rawTemplates(): String? = runBlocking { context.museSettingsDataStore.data.first()[templateKey] }

    private fun setRawTemplates(value: String?) {
        runBlocking {
            context.museSettingsDataStore.edit { prefs ->
                if (value == null) prefs.remove(templateKey) else prefs[templateKey] = value
            }
        }
    }
}
