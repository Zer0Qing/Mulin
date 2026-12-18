package io.zer0.muse.tools.system

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AutomationPermissionLaunchTest {
    @Test
    fun shizukuLaunchDistinguishesAppDownloadAndNoHandler() {
        val context = LaunchContext(ApplicationProvider.getApplicationContext())
        val installer = ShizukuInstaller(context)
        assertEquals(ShizukuInstaller.Destination.APP, installer.openDestination())
        context.blockApp = true
        assertEquals(ShizukuInstaller.Destination.DOWNLOAD, installer.openDestination())
        context.blockDownload = true
        assertEquals(ShizukuInstaller.Destination.FAILED, installer.openDestination())
    }

    private class LaunchContext(base: Context) : ContextWrapper(base) {
        var blockApp = false
        var blockDownload = false
        private val packages = mockk<PackageManager>(relaxed = true) {
            every { getLaunchIntentForPackage(ShizukuInstaller.SHIZUKU_PACKAGE) } returns Intent(Intent.ACTION_MAIN)
        }

        override fun getPackageManager(): PackageManager = packages

        override fun startActivity(intent: Intent) {
            if (if (intent.action == Intent.ACTION_MAIN) blockApp else blockDownload) throw ActivityNotFoundException()
        }
    }
}
