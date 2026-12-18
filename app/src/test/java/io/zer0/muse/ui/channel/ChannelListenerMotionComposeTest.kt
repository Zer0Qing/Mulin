package io.zer0.muse.ui.channel

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelConnectionState
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.ChannelRuntimeStatus
import io.zer0.muse.ui.theme.MuseMotion
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w320dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChannelListenerMotionComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun listenerFeedbackNeverKeepsSuccessAfterFailureOrDisconnection() {
        var runtime by mutableStateOf<ChannelRuntimeStatus?>(null)
        var disconnected by mutableStateOf(false)
        var scale by mutableStateOf(1f)
        compose.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(scale) {
                    Ux89ChannelListenerStatus(enabled = true, disconnected = disconnected, status = runtime)
                }
            }
        }

        val listening = compose.onNodeWithText(label(R.string.ux89_channel_listening))
        compose.onNodeWithText(label(R.string.ux89_channel_listener_unconfirmed)).assertIsDisplayed()
        listening.assertDoesNotExist()
        compose.runOnIdle { runtime = snapshot(ChannelConnectionState.CONNECTING) }
        compose.onNodeWithText(label(R.string.channel_status_connecting)).assertIsDisplayed()
        listening.assertDoesNotExist()

        fun publishBeforeAnimationSettles(state: ChannelConnectionState) {
            compose.runOnIdle {
                // Deliver the snapshot while the test clock is paused so the next frame sees the new receipt.
                Snapshot.withMutableSnapshot { runtime = snapshot(state) }
            }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }

        compose.mainClock.autoAdvance = false
        try {
            publishBeforeAnimationSettles(ChannelConnectionState.CONNECTED)
            listening.assertIsDisplayed()
            publishBeforeAnimationSettles(ChannelConnectionState.AUTH_ERROR)
            listening.assertDoesNotExist()
            compose.onNodeWithText(label(R.string.ux89_channel_listener_access_error)).assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }

        compose.runOnIdle {
            scale = 0f
            runtime = snapshot(ChannelConnectionState.CONNECTED)
            disconnected = true
        }
        compose.onNodeWithText(label(R.string.channel_account_disconnected)).assertIsDisplayed()
        listening.assertDoesNotExist()
    }

    private fun snapshot(state: ChannelConnectionState) = ChannelRuntimeStatus("fixture", ChannelPlatform.WECLAW, state)
    private fun label(id: Int) = compose.activity.getString(id)
}
