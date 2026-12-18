package io.zer0.muse.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.feedback.FeedbackType
import org.junit.Assert.assertEquals
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CenterPagesDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun authorSupportSwitchesBetweenSingleCodes() {
        compose.setContent { MuseTheme { AuthorSupportPage(onBack = {}, onOpenFeedback = {}) } }
        val alipay = text(R.string.author_support_alipay)
        val wechat = text(R.string.author_support_wechat)
        val alipayCode = compose.activity.getString(R.string.author_support_code_label, alipay)
        val wechatCode = compose.activity.getString(R.string.author_support_code_label, wechat)

        compose.onNodeWithText(alipay).assertIsSelected()
        compose.onNodeWithContentDescription(alipayCode).assertExists()
        compose.onNodeWithContentDescription(wechatCode).assertDoesNotExist()

        compose.onNodeWithText(wechat).performClick()
        compose.onNodeWithText(wechat).assertIsSelected()
        compose.onNodeWithContentDescription(wechatCode).assertExists()
        compose.onNodeWithContentDescription(alipayCode).assertDoesNotExist()

        compose.onNodeWithText(alipay).performClick()
        compose.onNodeWithContentDescription(alipayCode).assertExists()
    }

    @Test
    fun authorSupportPresetsTheFeedbackTypeForEachEntry() {
        val opened = mutableListOf<FeedbackType>()
        compose.setContent {
            MuseTheme { AuthorSupportPage(onBack = {}, onOpenFeedback = { opened.add(it) }) }
        }
        val experience = text(R.string.feedback_type_experience)
        val issue = text(R.string.feedback_type_issue)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(experience))
        compose.onNodeWithText(experience).performClick()
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(issue))
        compose.onNodeWithText(issue).performClick()
        compose.runOnIdle { assertEquals(listOf(FeedbackType.EXPERIENCE, FeedbackType.ISSUE), opened) }
    }

    @Test
    fun resourceTabShowsNamedModelsFromTheSharedCatalog() {
        compose.setContent { MuseTheme { RuntimeSettingsPage(onBack = {}, onOpenTerminal = {}) } }
        val models = text(R.string.resource_models_tab)
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText(models).fetchSemanticsNodes().isNotEmpty()
        }
        val runtime = text(R.string.onboarding_runtime_ubuntu)
        compose.onAllNodesWithText(runtime).assertCountEquals(1)
        compose.onNodeWithText(models).performClick()
        compose.onNodeWithText(models).assertIsSelected()
        compose.onAllNodesWithText(LocalTextModelStore.DISPLAY_NAME, substring = true).onFirst().assertExists()
        compose.onAllNodesWithText(text(R.string.resource_model_asr), substring = true).onFirst().assertExists()
    }

    @Test
    fun offlineSpeechEntryStartsWithTheSpeechCategoryOnly() {
        compose.setContent {
            MuseTheme {
                RuntimeSettingsPage(onBack = {}, onOpenTerminal = {}, initialSpeechFilter = true)
            }
        }
        val speech = text(R.string.resource_model_asr)
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText(speech).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithText(text(R.string.resource_models_tab)).assertIsSelected()
        val speechFilter = compose.onNodeWithText(text(R.string.resource_model_filter_speech))
        val speaker = text(R.string.resource_model_speaker)
        speechFilter.assertIsSelected()
        compose.onAllNodesWithText(speech).assertCountEquals(1)
        compose.onAllNodesWithText(speaker).assertCountEquals(1)
        compose.onNodeWithText(text(R.string.onboarding_runtime_ubuntu)).assertDoesNotExist()
        compose.onNodeWithText(LocalTextModelStore.DISPLAY_NAME, substring = true).assertDoesNotExist()

        val all = compose.onNodeWithText(text(R.string.common_all))
        all.performClick().assertIsSelected()
        compose.onAllNodesWithText(speech).assertCountEquals(1)
        compose.onAllNodesWithText(speaker).assertCountEquals(1)
        compose.onAllNodesWithText(LocalTextModelStore.DISPLAY_NAME, substring = true).assertCountEquals(1)
        speechFilter.performClick().assertIsSelected()
        compose.onNodeWithText(LocalTextModelStore.DISPLAY_NAME, substring = true).assertDoesNotExist()
    }

    private fun text(id: Int): String = compose.activity.getString(id)
}
