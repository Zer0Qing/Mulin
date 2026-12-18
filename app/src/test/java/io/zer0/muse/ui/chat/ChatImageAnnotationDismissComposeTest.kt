package io.zer0.muse.ui.chat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_SCRIM_TAG
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatImageAnnotationDismissComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var editorOpen by mutableStateOf(true)

    @Test
    fun `closing a blank canvas or an undone outline exits directly`() {
        openEditor()
        node(R.string.common_cancel).performClick()
        node(R.string.settings_unsaved_changes_title).assertDoesNotExist()
        node(R.string.chat_annotation_title).assertDoesNotExist()

        reopenEditor()
        addOutline()
        node(R.string.chat_annotation_undo).performClick()
        node(R.string.common_cancel).performClick()
        node(R.string.settings_unsaved_changes_title).assertDoesNotExist()
        node(R.string.chat_annotation_title).assertDoesNotExist()
    }

    @Test
    fun `outside tap asks once and cancelling keeps the outline until discarded`() {
        openEditor()
        addOutline()
        compose.onNodeWithTag(MUSE_DIALOG_SCRIM_TAG, useUnmergedTree = true).performTouchInput {
            click(Offset(width * 0.03f, center.y))
        }
        node(R.string.settings_unsaved_changes_title).assertExists()
        node(R.string.common_cancel).performClick()
        node(R.string.chat_annotation_undo).assertExists()

        node(R.string.common_cancel).performClick()
        node(R.string.settings_unsaved_discard).performClick()
        node(R.string.chat_annotation_title).assertDoesNotExist()

        reopenEditor()
        node(R.string.chat_annotation_undo).assertDoesNotExist()
    }

    @Test
    fun `failed save keeps the same drawing available for an explicit retry`() {
        val attemptedCopies = mutableListOf<String>()
        openEditor { copy ->
            attemptedCopies.add(copy)
            attemptedCopies.size == 2
        }
        addOutline()
        node(R.string.chat_annotation_save_copy).performClick()
        waitFor(R.string.chat_annotation_failed)
        assertSingleLiveError(R.string.chat_annotation_failed)
        node(R.string.chat_annotation_undo).assertExists()
        node(R.string.chat_annotation_save_copy).assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text(R.string.chat_annotation_title)).fetchSemanticsNodes().isEmpty()
        }
        compose.runOnIdle {
            assertEquals(2, attemptedCopies.size)
            assertEquals(attemptedCopies.first(), attemptedCopies.last())
            assertTrue(AnnotatedChatImage.isCopy(attemptedCopies.last()))
        }
    }

    @Test
    fun `an unreadable source announces its own error and cannot save a copy`() {
        openEditor(source = "unreadable", ready = R.string.chat_annotation_read_failed) {
            error("No copy should be saved")
        }
        assertSingleLiveError(R.string.chat_annotation_read_failed)
        node(R.string.chat_annotation_failed).assertDoesNotExist()
        node(R.string.chat_annotation_save_copy).assertIsNotEnabled()
        node(R.string.common_cancel).performClick()
        node(R.string.chat_annotation_title).assertDoesNotExist()
    }

    @Test
    fun `an exception saving the copy leaves the drawing and save action available`() {
        openEditor { error("Draft write failed") }
        addOutline()
        node(R.string.chat_annotation_save_copy).performClick()
        waitFor(R.string.chat_annotation_failed)
        assertSingleLiveError(R.string.chat_annotation_failed)
        node(R.string.chat_annotation_undo).assertExists()
        node(R.string.chat_annotation_save_copy).assertIsEnabled()
    }

    @Test
    fun `switching drafts clears the failed annotation even when both drafts contain the same image`() {
        val source = makeSource()
        var session by mutableStateOf("first")
        val save: suspend (String) -> Boolean = { false }
        compose.setContent {
            MuseTheme {
                InputBar(
                    state = MuseInputState(reasoningSessionId = session, pendingImages = listOf(source), autoFocus = false),
                    callbacks = InputBarCallbacks(beginImageAnnotation = { selected ->
                        assertEquals(source, selected)
                        save
                    }),
                )
            }
        }
        fun annotatePendingImage() {
            val imageLabel = compose.activity.getString(R.string.chat_pending_image_cd, 1)
            compose.onNodeWithContentDescription(imageLabel).performClick()
            node(R.string.chat_annotation_title).assertIsEnabled().performClick()
            waitFor(R.string.access_choose_region)
        }

        annotatePendingImage()
        addOutline()
        node(R.string.chat_annotation_save_copy).performClick()
        waitFor(R.string.chat_annotation_failed)
        compose.runOnIdle { session = "second" }
        node(R.string.chat_annotation_title).assertDoesNotExist()

        annotatePendingImage()
        node(R.string.chat_annotation_failed).assertDoesNotExist()
        node(R.string.chat_annotation_undo).assertDoesNotExist()
        node(R.string.chat_annotation_save_copy).assertIsNotEnabled()
    }

    private fun assertSingleLiveError(@StringRes id: Int) {
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.onAllNodes(hasText(text(id)) and polite).assertCountEquals(1)
        compose.onAllNodesWithText(text(id)).assertCountEquals(1)
    }

    private fun openEditor(
        source: String = makeSource(),
        @StringRes ready: Int = R.string.access_choose_region,
        save: suspend (String) -> Boolean = { true },
    ) {
        compose.setContent {
            MaterialTheme {
                if (editorOpen) ChatImageAnnotationDialog(source, save) { editorOpen = false }
            }
        }
        waitFor(ready)
    }

    private fun makeSource(): String {
        val bitmap = Bitmap.createBitmap(80, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        return try {
            encodeChatImage(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun reopenEditor() {
        compose.runOnIdle { editorOpen = true }
        waitFor(R.string.access_choose_region)
    }

    private fun addOutline() {
        node(R.string.access_choose_region).performScrollTo().performClick()
        waitFor(R.string.access_add_frame)
        node(R.string.access_add_frame).performScrollTo().performClick()
        waitFor(R.string.chat_annotation_undo)
    }

    private fun text(@StringRes id: Int): String = compose.activity.getString(id)

    private fun node(@StringRes id: Int): SemanticsNodeInteraction = compose.onNodeWithText(text(id))

    private fun waitFor(@StringRes id: Int) {
        val label = text(id)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
