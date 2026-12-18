package io.zer0.muse.ui.agentbot

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.BotActionField
import io.zer0.muse.data.agentbot.BotActionKind
import io.zer0.muse.data.agentbot.BotActionRequest
import io.zer0.muse.data.agentbot.BotActionSpec
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.TaskRunStatus
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.chat.ChatReplyTestServer
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.screen.HomeScreen
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
class BotLiveCompactHomeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext
    private val english = app.withAppLanguage("en")

    @Test fun classicHomeKeepsPauseSendAndTranscriptAboveKeyboard() = exercise(HomeLayoutMode.CLASSIC)

    @Test fun drawerHomeKeepsPauseSendAndTranscriptAboveKeyboard() = exercise(HomeLayoutMode.DRAWER)

    @Test
    fun narrowLandscapeKeepsDraftAndImageWithPendingAction() {
        val mount = mutableStateOf(true)
        val focusManager = AtomicReference<FocusManager>()
        val orientation = compose.activity.requestedOrientation
        val image = java.io.File.createTempFile("live86-attachment-", ".png", app.cacheDir)
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            image.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        BotLiveConversationDeviceFixture(app).use { bot ->
            val request = BotActionRequest(
                "narrow-action",
                bot.botId,
                bot.sessionId,
                "narrow-question",
                BotActionKind.FORM,
                listOf(BotActionSpec(BotActionField.NICKNAME, required = true)),
            )
            val gate = bot.viewModel.botActionGate
            BotLiveFeatures.setEnabled(bot.botId, true)
            compose.activityRule.scenario.onActivity { activity ->
                activity.enableEdgeToEdge()
                @Suppress("DEPRECATION")
                activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            compose.waitUntil(TIMEOUT) { compose.activity.resources.configuration.orientation == 2 }
            compose.setContent {
                if (mount.value) {
                    bot.Screen("en") { content ->
                        val focus = LocalFocusManager.current
                        SideEffect { focusManager.set(focus) }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Box(Modifier.width(320.dp).fillMaxHeight()) {
                                val density = LocalDensity.current
                                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.6f), content = content)
                            }
                        }
                    }
                }
            }
            try {
                val editor = compose.onNode(hasSetTextAction())
                val send = compose.onNode(hasContentDescription(english.getString(R.string.action_send)) and hasClickAction())
                val pause = compose.onNode(hasContentDescription(english.getString(R.string.bot_live_panel_pause)) and hasClickAction())
                val task = compose.onNodeWithTag("bot_live_panel_open")
                val details = compose.onNodeWithTag("bot_action_continue")
                val transcript = compose.onNodeWithTag("bot_conversation_transcript")
                compose.waitUntil(TIMEOUT) { editor.isDisplayed() && bot.viewModel.boundSessionId.value == bot.sessionId }
                editor.performTextReplacement("Find the synthetic report")
                send.assertIsDisplayed().performTouchInput { click() }
                bot.scheduler.start(intervalMs = 100)
                compose.waitUntil(TIMEOUT) { bot.toolStarts.isNotEmpty() && pause.isDisplayed() }
                val heldAction = CoroutineScope(Dispatchers.Default).launch { gate.await(request) }
                try {
                    editor.performTouchInput { click() }
                    compose.waitUntil(TIMEOUT) { windowGeometry().ime && details.isDisplayed() }
                    compose.runOnIdle {
                        val recipient = checkNotNull(bot.viewModel.composerRecipient())
                        bot.viewModel.addPendingImages(recipient, listOf(Uri.fromFile(image)), app)
                    }
                    compose.waitUntil(TIMEOUT) { bot.viewModel.composer.value.pendingImages.size == 1 }
                    val attachment = bot.viewModel.composer.value.pendingImages.single()
                    val draft = "Go"
                    editor.performTextReplacement(draft)
                    val controls = listOf(task, pause, send, transcript, editor, details)
                        .map { it.assertIsDisplayed().fetchSemanticsNode().boundsInWindow }
                    val window = windowGeometry()
                    evidence("narrow", "before", window, controls)
                    val minimum = 48f * compose.activity.resources.displayMetrics.density
                    assertTrue("The narrow editor cannot show the draft", controls[4].width + 1 >= minimum)
                    assertTrue(compose.onNode(hasSetTextAction() and hasText(draft)).isDisplayed())
                    val touchTargets = listOf(controls[0], controls[1], controls[2], controls[5])
                    touchTargets.forEachIndexed { index, area ->
                        assertTrue(
                            "Narrow control is clipped or too small: $area",
                            window.safe.containsArea(area) &&
                                area.width + 1 >= minimum && area.height + 1 >= minimum,
                        )
                        assertTrue(
                            "Narrow control covers the transcript or the editor",
                            !area.overlaps(controls[3]) &&
                                !area.overlaps(controls[4]),
                        )
                        assertTrue("Narrow touch targets overlap", touchTargets.drop(index + 1).none(area::overlaps))
                    }
                    pause.performTouchInput { click() }
                    compose.waitUntil(TIMEOUT) { bot.states().single().phase == BotLivePhase.PAUSED && bot.toolStops.size == 1 }
                    try {
                        compose.runOnIdle { checkNotNull(focusManager.get()).clearFocus(force = true) }
                        hideKeyboard()
                        compose.waitUntil(TIMEOUT) { !windowGeometry().ime }
                        compose.waitUntil(TIMEOUT) { transcript.fetchSemanticsNode().boundsInWindow.width > controls[3].width }
                        assertTrue(compose.onNode(hasSetTextAction() and hasText(draft)).isDisplayed())
                        assertEquals(listOf(attachment), bot.viewModel.composer.value.pendingImages)
                        assertEquals(request.id, gate.pending.value?.id)
                    } finally {
                        val resume = compose.onNode(
                            hasContentDescription(english.getString(R.string.bot_live_panel_resume)) and hasClickAction(),
                        )
                        val current = listOf(task, resume, send, transcript, editor, details).map {
                            if (it.isDisplayed()) it.fetchSemanticsNode().boundsInWindow else null
                        }
                        evidence("narrow", "closed-ime", windowGeometry(), current)
                    }
                    details.assertIsDisplayed().performTouchInput { click() }
                    compose.onNodeWithTag("bot_action_sheet").assertIsDisplayed()
                } finally {
                    runBlocking { heldAction.cancelAndJoin() }
                }
            } finally {
                compose.runOnIdle { mount.value = false }
                compose.waitForIdle()
                compose.activityRule.scenario.onActivity { it.requestedOrientation = orientation }
                check(image.delete())
            }
        }
    }

    private fun exercise(mode: HomeLayoutMode) {
        val graph = GlobalContext.get()
        val settings = graph.get<SettingsRepository>()
        val sessions = graph.get<SessionRepository>()
        val assistants = graph.get<AssistantRepository>()
        val botRepository = graph.get<AgentBotRepository>()
        val ledger = requireNotNull(botRepository.liveLedger)
        val chat = graph.get<ChatViewModel>()
        val prev = runBlocking { settings.appearance.homeLaunchPreferencesFlow.first() }
        val priorProactive = runBlocking { settings.proactiveMessageConfigFlow.first() }
        val bot = "compact-home-" + UUID.randomUUID().toString()
        val provider = "compact-provider-" + UUID.randomUUID().toString()
        val instrumenting = mutableStateOf(true)
        val originalOrientation = compose.activity.requestedOrientation
        val hold = CountDownLatch(1)
        ChatReplyTestServer(listOf("Synthetic summary", "Synthetic reply"), beforeResponse = {
            if (it == 0) check(hold.await(70, TimeUnit.SECONDS))
        }).use { server ->
            val model = Model("compact-fixture", providerId = provider, abilities = setOf(ModelAbility.TOOL))
            val session = runBlocking {
                settings.saveHomeLayoutMode(mode)
                settings.saveDefaultHomePage(1)
                settings.saveProactiveMessageConfig(priorProactive.copy(agentId = bot))
                settings.upsertProvider(
                    ProviderConfig(
                        provider,
                        "Compact fixture",
                        baseUrl = server.baseUrl,
                        allowMissingApiKey = true,
                        models = listOf(model),
                    ),
                )
                assistants.upsert(
                    AssistantEntity(
                        bot,
                        "Compact fixture",
                        modelId = model.id,
                        providerId = provider,
                        memoryEnabled = false,
                    ),
                )
                sessions.createAgentSession(bot).also { id ->
                    botRepository.ensureBinding(bot, id)
                    sessions.appendMessage(id, UIMessage(role = MessageRole.ASSISTANT, content = "A synthetic message."))
                }
            }
            val space = runBlocking { settings.currentSpaceIdFlow.first() }
            BotLiveFeatures.setEnabled(bot, true)
            try {
                compose.activityRule.scenario.onActivity { activity ->
                    activity.enableEdgeToEdge()
                    @Suppress("DEPRECATION")
                    activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                compose.waitUntil(TIMEOUT) { compose.activity.resources.configuration.orientation == 2 }
                compose.setContent {
                    if (instrumenting.value) {
                        RuntimeLocaleProvider("en") {
                            MuseTheme(darkTheme = false) { HomeScreen(onOpenSettings = {}, viewModel = chat) }
                        }
                    }
                }
                assertTrue(runBlocking { chat.openSearchResult(session) })
                val editor = compose.onNode(hasSetTextAction())
                val sendMatcher = hasContentDescription(english.getString(R.string.action_send)) and hasClickAction()
                val send = compose.onNode(sendMatcher)
                val task = compose.onNodeWithTag("bot_live_panel_open")
                val pause = compose.onNode(hasContentDescription(english.getString(R.string.bot_live_panel_pause)) and hasClickAction())
                val transcript = compose.onNodeWithTag("bot_conversation_transcript")
                val seed = compose.onNode(hasText("A synthetic message."))
                compose.waitUntil(TIMEOUT) { editor.isDisplayed() && transcript.isDisplayed() && seed.isDisplayed() }
                editor.performTouchInput { click() }
                compose.waitUntil(TIMEOUT) {
                    compose.runOnIdle {
                        ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    }
                }
                editor.performTextReplacement(REQUEST)
                compose.waitUntil(TIMEOUT) { send.isDisplayed() }
                send.performTouchInput { click() }
                compose.waitUntil(TIMEOUT) { server.requests.isNotEmpty() && pause.isDisplayed() }
                val state = runBlocking { ledger.listTasks(bot, session, space).single() }
                val draft = "show progress"
                editor.performTextReplacement(draft)
                compose.waitUntil(TIMEOUT) { editor.isDisplayed() && send.isDisplayed() && pause.isDisplayed() }
                compose.waitUntil(TIMEOUT) { transcript.isDisplayed() }
                val name = mode.name.lowercase()
                fun geometry(): Pair<WindowGeometry, List<Rect>> {
                    val regions = listOf(task, pause, send, transcript, editor).map { it.fetchSemanticsNode().boundsInWindow }
                    return windowGeometry() to regions
                }
                val first = geometry()
                evidence(name, "initial", first.first, first.second)
                var latest = first
                val deadline = SystemClock.elapsedRealtime() + 4_000
                while (SystemClock.elapsedRealtime() < deadline &&
                    (!latest.first.ime || latest.second.take(3).any { !latest.first.safe.containsArea(it) })
                ) {
                    Thread.sleep(32)
                    latest = geometry()
                }
                val (window, regions) = latest
                val safe = window.safe
                evidence(name, "before", window, regions)
                assertTrue("Keyboard never entered visible state", window.ime)
                val readable = compose.onAllNodes(
                    hasAnyAncestor(hasTestTag("bot_conversation_transcript")) and
                        (hasText(REQUEST) or hasText("A synthetic message.")),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().any { it.boundsInWindow.height > 0f && safe.containsArea(it.boundsInWindow) }
                assertTrue("No complete message line was visible", readable)
                assertTrue("Draft editor was clipped", safe.containsArea(regions[4]))
                assertTrue(compose.onAllNodes(hasSetTextAction() and hasText(draft)).fetchSemanticsNodes().isNotEmpty())
                val minimum = 48f * compose.activity.resources.displayMetrics.density
                val controls = regions.take(3)
                controls.forEach { rect ->
                    assertTrue("Touch target is smaller than 48dp: $rect", rect.width + 1 >= minimum && rect.height + 1 >= minimum)
                    assertTrue(
                        "Touch target intersects system bars or IME: $rect, safe $safe",
                        rect.left >= safe.left &&
                            rect.right <= safe.right && rect.top >= safe.top && rect.bottom <= safe.bottom,
                    )
                }
                for ((index, rect) in controls.withIndex()) {
                    controls.drop(index + 1).forEach { other -> assertTrue("Interactive regions overlap", !rect.overlaps(other)) }
                    assertTrue("Interactive region overlays transcript", !rect.overlaps(transcript.fetchSemanticsNode().boundsInWindow))
                }
                pause.performTouchInput { click() }
                compose.waitUntil(TIMEOUT) {
                    runBlocking {
                        ledger.get(state.binding.taskId)?.phase == BotLivePhase.PAUSED &&
                            botRepository.listRuns(state.binding.taskId).single().status == TaskRunStatus.UNKNOWN
                    }
                }
                assertTrue(compose.onAllNodes(hasSetTextAction() and hasText(draft)).fetchSemanticsNodes().isNotEmpty())
                val resume = compose.onNode(hasContentDescription(english.getString(R.string.bot_live_panel_resume)) and hasClickAction())
                fun resultingBounds() = listOf(task, resume, send, transcript, editor).map {
                    if (it.isDisplayed()) it.fetchSemanticsNode().boundsInWindow else null
                }
                assertTrue("IME closed before the send click", windowGeometry().ime)
                send.assertIsDisplayed().performTouchInput { click() }
                compose.waitUntil(TIMEOUT) {
                    runBlocking { sessions.getRecentMessages(session, 30).count { it.role == MessageRole.USER && it.content == draft } == 1 }
                }
                evidence(name, "after", windowGeometry(), resultingBounds())
                val unsent = "Keep this draft"
                editor.performTextReplacement(unsent)
                assertTrue(compose.onNode(hasSetTextAction() and hasText(unsent)).isDisplayed())
                hideKeyboard()
                compose.waitUntil(TIMEOUT) {
                    !windowGeometry().ime && transcript.fetchSemanticsNode().boundsInWindow.width > regions[3].width
                }
                assertTrue(compose.onNode(hasSetTextAction() and hasText(unsent)).isDisplayed())
                val closedWindow = windowGeometry()
                val closedBounds = resultingBounds()
                evidence(name, "closed-ime", closedWindow, closedBounds)
                val closedTranscript = requireNotNull(closedBounds[3])
                assertTrue(
                    "Transcript intersects the status bar after the keyboard closes",
                    closedTranscript.top >= closedWindow.safe.top,
                )
                assertEquals(
                    1,
                    runBlocking { sessions.getRecentMessages(session, 30).count { it.role == MessageRole.USER && it.content == draft } },
                )
                assertEquals(
                    0,
                    runBlocking { sessions.getRecentMessages(session, 30).count { it.role == MessageRole.USER && it.content == unsent } },
                )
            } finally {
                hold.countDown()
                compose.runOnIdle { instrumenting.value = false }
                compose.waitForIdle()
                BotLiveFeatures.setEnabled(bot, false)
                runBlocking {
                    settings.saveProactiveMessageConfig(priorProactive)
                    settings.saveHomeLayoutMode(prev.layout)
                    settings.saveDefaultHomePage(prev.defaultPage)
                    settings.deleteProvider(provider)
                }
                compose.activityRule.scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }
    }

    private data class WindowGeometry(val safe: Rect, val ime: Boolean, val detail: String)

    private fun windowGeometry(): WindowGeometry = compose.runOnIdle {
        val decor = compose.activity.window.decorView
        val insets = requireNotNull(ViewCompat.getRootWindowInsets(decor))
        val frame = android.graphics.Rect().also(decor::getWindowVisibleDisplayFrame)
        val bounds = android.graphics.Rect(compose.activity.windowManager.currentWindowMetrics.bounds)
        val obstructed = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
        )
        bounds.set(
            bounds.left + obstructed.left,
            bounds.top + obstructed.top,
            bounds.right - obstructed.right,
            bounds.bottom - obstructed.bottom,
        )
        check(frame.intersect(bounds)) { "The window has no space outside the system insets" }
        val screen = IntArray(2).also(decor::getLocationOnScreen)
        val window = IntArray(2).also(decor::getLocationInWindow)
        frame.offset(window[0] - screen[0], window[1] - screen[1])
        WindowGeometry(
            Rect(frame.left.toFloat(), frame.top.toFloat(), frame.right.toFloat(), frame.bottom.toFloat()),
            insets.isVisible(WindowInsetsCompat.Type.ime()),
            "screen=${screen.toList()} window=${window.toList()} " +
                "obstructed=$obstructed focus=${compose.activity.currentFocus?.javaClass?.simpleName}",
        )
    }

    private fun hideKeyboard() = compose.runOnIdle {
        val window = compose.activity.window
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
    }

    private fun Rect.containsArea(rect: Rect): Boolean = rect.width > 0 && rect.height > 0 &&
        rect.left >= left && rect.right <= right && rect.top >= top && rect.bottom <= bottom

    private fun evidence(mode: String, phase: String, window: WindowGeometry, bounds: List<Rect?>) {
        val id = "live86-home-$mode-$phase"
        app.cacheDir.resolve("$id.txt").writeText(
            "safe=${window.safe} ime=${window.ime} ${window.detail}\n" +
                "task=${bounds[0]}\npauseOrResume=${bounds[1]}\nsend=${bounds[2]}\ntranscript=${bounds[3]}\neditor=${bounds[4]}\n" +
                "pending=${bounds.getOrNull(5)}\n",
        )
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            app.cacheDir.resolve("$id.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        private const val TIMEOUT = 22_000L
        private const val REQUEST = "Find synthetic records for the layout test"
    }
}
