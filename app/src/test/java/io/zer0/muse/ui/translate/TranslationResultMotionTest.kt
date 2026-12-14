package io.zer0.muse.ui.translate

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TranslationResultMotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun reducedMotionPreservesEditorFocusAndRemovesResultActionsOnClear() {
        var result by mutableStateOf("")
        var translating by mutableStateOf(false)
        compose.setContent {
            MuseTheme {
                MuseMotion.WithAnimatorScale(0f) {
                    Column {
                        BasicTextField("Draft", onValueChange = {}, modifier = Modifier.testTag("draft"))
                        TranslationResultCard(
                            translatedText = result,
                            translating = translating,
                            openingChat = false,
                            onCancel = {},
                            onCopy = {},
                            onSpeak = {},
                            onUseAsInput = {},
                            onSendToNewChat = {},
                        )
                    }
                }
            }
        }

        val draft = compose.onNodeWithTag("draft")
        val copy = compose.onNodeWithContentDescription(compose.activity.getString(R.string.translate_page_copy))
        draft.performClick().assertIsFocused()
        compose.runOnIdle {
            translating = true
            result = "First fragment"
        }
        compose.onNodeWithText("First fragment").assertIsDisplayed()
        copy.assertDoesNotExist()
        compose.runOnIdle {
            translating = false
            result = "Final translation"
        }
        compose.onNodeWithText("Final translation").assertIsDisplayed()
        copy.assertIsDisplayed()
        compose.runOnIdle { result = "" }
        copy.assertDoesNotExist()
        compose.onNodeWithText("Final translation").assertDoesNotExist()
        draft.assertIsFocused()
    }

    @Test
    fun pendingTranslationKeepsTheExistingResultPlaybackStoppableThroughItsMenu() {
        var stopped = 0
        var canceled = 0
        var speaking by mutableStateOf(true)
        compose.setContent {
            MuseTheme {
                TranslationResultCard(
                    translatedText = "",
                    translating = true,
                    openingChat = false,
                    onCancel = { canceled++ },
                    onCopy = {},
                    onSpeak = { error("No completed result to read") },
                    onUseAsInput = {},
                    onSendToNewChat = {},
                    speaking = speaking,
                    onStopSpeaking = {
                        stopped++
                        speaking = false
                    },
                )
            }
        }
        val more = compose.onNodeWithContentDescription(compose.activity.getString(R.string.translate_page_more))
        val cancel = compose.onNodeWithText(compose.activity.getString(R.string.common_cancel))
        more.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.translate_page_stop_speaking)).performClick()
        more.assertDoesNotExist()
        cancel.assertIsDisplayed()
        assertEquals(1, stopped)
        assertEquals(0, canceled)
        cancel.performClick()
        assertEquals(1, stopped)
        assertEquals(1, canceled)
    }
}
