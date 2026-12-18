package io.zer0.muse.ui.screen

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.lorebook.LorebookDao
import io.zer0.muse.data.lorebook.LorebookEntity
import io.zer0.muse.data.lorebook.LorebookRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LorebookEntryHomeComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val catalog = MutableStateFlow<List<LorebookEntity>>(emptyList())
    private val repository = LorebookRepository(mockk<LorebookDao> { every { observeAll() } returns catalog })
    private val assistant = AssistantEntity("assistant", "Fixture assistant")

    @Test
    fun emptyCatalogOffersCreateAndTriggerHelpIsBesideTheKeywords() {
        showPage()
        val empty = label(R.string.lorebook_empty_title)
        val next = label(R.string.lorebook_new_cd)
        assertEquals("还没有世界书条目", empty)
        val title = compose.onNodeWithText(empty).assertIsDisplayed()
        val create = compose.onNode(hasText(next) and hasClickAction()).assertIsDisplayed()
        assertTrue(title.fetchSemanticsNode().boundsInRoot.bottom <= create.fetchSemanticsNode().boundsInRoot.top)
        val help = label(R.string.lorebook_activation_help)
        compose.onNodeWithText(help).assertDoesNotExist()

        create.performClick()
        val keywords = compose.onNodeWithText(label(R.string.lorebook_field_keywords), useUnmergedTree = true).assertIsDisplayed()
        val explanation = compose.onNodeWithText(help).performScrollTo().assertIsDisplayed()
        assertTrue(keywords.fetchSemanticsNode().boundsInRoot.top < explanation.fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun emptyVolumeUsesEntryLanguageAndAnEnabledUnboundEntryStillOffersBinding() {
        val volume = LorebookEntity(id = LorebookRepository.VOLUME_PREFIX + "empty", name = "Fixture volume")
        catalog.value = listOf(volume)
        showPage()
        compose.onNode(hasText(volume.name) and hasClickAction()).performClick()
        compose.onNodeWithText(label(R.string.lorebook_empty_title)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.ui107_rolebook_volume_unbound)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()

        val entry = LorebookEntity(
            id = "entry",
            name = "Fixture entry",
            keywordsJson = LorebookRepository.encodeKeywords(listOf("orchard")),
            content = "A hidden orchard",
            enabled = true,
        )
        compose.runOnIdle { catalog.value = listOf(entry) }
        compose.onNodeWithText(label(R.string.ui106_rolebook_no_binding)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.lorebook_activation_help)).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.lorebook_bind_assistant)) and hasClickAction()).performClick()
        compose.onNodeWithText(label(R.string.lorebook_binding_pick)).assertIsDisplayed()
        compose.onNode(hasText(assistant.name) and hasClickAction()).assertIsDisplayed()
    }

    private fun showPage() {
        val assistants = mockk<AssistantRepository> {
            every { observeAll } returns flowOf(listOf(assistant))
            every { parseLorebookIds(assistant) } returns emptyList()
        }
        val services = koinApplication { modules(module { single { assistants } }) }
        compose.setContent {
            KoinIsolatedContext(services) {
                MuseTheme { LorebookScreen(onBack = {}, repository = repository) }
            }
        }
    }

    private fun label(res: Int) = compose.activity.getString(res)
}
