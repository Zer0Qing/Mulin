package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import io.zer0.muse.R
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentConversationStatusStackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun longApprovalStaysOnOneLineAndOpensItsOwnAction() {
        val detail = "调研 2027 年中国大陆普通专升本各省份的考试大纲发布规律与报名时间，取样不少于 8 个省份并归纳早开、常规、晚开节奏"
        var opened = 0
        compose.setContent {
            MuseTheme { StatusBars("conversation", listOf(approval("approval", detail) { opened++ })) }
        }

        val longTitle = textLayout(detail)
        assertEquals(1, longTitle.lineCount)
        assertTrue(longTitle.isLineEllipsized(0))
        assertCompleteLabel("待确认")
        count().assertDoesNotExist()
        primary().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun otherApprovalOpensFromListWithoutInvokingFirst() {
        val selected = mutableListOf<String>()
        compose.setContent {
            MuseTheme {
                StatusBars(
                    "conversation",
                    listOf(
                        approval("first", "导出报告") { selected += "first" },
                        approval("second", "共享资料") { selected += "second" },
                    ),
                )
            }
        }

        compose.onNodeWithText("共享资料").assertDoesNotExist()
        count().performTouchInput { click() }
        compose.onNodeWithText("共享资料").assertIsDisplayed()
        compose.onNodeWithTag("ui106-botstatus-item:second").performClick()
        compose.runOnIdle { assertEquals(listOf("second"), selected) }
    }

    @Test fun dismissKeepsItemsAndHideOnlyAffectsTheChosenOrdinaryItem() {
        var opened = 0
        compose.setContent {
            MuseTheme {
                StatusBars(
                    "conversation",
                    listOf(
                        approval("approval", "导出报告") { opened++ },
                        activity("task", "整理笔记"),
                        activity("second", "查阅资料"),
                    ),
                )
            }
        }

        count().performClick()
        compose.onNodeWithTag("ui106-botstatus-item:task").assertIsDisplayed()
        closePanel()
        count().performClick()
        compose.onNodeWithTag("ui106-botstatus-item:task").assertIsDisplayed()
        compose.onNodeWithTag("ui106-botstatus-hide:approval").assertDoesNotExist()
        compose.onNodeWithTag("ui106-botstatus-hide:task").performClick()
        compose.onNodeWithTag("ui106-botstatus-item:task").assertDoesNotExist()
        compose.onNodeWithTag("ui106-botstatus-item:second").assertIsDisplayed()
        compose.onNodeWithTag("ui106-botstatus-item:approval").assertIsDisplayed()
        compose.onNodeWithTag("ui106-botstatus-restore:task").performClick()
        compose.onNodeWithTag("ui106-botstatus-item:task").assertIsDisplayed()
        compose.onNodeWithTag("ui106-botstatus-hide:task").performClick()
        closePanel()
        primary().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun hiddenItemsDoNotCrossConversationOrRestartScope() {
        val conversation = mutableStateOf("one:0")
        val items = listOf(approval("approval", "导出报告") {}, activity("task", "后台任务"))
        compose.setContent { MuseTheme { StatusBars(conversation.value, items) } }

        count().performClick()
        compose.onNodeWithTag("ui106-botstatus-hide:task").performClick()
        closePanel()
        count().assertDoesNotExist()
        primary().assertIsDisplayed()

        compose.runOnIdle { conversation.value = "two:0" }
        count().assertIsDisplayed()
        compose.runOnIdle { conversation.value = "one:1" }
        count().assertIsDisplayed()
    }

    @Test fun ordinaryTaskTitleAndProgressHaveSeparateProfileCurrentAndListTargets() {
        val taskTitle = "核对实验数据与两批采集记录"
        val running = label(R.string.chat_list_status_in_progress)
        val originalRunning = label(R.string.agent_bot_status_running)
        val task = activity("task", taskTitle).copy(
            note = originalRunning,
            actionLabel = label(R.string.agent_screen_open_task),
            progress = Ui106BotStatusProgress(1, 3),
            evidence = "核验使用的完整工作说明",
        )
        val nextTask = activity("next", "整理访谈摘要").copy(note = task.note, headerLabel = running)
        val historical = approval("verify", "旧任务待核验") {}.copy(showInHeader = false)
        val items = mutableStateOf(listOf(task, nextTask, historical))
        var profileOpens = 0
        compose.setContent {
            MuseTheme(fontSizeScale = "1.6") {
                StatusBars("conversation", items.value, compactIdentity = true, onProfile = { profileOpens++ })
            }
        }

        val name = compose.onNodeWithTag(AGENT_HEADER_NAME_TAG, useUnmergedTree = true)
        val avatar = compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true)
        val current = primary().assertIsDisplayed().assertHeightIsAtLeast(MuseIconSizes.touchTarget)
            .assertWidthIsAtLeast(MuseIconSizes.touchTarget)
            .assertContentDescriptionEquals(compose.activity.getString(R.string.ui106_botstatus_steps, 1, 3))
        val all = count().assertIsDisplayed().assertHeightIsAtLeast(MuseIconSizes.touchTarget)
            .assertWidthIsAtLeast(MuseIconSizes.touchTarget)
            .assertContentDescriptionEquals(compose.activity.resources.getQuantityString(R.plurals.chat_status_remaining, 1, 1))
        val primaryBounds = current.fetchSemanticsNode().boundsInRoot
        val moreBounds = all.fetchSemanticsNode().boundsInRoot
        assertTrue(primaryBounds.top >= name.fetchSemanticsNode().boundsInRoot.bottom)
        assertTrue(primaryBounds.right < moreBounds.left)
        assertCompleteLabel(originalRunning)
        val titleLayout = textLayout(taskTitle)
        assertEquals(1, titleLayout.lineCount)
        assertTrue(titleLayout.getLineEnd(0, visibleEnd = true) > 0)
        compose.onNodeWithText("核验使用的完整工作说明").assertDoesNotExist()

        avatar.performTouchInput { click() }
        name.performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, profileOpens) }
        compose.onNodeWithTag("ui106-botstatus-close").assertDoesNotExist()

        current.performTouchInput { click() }
        compose.onNodeWithText(label(R.string.ui106_botstatus_current)).assertIsDisplayed()
        compose.onNodeWithText("核验使用的完整工作说明").assertIsDisplayed()
        compose.onNodeWithText("整理访谈摘要").assertDoesNotExist()
        closePanel()

        all.performTouchInput { click() }
        compose.onNodeWithTag("ui106-botstatus-item:next").assertIsDisplayed().performTouchInput { click() }
        compose.onNodeWithText(label(R.string.ui106_botstatus_current)).assertIsDisplayed()
        closePanel()
        compose.onNodeWithText("整理访谈摘要", useUnmergedTree = true).assertIsDisplayed()
        assertCompleteLabel(running)
        compose.onNodeWithText("旧任务待核验").assertDoesNotExist()

        all.performTouchInput { click() }
        compose.onNodeWithTag("ui106-botstatus-item:verify").assertIsDisplayed()
        closePanel()
        compose.runOnIdle { items.value = listOf(historical) }
        primary().assertDoesNotExist()
        count().assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h560dp-mdpi")
    fun longAssistantNameKeepsFullAccessibilityTextInsideTheCapsule() {
        val fullName = "Assistant for the research and editorial planning team"
        compose.setContent {
            MuseTheme(fontSizeScale = "1.6") {
                StatusBars("conversation", emptyList(), assistantName = fullName)
            }
        }

        val title = compose.onNodeWithText(fullName, useUnmergedTree = true).assertIsDisplayed()
        val capsule = compose.onNodeWithTag(AGENT_HEADER_NAME_TAG, useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val bounds = title.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.left > capsule.left && bounds.right < capsule.right)
        val layout = textLayout(fullName)
        assertEquals(1, layout.lineCount)
        assertTrue(layout.isLineEllipsized(0))
        assertTrue(layout.getLineEnd(0, visibleEnd = true) > 0)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w280dp-h640dp-mdpi")
    fun tightHeaderKeepsIdentityAndUsesASecondLineForTheTaskTitle() {
        val taskTitle = "核对两份展览说明中的开放时间与交通安排"
        val running = label(R.string.chat_list_status_in_progress)
        val task = activity("task", taskTitle).copy(
            note = label(R.string.agent_bot_status_running),
            headerLabel = running,
            progress = Ui106BotStatusProgress(12, 18),
        )
        val parallel = List(12) { index -> activity("task-${index + 1}", "整理补充资料") }
        var profilesOpened = 0
        compose.setContent {
            MuseTheme(fontSizeScale = "1.6") {
                StatusBars("conversation", listOf(task) + parallel, compactIdentity = true, onProfile = { profilesOpened++ })
            }
        }

        val name = compose.onNodeWithTag(AGENT_HEADER_NAME_TAG, useUnmergedTree = true).assertIsDisplayed()
        val avatar = compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true).assertIsDisplayed()
        val search = compose.onNodeWithContentDescription(label(R.string.home_drawer_global_search)).assertIsDisplayed()
        val bounds = name.fetchSemanticsNode().boundsInRoot
        assertCompleteLabel("小聆")
        assertTrue(avatar.fetchSemanticsNode().boundsInRoot.right <= bounds.left)
        assertTrue(bounds.right <= search.fetchSemanticsNode().boundsInRoot.left)
        name.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, profilesOpened) }

        val currentBounds = primary().assertIsDisplayed().assertHeightIsAtLeast(MuseIconSizes.touchTarget)
            .assertContentDescriptionEquals(compose.activity.getString(R.string.ui106_botstatus_steps, 12, 18))
            .fetchSemanticsNode().boundsInRoot
        val allBounds = count().assertIsDisplayed().assertHeightIsAtLeast(MuseIconSizes.touchTarget)
            .assertContentDescriptionEquals(compose.activity.resources.getQuantityString(R.plurals.chat_status_remaining, 12, 12))
            .fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.bottom <= currentBounds.top)
        assertTrue(currentBounds.right <= allBounds.left)
        assertCompleteLabel(running)
        val statusBounds = compose.onNodeWithText(running, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val titleBounds = compose.onNodeWithText(taskTitle, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val titleLayout = textLayout(taskTitle)
        assertEquals(1, titleLayout.lineCount)
        assertTrue("Title only shows an ellipsis", titleLayout.getLineEnd(0, visibleEnd = true) >= 2)
        assertTrue(statusBounds.bottom <= titleBounds.top)
        assertTrue(titleBounds.bottom <= currentBounds.bottom)
    }

    @Test fun singleBrowserActivityUsesLightweightCapsuleAndReturnsItsTopSpace() {
        val items = mutableStateOf(emptyList<Ui106BotStatusItem>())
        var topHeight = 0
        compose.setContent { MuseTheme { StatusBars("conversation", items.value, onTopHeight = { topHeight = it }) } }
        val idleHeight = compose.runOnIdle { topHeight }
        compose.runOnIdle {
            items.value = listOf(Ui106BotStatusItem("browser", ConversationStatusKind.BROWSER, "正在查阅"))
        }
        primary().assertIsDisplayed().assertHeightIsEqualTo(MuseIconSizes.touchTarget)
        compose.onNodeWithTag(AGENT_STATUS_SURFACE_TAG, useUnmergedTree = true)
            .assertHeightIsEqualTo(MuseIconSizes.iconLarge)
        count().assertDoesNotExist()
        val statusHeight = with(compose.density) { MuseIconSizes.touchTarget.roundToPx() }
        compose.runOnIdle { assertEquals(idleHeight + statusHeight, topHeight) }

        primary().performTouchInput { click() }
        compose.onNodeWithText(label(R.string.ui106_botstatus_current)).assertIsDisplayed()
        closePanel()
        compose.runOnIdle { items.value = emptyList() }
        primary().assertDoesNotExist()
        compose.runOnIdle { assertEquals(idleHeight, topHeight) }
    }

    @Test fun incomingWorkDoesNotReplaceSelectionAndApprovalsStillTakePriority() {
        val state = Ui106BotStatusState()
        val first = activity("first", "整理笔记")
        val later = activity("later", "查阅资料")
        val pending = approval("approval", "导出报告") {}

        state.retainWorkingSelection(listOf(first))
        assertEquals(first, state.current(listOf(later, first)))
        assertEquals(pending, state.current(listOf(later, first, pending)))
        state.hide(pending)
        val visible = state.visible(listOf(later, first, pending), setOf(ConversationStatusKind.ACTION.name))
        assertEquals(pending, state.current(visible))
        assertEquals(first, state.current(listOf(later, first)))
    }

    @Composable
    private fun StatusBars(
        scope: String,
        items: List<Ui106BotStatusItem>,
        compactIdentity: Boolean = false,
        onProfile: () -> Unit = {},
        onTopHeight: (Int) -> Unit = {},
        assistantName: String = "小聆",
    ) {
        val state = remember(scope) { Ui106BotStatusState() }
        val visible = state.visible(items, emptySet())
        val headerItems = visible.filter { it.showInHeader }
        val current = state.current(headerItems)
        SideEffect { state.retainWorkingSelection(headerItems) }
        val open: (Ui106BotStatusItem) -> Unit = { item ->
            state.close()
            item.action?.invoke()
        }
        AgentConversationTopOverlay(onHeightChanged = onTopHeight) {
            AgentConversationHeader(host = null, museClassic = false, header = {
                AgentFloatingHeader(
                    assistant = agentProfileAssistant(null, assistantName, null),
                    leadingIcon = MuseIcons.sliders,
                    leadingLabel = label(R.string.home_settings_cd),
                    onLeadingClick = {},
                    onOpenProfile = onProfile,
                    onOpenSearch = {},
                    quickActions = emptyList(),
                    sessionRows = emptyList(),
                    toolRows = emptyList(),
                    hasActivity = false,
                    compactIdentity = compactIdentity,
                )
            }) {
                key(state) {
                    AgentStatusCapsule(current, headerItems.size, { item ->
                        if (item.requiresAttention) open(item) else state.openCurrent(item)
                    }, state::openAll)
                }
            }
        }
        AgentConversationStatusStack(state, items, visible, emptySet(), { _, _ -> }, open)
    }

    private fun assertCompleteLabel(label: String) {
        val node = compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val layout = textLayout(label)
        val bounds = node.boundsInRoot
        assertEquals(node.size.width.toFloat(), bounds.width, 1f)
        assertEquals(node.size.height.toFloat(), bounds.height, 1f)
        assertEquals(label.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        // Text semantics can reconstruct a paragraph at a wider constraint than the placed node.
        for (line in 0 until layout.lineCount) {
            assertFalse(label, layout.isLineEllipsized(line))
            assertTrue(label, layout.getLineRight(line) - layout.getLineLeft(line) <= bounds.width + 1f)
            assertTrue(label, layout.getLineTop(line) >= 0f && layout.getLineBottom(line) <= bounds.height + 1f)
        }
    }

    private fun textLayout(label: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        return layouts.single()
    }

    private fun label(id: Int): String = compose.activity.getString(id)
    private fun closePanel() = compose.onNodeWithTag("ui106-botstatus-close").performClick()
    private fun count() = compose.onNodeWithTag(AGENT_STATUS_ALL_TAG)
    private fun primary() = compose.onNodeWithTag(AGENT_STATUS_CURRENT_TAG)

    private fun approval(id: String, title: String, action: () -> Unit) = Ui106BotStatusItem(
        id = id,
        kind = ConversationStatusKind.ACTION,
        title = title,
        note = "待确认",
        action = action,
    )

    private fun activity(id: String, title: String) = Ui106BotStatusItem(id, ConversationStatusKind.COLLABORATION, title)
}
