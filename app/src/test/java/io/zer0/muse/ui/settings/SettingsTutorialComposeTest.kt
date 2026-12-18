package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w320dp-h680dp-xhdpi")
class SettingsTutorialComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun firstScreenShowsBothStarterTasksOnANarrowPhoneWithLargeText() {
        val opened = mutableListOf<TutorialTopic>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MuseTheme(darkTheme = true, fontSizeScale = "1.5") {
                    SettingsTutorialPage(onBack = {}, onOpenTopic = { opened.add(it) })
                }
            }
        }

        compose.onNodeWithText(text(R.string.settings_tutorial_start)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.settings_tutorial_model)).assertIsDisplayed().performClick()
        compose.onNodeWithText(text(R.string.settings_tutorial_first_chat)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(TutorialTopic.MODEL, TutorialTopic.FIRST_CHAT), opened) }
    }

    @Test
    fun searchingBodyCopyFindsTopicAndBackRestoresExpandedDirectory() {
        val opened = mutableListOf<TutorialTopic>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MuseTheme {
                SettingsTutorialPage(onBack = {}, onOpenTopic = { opened.add(it) })
            }
        }

        val categoryTitle = text(R.string.settings_tutorial_chat)
        val list = compose.onNodeWithTag(TUTORIAL_LIST_TAG)
        val documentTitle = text(R.string.settings_tutorial_knowledge)
        val retryTitle = text(R.string.settings_tutorial_retry)
        list.performScrollToNode(hasText(categoryTitle))
        compose.onNodeWithText(categoryTitle).performClick()

        compose.onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("check the excerpt")
        compose.onNodeWithText(documentTitle).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(TutorialTopic.KNOWLEDGE), opened) }
        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText(documentTitle).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        list.performScrollToNode(hasText(retryTitle))
        compose.onNodeWithText(retryTitle).assertIsDisplayed()
    }

    @Test
    fun longArticleKeepsItsFeatureLinkReachableWithLargeText() {
        val opened = mutableListOf<TutorialDestination>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MuseTheme(fontSizeScale = "1.5") {
                    SettingsTutorialTopicPage(
                        topic = TutorialTopic.PRIVACY,
                        onBack = {},
                        onOpen = { opened.add(it) },
                    )
                }
            }
        }

        val title = hasText(text(R.string.settings_tutorial_privacy))
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        compose.onAllNodes(title).assertCountEquals(1)
        compose.onNode(title and heading).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.settings_tutorial_title)).assertDoesNotExist()
        val list = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG)
        val destination = text(R.string.device_context_title)
        list.performScrollToNode(hasText(destination))
        compose.onNodeWithText(destination).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(TutorialDestination.DEVICE_CONTEXT), opened) }

        val markRead = text(R.string.ui106_settings_tutorial_mark_read)
        val markUnread = text(R.string.ui106_settings_tutorial_mark_unread)
        list.performScrollToNode(hasText(markRead))
        compose.onNodeWithText(markRead).performClick()
        compose.onNodeWithText(markUnread).assertIsDisplayed().performClick()
        compose.onNodeWithText(markRead).assertIsDisplayed()
    }

    private fun text(id: Int): String = context.getString(id)
}
