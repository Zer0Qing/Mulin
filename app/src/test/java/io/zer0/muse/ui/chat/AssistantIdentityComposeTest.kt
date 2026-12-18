package io.zer0.muse.ui.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.agentbot.AgentBotMessageHandoffPreview
import io.zer0.muse.ui.agentbot.HanaMessageHandoff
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
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w320dp-h568dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantIdentityComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun matchingAvatarsAndNamesKeepTheirSpokenLabelsAndTargetAfterReorder() {
        val name = "用于窄屏大字换行的同名合成助手".repeat(4)
        val source = (1..30).joinToString("\n") { "合成原消息的第 ${it} 行" }
        val a = AssistantEntity(id = "fixture-assistant-a", name = name, avatarEmoji = "🌙")
        val b = a.copy(id = "fixture-assistant-b", summary = "private-fixture@example.invalid")
        val single = AssistantEntity(id = "fixture-single", name = "独立助手")
        val assistants = mutableStateOf(listOf(a, b, single))
        val selected = mutableStateOf<AssistantEntity?>(null)
        var confirmed: String? = null
        compose.setContent {
            MuseTheme(fontSizeScale = "1.6") {
                val picked = selected.value
                if (picked == null) {
                    ChatAssistantPicker(
                        assistants = assistants.value,
                        currentId = null,
                        originChanged = false,
                        onDismiss = {},
                        onPick = {
                            selected.value = it
                            true
                        },
                    )
                } else {
                    AgentBotMessageHandoffPreview(
                        handoff = HanaMessageHandoff(
                            assistantId = picked.id,
                            assistantName = picked.name,
                            sessionId = "fixture-target-session",
                            sourceSessionId = "fixture-source-session",
                            spaceId = "fixture-space",
                            sourceMessageId = "fixture-source-message",
                            sourceText = source,
                            sourceVariantGroupId = null,
                            sourceVariantIndex = 0,
                            sourceVariantCount = 1,
                            sourceSeq = 2,
                            materials = emptyList(),
                            images = emptyList(),
                            generation = 0,
                        ),
                        assistant = picked,
                        assistants = assistants.value,
                        onDismiss = {},
                        onSubmit = { confirmed = it.assistantId },
                    )
                }
            }
        }

        val first = hasText(name) and hasText("KHHUUL")
        val second = hasText(name) and hasText("FNJMXW")
        compose.onNode(first and hasClickAction()).performScrollTo().assertIsDisplayed()
        compose.onNode(second and hasClickAction()).performScrollTo().assertIsDisplayed()
        val titles = compose.onAllNodesWithText(name, useUnmergedTree = true)
        assertEquals(2, titles.fetchSemanticsNodes().size)
        for (index in 0..1) {
            val layout = titles[index].textLayout()
            assertEquals(2, layout.lineCount)
            assertTrue(layout.isLineEllipsized(1))
        }
        for (label in listOf("KHHUUL", "FNJMXW")) {
            val layout = compose.onNodeWithText(label, useUnmergedTree = true).textLayout()
            assertOneVisibleLine(label, layout)
        }
        compose.onNodeWithText("独立助手").performScrollTo().assertIsDisplayed()
        assertEquals(1, compose.onNodeWithText("独立助手", useUnmergedTree = true).textLayout().lineCount)
        compose.onNodeWithText(b.summary).assertDoesNotExist()

        compose.runOnIdle { assistants.value = listOf(single, b, a) }
        compose.onNode(second and hasClickAction()).performScrollTo().performClick()
        compose.onNode(second).assertIsDisplayed()
        val title = compose.onNodeWithText(name, useUnmergedTree = true).textLayout()
        assertEquals(2, title.lineCount)
        assertTrue(title.isLineEllipsized(1))
        val label = compose.onNodeWithText("FNJMXW", useUnmergedTree = true).textLayout()
        assertOneVisibleLine("FNJMXW", label)
        val resources = compose.activity.resources
        compose.onNodeWithText(resources.getString(R.string.common_expand)).performScrollTo().performClick()
        compose.onNodeWithText(resources.getString(R.string.common_collapse)).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(source) and hasSetTextAction()).assertExists()
        val quote = compose.onNode(hasText(source) and !hasSetTextAction(), useUnmergedTree = true).textLayout()
        assertTrue(quote.lineCount >= 30)
        assertTrue(!quote.isLineEllipsized(quote.lineCount - 1))
        compose.onNodeWithText(resources.getString(R.string.hana_handoff_delivery_origin))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("KHHUUL").assertDoesNotExist()
        compose.onNodeWithTag("hana_handoff_dismiss").assertIsDisplayed()
        compose.onNodeWithTag("hana_handoff_confirm").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(b.id, confirmed) }
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        checkNotNull(fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action)(results)
        return results.single()
    }

    private fun assertOneVisibleLine(label: String, layout: TextLayoutResult) {
        assertEquals(1, layout.lineCount)
        assertEquals(label.length, layout.getLineEnd(0, visibleEnd = true))
        assertTrue(kotlin.math.ceil(layout.getLineRight(0) - layout.getLineLeft(0)) <= layout.size.width + 1)
    }

    @Test
    fun builtInStatusAndCollidingCodesAreStableAcrossDisplayOrder() {
        val first = AssistantEntity(id = "fixture-collision-08583", name = "相同名字")
        val second = first.copy(id = "fixture-collision-16055")
        val builtIn = first.copy(id = "default")
        val disabled = first.copy(id = "disabled", enabled = false)
        val unique = first.copy(id = "unique", name = "独立助手")
        val assistants = listOf(second, builtIn, unique, disabled, first)
        val expected = mapOf(
            first.id to ChatAssistantIdentity.Code("ENRYZX"),
            second.id to ChatAssistantIdentity.Code("AFKRLE"),
            builtIn.id to ChatAssistantIdentity.BuiltIn,
        )
        assertEquals(expected, assistantChoiceIdentities(assistants, "未命名助手"))
        assertEquals(expected, assistantChoiceIdentities(assistants.reversed(), "未命名助手"))
    }
}
