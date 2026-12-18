package io.zer0.muse.ui.terminal

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.zer0.muse.R
import io.zer0.muse.terminal.TerminalChatOrigin
import io.zer0.muse.terminal.TerminalChatTarget
import io.zer0.muse.terminal.TerminalReceipt
import io.zer0.muse.terminal.TerminalSendPreview
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TerminalActionsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val target = TerminalChatTarget(TerminalChatOrigin("fixture-chat", 2, 0), "Time zones")
    private val receipt = TerminalReceipt(3, "date -u", target.origin).also { it.append("fixture output\r\n".toByteArray()) }
    private var liveTarget = target
    private val previousFontScale = RuntimeEnvironment.getFontScale()

    @After
    fun restoreFontScale() {
        RuntimeEnvironment.setFontScale(previousFontScale)
    }

    @Test
    fun previewAndCancelLeaveTheQueueEmptyAndExplicitConfirmationSendsTheReviewedPayload() {
        val sends = mutableListOf<Pair<TerminalChatTarget, String>>()
        render { destination, text -> sends.add(destination to text) }
        openPreview()

        compose.onNode(
            hasText(label(R.string.terminal_preview_confirm)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading),
        ).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.terminal_preview_target)).assertIsDisplayed()
        compose.onNodeWithText(target.title).assertIsDisplayed()
        compose.onNodeWithText("date -u\nfixture output").assertIsDisplayed()
        compose.runOnIdle { assertTrue(sends.isEmpty()) }

        button(R.string.common_cancel).performClick()
        button(R.string.terminal_preview_confirm).assertDoesNotExist()
        compose.runOnIdle { assertTrue(sends.isEmpty()) }
        openPreview()
        button(R.string.terminal_preview_confirm).performClick()

        val message = compose.activity.getString(R.string.runtime_terminal_receipt, "date -u", "fixture output")
        compose.runOnIdle { assertEquals(listOf(target to message), sends) }
        button(R.string.terminal_preview_confirm).assertDoesNotExist()
    }

    @Test
    fun lateOutputIsDisplayedAndNeedsASecondExplicitConfirmation() {
        val sends = mutableListOf<String>()
        render { _, text -> sends.add(text) }
        openPreview()
        compose.runOnIdle { receipt.append("late line".toByteArray()) }
        button(R.string.terminal_preview_confirm).performClick()

        compose.onNodeWithText(label(R.string.terminal_preview_updated)).assertIsDisplayed()
        compose.onNodeWithText("date -u\nfixture output\r\nlate line").assertIsDisplayed()
        compose.runOnIdle { assertTrue(sends.isEmpty()) }

        button(R.string.terminal_preview_confirm).performClick()
        val expected = compose.activity.getString(R.string.runtime_terminal_receipt, "date -u", "fixture output\r\nlate line")
        compose.runOnIdle { assertEquals(listOf(expected), sends) }
    }

    @Test
    fun returningToTheSameChatIdDoesNotSendAnOldPreview() {
        var calls = 0
        render { _, _ ->
            calls++
            true
        }
        openPreview()
        compose.runOnIdle { liveTarget = target.copy(origin = target.origin.copy(switchToken = 4)) }
        button(R.string.terminal_preview_confirm).performClick()

        button(R.string.terminal_preview_confirm).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, calls)
            assertEquals(label(R.string.terminal_preview_unavailable), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun callbackExceptionClosesThePreviewAndDoesNotRetryAutomatically() {
        var calls = 0
        render { _, _ ->
            calls++
            error("Synthetic submit exception")
        }
        openPreview()
        button(R.string.terminal_preview_confirm).performClick()

        button(R.string.terminal_preview_confirm).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, calls)
            assertEquals(label(R.string.terminal_preview_send_failed), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun largeTextKeepsBothActionsVisibleBesideLongOutput() {
        receipt.append(("another synthetic line\n".repeat(500)).toByteArray())
        render(fontScale = 2f) { _, _ -> error("Only the preview is opened") }
        openPreview()

        val cancel = button(R.string.common_cancel).assertIsDisplayed()
        val confirm = button(R.string.terminal_preview_confirm).assertIsDisplayed()
        assertTrue(cancel.fetchSemanticsNode().boundsInRoot.top < confirm.fetchSemanticsNode().boundsInRoot.top)
        cancel.performClick()
        button(R.string.terminal_preview_confirm).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun longTargetUsesFullWidthAndTheExactReceiptRemainsInTheScrollableBody() {
        val title = "Time zones for the December release and the follow-up conversation"
        liveTarget = target.copy(title = title)
        val tail = "first output line\n" + "fixture output\n".repeat(80) + "last output line"
        val longReceipt = TerminalReceipt(3, "date -u", target.origin).also { it.append(tail.toByteArray()) }
        render(fontScale = 2f, receiptToPreview = longReceipt) { _, _ -> error("Only the preview is opened") }
        openPreview()

        val label = compose.onNodeWithText(label(R.string.terminal_preview_target)).assertIsDisplayed()
        val titleWithLayout = hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val titleNode = compose.onNode(titleWithLayout, useUnmergedTree = true).assertIsDisplayed()
        assertTrue(label.fetchSemanticsNode().boundsInRoot.bottom <= titleNode.fetchSemanticsNode().boundsInRoot.top)
        val titleLayouts = mutableListOf<TextLayoutResult>()
        titleNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(titleLayouts)) }
        val titleLayout = titleLayouts.single()
        assertEquals(2f, titleLayout.layoutInput.density.fontScale)
        assertTrue(titleLayout.lineCount > 1)
        assertFalse(titleLayout.hasVisualOverflow)
        assertTrue((0 until titleLayout.lineCount).none(titleLayout::isLineEllipsized))

        val scroll = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy)
        val payload = "date -u\n" + tail
        val payloadWithLayout = hasText(payload) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val payloadNode = compose.onNode(payloadWithLayout and hasAnyAncestor(scroll), useUnmergedTree = true)
        val outputLayouts = mutableListOf<TextLayoutResult>()
        payloadNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(outputLayouts)) }
        val outputLayout = outputLayouts.single()
        assertEquals(payload, outputLayout.layoutInput.text.text)
        assertFalse(outputLayout.didOverflowHeight)
        assertEquals(payload.length, outputLayout.getLineEnd(outputLayout.lineCount - 1))
        button(R.string.terminal_preview_confirm).assertIsDisplayed()
    }

    private fun render(
        fontScale: Float = 1f,
        receiptToPreview: TerminalReceipt = receipt,
        onSend: (TerminalChatTarget, String) -> Boolean,
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent {
            check(LocalDensity.current.fontScale == fontScale)
            MuseTheme {
                var showActions by remember { mutableStateOf(false) }
                MuseCapsuleButton(text = "More", onClick = { showActions = true })
                TerminalActions(
                    showActions = showActions,
                    onDismissActions = { showActions = false },
                    canPreview = true,
                    capturePreview = { TerminalSendPreview.capture(receiptToPreview, 3, liveTarget) },
                    onSendToAi = onSend,
                    onWorkspaceOutput = {},
                    onClear = {},
                    onRestart = null,
                    onStopProcess = null,
                )
            }
        }
    }

    private fun openPreview() {
        compose.onNode(hasText("More") and hasClickAction()).performClick()
        button(R.string.terminal_preview_send).performClick()
    }

    private fun button(key: Int) = compose.onNode(hasText(label(key)) and hasClickAction())

    private fun label(key: Int): String = compose.activity.getString(key)
}
