package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.schedule.GroupGenerationTracker
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupRoundControlsDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun pauseResumeAndSkipReflectTheSchedulerBoundary() {
        val tracker = GroupGenerationTracker()
        val runId = "fixture"
        tracker.start(runId, "fixture-chat", "fixture-round")
        tracker.prepareRound(runId, listOf("First", "Second", "Third"))
        runBlocking { assertTrue(tracker.beginMember(runId, "first", listOf("Second", "Third"))) }
        compose.setContent {
            val runs by tracker.runs.collectAsState()
            val run = runs[runId]
            val phase = run?.roundPhase
            if (run != null && phase != null) {
                MuseTheme {
                    GroupRoundControls(
                        phase = phase,
                        upcomingSpeakers = run.upcomingSpeakerNames,
                        onPause = { tracker.pause(runId) },
                        onResume = { tracker.resume(runId) },
                        onSkip = { tracker.skip(runId) },
                    )
                }
            }
        }
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            compose.onNodeWithText(context.getString(R.string.groupchat_round_pause)).performClick()
            compose.onNodeWithText(context.getString(R.string.groupchat_round_pausing)).assertIsDisplayed()

            val waiting = scope.async { tracker.beginMember(runId, "second", listOf("Third")) }
            val paused = compose.onNodeWithText(context.getString(R.string.groupchat_round_paused))
            compose.waitUntil(8_000) { tracker.runs.value[runId]?.currentSpeakerId == null }
            paused.assertIsDisplayed()
            assertFalse(waiting.isCompleted)

            compose.onNodeWithText(context.getString(R.string.groupchat_round_resume)).performClick()
            runBlocking { assertTrue(withTimeout(5_000) { waiting.await() }) }

            compose.onNodeWithText(context.getString(R.string.groupchat_round_skip)).performClick()
            compose.onNodeWithText(context.getString(R.string.groupchat_round_ending)).assertIsDisplayed()
            runBlocking { assertFalse(tracker.beginMember(runId, "third", emptyList())) }
        } finally {
            scope.cancel()
        }
    }
}
