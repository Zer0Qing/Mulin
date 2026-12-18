package io.zer0.muse.ui.agentbot

import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLiveProgressMilestone
import io.zer0.muse.qa91.captureQa91
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.BEFORE_FIRST_TOKEN
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.DURING_STREAM
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.FIRST_EXPRESSION
import io.zer0.muse.ui.agentbot.BotLiveConversationDeviceFixture.Companion.STREAM_PREFIX
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
class BotLiveInputTimingDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val readFollowUpSpace = arguments.getString("botLiveTimingFollowUp") != "omit"
    private val attempts = if (arguments.getString("botLiveTimingProbe") == "one") 1 else ATTEMPTS
    private val minimumSamples = if (attempts == 1) 1 else MIN_SAMPLES
    private val zh = context.withAppLanguage("zh")
    private val sendLabel = zh.getString(R.string.action_send)
    private val output get() = context.cacheDir.resolve("live86-input-echo-timing.tsv")

    @Test
    fun coldFirstSend() = withBot("cold") { harness ->
        val body = BEFORE_FIRST_TOKEN
        val outcome = harness.measureSend("cold_first_send", body, expectFollowUp = true)
        assertTrue("Cold sample failed: ${harness.lastFailure}", outcome)
        harness.assertPersistedOrder(listOf(body))
    }

    @Test
    fun warmBeforeFirstToken() = withBot("warm") { harness ->
        val bodies = (1..attempts).map { "纸鸢看见第 $it 朵云。" }
        val expected = mutableListOf<String>()
        val valid = bodies.count { body ->
            harness.startHeldTurn(BEFORE_FIRST_TOKEN)
            expected += BEFORE_FIRST_TOKEN
            expected += body
            harness.measureSend("warm_before_first_token", body, expectFollowUp = true)
        }
        harness.assertPersistedOrder(expected)
        assertTrue("Warm before-first-token sample count is insufficient: ${harness.lastFailure}", valid >= minimumSamples)
    }

    @Test
    fun warmDuringStream() = withBot("warm") { harness ->
        val bodies = (1..attempts).map { "纸鸢数到第 $it 颗星。" }
        val expected = mutableListOf<String>()
        val valid = bodies.count { body ->
            harness.startHeldTurn(DURING_STREAM)
            expected += DURING_STREAM
            expected += body
            harness.measureSend("warm_streaming", body, expectFollowUp = true)
        }
        harness.assertPersistedOrder(expected)
        assertTrue("Warm streaming sample count is insufficient: ${harness.lastFailure}", valid >= minimumSamples)
    }

    @Test
    fun warmDuringTool() = withBot("warm") { harness ->
        val taskId = harness.startHeldTool()
        val originalRuns = harness.bot.runs(taskId).map { it.runId }
        val originalModelCount = harness.bot.backgroundRequests.size
        val originalForegroundCount = harness.bot.foregroundInputs.size
        val inputs = TOOL_INPUTS.take(attempts)
        val valid = inputs.count { body ->
            assertTrue("Synthetic tool stopped before the sample", harness.bot.toolStops.isEmpty())
            harness.measureSend("warm_tool_running", body, expectFollowUp = false)
        }
        harness.assertPersistedOrder(listOf(TASK_REQUEST) + inputs)
        assertTrue(
            "A tool status reply was lost or duplicated",
            await {
                harness.bot.messages().count { it.role == MessageRole.ASSISTANT && it.content.contains(TASK_REQUEST) } == inputs.size
            },
        )
        assertTrue(
            "Tool status query changed task ownership or spawned a task",
            harness.bot.states().map { it.binding.taskId } == listOf(taskId),
        )
        assertTrue("Tool status query created a new run", harness.bot.runs(taskId).map { it.runId } == originalRuns)
        assertTrue(
            "Tool status query called a model",
            harness.bot.backgroundRequests.size == originalModelCount &&
                harness.bot.foregroundInputs.size == originalForegroundCount,
        )
        assertTrue(
            "Tool executed more than once or was cancelled",
            harness.bot.toolStarts.toList() == listOf(FIRST_EXPRESSION) &&
                harness.bot.toolStops.isEmpty(),
        )
        assertTrue("Warm tool sample count is insufficient: ${harness.lastFailure}", valid >= minimumSamples)
    }

    @Test
    fun verifiedProgress() = withBot("progress") { harness ->
        val task = harness.startHeldTool()
        val body = zh.getString(R.string.bot_live_progress_login)
        val visible = harness.measureProgress(task, body)
        assertTrue("Progress sample failed: ${harness.lastFailure}", visible)
    }

    @Test
    fun rolledBackEchoRetriesOnceWithoutOverwritingTheNextDraft() = withBot("reconciliation") { harness ->
        val body = "纸鸢落在窗边。"
        val retry = harness.rejectedInput(body)
        assertTrue("Rollback left a message behind", harness.bot.messages().none { it.id.toString() == retry.id })
        assertTrue("Rollback left native admission behind", harness.bot.nativeSource(retry.id) == null)
        val nextDraft = "下一条草稿"
        check(harness.replaceDraft(nextDraft))
        captureQa91("retry-before")
        check(harness.tapRetry(retry.id))
        captureQa91("retry-after")
        assertTrue(await { harness.bot.messages().count { it.id.toString() == retry.id && it.content == body } == 1 })
        assertTrue(await { harness.bot.nativeSource(retry.id) != null })
        assertTrue(await { harness.bot.viewModel.inputEchoes.value.none { it.id == retry.id } })
        assertTrue(harness.bot.viewModel.composer.value.text == nextDraft)
        assertTrue("The retry remained clickable after admission", !harness.tapRetry(retry.id, wait = false))
        val old = harness.rejectedInput("留下另一个未保存的输入。")
        val other = harness.bot.anotherAgentSession()
        onMain { harness.bot.viewModel.bind(harness.bot.botId, other) }
        assertTrue(await { harness.bot.viewModel.boundSessionId.value == other && !harness.bot.viewModel.isCurrentInputEcho(old) })
        assertTrue("A previous conversation's retry remained clickable", !harness.tapRetry(old.id, wait = false))
        assertTrue(harness.bot.messages(other).none { it.content == old.body })
        onMain { harness.bot.viewModel.bind(harness.bot.botId, harness.bot.sessionId) }
        assertTrue(await { harness.bot.viewModel.isCurrentInputEcho(old) && harness.bot.viewModel.inputEchoes.value.contains(old) })
    }

    private fun withBot(mode: String, block: (Harness) -> Unit) {
        assumeTrue(arguments.getString("botLiveTiming") == mode)
        val observer = BotLiveTimingDatabase(readFollowUpSpace)
        BotLiveConversationDeviceFixture(context, observer).use { bot ->
            BotLiveFeatures.setEnabled(bot.botId, true)
            // Keep the activity on its Choreographer clock while measuring physical frames.
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                lateinit var window: android.view.Window
                scenario.onActivity { activity ->
                    activity.enableEdgeToEdge()
                    @Suppress("DEPRECATION")
                    activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    window = activity.window
                    activity.setContent { bot.Screen() }
                }
                require(await { bot.viewModel.boundSessionId.value == bot.sessionId }) { "Fixture did not bind" }
                val ui = onMain { BotLiveTimingFrameProbe(window) }
                try {
                    val harness = Harness(bot, observer, ui, window.decorView)
                    check(harness.openComposer()) { "Fixture keyboard did not open" }
                    block(harness)
                } finally {
                    onMain { ui.close() }
                }
            }
        }
    }

    private inner class Harness(
        val bot: BotLiveConversationDeviceFixture,
        val database: BotLiveTimingDatabase,
        val ui: BotLiveTimingFrameProbe,
        val decor: android.view.View,
    ) {
        var lastFailure = ""
            private set

        fun rejectedInput(body: String): AgentInputEcho {
            val target = BotLiveTimingDatabase.Target(bot.sessionId, MessageRole.USER.name, body)
            target.rejectBeforeCommit.set(true)
            check(database.target.compareAndSet(null, target))
            try {
                check(enterText(body) && dispatchTap(null, seekSend()))
                check(await { bot.viewModel.inputEchoes.value.any { it.body == body && it.retry } })
                return bot.viewModel.inputEchoes.value.single { it.body == body && it.retry }
            } finally {
                database.target.compareAndSet(target, null)
            }
        }

        fun replaceDraft(body: String): Boolean = enterText(body)

        fun tapRetry(id: String, wait: Boolean = true): Boolean {
            val find = { ui.retryBounds(id, zh.getString(R.string.common_retry)) }
            val bounds = if (wait) seekBounds(find) else onMain(find)
            if (arguments.getString("qa91Screenshots") == "yes") {
                val ime = onMain { ViewCompat.getRootWindowInsets(decor)?.getInsets(WindowInsetsCompat.Type.ime()) }
                android.util.Log.i("BotLiveRetryProbe", "retry bounds=$bounds ime=$ime")
            }
            return dispatchTap(null, bounds)
        }

        fun startHeldTurn(body: String) {
            val seen = bot.foregroundInputs.count { it == body }
            check(enterText(body) && dispatchTap(null, seekSend())) { "Could not send a phase setup input" }
            check(
                await {
                    bot.foregroundInputs.count { it == body } == seen + 1 &&
                        if (body == DURING_STREAM) {
                            bot.waitingDuringStream.isCompleted &&
                                bot.viewModel.streaming.value.active && bot.viewModel.streaming.value.text.contains(STREAM_PREFIX)
                        } else {
                            bot.waitingForFirstToken.isCompleted && bot.viewModel.streaming.value.active
                        }
                },
            ) { "Synthetic foreground phase did not start" }
        }

        fun startHeldTool(): String {
            check(enterText(TASK_REQUEST) && dispatchTap(null, seekSend())) { "Could not start the synthetic task" }
            check(await { bot.states().size == 1 }) { "Synthetic task was not created" }
            val taskId = bot.states().single().binding.taskId
            bot.scheduler.start(intervalMs = 100)
            check(await { bot.toolStarts.toList() == listOf(FIRST_EXPRESSION) }) { "Synthetic tool did not start" }
            return taskId
        }

        fun measureSend(phase: String, body: String, expectFollowUp: Boolean): Boolean =
            measure(phase, body, MessageRole.USER, expectFollowUp) { sample ->
                if (!enterText(body)) return@measure "input_setup"
                val bounds = seekSend()
                if (bounds == null) return@measure "send_button"
                if (!dispatchTap(sample, bounds)) "touch_dispatch" else null
            }

        fun measureProgress(taskId: String, body: String): Boolean =
            measure("verified_progress", body, MessageRole.ASSISTANT, expectFollowUp = false) { sample ->
                bot.deliverFixtureProgress(taskId, BotLiveProgressMilestone.LOGIN_PAGE) {
                    sample.started.set(SystemClock.elapsedRealtimeNanos())
                }
                null
            }

        private fun measure(
            phase: String,
            body: String,
            role: MessageRole,
            expectFollowUp: Boolean,
            drive: (BotLiveTimingFrameProbe.Sample) -> String?,
        ): Boolean {
            val target = BotLiveTimingDatabase.Target(bot.sessionId, role.name, body)
            val sample = BotLiveTimingFrameProbe.Sample(target)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val transcriptRole = if (role == MessageRole.USER) AgentBotUiState.Role.USER else AgentBotUiState.Role.BOT
            onMain {
                check(database.target.compareAndSet(null, target))
                ui.arm(sample)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    bot.viewModel.busy.collect { state ->
                        if (state.sending && sample.touch.get() != 0L) sample.admitted.compareAndSet(0, SystemClock.elapsedRealtimeNanos())
                    }
                }
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    bot.viewModel.transcript.collect { rows ->
                        val id = target.commit.get()?.messageId
                        if (id != null && rows.any { it.messageId == id && it.role == transcriptRole && it.text == body }) {
                            sample.published.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())
                        }
                    }
                }
                if (role == MessageRole.USER) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        bot.viewModel.inputEchoes.collect { rows ->
                            val echo = rows.singleOrNull { !it.retry && it.sessionId == bot.sessionId && it.body == body }
                            if (echo != null && sample.touch.get() != 0L) {
                                sample.echoPublished.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())
                                sample.echoId.compareAndSet(null, echo.id)
                            }
                        }
                    }
                }
            }
            var failure = "sample_aborted"
            var testObserved = 0L
            try {
                val driveFailure = drive(sample)
                val drew = driveFailure == null && sample.finished.await(SAMPLE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                testObserved = SystemClock.elapsedRealtimeNanos()
                if (drew) await { sample.published.get() != 0L }
                if (drew && expectFollowUp) target.followUpFinished.await(SAMPLE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                val started = sample.started.get()
                val touch = sample.touch.get()
                val admitted = sample.admitted.get()
                val commit = target.commit.get()?.at ?: 0L
                val published = sample.published.get()
                val echoPublished = sample.echoPublished.get()
                val visibleAt = if (echoPublished > 0) echoPublished else published
                val echoId = sample.echoId.get()
                val firstCandidate = sample.firstCandidate.get()
                val frame = sample.frame.get()
                val followUpStart = target.followUpStart.get()
                val followUpEnd = target.followUpEnd.get()
                failure = when {
                    driveFailure != null -> driveFailure
                    started == 0L -> "start_missing"
                    role == MessageRole.USER && touch < started -> "touch_missing"
                    role == MessageRole.USER && admitted < touch -> "admission_missing"
                    commit < maxOf(started, admitted) -> "commit_missing_or_unordered"
                    target.duplicateCommits.get() != 0 -> "duplicate_commit"
                    echoId != null && echoId != target.commit.get()?.messageId -> "echo_identity_mismatch"
                    published < commit -> "publication_missing_or_unordered"
                    firstCandidate == 0L -> "draw_candidate_missing"
                    !drew || frame == null -> "draw_unverified"
                    firstCandidate < visibleAt ||
                        frame.submitted < firstCandidate ||
                        frame.copied < frame.submitted || testObserved < frame.copied -> "frame_unordered"
                    expectFollowUp && (followUpStart < commit || followUpEnd < followUpStart) -> "follow_up_incomplete"
                    !expectFollowUp && followUpStart != 0L -> "unexpected_follow_up"
                    else -> "ok"
                }
                return failure == "ok"
            } finally {
                if (failure != "ok") {
                    lastFailure = "$failure ${sample.diagnostic.get()}"
                    Log.i("BotLiveTiming", "$phase $lastFailure")
                }
                onMain {
                    ui.arm(null)
                    database.target.compareAndSet(target, null)
                    scope.cancel()
                }
                record(phase, failure, sample, testObserved)
            }
        }

        fun assertPersistedOrder(expected: List<String>) {
            val users = bot.messages().filter { it.role == MessageRole.USER }
            assertTrue("User inputs were lost, duplicated, or reordered", expected == users.map { it.content })
            assertTrue("A user input was not recorded as a native input", users.all { bot.nativeSource(it.id.toString()) != null })
        }

        fun openComposer(): Boolean = dispatchTap(null, seekBounds(ui::composerBounds)) && await {
            onMain { ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        }

        private fun enterText(body: String): Boolean = await { !bot.viewModel.busy.value.sending } &&
            await { onMain { ui.replaceComposer(body) } }

        private fun seekSend(): Rect? = seekBounds { ui.sendBounds(sendLabel) }

        private fun seekBounds(find: () -> Rect?): Rect? {
            var found: Rect? = null
            await {
                found = onMain(find)
                found != null
            }
            return found
        }

        private fun dispatchTap(sample: BotLiveTimingFrameProbe.Sample?, bounds: Rect?): Boolean {
            if (bounds == null) return false
            val offset = onMain {
                sample?.tapBounds = bounds
                val screen = IntArray(2).also(decor::getLocationOnScreen)
                val win = IntArray(2).also(decor::getLocationInWindow)
                (screen[0] - win[0]) to (screen[1] - win[1])
            }
            val down = SystemClock.uptimeMillis()
            sample?.started?.set(SystemClock.elapsedRealtimeNanos())
            return listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).all { action ->
                val event = MotionEvent.obtain(
                    down,
                    SystemClock.uptimeMillis(),
                    action,
                    bounds.exactCenterX() + offset.first,
                    bounds.exactCenterY() + offset.second,
                    0,
                )
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    instrumentation.uiAutomation.injectInputEvent(event, true)
                } finally {
                    event.recycle()
                }
            }
        }
    }

    private fun record(phase: String, result: String, sample: BotLiveTimingFrameProbe.Sample, observed: Long) {
        val started = sample.started.get()
        fun relative(at: Long) = if (started > 0 && at >= started) (at - started) / 1_000 else -1L
        val frame = sample.frame.get()
        val stages = listOf(
            sample.touch.get(), sample.admitted.get(), sample.target.commit.get()?.at ?: 0L,
            sample.target.followUpStart.get(), sample.target.followUpEnd.get(), sample.published.get(),
            sample.firstCandidate.get(), frame?.submitted ?: 0L, frame?.copied ?: 0L, observed, sample.echoPublished.get(),
        ).map(::relative)
        val followUpMode = if (readFollowUpSpace) "read_space" else "omit_space_read"
        output.appendText((listOf(phase, followUpMode, result) + stages).joinToString("\t", postfix = "\n"))
    }

    private fun await(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            Thread.sleep(8)
        }
        return false
    }

    private fun <T> onMain(action: () -> T): T = FutureTask(action).also(instrumentation::runOnMainSync).get()

    private companion object {
        const val ATTEMPTS = 24
        const val MIN_SAMPLES = 20
        const val SAMPLE_TIMEOUT_SECONDS = 5L
        const val TASK_REQUEST = "帮我整理风筝样稿"
        val TOOL_INPUTS = listOf(
            "进展怎么样？", "做到哪一步了？", "查一下进度", "进度如何？", "状态怎么样？", "看下状态",
            "看进度", "当前任务的状态如何？", "看任务状态", "看一下进展", "已经做到哪里了？", "任务进展呢？",
            "show progress", "show task progress", "check progress", "check task progress", "give me progress",
            "give me task progress", "show status", "show task status", "check status", "check task status",
            "give me status", "give me task status",
        )
    }
}
