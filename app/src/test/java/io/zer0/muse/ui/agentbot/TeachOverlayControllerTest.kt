package io.zer0.muse.ui.agentbot

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentTeachRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class TeachOverlayControllerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun overlayFinishCanCloseAnEmptyRecording() {
        ShadowSettings.setCanDrawOverlays(true)
        val recorder = AgentTeachRecorder()
        val controller = TeachOverlayController(app, recorder, ownsRecording = { true }, onFinishRequested = {
            recorder.finish()
        })
        try {
            recorder.start("fixture")
            controller.refreshPresentation()
            val manager = app.getSystemService(WindowManager::class.java)
            val windows = checkNotNull(shadowOf(manager) as? ShadowWindowManagerImpl).views
            val overlay = windows.filterIsInstance<LinearLayout>().single()
            val label = app.getString(R.string.agent_hub_teach_finish)
            val finish = (0 until overlay.childCount).mapNotNull { overlay.getChildAt(it) as? TextView }
                .single { it.text.toString() == label }
            assertTrue(finish.isEnabled)
            assertTrue(finish.performClick())
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(recorder.state.value.recording)
            assertEquals(TeachOverlayController.Presentation.NONE, controller.state.value.presentation)
        } finally {
            controller.release()
        }
    }

    @Test
    fun notificationOffersFinishAtZeroStepsAndRemovesItselfAfterTheAction() {
        ShadowSettings.setCanDrawOverlays(false)
        val notifications = app.getSystemService(NotificationManager::class.java)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notifications).setNotificationsEnabled(true)
        val recorder = AgentTeachRecorder()
        val controller = TeachOverlayController(app, recorder, ownsRecording = { true }, onFinishRequested = {
            recorder.finish()
        })
        try {
            recorder.start("fixture")
            controller.refreshPresentation()
            val entry = notifications.activeNotifications.single()
            val label = app.getString(R.string.agent_hub_teach_finish)
            val finish = entry.notification.actions.single { it.title.toString() == label }
            finish.actionIntent.send()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(recorder.state.value.recording)
            assertTrue(notifications.activeNotifications.isEmpty())
        } finally {
            controller.release()
        }
    }
}
