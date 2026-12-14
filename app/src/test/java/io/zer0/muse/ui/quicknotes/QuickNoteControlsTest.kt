package io.zer0.muse.ui.quicknotes

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.quicknote.QuickNoteEntity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QuickNoteControlsTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val note = QuickNoteEntity("id", "Show title", "Show body", listOf("sample"), contentType = "markdown")

    @Test
    fun editorLocksInputsAndFormatWhileSaving() {
        compose.setContent {
            MaterialTheme { QuickNoteDialog(note, true, {}, { _, _, _, _ -> error("Saving") }) }
        }
        listOf(
            note.title,
            note.content,
            "sample",
            context.getString(R.string.quick_notes_toggle_markdown),
            context.getString(R.string.quick_notes_markdown_preview),
        ).forEach {
            compose.onNodeWithText(it).assertIsNotEnabled()
        }
    }

    @Test
    fun encryptedEditorDoesNotOfferAnEmptyPreview() {
        compose.setContent {
            MaterialTheme { QuickNoteDialog(note.copy(encrypted = true), false, {}, { _, _, _, _ -> }) }
        }
        compose.onNodeWithText(context.getString(R.string.quick_notes_markdown_preview)).assertDoesNotExist()
        compose.onNodeWithText(note.content).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.quick_notes_edit_encrypted)).assertExists()
    }

    @Test
    fun newFolderRequiresNonWhitespaceAndSavesTrimmedName() {
        var chosen = ""
        compose.setContent { MaterialTheme { QuickNoteFolderDialog(emptyList(), {}, { chosen = it }) } }
        val save = compose.onNodeWithText(context.getString(R.string.common_save))
        save.assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("   ")
        save.assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("  Work  ")
        save.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("Work", chosen) }
    }

    @Test
    fun collapseKeepsExactTextAndSaveOnlyClearsTheSubmittedDraft() {
        val draft = QuickCaptureDraft()
        draft.collapse("  first\nsecond  ")
        draft.collapse(null)
        assertEquals("  first\nsecond  ", draft.text)
        draft.saved("first")
        assertEquals("  first\nsecond  ", draft.text)
        draft.saved("first\nsecond")
        assertEquals("", draft.text)
        draft.collapse("second")
        draft.collapse("")
        assertEquals("", draft.text)
    }
}
