package io.zer0.muse.ui.common.state

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.zer0.muse.ui.common.settings.StatusDot
import io.zer0.muse.ui.common.surface.SessionCardSkeletons
import io.zer0.muse.ui.theme.MuseMotion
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
@Config(application = Application::class, sdk = [33], qualifiers = "w320dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoadingMotionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun loadingDrawsWithoutRestartingItsHostAndQuietsWhenMotionIsDisabled() {
        val scale = mutableFloatStateOf(1f)
        var commits = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MuseMotion.WithAnimatorScale(scale.floatValue) {
                SideEffect { commits++ }
                Column {
                    MuseSpinner(color = Color.Black)
                    MuseIndeterminateProgressBar(color = Color.Black, trackColor = Color.Gray)
                    StatusDot(Color.Red, pulse = true)
                    SessionCardSkeletons(count = 3)
                }
            }
        }

        val first = frame(80)
        val initialCommits = commits
        assertFalse(first.sameAs(frame(400)))
        assertEquals(initialCommits, commits)
        compose.runOnIdle { scale.floatValue = 0f }
        val still = frame(80)
        assertTrue(still.sameAs(frame(400)))
    }

    private fun frame(elapsed: Long): Bitmap {
        compose.mainClock.advanceTimeBy(elapsed)
        return compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(Canvas(it))
            }
        }
    }
}
