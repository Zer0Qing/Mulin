package io.zer0.muse.intent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.notification.MuseNotificationManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class TaskerNotificationPolicyTest {
    @Test fun `never policy suppresses the notification`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notification = MuseNotificationManager(context)
        assertEquals(
            TaskerNotice.POLICY_SUPPRESSED,
            notification.postTaskerCompletionNotice("never", "run", "session", "Fixture", "Synthetic reply"),
        )
    }

    @Test fun `absent completion channel is recorded as a system block`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notification = MuseNotificationManager(context)
        assertEquals(
            TaskerNotice.SYSTEM_BLOCKED,
            notification.postTaskerCompletionNotice("always", "run", "session", "Fixture", "Synthetic reply"),
        )
    }
}
