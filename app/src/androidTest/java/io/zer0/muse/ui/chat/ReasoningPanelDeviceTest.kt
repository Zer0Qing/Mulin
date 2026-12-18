package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.ui.common.chat.MuseThinkingPanel
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class ReasoningPanelDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun collapsedProcessCardLeavesContentGapBeforeTheReplyAvatar() {
        compose.setContent {
            MuseTheme {
                MessageBubble(
                    msg = UIMessage(role = MessageRole.ASSISTANT, content = "Sample reply", reasoning = "Sample reasoning"),
                    isStreaming = false,
                    isLastAssistant = true,
                    isTranslating = false,
                    isReasoningExpanded = false,
                    replyTrace = ChatReplyTrace(
                        receipts = emptyList(),
                        active = false,
                        toolRoundActive = false,
                        elapsedOriginMs = null,
                    ),
                    onEdit = null,
                    onQuote = {},
                    onRegenerate = null,
                    onTranslate = {},
                )
            }
        }

        val header = compose.onNode(hasText(context.getString(R.string.ux91_traceui_thinking)) and hasClickAction())
        val avatar = compose.onNodeWithContentDescription(context.getString(R.string.common_avatar_cd, BUILT_IN_ASSISTANT_NAME))
        val gap = avatar.fetchSemanticsNode().boundsInRoot.top - header.fetchSemanticsNode().boundsInRoot.bottom
        val expected = with(compose.density) { MusePaddings.contentGap.roundToPx() }
        assertTrue(gap >= expected)
    }

    @Test
    fun collapsedReasoningStaysPrivateAndManualExpansionSurvivesCompletion() {
        val body = "Review the sample"
        var active by mutableStateOf(true)
        var expanded by mutableStateOf(false)
        val selectionToolbarShown = AtomicBoolean(false)
        val toolbar = object : TextContextMenuProvider {
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                selectionToolbarShown.set(true)
                awaitCancellation()
            }
        }
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar) {
                    Column(Modifier.safeDrawingPadding()) {
                        MuseThinkingPanel(
                            reasoning = body,
                            expanded = expanded,
                            onToggle = { expanded = !expanded },
                            translucentBackground = false,
                            isThinkingActive = active,
                            reasoningDurationMs = 4_000L.takeUnless { active },
                        )
                    }
                }
            }
        }

        fun header(label: Int) = compose.onNode(hasText(context.getString(label)) and hasClickAction())
        val text = compose.onNodeWithText(body, useUnmergedTree = true)
        header(R.string.chat_thinking_active).assertIsDisplayed()
        text.assertDoesNotExist()
        header(R.string.chat_thinking_active).performClick()
        text.assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.chat_thinking_active), useUnmergedTree = true).assertCountEquals(1)

        compose.runOnIdle { active = false }
        header(R.string.ux91_traceui_thinking).assertIsDisplayed()
        val elapsed = context.getString(R.string.chat_reasoning_elapsed, 4L)
        val expandedLabel = context.getString(R.string.ux91_traceui_expanded)
        val completedSummary = SemanticsMatcher("Completed reasoning is expanded and announces its elapsed time") {
            val summary = it.config.getOrNull(SemanticsProperties.StateDescription)
            summary != null && elapsed in summary && expandedLabel in summary
        }
        compose.onNode(
            hasText(context.getString(R.string.ux91_traceui_thinking)) and hasClickAction() and completedSummary,
        ).assertIsDisplayed()
        text.assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.ux91_traceui_thinking), useUnmergedTree = true).assertCountEquals(1)
        val layouts = mutableListOf<TextLayoutResult>()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        text.performTouchInput { longClick(layouts.single().getBoundingBox(1).center) }
        compose.runOnIdle { assertFalse(selectionToolbarShown.get()) }

        header(R.string.ux91_traceui_thinking).performClick()
        text.assertDoesNotExist()
    }
}
