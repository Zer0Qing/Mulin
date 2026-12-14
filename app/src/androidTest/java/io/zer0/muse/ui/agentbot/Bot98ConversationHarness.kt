package io.zer0.muse.ui.agentbot

import android.content.res.Configuration
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.qa91.captureQa91
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.flow.Flow

internal class Bot98ConversationHarness(
    val compose: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>,
) {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val chinese = context.withAppLanguage("zh")
    val editor get() = compose.onNode(hasSetTextAction())
    val sendButton get() = compose.onNode(hasContentDescription(label(R.string.action_send)))

    fun withBot(
        live: Boolean = false,
        narrowLarge: Boolean = false,
        history: List<String> = emptyList(),
        showThinking: Boolean? = null,
        foregroundResponse: ((String) -> Flow<ChatStreamEvent>?)? = null,
        loopbackResponse: (String) -> String? = { null },
        holdNewRuns: Boolean = false,
        test: (BotLiveConversationDeviceFixture) -> Unit,
    ) {
        prepareWindow()
        BotLiveConversationDeviceFixture(
            context, foregroundResponse = foregroundResponse, loopbackResponse = loopbackResponse, holdNewRuns = holdNewRuns,
        ).use { bot ->
            BotLiveFeatures.setEnabled(bot.botId, live)
            bot.seedOlderTranscript(history)
            showThinking?.let(bot::setAgentThinkingVisible)
            val mounted = mutableStateOf(true)
            compose.setContent {
                if (mounted.value) {
                    bot.Screen(dark = narrowLarge) { screen ->
                        if (narrowLarge) NarrowLargeText(screen) else screen()
                    }
                }
            }
            try {
                waitUntil { bot.viewModel.boundSessionId.value == bot.sessionId && editor.isDisplayed() }
                test(bot)
            } finally {
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
            }
        }
    }

    fun prepareWindow() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
            @Suppress("DEPRECATION")
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    fun send(text: String) {
        editor.performTextReplacement(text)
        waitFor(sendButton).performTouchInput { click() }
    }

    fun action(resource: Int): SemanticsNodeInteraction = compose.onNode(uiLabel(resource) and hasClickAction())

    fun uiLabel(resource: Int): SemanticsMatcher {
        val value = label(resource)
        return hasText(value) or hasContentDescription(value)
    }

    fun label(resource: Int): String = chinese.getString(resource)

    fun tag(name: String): SemanticsNodeInteraction = compose.onNodeWithTag(name, useUnmergedTree = true)

    fun waitFor(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
        waitUntil { node.isDisplayed() }
        return node
    }

    fun waitUntil(condition: () -> Boolean) {
        compose.waitUntil(20_000L) { condition() }
    }

    fun imeVisible(): Boolean = compose.runOnIdle {
        ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    fun hideIme() {
        compose.runOnIdle {
            val window = compose.activity.window
            WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        waitUntil { !imeVisible() }
    }

    fun screenshot(stage: String) {
        compose.waitForIdle()
        captureQa91("bot98-$stage")
    }

    @Composable
    private fun NarrowLargeText(content: @Composable () -> Unit) {
        val configuration = Configuration(LocalConfiguration.current).apply {
            screenWidthDp = 320
            smallestScreenWidthDp = 320
            fontScale = 1.6f
        }
        val density = Density(LocalDensity.current.density, fontScale = configuration.fontScale)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 320.dp).fillMaxSize()) {
                CompositionLocalProvider(
                    LocalConfiguration provides configuration,
                    LocalDensity provides density,
                    content = content,
                )
            }
        }
    }
}
