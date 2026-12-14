package io.zer0.muse.ui.quicknotes

import android.app.Application
import android.content.ActivityNotFoundException
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuickCaptureSettingsRowsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var capture by mutableStateOf(false)
    private var overlay by mutableStateOf(false)
    private var permissionGranted = false
    private var permissionRequests = 0
    private var cannotOpenSettings = false
    private val changes = mutableListOf<Boolean>()
    private val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    @After fun clearToast() = MuseToast.clear()

    @Test
    fun permissionDenialLeavesRecoveryAvailableAndGrantEnablesTheRequestedOverlay() {
        showRows()
        val inApp = switch(R.string.quick_capture_settings_in_app_entry)
        val crossApp = switch(R.string.quick_capture_settings_cross_app)
        val permission = compose.onNodeWithText(text(R.string.quick_capture_settings_open_overlay_permission))
        crossApp.assertIsNotEnabled().assertIsOff()
        permission.assertDoesNotExist()
        inApp.performClick().assertIsOn()
        crossApp.performClick().assertIsOff()
        compose.runOnIdle { assertEquals(0, permissionRequests) }
        permission.performClick()
        resumeFromSettings(granted = false)
        crossApp.assertIsOff()
        permission.assertExists()
        compose.runOnIdle { assertEquals(emptyList<Boolean>(), changes) }

        permission.performClick()
        resumeFromSettings(granted = true)
        crossApp.assertIsOn()
        permission.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2, permissionRequests)
            assertEquals(listOf(true), changes)
        }
        inApp.performClick().assertIsOff()
        crossApp.assertIsNotEnabled().assertIsOff()
    }

    @Test
    fun settingsLaunchFailureCanBeRetriedAndAnAlreadyGrantedSwitchNeedsNoPrompt() {
        capture = true
        cannotOpenSettings = true
        showRows()
        val crossApp = switch(R.string.quick_capture_settings_cross_app)
        val permission = compose.onNodeWithText(text(R.string.quick_capture_settings_open_overlay_permission))
        crossApp.performClick()
        permission.performClick()
        try {
            assertEquals(text(R.string.quick_capture_overlay_permission_error), MuseToast.message.value?.text)
            permission.assertExists()
            resumeFromSettings(granted = true)
            crossApp.assertIsOff()
            permission.assertDoesNotExist()
            crossApp.performClick().assertIsOn()
            crossApp.performClick().assertIsOff()
            compose.runOnIdle {
                assertEquals(1, permissionRequests)
                assertEquals(listOf(true, false), changes)
            }
        } finally {
            MuseToast.clear()
        }
    }

    @Test
    fun storedOverlayAndExistingPermissionRenderTheCrossAppSwitchOn() {
        capture = true
        overlay = true
        permissionGranted = true
        showRows()
        switch(R.string.quick_capture_settings_in_app_entry).assertIsOn()
        switch(R.string.quick_capture_settings_cross_app).assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText(text(R.string.quick_capture_settings_open_overlay_permission)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, permissionRequests)
            assertEquals(listOf(false), changes)
        }
    }

    private fun text(id: Int): String = compose.activity.getString(id)

    private fun switch(id: Int) = compose.onNode(switchRole and hasText(text(id)))

    private fun showRows() {
        compose.setContent {
            MuseTheme {
                Column {
                    QuickCaptureSettingsRows(
                        quickCaptureEnabled = capture,
                        quickCaptureOverlayEnabled = overlay,
                        canDrawOverlays = { permissionGranted },
                        openOverlayPermission = {
                            permissionRequests++
                            if (cannotOpenSettings) throw ActivityNotFoundException("Missing test settings")
                        },
                        onCaptureChange = {
                            capture = it
                            if (!it) overlay = false
                        },
                        onOverlayChange = {
                            changes += it
                            overlay = it
                        },
                    )
                }
            }
        }
    }

    private fun resumeFromSettings(granted: Boolean) {
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.runOnIdle { permissionGranted = granted }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }
}
