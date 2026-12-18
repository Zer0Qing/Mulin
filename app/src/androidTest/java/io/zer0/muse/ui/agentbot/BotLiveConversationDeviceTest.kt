package io.zer0.muse.ui.agentbot

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveCommandStatus
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveProgressKind
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.BEFORE_FIRST_TOKEN
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.BOT_NAME
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.DURING_STREAM
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.FIRST_EXPRESSION
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.ORDINARY_REPLY
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.STREAM_PREFIX
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
class BotLiveConversationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val chineseContext get() = localized("zh")
    private var currentMount: MutableState<Boolean>? = null
    private val submittedAt = mutableMapOf<String, Long>()

    @Test
    fun nativeSwitchKeepsDisabledAndOrdinaryInputOnTheirExistingRoutes() = withBot { bot ->
        waitForText(chineseContext.getString(R.string.assistant_intro, BOT_NAME))
        screenshot("empty")
        val switchLabel = label(R.string.bot_live_panel_enabled)
        compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
        val toggle = compose.onNodeWithContentDescription(switchLabel, useUnmergedTree = true)
        toggle.performScrollTo().assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        pressBack()

        send(bot, DISABLED_REQUEST)
        waitForText(ORDINARY_REPLY)
        assertEquals(listOf(DISABLED_REQUEST), bot.foregroundInputs.toList())
        assertNull(bot.nativeSource(userId(bot, DISABLED_REQUEST)))
        assertTrue(bot.states().isEmpty())
        node(PANEL).assertDoesNotExist()

        compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
        toggle.performScrollTo().performClick().assertIsOn()
        assertTrue(BotLiveFeatures.enabled(bot.botId))
        pressBack()

        val (ordinarySession, ordinaryMessage) = bot.ordinaryInput(DISABLED_REQUEST)
        assertEquals(listOf(DISABLED_REQUEST), bot.messages(ordinarySession).map { it.content })
        assertNull(bot.nativeSource(ordinaryMessage))
        send(bot, DISABLED_REQUEST)
        compose.waitUntil(TIMEOUT) { bot.states().size == 1 }
        val binding = bot.states().single().binding
        assertNotNull(bot.nativeSource(binding.requestMessageId))
        assertEquals(bot.sessionId, binding.originSessionId)
        assertEquals(listOf(DISABLED_REQUEST), bot.foregroundInputs.toList())
    }

    @Test
    fun threeInputsStayOrderedBeforeFirstTokenDuringStreamingAndDuringTool() = withBot(enabled = true) { bot ->
        send(bot, BEFORE_FIRST_TOKEN)
        compose.waitUntil(TIMEOUT) { bot.waitingForFirstToken.isCompleted }
        val before = listOf("窗外有风。", "纸鸢带着尾巴。", "我在窗边等。")
        before.forEach { send(bot, it) }
        waitForText(before.last())
        assertUserOrder(bot, listOf(BEFORE_FIRST_TOKEN) + before)

        send(bot, DURING_STREAM)
        compose.waitUntil(TIMEOUT) { bot.waitingDuringStream.isCompleted }
        waitForText(STREAM_PREFIX)
        val during = listOf("云变白了。", "风小了一点。", "故事写到这里。")
        during.forEach { send(bot, it) }
        waitForText(during.last())
        assertUserOrder(bot, listOf(BEFORE_FIRST_TOKEN) + before + DURING_STREAM + during)

        send(bot, FIRST_TASK)
        compose.waitUntil(TIMEOUT) { bot.states().size == 1 }
        val task = bot.states().single().binding.taskId
        bot.scheduler.start(intervalMs = 100)
        compose.waitUntil(TIMEOUT) { FIRST_EXPRESSION in bot.toolStarts }
        val originalRuns = bot.runs(task).map { it.runId }
        val originalModelCount = bot.backgroundRequests.size
        val originalForegroundCount = bot.foregroundInputs.size
        val inTool = listOf("进展怎么样？", "做到哪一步了？", "查一下进度")
        inTool.forEachIndexed { index, input ->
            send(bot, input)
            compose.waitUntil(TIMEOUT) {
                bot.messages().count { it.role == MessageRole.ASSISTANT && it.content.contains(FIRST_TASK) } == index + 1
            }
        }
        waitForText(inTool.last())
        assertUserOrder(bot, listOf(BEFORE_FIRST_TOKEN) + before + DURING_STREAM + during + FIRST_TASK + inTool)
        assertEquals(listOf(task), bot.states().map { it.binding.taskId })
        assertEquals(originalRuns, bot.runs(task).map { it.runId })
        assertEquals(originalModelCount, bot.backgroundRequests.size)
        assertEquals(originalForegroundCount, bot.foregroundInputs.size)
        assertEquals(listOf(FIRST_EXPRESSION), bot.toolStarts.toList())
        assertTrue(bot.toolStops.isEmpty())
    }

    @Test
    fun pauseAmendResumeRejectsLateExecutionAndCancellationSurvivesReopening() = withBot(enabled = true) { bot ->
        send(bot, FIRST_TASK)
        compose.waitUntil(TIMEOUT) { bot.states().size == 1 }
        val task = bot.states().single().binding.taskId
        bot.scheduler.start(intervalMs = 100)
        compose.waitUntil(TIMEOUT) { FIRST_EXPRESSION in bot.toolStarts }
        val stalePermit = bot.currentPermit(task)

        clickControl(R.string.bot_live_panel_pause)
        waitForPhase(bot, task, BotLivePhase.PAUSED)
        assertEquals(listOf(FIRST_EXPRESSION), bot.toolStops.toList())
        assertEquals(listOf(FIRST_EXPRESSION), bot.toolStarts.toList())
        assertFalse(runBlocking { bot.ledger.canExecute(stalePermit) })
        waitForText(label(R.string.bot_live_panel_paused))
        screenshot("paused")

        send(bot, EAST_ONLY)
        val amendmentId = userId(bot, EAST_ONLY)
        compose.waitUntil(TIMEOUT) { bot.command(task, amendmentId)?.status == BotLiveCommandStatus.APPLIED }
        assertEquals(BotLiveCommandKind.AMEND, bot.command(task, amendmentId)?.kind)
        waitForPhase(bot, task, BotLivePhase.PAUSED)
        clickControl(R.string.bot_live_panel_resume)
        compose.waitUntil(TIMEOUT) { bot.toolStarts.size == 2 }
        assertTrue(bot.backgroundRequests.last().contains(EAST_ONLY))
        val currentPermit = bot.currentPermit(task)
        assertNotEquals(stalePermit.binding.runId, currentPermit.binding.runId)
        assertFalse(runBlocking { bot.ledger.canExecute(stalePermit) })

        node(PANEL).performClick()
        node(CANCEL).performScrollTo().performClick()
        node(CONFIRM_CANCEL).assertIsEnabled().performClick()
        waitForPhase(bot, task, BotLivePhase.CANCELLED)
        assertEquals(listOf(FIRST_EXPRESSION, FIRST_EXPRESSION), bot.toolStarts.toList())
        assertFalse(runBlocking { bot.ledger.canExecute(currentPermit) })
        assertFalse(
            runBlocking {
                bot.ledger.appendProgress(
                    currentPermit.binding,
                    BotLiveProgressKind.MILESTONE,
                    "late-fixture-event",
                    currentPermit.stateVersion,
                    Long.MAX_VALUE,
                )
            },
        )

        reopen(bot)
        waitForNode(hasTestTag(PANEL))
        node(PANEL).assertIsDisplayed().performClick()
        val cancelled = hasAnyAncestor(hasTestTag(DETAIL)) and hasText(label(R.string.bot_live_panel_cancelled))
        waitForNode(cancelled)
        compose.onNode(cancelled, useUnmergedTree = true).assertIsDisplayed()
        node(CANCEL).assertDoesNotExist()
        assertEquals(2, bot.runs(task).size)
        pressBack()
        screenshot("reopened")
    }

    @Test
    fun twoTasksAskOnceAndKeepEachAmendmentScopedInDarkNarrowLargeText() = withBot(
        enabled = true,
        dark = true,
        narrowLarge = true,
    ) { bot ->
        send(bot, FIRST_TASK)
        compose.waitUntil(TIMEOUT) { bot.states().size == 1 }
        val first = bot.states().single().binding.taskId
        send(bot, SECOND_TASK)
        compose.waitUntil(TIMEOUT) { bot.states().size == 2 }
        val second = bot.states().single { it.binding.taskId != first }.binding.taskId

        send(bot, "进展怎么样？")
        compose.waitUntil(TIMEOUT) {
            bot.messages().any { it.role == MessageRole.ASSISTANT && it.content.contains(FIRST_TASK) && it.content.contains(SECOND_TASK) }
        }
        assertTrue(bot.runs(first).isEmpty() && bot.runs(second).isEmpty())
        assertTrue(bot.backgroundRequests.isEmpty())
        bot.scheduler.start(intervalMs = 100)
        waitForPhase(bot, first, BotLivePhase.RUNNING)
        waitForPhase(bot, second, BotLivePhase.RUNNING)
        compose.waitUntil(TIMEOUT) { bot.toolStarts.size == 2 }
        send(bot, "查一下进度")
        compose.waitUntil(TIMEOUT) {
            bot.messages().count {
                it.role == MessageRole.ASSISTANT && it.content.contains(FIRST_TASK) && it.content.contains(SECOND_TASK)
            } == 2
        }
        assertEquals(1, bot.runs(first).size)
        assertEquals(1, bot.runs(second).size)
        assertEquals(2, bot.backgroundRequests.size)

        send(bot, EAST_ONLY)
        val source = userId(bot, EAST_ONLY)
        compose.waitUntil(TIMEOUT) { bot.viewModel.liveConversation.clarification.value.toSet() == setOf(first, second) }
        waitForPhase(bot, first, BotLivePhase.NEEDS_CONFIRMATION)
        waitForPhase(bot, second, BotLivePhase.NEEDS_CONFIRMATION)
        val choiceLabel = label(R.string.bot_live_panel_choose)
        val politeQuestion = hasText(choiceLabel) and
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        waitForNode(politeQuestion)
        assertEquals(1, compose.onAllNodes(politeQuestion, useUnmergedTree = true).fetchSemanticsNodes().size)
        screenshot("choose-dark-large")

        node(PANEL).assertIsDisplayed().assertHasClickAction().performClick()
        node(taskRow(first)).assertIsDisplayed().assertHasClickAction().performClick()
        compose.waitUntil(TIMEOUT) { bot.viewModel.liveConversation.selected.value == first }
        assertEquals(BotLiveCommandKind.AMEND, bot.command(first, source)?.kind)
        assertNull(bot.command(second, source))
        assertTrue(bot.viewModel.liveConversation.clarification.value.isEmpty())

        node(PANEL).performClick()
        node(taskRow(second)).assertHasClickAction().performClick()
        node(INTERJECT).performScrollTo().performClick()
        compose.waitUntil(TIMEOUT) { bot.viewModel.liveConversation.selected.value == second }
        send(bot, SOUTH_ONLY)
        val secondSource = userId(bot, SOUTH_ONLY)
        compose.waitUntil(TIMEOUT) { bot.command(second, secondSource)?.kind == BotLiveCommandKind.AMEND }
        assertNull(bot.command(first, secondSource))
        assertEquals(setOf(first, second), bot.states().map { it.binding.taskId }.toSet())
    }

    @Test
    fun landscapeEnglishKeepsSendAndTaskControlsAccessible() {
        val original = compose.activity.requestedOrientation
        try {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            compose.waitUntil(TIMEOUT) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
            withBot(enabled = true, language = "en") { bot ->
                send(bot, "Find the synthetic report", language = "en")
                bot.scheduler.start(intervalMs = 100)
                compose.waitUntil(TIMEOUT) { FIRST_EXPRESSION in bot.toolStarts }
                val pauseLabel = localized("en").getString(R.string.bot_live_panel_pause)
                compose.waitUntil(TIMEOUT) {
                    compose.onAllNodes(hasContentDescription(pauseLabel) and hasClickAction())
                        .fetchSemanticsNodes().size == 1
                }
                val pause = compose.onNodeWithContentDescription(pauseLabel)
                val task = bot.states().single().binding.taskId
                viewportEvidence("landscape-before-pause", hasContentDescription(pauseLabel))
                compose.waitUntil(TIMEOUT) { pause.isDisplayed() }
                pause.assertIsDisplayed().assertHasClickAction().performTouchInput { click() }
                waitForPhase(bot, task, BotLivePhase.PAUSED)
                assertEquals(listOf(FIRST_EXPRESSION), bot.toolStops.toList())
                node(PANEL).assertHasClickAction().performClick()
                node(CANCEL).performScrollTo().assertIsDisplayed().assertHasClickAction()
                screenshot("landscape-english")
            }
        } finally {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = original }
        }
    }

    @Test
    fun backgroundProgressKeepsTheHistoryAnchorUntilTheUserReturnsToTheEnd() = withBot(enabled = true) { bot ->
        val history = (1..18).map { "合成历史消息第 $it 条" }
        bot.seedOlderTranscript(history)
        send(bot, FIRST_TASK)
        bot.scheduler.start(intervalMs = 100)
        compose.waitUntil(TIMEOUT) { FIRST_EXPRESSION in bot.toolStarts }
        val task = bot.states().single().binding.taskId
        val transcript = node("bot_conversation_transcript")
        transcript.performTouchInput { swipeDown() }
        compose.waitForIdle()
        val anchor = history.dropLast(4).firstOrNull { compose.onNodeWithText(it).isDisplayed() }
            ?: error("No older message became visible after scrolling")
        val progress = label(R.string.bot_live_progress_needs_user)
        bot.deliverFixtureProgress(task, "fixture-progress")
        compose.waitUntil(TIMEOUT) { bot.messages().any { it.role == MessageRole.ASSISTANT && it.content == progress } }
        compose.waitForIdle()
        compose.onNodeWithText(anchor).assertIsDisplayed()
        assertFalse(compose.onNodeWithText(progress).isDisplayed())
        repeat(3) { transcript.performTouchInput { swipeUp() } }
        waitForText(progress)
        val started = SystemClock.elapsedRealtime()
        bot.deliverFixtureProgress(task, io.zer0.muse.data.agentbot.BotLiveProgressMilestone.LOGIN_PAGE)
        waitForText(label(R.string.bot_live_progress_login))
        timing("progress-to-visible", started)
        screenshot("history-progress")
    }

    @Test
    fun reducedMotionKeepsTaskControlsAvailable() {
        withBot(enabled = true, reducedMotion = true) { bot ->
            send(bot, FIRST_TASK)
            waitForNode(hasTestTag(PANEL))
            assertTrue(compose.onNodeWithTag("bot_live_reduced_motion").isDisplayed())
            node(PANEL).assertHasClickAction().performClick()
            node(CANCEL).performScrollTo().assertIsDisplayed().assertHasClickAction()
        }
    }

    private fun withBot(
        enabled: Boolean = false,
        dark: Boolean = false,
        narrowLarge: Boolean = false,
        language: String = "zh",
        reducedMotion: Boolean = false,
        block: (BotLiveConversationDeviceFixture) -> Unit,
    ) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            @Suppress("DEPRECATION")
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        BotLiveConversationDeviceFixture(context).use { bot ->
            if (enabled) BotLiveFeatures.setEnabled(bot.botId, true)
            val mount = mutableStateOf(true)
            currentMount = mount
            compose.setContent {
                if (mount.value) {
                    bot.Screen(language, dark) { screen ->
                        when {
                            reducedMotion -> MuseMotion.WithAnimatorScale(0f) {
                                Box(Modifier.testTag(if (MuseMotion.isReducedMotion()) "bot_live_reduced_motion" else "")) {
                                    screen()
                                }
                            }
                            narrowLarge -> NarrowLargeText(screen)
                            else -> screen()
                        }
                    }
                }
            }
            try {
                compose.waitUntil(TIMEOUT) { bot.viewModel.boundSessionId.value == bot.sessionId }
                block(bot)
            } finally {
                compose.runOnIdle { mount.value = false }
                compose.waitForIdle()
                currentMount = null
            }
        }
    }

    private fun reopen(bot: BotLiveConversationDeviceFixture) {
        val mount = checkNotNull(currentMount)
        compose.runOnIdle { mount.value = false }
        compose.waitForIdle()
        bot.reopen()
        compose.runOnIdle { mount.value = true }
        compose.waitUntil(TIMEOUT) { bot.viewModel.boundSessionId.value == bot.sessionId }
    }

    @Composable
    private fun NarrowLargeText(content: @Composable () -> Unit) {
        val original = LocalConfiguration.current
        val config = Configuration(original).apply {
            screenWidthDp = 320
            smallestScreenWidthDp = 320
            fontScale = 1.6f
        }
        val density = Density(LocalDensity.current.density, fontScale = config.fontScale)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 320.dp).fillMaxSize()) {
                CompositionLocalProvider(LocalConfiguration provides config, LocalDensity provides density, content = content)
            }
        }
    }

    private fun send(bot: BotLiveConversationDeviceFixture, input: String, language: String = "zh") {
        val previous = bot.viewModel.transcript.value.count { it.role == AgentBotUiState.Role.USER && it.text == input }
        compose.onNode(hasSetTextAction()).performTextReplacement(input)
        submittedAt[input] = SystemClock.elapsedRealtime()
        compose.onNodeWithContentDescription(localized(language).getString(R.string.action_send)).performClick()
        compose.waitUntil(TIMEOUT) {
            val count = bot.viewModel.transcript.value.count { it.role == AgentBotUiState.Role.USER && it.text == input }
            count == previous + 1 && !bot.viewModel.busy.value.sending
        }
    }

    private fun clickControl(resource: Int) {
        val description = label(resource)
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(hasContentDescription(description) and hasClickAction())
                .fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithContentDescription(description).assertIsDisplayed().performClick()
    }

    private fun waitForPhase(bot: BotLiveConversationDeviceFixture, taskId: String, phase: BotLivePhase) {
        compose.waitUntil(TIMEOUT) {
            bot.states().any { it.binding.taskId == taskId && it.phase == phase && !it.hasPendingControl }
        }
    }

    private fun assertUserOrder(bot: BotLiveConversationDeviceFixture, expected: List<String>) {
        assertEquals(expected, bot.messages().filter { it.role == MessageRole.USER }.map { it.content })
    }

    private fun userId(bot: BotLiveConversationDeviceFixture, text: String): String =
        bot.messages().single { it.role == MessageRole.USER && it.content == text }.id.toString()

    private fun waitForText(value: String) {
        waitForNode(hasText(value))
        val text = compose.onNodeWithText(value)
        try {
            compose.waitUntil(TIMEOUT) { text.isDisplayed() }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            viewportEvidence("text-visibility", hasText(value))
            throw timeout
        }
        text.assertIsDisplayed()
        submittedAt.remove(value)?.let { timing("input-to-visible", it) }
    }

    private fun waitForNode(matcher: SemanticsMatcher) {
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun pressBack() {
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun screenshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("botLiveScreenshots") != "yes") return
        compose.waitForIdle()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val output = context.cacheDir.resolve("live86-$name.png")
            output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun timing(name: String, startedAt: Long) {
        if (InstrumentationRegistry.getArguments().getString("botLiveScreenshots") != "yes") return
        context.cacheDir.resolve("live86-timing.txt")
            .appendText("$name ${SystemClock.elapsedRealtime() - startedAt}\n")
    }

    private fun viewportEvidence(name: String, target: SemanticsMatcher) {
        if (InstrumentationRegistry.getArguments().getString("botLiveScreenshots") != "yes") return
        val window = compose.runOnIdle {
            val root = compose.activity.window.decorView
            val insets = ViewCompat.getRootWindowInsets(root)
            val frame = android.graphics.Rect().also(root::getWindowVisibleDisplayFrame)
            "size=${root.width}x${root.height} visible=$frame " +
                "ime=${insets?.isVisible(WindowInsetsCompat.Type.ime())} " +
                "imeBottom=${insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom} " +
                "focus=${root.findFocus()?.javaClass?.simpleName}"
        }
        val nodes = compose.onAllNodes(target or hasTestTag(PANEL) or hasSetTextAction(), useUnmergedTree = true)
            .fetchSemanticsNodes()
        val bounds = nodes.joinToString("\n") { node -> "node=${node.id} bounds=${node.boundsInWindow} size=${node.size}" }
        val scrolling = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().joinToString("\n") { node ->
            val range = node.config[SemanticsProperties.VerticalScrollAxisRange]
            "list=${node.boundsInWindow} scroll=${range.value()}/${range.maxValue()}"
        }
        context.cacheDir.resolve("live86-window-$name.txt").writeText("$window\n$bounds\n$scrolling\n")
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            context.cacheDir.resolve("live86-window-$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun localized(language: String): Context = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        },
    )

    private fun label(resource: Int): String = chineseContext.getString(resource)

    private companion object {
        const val TIMEOUT = 20_000L
        const val PANEL = "bot_live_panel_open"
        const val DETAIL = "bot_live_panel_detail"
        const val INTERJECT = "bot_live_panel_interject"
        const val CANCEL = "bot_live_panel_cancel"
        const val CONFIRM_CANCEL = "bot_live_panel_confirm_cancel"
        const val DISABLED_REQUEST = "帮我整理虚构样稿"
        const val FIRST_TASK = "帮我整理风筝样稿"
        const val SECOND_TASK = "帮我整理纸飞机样稿"
        const val EAST_ONLY = "只查华东"
        const val SOUTH_ONLY = "只查华南"

        fun taskRow(taskId: String) = "bot_live_panel_task_$taskId"
    }
}
