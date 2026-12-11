package io.zer0.muse.ui.assistant

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.AgentCapability
import io.zer0.muse.ui.settings.SETTINGS_SCROLL_CONTAINER_TAG
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AssistantCapabilityDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo get() = GlobalContext.get().get<AssistantRepository>()

    @Before
    fun setUp() = compose.runOnUiThread { compose.activity.enableEdgeToEdge() }

    @Test
    fun editsAndRemovesUnicodeLabelsAndMatchesOnlySavedCapabilities() {
        val specialty = "海图校核"
        val assistant = AssistantEntity(UUID.randomUUID().toString(), "Capability matching fixture")
        runBlocking { repo.upsert(assistant) }
        try {
            compose.setContent { MuseTheme { AssistantAdvancedPage(assistant.id, onBack = {}) } }
            awaitLabel(context.getString(R.string.assistant_detail_custom_headers_label))
            openCardItem(R.string.assistant_detail_capabilities_title)
            clickInDialog(R.string.assistant_cap_code)
            val editor = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            editor.performScrollTo().performTextReplacement(specialty)
            clickInDialog(R.string.assistant_detail_add)
            val removeDescription = context.getString(R.string.assistant_cap_remove, specialty)
            compose.onNodeWithContentDescription(removeDescription).assertExists()
            editor.performScrollTo().performTextReplacement(specialty)
            inDialog(R.string.assistant_detail_add).assertIsNotEnabled()
            inDialog(R.string.common_save).assertIsNotEnabled()
            assertEquals(emptyList<String>(), readCapabilities(assistant.id))
            editor.performTextReplacement("")
            saveAndCheck(assistant.id, setOf(AgentCapability.CODE, specialty))

            match("需要做海图校核", context.getString(R.string.assistant_cap_match_assistant, assistant.name))

            openCardItem(R.string.assistant_detail_capabilities_title)
            compose.onNodeWithContentDescription(removeDescription).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            assertEquals(setOf(AgentCapability.CODE, specialty), readCapabilities(assistant.id).toSet())
            saveAndCheck(assistant.id, setOf(AgentCapability.CODE))

            match("需要做海图校核", context.getString(R.string.assistant_cap_no_match))

            openCardItem(R.string.assistant_detail_capabilities_title)
            editor.performScrollTo().performTextReplacement(context.getString(R.string.assistant_cap_code))
            inDialog(R.string.assistant_detail_add).assertIsNotEnabled()
            val other = "车间索引"
            editor.performTextReplacement(other)
            saveAndCheck(assistant.id, setOf(AgentCapability.CODE, other))
        } finally {
            runBlocking { repo.delete(assistant.id) }
        }
    }

    private fun match(task: String, expected: String) {
        openCardItem(R.string.assistant_cap_try)
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(task)
        inDialog(R.string.assistant_cap_match).assertIsEnabled().performClick()
        awaitLabel(expected)
        clickInDialog(R.string.common_cancel)
        awaitNoDialog()
    }

    private fun openCardItem(resource: Int) {
        val text = context.getString(resource)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).performClick()
    }

    private fun inDialog(resource: Int) = compose.onNode(hasText(context.getString(resource)) and hasAnyAncestor(isDialog()))

    private fun clickInDialog(resource: Int) = inDialog(resource).performSemanticsAction(SemanticsActions.OnClick)

    private fun saveAndCheck(assistantId: String, expected: Set<String>) {
        inDialog(R.string.common_save).assertIsEnabled().performClick()
        try {
            compose.waitUntil(10_000) { readCapabilities(assistantId).toSet() == expected }
            awaitNoDialog()
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError("Expected $expected, stored ${readCapabilities(assistantId)}", failure)
        }
    }

    private fun awaitLabel(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitNoDialog() =
        compose.waitUntil(10_000) { compose.onAllNodes(isDialog(), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }

    private fun readCapabilities(id: String) = runBlocking { AgentCapability.fromEntity(requireNotNull(repo.getById(id))) }
}
