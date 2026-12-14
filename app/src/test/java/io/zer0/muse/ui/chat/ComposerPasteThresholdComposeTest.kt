package io.zer0.muse.ui.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
class ComposerPasteThresholdComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun promptStartsAtTheSelectedLengthAndOffersBothPasteAndAttachment() {
        val threshold = 1000
        var draft by mutableStateOf("")
        var enabled by mutableStateOf(true)
        var attached = ""
        compose.setContent {
            MuseTheme {
                InputBar(
                    state = MuseInputState(
                        text = draft,
                        autoFocus = false,
                        pasteAsFileEnabled = enabled,
                        pasteAsFileThreshold = threshold,
                    ),
                    callbacks = InputBarCallbacks(
                        onTextChanged = { draft = it },
                        onAddPastedTextAsDocument = {
                            attached = it
                            true
                        },
                    ),
                )
            }
        }

        val field = compose.onNode(hasSetTextAction())
        val prompt = compose.onNodeWithText(compose.activity.getString(R.string.chat_paste_as_file_title))
        val below = "a".repeat(threshold - 1)
        field.performTextReplacement(below)
        prompt.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(below, draft)
            draft = "Existing draft"
        }

        val exact = "b".repeat(threshold)
        field.performTextReplacement(exact)
        prompt.assertIsDisplayed()
        compose.runOnIdle { assertEquals("Existing draft", draft) }
        compose.onNodeWithText(compose.activity.getString(R.string.chat_paste_as_file_paste)).performClick()
        prompt.assertDoesNotExist()
        compose.runOnIdle { assertEquals(exact, draft) }

        val above = "c".repeat(threshold + 1)
        field.performTextReplacement(above)
        prompt.assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.chat_paste_as_file_attach)).performClick()
        prompt.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(above, attached)
            assertEquals(exact, draft)
            enabled = false
        }

        field.performTextReplacement(above)
        prompt.assertDoesNotExist()
        compose.runOnIdle { assertEquals(above, draft) }
    }
}
