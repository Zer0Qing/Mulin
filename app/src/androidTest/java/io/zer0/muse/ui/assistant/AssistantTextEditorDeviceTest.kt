package io.zer0.muse.ui.assistant

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import io.zer0.muse.ui.settings.SETTINGS_SCROLL_CONTAINER_TAG
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class AssistantTextEditorDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo get() = GlobalContext.get().get<AssistantRepository>()

    @Before
    fun setUp() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }

    @Test
    fun returningImmediatelyOffersToSaveTheLatestName() = withAssistant { original ->
        val exits = AtomicInteger()
        compose.setContent { MuseTheme { AssistantBasicPage(original.id) { exits.incrementAndGet() } } }
        val name = hasSetTextAction() and hasText(original.name)
        compose.waitUntil(10_000) { compose.onAllNodes(name).fetchSemanticsNodes().size == 1 }
        compose.onNode(name).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNode(name).performTextReplacement("New fixture name")
        compose.runOnIdle {
            val dispatcher = compose.activity.onBackPressedDispatcher
            assertTrue(dispatcher.hasEnabledCallbacks())
            dispatcher.onBackPressed()
        }

        assertEquals("System back must offer to save the edited name", 0, exits.get())
        assertEquals(original.name, read(original.id).name)
        awaitText(label(R.string.assistant_edit_save_before_leaving))
        dialogButton(R.string.assistant_edit_keep_editing).performClick()
        compose.onNode(hasSetTextAction() and hasText("New fixture name")).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        dialogButton(R.string.common_save).performClick()
        compose.waitUntil(10_000) { exits.get() == 1 }
        assertEquals("New fixture name", read(original.id).name)
    }

    @Test
    fun longPromptKeepsBothActionsBelowTheEditorAtLargeFontScale() = withAssistant { original ->
        val prompt = (1..20).joinToString("\n") { "提示词第 $it 行" }
        runBlocking { repo.update(original.id) { it.copy(systemPrompt = prompt) } }
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.8f)) {
                    Box(Modifier.width(300.dp)) {
                        AssistantPromptPage(original.id) {}
                    }
                }
            }
        }
        awaitText(prompt)
        val editor = compose.onNode(hasSetTextAction() and hasText(prompt))
        val choose = compose.onNode(hasClickAction() and hasText(label(R.string.ui106_assistant_choose_template)))
        val load = compose.onNode(hasClickAction() and hasText(label(R.string.assistant_edit_load_builtin)))
        choose.performScrollTo().assertIsDisplayed()
        val fieldBounds = editor.getUnclippedBoundsInRoot()
        val chooseBounds = choose.getUnclippedBoundsInRoot()
        val loadBounds = load.getUnclippedBoundsInRoot()
        assertTrue(chooseBounds.top - fieldBounds.bottom >= MuseSpacing.sm)
        assertTrue(loadBounds.top >= chooseBounds.bottom)
        assertTrue(chooseBounds.bottom - chooseBounds.top >= MuseIconSizes.touchTarget - 1.dp)
        assertTrue(loadBounds.bottom - loadBounds.top >= MuseIconSizes.touchTarget - 1.dp)
        load.performScrollTo().assertIsDisplayed()
        scrollTo(label(R.string.ui106_assistant_preview_prompt))
        compose.onNodeWithText(label(R.string.ui106_assistant_preview_prompt)).performClick()
        compose.onNode(hasSetTextAction() and hasText(prompt)).assertDoesNotExist()
        compose.onNodeWithText(prompt).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun builtInPromptLoadsIntoTheDraftAndOnlyChangesTheSystemPromptOnSave() = withAssistant { original ->
        val exits = AtomicInteger()
        val builtInPrompt = repo.loadDefaultPrompt()
        compose.setContent { MuseTheme { AssistantPromptPage(original.id) { exits.incrementAndGet() } } }
        awaitText(original.personaDefinition)
        scrollTo(label(R.string.assistant_edit_load_builtin))
        compose.onNodeWithText(label(R.string.assistant_edit_load_builtin)).performClick()
        dialogButton(R.string.assistant_edit_load_action).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(MUSE_DIALOG_CARD_TAG)).fetchSemanticsNodes().isEmpty() }
        assertEquals(original.systemPrompt, read(original.id).systemPrompt)
        compose.onNode(hasSetTextAction() and hasText(builtInPrompt)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_save)).performClick()
        compose.waitUntil(10_000) { exits.get() == 1 }

        val saved = read(original.id)
        assertEquals(builtInPrompt, saved.systemPrompt)
        assertEquals(original.personaDefinition, saved.personaDefinition)
        assertEquals(original.thinkingChain, saved.thinkingChain)
        assertEquals(original.messageTemplate, saved.messageTemplate)
        assertEquals(original.presetMessagesJson, saved.presetMessagesJson)
    }

    @Test
    fun selectedTemplateReplacesOnlyThePromptDraftUntilSaved() = withAssistant { original ->
        val exits = AtomicInteger()
        val template = runBlocking {
            GlobalContext.get().get<SettingsRepository>().promptTemplateLibraryFlow.first().first()
        }
        val selected = androidx.compose.runtime.mutableStateOf<String?>(template.id)
        val selections = AtomicInteger()
        compose.setContent {
            MuseTheme {
                AssistantPromptPage(
                    assistantId = original.id,
                    onOpenTemplates = null,
                    selectedTemplateId = selected.value,
                    onTemplateSelectionConsumed = {
                        selected.value = null
                        selections.incrementAndGet()
                    },
                    onBack = { exits.incrementAndGet() },
                )
            }
        }
        compose.waitUntil(10_000) { selections.get() == 1 }
        compose.onNode(hasSetTextAction() and hasText(template.content)).performScrollTo().assertIsDisplayed()
        assertEquals(original.systemPrompt, read(original.id).systemPrompt)
        compose.onNodeWithText(label(R.string.common_save)).performClick()
        compose.waitUntil(10_000) { exits.get() == 1 }

        val saved = read(original.id)
        assertEquals(template.content, saved.systemPrompt)
        assertEquals(original.personaDefinition, saved.personaDefinition)
        assertEquals(original.presetMessagesJson, saved.presetMessagesJson)
    }

    @Test
    fun invalidPresetBlocksSaveAndRoleRestoreUntilTheUserDiscardsIt() = withAssistant { original ->
        val exits = AtomicInteger()
        runBlocking {
            repo.update(original.id) { it.copy(name = "Current role name") }
            assertEquals(1, repo.observeRoleRevisions(original.id).first().size)
        }
        compose.setContent { MuseTheme { AssistantPromptPage(original.id) { exits.incrementAndGet() } } }
        awaitText(original.personaDefinition)
        scrollTo(label(R.string.assistant_detail_preset_messages_label))
        compose.onNode(hasSetTextAction() and hasText(original.presetMessagesJson))
            .performScrollTo().assertIsDisplayed().performTextReplacement("{}")
        compose.onNode(hasSetTextAction() and hasText("{}")).assertExists()
        val ime = WindowInsetsCompat.Type.ime()
        compose.runOnIdle { ViewCompat.getWindowInsetsController(compose.activity.window.decorView)?.hide(ime) }
        compose.waitUntil(10_000) {
            compose.runOnUiThread { ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(ime) != true }
        }
        val error = label(R.string.assistant_edit_preset_invalid)
        scrollTo(error)
        compose.onNodeWithText(error).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_save)).assertIsNotEnabled()

        scrollTo(label(R.string.assistant_role_history))
        compose.onNodeWithText(label(R.string.assistant_role_history)).performClick()
        val revision = hasText(original.name) and hasClickAction() and hasAnyAncestor(isDialog())
        compose.waitUntil(10_000) { compose.onAllNodes(revision).fetchSemanticsNodes().size == 1 }
        compose.onNode(revision).performScrollTo().assertIsDisplayed().performClick()
        dialogButton(R.string.assistant_edit_finish_before_restore).assertIsDisplayed()
        dialogButton(R.string.assistant_role_history_restore_action).assertIsNotEnabled()
        dialogButton(R.string.common_cancel).performClick()

        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        dialogButton(R.string.assistant_edit_discard).performClick()
        compose.waitUntil(10_000) { exits.get() == 1 }
        assertEquals(original.presetMessagesJson, read(original.id).presetMessagesJson)
        assertEquals("Current role name", read(original.id).name)
    }

    private fun dialogButton(id: Int) = compose.onNode(hasText(label(id)) and hasAnyAncestor(isDialog()))

    private fun scrollTo(text: String) = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(text))

    private fun awaitText(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun read(id: String) = runBlocking { requireNotNull(repo.getById(id)) }

    private fun label(id: Int): String = context.getString(id)

    private inline fun withAssistant(exercise: (AssistantEntity) -> Unit) {
        val assistant = AssistantEntity(
            id = UUID.randomUUID().toString(),
            name = "Original fixture name",
            personaDefinition = "Fixture persona",
            systemPrompt = "Fixture system prompt",
            thinkingChain = "Fixture instructions",
            messageTemplate = "Fixture template",
        )
        runBlocking { repo.upsert(assistant) }
        try {
            exercise(assistant)
        } finally {
            runBlocking { repo.delete(assistant.id) }
        }
    }
}
