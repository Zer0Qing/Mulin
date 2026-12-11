package io.zer0.muse.tools.system

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.accessibility.IAccessibilityProvider
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog
import java.io.FileOutputStream
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AccessibilityProviderConnectionTest {

    @Test
    fun providerOnlyWaitsForTheFirstConnectionAndWritesToTheHostDescriptor() = runBlocking {
        val context = ProviderContext(ApplicationProvider.getApplicationContext())
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            component.flattenToString().replace(
                AccessibilityClient.PROVIDER_BRIDGE_CLASS, AccessibilityClient.PROVIDER_SERVICE_CLASS,
            ),
        )
        val client = AccessibilityClient(context)
        val connectionState = async { client.connectionState() }
        val first = withContext(Dispatchers.IO) { context.binds.poll(3, TimeUnit.SECONDS) }
        requireNotNull(first).onServiceConnected(component, provider("first").asBinder())
        assertEquals(AccessibilityClient.ConnectionState.READY, connectionState.await())

        first.onBindingDied(component)
        assertSame(first, context.unbinds.poll(3, TimeUnit.SECONDS))
        val reading = async { client.getPageInfo() }
        val second = withContext(Dispatchers.IO) { context.binds.poll(3, TimeUnit.SECONDS) }
        requireNotNull(second).onServiceConnected(component, provider("second").asBinder())
        first.onServiceDisconnected(component)
        assertEquals("second", reading.await())
        shadowOf(Looper.getMainLooper()).idle()

        val target = File(context.cacheDir, "screenshot-provider-test.png")
        try {
            assertTrue(client.canTakeScreenshot())
            val saved = client.screenshot(target.absolutePath)
            assertTrue(ShadowLog.getLogsForTag("AccessibilityClient").joinToString { it.msg }, saved)
            assertEquals("second", target.readText())
        } finally {
            target.delete()
        }
    }

    private fun provider(text: String): IAccessibilityProvider = object : IAccessibilityProvider.Stub() {
        override fun getUiHierarchy() = text
        override fun isAccessibilityServiceEnabled() = true
        override fun canTakeScreenshot() = true
        override fun takeScreenshotToFd(destination: ParcelFileDescriptor, format: String): Boolean {
            // The in-process test stub shares the host's descriptor object.
            FileOutputStream(destination.fileDescriptor).write(text.toByteArray())
            return true
        }
        override fun takeScreenshot(path: String, format: String) = false
        override fun performClick(x: Int, y: Int) = false
        override fun performLongPress(x: Int, y: Int) = false
        override fun performGlobalAction(actionId: Int) = false
        override fun performSwipe(x1: Int, y1: Int, x2: Int, y2: Int, duration: Long) = false
        override fun findFocusedNodeId() = ""
        override fun setTextOnNode(nodeId: String, text: String) = false
        override fun getCurrentActivityName() = ""
    }

    private class ProviderContext(base: Context) : ContextWrapper(base) {
        val binds = LinkedBlockingQueue<ServiceConnection>()
        val unbinds = LinkedBlockingQueue<ServiceConnection>()
        private val packages = mockk<PackageManager> {
            @Suppress("DEPRECATION")
            every { getPackageInfo(AccessibilityClient.PROVIDER_PACKAGE, 0) } returns PackageInfo()
        }

        override fun getApplicationContext(): Context = this
        override fun getPackageManager(): PackageManager = packages
        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean = binds.offer(conn)
        override fun unbindService(conn: ServiceConnection) {
            unbinds.offer(conn)
        }
    }

    private companion object {
        val component = ComponentName(AccessibilityClient.PROVIDER_PACKAGE, AccessibilityClient.PROVIDER_BRIDGE_CLASS)
    }
}
