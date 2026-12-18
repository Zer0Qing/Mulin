package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotGoalPlanDraft
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w320dp-h580dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HanaHandoffDialogComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun expandingTheQuoteKeepsBothActionsReachableAtLargeType() {
        val original = draft(
            source = (1..30).joinToString("\n") { "原消息中的第 ${it} 行" },
            index = 1,
            count = 3,
        )
        var confirmed: HanaMessageHandoff? = null
        compose.setContent {
            MuseTheme(fontSizeScale = "1.6") {
                AgentBotMessageHandoffPreview(original, null, onDismiss = {}, onSubmit = { confirmed = it })
            }
        }

        compose.onNodeWithText(label(R.string.hana_handoff_title)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.hana_handoff_branch, 2, 3)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.hana_handoff_materials)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.hana_handoff_source_label, 17)).assertDoesNotExist()
        compose.onNodeWithTag("hana_handoff_dismiss").assertIsDisplayed()
        compose.onNodeWithTag("hana_handoff_confirm").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_expand)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.common_collapse)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("hana_handoff_dismiss").assertIsDisplayed()
        compose.onNodeWithTag("hana_handoff_confirm").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(original, confirmed) }
    }

    @Test
    fun deliveryUsesActualConversationOwnershipAndInvalidMaterialsBlockConfirmation() {
        val state = mutableStateOf(draft())
        compose.setContent {
            MuseTheme { AgentBotMessageHandoffPreview(state.value, null, onDismiss = {}, onSubmit = {}) }
        }

        compose.onNodeWithText(label(R.string.hana_handoff_delivery_origin)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.hana_handoff_delivery_here)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.hana_handoff_branch, 1, 1)).assertDoesNotExist()

        compose.runOnIdle {
            state.value = state.value.copy(
                sourceSessionId = state.value.sessionId,
                materials = listOf(HanaHandoffMaterial("material", "会议纪要", null)),
                phase = HanaHandoffPhase.MATERIALS_UNAVAILABLE,
            )
        }
        compose.onNodeWithText(label(R.string.hana_handoff_delivery_origin)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.hana_handoff_delivery_here)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(label(R.string.hana_handoff_material_unavailable)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("会议纪要").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("hana_handoff_confirm").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    fun blockedExecutionOpensTheBackgroundSettingWithoutExecuting() {
        val plan = requireNotNull(BotGoalPlanDraft.read("proposal", """
            ```bot-goal-plan
            {"schema":1,"title":"计划","objective":"核对来源","scope":"原消息","steps":["读取资料"],"deliverable":"摘要","acceptance":["有出处"]}
            ```
        """.trimIndent()))
        val enabled = mutableStateOf(false)
        val settingChanges = mutableListOf<Boolean>()
        var executed = 0
        compose.setContent {
            MuseTheme {
                AgentBotGoalPlanPreview(
                    draft = plan,
                    teams = emptyList(),
                    canExecute = enabled.value,
                    onDismiss = {},
                    onFavorite = {},
                    onExecute = { _, _ -> executed++ },
                    onOpenRun = null,
                    backgroundBlocked = !enabled.value,
                    backgroundSettingsRow = ChatMoreRow.Toggle(
                        key = BOT_LIVE_ENABLED_MENU_KEY,
                        icon = MuseIcons.activity,
                        label = label(R.string.bot_live_panel_enabled),
                        checked = enabled.value,
                    ) {
                        settingChanges += it
                        enabled.value = it
                    },
                )
            }
        }

        val settingLabel = label(R.string.bot_live_panel_enabled)
        val backgroundSwitch = compose.onNode(hasContentDescription(settingLabel) and isToggleable())
        compose.onNodeWithText(label(R.string.hana_goal_handoff_enable_background)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.bot98_planview_execute)).assertIsNotEnabled()
        backgroundSwitch.assertDoesNotExist()

        compose.onNodeWithText(label(R.string.hana_goal_background_settings)).performClick()
        compose.onNodeWithText(settingLabel).assertIsDisplayed()
        backgroundSwitch.assertIsDisplayed().assertIsOff()
        compose.runOnIdle {
            assertEquals(emptyList<Boolean>(), settingChanges)
            assertEquals(0, executed)
        }

        backgroundSwitch.performClick().assertIsOn()
        compose.runOnIdle {
            assertEquals(listOf(true), settingChanges)
            assertEquals(0, executed)
        }
    }

    private fun label(id: Int, vararg args: Int) = compose.activity.getString(id, *args.toTypedArray())

    private fun draft(source: String = "原话", index: Int = 0, count: Int = 1) = HanaMessageHandoff(
        assistantId = "assistant",
        assistantName = "资料助手",
        sessionId = "work",
        sourceSessionId = "origin",
        spaceId = "space",
        sourceMessageId = "message",
        sourceVariantGroupId = "version",
        sourceVariantIndex = index,
        sourceVariantCount = count,
        sourceSeq = 17,
        sourceText = source,
        materials = emptyList(),
        images = emptyList(),
        generation = 1,
    )
}
