package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentTeachRecorder
import io.zer0.muse.data.agentbot.TeachEventSanitizer
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TeachRecordingControlsTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun conversationFinishIsAvailableWithoutExternalControlsAndExitsAnEmptyRecording() {
        val recorder = AgentTeachRecorder()
        recorder.start("fixture")
        var result: AgentTeachRecorder.FinishedDraft? = null

        compose.setContent {
            val state by recorder.state.collectAsState()
            MuseTheme(darkTheme = false) {
                TeachRecordingFinishDock(state) { result = recorder.finish() }
            }
        }

        val finish = compose.onNodeWithText(compose.activity.getString(R.string.agent_hub_teach_finish))
        finish.assertIsEnabled().performClick()
        finish.assertDoesNotExist()
        assertFalse(recorder.state.value.recording)
        assertNull(result)
    }

    @Test
    fun reducedMotionDockTracksRecorderStateAcrossRapidStartsAndStops() {
        val recorder = AgentTeachRecorder()
        compose.setContent {
            val state by recorder.state.collectAsState()
            MuseTheme(darkTheme = false) {
                MuseMotion.WithAnimatorScale(0f) {
                    TeachRecordingFinishDock(state) { recorder.finish() }
                }
            }
        }

        val finish = compose.onNodeWithText(compose.activity.getString(R.string.agent_hub_teach_finish))
        finish.assertDoesNotExist()
        repeat(2) {
            compose.runOnIdle { recorder.start("fixture") }
            finish.assertIsEnabled().performClick()
            finish.assertDoesNotExist()
        }
    }

    @Test
    fun workbenchFinishPreservesStepsAtTheTimeLimit() {
        var now = 10L
        val recorder = AgentTeachRecorder { now }
        recorder.start("fixture")
        recorder.recordStep("Open the checklist")
        recorder.togglePause()
        now += TeachEventSanitizer.MAX_DURATION_MS
        recorder.refreshLimit()
        var result: AgentTeachRecorder.FinishedDraft? = null

        compose.setContent {
            MuseTheme(darkTheme = false) {
                TeachRecordingFinishButton { result = recorder.finish() }
            }
        }

        compose.onNodeWithText(compose.activity.getString(R.string.agent_hub_teach_finish))
            .assertIsEnabled().performClick()
        assertEquals("Open the checklist", result?.steps?.single()?.action)
        assertFalse(recorder.state.value.recording)
    }
}
