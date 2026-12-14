package io.zer0.muse.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.ui.runtime.RuntimeInstallProgress
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsOperationMotionComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun progressSemanticsFollowReceiptsImmediatelyThroughAdvanceResetAndUnknownStage() {
        val progress = mutableStateOf<Float?>(0.2f)
        compose.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(1f) {
                    SettingsDownloadProgress(progress.value, Modifier.testTag("operation-progress"))
                }
            }
        }
        val bar = compose.onNodeWithTag("operation-progress")
        fun assertProgress(info: ProgressBarRangeInfo) {
            bar.assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, info))
        }

        assertProgress(ProgressBarRangeInfo(0.2f, 0f..1f))
        compose.mainClock.autoAdvance = false
        try {
            applyOnPausedClock { progress.value = 0.9f }
            assertProgress(ProgressBarRangeInfo(0.9f, 0f..1f))

            applyOnPausedClock { progress.value = 0.1f }
            assertProgress(ProgressBarRangeInfo(0.1f, 0f..1f))

            applyOnPausedClock { progress.value = null }
            assertProgress(ProgressBarRangeInfo.Indeterminate)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun realRuntimeStageReplacesPreviousLabelBeforeFeedbackSettles() {
        val stage = mutableStateOf<RuntimeInstaller.Progress>(RuntimeInstaller.Progress.Downloading(90L, 100L))
        lateinit var downloading: String
        lateinit var verifying: String
        lateinit var ready: String
        compose.setContent {
            val context = LocalContext.current
            SideEffect {
                downloading = context.getString(R.string.runtime_stage_downloading)
                verifying = context.getString(R.string.runtime_stage_verifying)
                ready = context.getString(R.string.resource_state_ready)
            }
            MaterialTheme {
                MuseMotion.WithAnimatorScale(1f) {
                    RuntimeInstallProgress(stage.value)
                }
            }
        }
        compose.runOnIdle { }
        compose.onNodeWithText(downloading).assertExists()
        compose.mainClock.autoAdvance = false
        try {
            applyOnPausedClock { stage.value = RuntimeInstaller.Progress.Verifying }
            compose.onNodeWithText(downloading).assertDoesNotExist()
            compose.onNodeWithText(verifying).assertExists()
            compose.onNodeWithText(ready).assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun feedbackSkipsHistorySettlesWhenMotionIsReducedAndDoesNotReplayOnReentry() {
        val result = mutableStateOf("previous")
        val scale = mutableStateOf(1f)
        val visit = mutableStateOf(0)
        lateinit var feedback: State<Float>
        compose.setContent {
            MuseMotion.WithAnimatorScale(scale.value) {
                key(visit.value) {
                    val intensity = rememberSettingsFeedback(result.value)
                    SideEffect { feedback = intensity }
                }
            }
        }

        compose.runOnIdle { assertEquals(0f, feedback.value, 0f) }
        compose.mainClock.autoAdvance = false
        try {
            applyOnPausedClock { result.value = "failure" }
            compose.mainClock.advanceTimeUntil(timeoutMillis = MuseAnimation.FAST_MS.toLong()) { feedback.value > 0f }
            compose.runOnIdle { assertTrue(feedback.value > 0f) }

            applyOnPausedClock { scale.value = 0f }
            compose.runOnIdle { assertEquals(0f, feedback.value, 0f) }

            applyOnPausedClock { result.value = "retry" }
            compose.runOnIdle { assertEquals(0f, feedback.value, 0f) }

            applyOnPausedClock {
                scale.value = 1f
                visit.value += 1
            }
            compose.runOnIdle { assertEquals(0f, feedback.value, 0f) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun applyOnPausedClock(update: () -> Unit) {
        // Publish the new state before driving the recomposition frame.
        compose.runOnIdle { Snapshot.withMutableSnapshot(update) }
        compose.mainClock.advanceTimeByFrame()
    }
}
