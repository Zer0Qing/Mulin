package io.zer0.muse.schedule

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.KeepAlivePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeepAlivePolicyTest {
    @Test
    fun lockChangesImmediatelyAndTextEditsDoNotExtendTheTimeout() {
        val events = mutableListOf<String>()
        val applier = KeepAlivePolicyApplier(
            notify = { title, text -> events.add("$title/$text") },
            acquire = { events.add("acquire") },
            release = { events.add("release") },
        )
        val initial = KeepAlivePolicy(true, false, "", "")
        assertTrue(applier.apply(initial))
        val held = initial.copy(wakeLock = true)
        assertTrue(applier.apply(held))
        assertTrue(applier.apply(held))
        assertTrue(applier.apply(held.copy(title = "title", text = "body")))
        assertTrue(applier.apply(initial))
        assertEquals(listOf("acquire", "title/body", "/", "release"), events)
    }

    @Test
    fun removingATaskUsesTheSystemServiceLifecycle() {
        val callback = KeepAliveService::class.java.getMethod("onTaskRemoved", Intent::class.java)
        assertEquals(android.app.Service::class.java, callback.declaringClass)
    }

    @Test
    fun failingNotificationDoesNotAcquireTheLock() {
        val applier = KeepAlivePolicyApplier(
            notify = { _, _ -> false },
            acquire = { error("unexpected lock") },
            release = { error("unexpected release") },
        )
        assertFalse(applier.apply(KeepAlivePolicy(true, true, "title", "")))
    }

    @Test
    fun deniedStartAndStopAreReportedSeparately() {
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startForegroundService(service: Intent): ComponentName = throw SecurityException("denied")
            override fun stopService(service: Intent): Boolean = throw SecurityException("denied")
        }
        assertFalse(KeepAliveService.start(context))
        assertEquals(KeepAliveStatus.StartFailed, KeepAliveService.status.value)
        KeepAliveService.stop(context)
        assertEquals(KeepAliveStatus.StopFailed, KeepAliveService.status.value)
        KeepAliveService.stop(context.applicationContext)
    }

    @Test
    fun batteryServiceMissingOrDeniedDoesNotMeanRestricted() {
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            var denied = false
            override fun getSystemService(name: String): android.os.PowerManager? {
                require(name == Context.POWER_SERVICE)
                if (denied) throw SecurityException("denied")
                return null
            }
        }
        assertEquals(null, BackgroundWakeDiagnostics.isIgnoringBatteryOptimizations(context))
        context.denied = true
        assertEquals(null, BackgroundWakeDiagnostics.isIgnoringBatteryOptimizations(context))
    }
}
