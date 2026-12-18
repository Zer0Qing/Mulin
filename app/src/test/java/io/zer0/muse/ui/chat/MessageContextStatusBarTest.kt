package io.zer0.muse.ui.chat

import android.app.Application
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MessageContextStatusBarTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun iconsFollowDialogBackgroundAndRestoreWithoutChangingHost() {
        val background = mutableStateOf(Color.White)
        val applyAppearance = mutableStateOf(false)
        val open = mutableStateOf(true)
        var dialogWindow: Window? = null
        compose.setContent {
            if (open.value) {
                Dialog(
                    onDismissRequest = { open.value = false },
                    properties = DialogProperties(decorFitsSystemWindows = false),
                ) {
                    val window = requireNotNull(LocalView.current.parent as? DialogWindowProvider).window
                    SideEffect { dialogWindow = window }
                    if (applyAppearance.value) MessageContextStatusBar(background.value)
                }
            }
        }
        val host = compose.activity.window
        val window = compose.runOnIdle { requireNotNull(dialogWindow) }
        val originalAppearance = compose.runOnIdle {
            WindowCompat.getInsetsController(host, host.decorView).isAppearanceLightStatusBars = false
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars
        }

        compose.runOnIdle { applyAppearance.value = true }
        compose.runOnIdle {
            assertTrue(hasDarkIcons(window))
            assertFalse(hasDarkIcons(host))
            background.value = Color.Black
        }
        compose.runOnIdle {
            assertFalse(hasDarkIcons(window))
            assertFalse(hasDarkIcons(host))
            background.value = Color.White
        }
        compose.runOnIdle {
            assertTrue(hasDarkIcons(window))
            open.value = false
        }
        compose.runOnIdle {
            assertEquals(originalAppearance, hasDarkIcons(window))
            assertFalse(hasDarkIcons(host))
        }
    }

    private fun hasDarkIcons(window: Window): Boolean =
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars
}
