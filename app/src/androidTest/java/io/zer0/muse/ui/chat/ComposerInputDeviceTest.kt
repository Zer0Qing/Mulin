package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposerInputDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun attachmentOnlyDraftCanBeSentByButtonImeAndExpandedEditor() {
        var sends = 0
        compose.setContent {
            MuseTheme {
                InputBar(
                    state = MuseInputState(
                        pendingDocuments = listOf(PendingDocument("notes.txt", "Notes", 5)),
                        showExpandButton = true,
                        enterToSend = true,
                        autoFocus = false,
                    ),
                    callbacks = InputBarCallbacks(onSend = { sends++ }),
                )
            }
        }

        val sendLabel = context.getString(R.string.action_send)
        compose.onNodeWithContentDescription(sendLabel).assertIsEnabled().performClick()
        val editor = compose.onNode(hasSetTextAction())
        editor.performClick()
        editor.performImeAction()
        compose.onNodeWithContentDescription(context.getString(R.string.chat_expand_input_cd)).performClick()
        compose.onNodeWithText(sendLabel).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(3, sends) }
    }

    @Test
    fun expandedEditorCanRetryAFullPasteOrPasteOnlyWhatFits() {
        val original = "Before old selection after"
        val pasted = "z".repeat(6_000)
        val selection = TextRange("Before ".length, original.length - " after".length)
        val attachmentPrompt = compose.onNodeWithText(context.getString(R.string.chat_paste_as_file_title))
        val attempts = mutableListOf<String>()
        var draft = original
        compose.setContent {
            var text by remember { mutableStateOf(original) }
            MuseTheme {
                InputBar(
                    state = MuseInputState(text = text, showExpandButton = true, autoFocus = false),
                    callbacks = InputBarCallbacks(
                        onTextChanged = {
                            draft = it
                            text = it
                        },
                        onAddPastedTextAsDocument = {
                            attempts.add(it)
                            attempts.size > 1
                        },
                    ),
                )
            }
        }
        compose.onNodeWithContentDescription(context.getString(R.string.chat_expand_input_cd)).performClick()
        val editor = compose.onNode(hasSetTextAction())
        fun pasteOverSelection() {
            editor.performClick().assertIsFocused()
            editor.performTextInputSelection(selection)
            editor.performTextInput(pasted)
            attachmentPrompt.assertIsDisplayed()
        }
        pasteOverSelection()
        compose.onNodeWithText(context.getString(R.string.chat_paste_as_file_attach)).performClick()
        compose.onNodeWithText(context.getString(R.string.chat_paste_as_file_failed)).assertExists()
        compose.runOnIdle { assertEquals(original, draft) }
        compose.onNodeWithText(context.getString(R.string.common_retry)).performClick()
        attachmentPrompt.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(pasted, pasted), attempts)
            assertEquals(original, draft)
        }

        pasteOverSelection()
        compose.onNodeWithText(context.getString(R.string.chat_paste_as_file_partial))
            .assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        attachmentPrompt.assertDoesNotExist()
        val count = INPUT_TEXT_MAX_LENGTH - "Before  after".length
        val expected = "Before ${pasted.take(count)} after"
        compose.runOnIdle {
            assertEquals(expected, draft)
            assertEquals(INPUT_TEXT_MAX_LENGTH, draft.length)
            assertEquals(listOf(pasted, pasted), attempts)
        }
        compose.onNode(hasSetTextAction() and hasText(expected)).assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun shiftEnterEditsTheDraftWithoutSendingIt() {
        var draft = "draft"
        var sends = 0
        compose.setContent {
            var text by remember { mutableStateOf(draft) }
            MuseTheme {
                InputBar(
                    state = MuseInputState(text = text, enterToSend = true, autoFocus = false),
                    callbacks = InputBarCallbacks(
                        onTextChanged = { changed ->
                            text = changed
                            draft = changed
                        },
                        onSend = { sends++ },
                    ),
                )
            }
        }

        val editor = compose.onNode(hasSetTextAction()).performClick().assertIsFocused()
        editor.performTextInputSelection(TextRange("draft".length))
        editor.performKeyInput {
            keyDown(Key.ShiftLeft)
            pressKey(Key.Enter)
            keyUp(Key.ShiftLeft)
        }
        compose.runOnIdle {
            assertEquals("draft", draft.replace("\n", ""))
            assertEquals(1, draft.count { it == '\n' })
            assertEquals("draft\n", draft)
            assertEquals(0, sends)
        }
        editor.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(1, sends) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun physicalEnterSendsAndModifiedArrowsStayInTheEditor() {
        val historyDirections = mutableListOf<Int>()
        var sends = 0
        compose.setContent {
            MuseTheme {
                InputBar(
                    state = MuseInputState(text = "Some text", enterToSend = true, autoFocus = false),
                    callbacks = InputBarCallbacks(
                        onNavigateInputHistory = { historyDirections.add(it) },
                        onSend = { sends++ },
                    ),
                )
            }
        }
        val editor = compose.onNode(hasSetTextAction()).performClick()
        editor.performKeyInput {
            keyDown(Key.ShiftLeft)
            pressKey(Key.DirectionUp)
            keyUp(Key.ShiftLeft)
            pressKey(Key.DirectionDown)
            pressKey(Key.Enter)
        }
        compose.runOnIdle {
            assertEquals(listOf(1), historyDirections)
            assertEquals(1, sends)
        }
    }
}
