package io.zer0.muse.crash

import android.app.ActivityManager
import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SafeModeDataWipeTest {
    @Test
    fun falseSystemResultLeavesLocalDirectoriesUntouched() {
        val manager = mockk<ActivityManager>()
        val context = mockk<Context>()
        every { context.getSystemService(ActivityManager::class.java) } returns manager
        every { manager.clearApplicationUserData() } returns false

        assertFalse(requestApplicationDataWipe(context))
        verify(exactly = 1) { manager.clearApplicationUserData() }
        verify(exactly = 0) {
            context.filesDir
            context.cacheDir
        }
    }
}
