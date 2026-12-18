package io.zer0.muse.automation.vdisplay

import android.content.Context
import android.os.RemoteException
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import io.zer0.muse.vdproto.IVirtualDisplayService
import io.zer0.muse.vdproto.ScreenshotFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VirtualDisplayClientTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `createDisplay requests a dedicated server-side display`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>()
        val service = mockk<IVirtualDisplayService>()
        coEvery { manager.ensureStarted() } returns Result.success(service)
        every { manager.currentGeneration(service) } returns "dedicated-generation"
        every { service.createDisplay(720, 1280, 320) } returns 51
        val client = VirtualDisplayClient(context, manager)

        val result = client.createDisplay()

        assertEquals(51, result.getOrThrow().displayId)
        assertEquals(720, result.getOrThrow().width)
        verify(exactly = 0) { service.ensureDisplay(any(), any(), any()) }
    }

    @Test
    fun `cancellation after remote allocation destroys the dedicated display`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>()
        val service = mockk<IVirtualDisplayService>()
        val parent = Job()
        coEvery { manager.ensureStarted() } returns Result.success(service)
        every { manager.currentGeneration(service) } returns "dedicated-generation"
        every { service.createDisplay(720, 1280, 320) } answers {
            parent.cancel()
            52
        }
        every { service.destroyDisplay(52) } just runs
        val client = VirtualDisplayClient(context, manager)
        val scope = CoroutineScope(coroutineContext + parent + Dispatchers.Unconfined)

        val cancellation = try {
            scope.async { client.createDisplay() }.await()
            null
        } catch (e: CancellationException) {
            // Expected: the client must still release the server-side allocation before propagating cancellation.
            e
        }
        assertTrue(
            "cancelled parent should cancel createDisplay",
            cancellation is CancellationException,
        )

        verify(exactly = 1) { service.destroyDisplay(52) }
    }

    @Test
    fun `destroy clears stale display id when the virtual display service is unavailable`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>(relaxed = true)
        every { manager.lastDisplayId } returns 53
        coEvery { manager.existingLiveProxy() } returns null
        val client = VirtualDisplayClient(context, manager)

        assertFalse(client.destroy(53))

        verify(exactly = 1) { manager.lastDisplayId = -1 }
    }

    @Test
    fun `screenshot clears cached id when a live service rejects the stale display`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>(relaxed = true)
        val service = mockk<IVirtualDisplayService>()
        every { manager.lastDisplayId } returns 42
        coEvery { manager.ensureStarted() } returns Result.success(service)
        every { service.requestScreenshotFrame(42) } throws RemoteException("display not found: 42")
        every { service.ensureDisplay(720, 1280, 320) } returns -1
        val client = VirtualDisplayClient(context, manager)

        assertNull(client.screenshot())

        verify(exactly = 1) { manager.lastDisplayId = -1 }
    }

    @Test
    fun `openApp clears cached id when a live service rejects the stale display`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>(relaxed = true)
        val service = mockk<IVirtualDisplayService>()
        every { manager.lastDisplayId } returns 42
        coEvery { manager.existingLiveProxy() } returns service
        coEvery { manager.ensureStarted() } returns Result.failure(IllegalStateException("service unavailable"))
        every { service.launchApp("com.example.target", 42) } throws RemoteException("stale display")
        val client = VirtualDisplayClient(context, manager)

        assertFalse(client.openApp("com.example.target", 42))

        verify(exactly = 1) { manager.lastDisplayId = -1 }
    }

    @Test
    fun `screenshot recreates compatibility display after service restart`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>(relaxed = true)
        val service = mockk<IVirtualDisplayService>()
        every { manager.lastDisplayId } returns 42
        coEvery { manager.ensureStarted() } returns Result.success(service)
        every { service.requestScreenshotFrame(42) } throws RemoteException("display not found: 42")
        every { service.ensureDisplay(720, 1280, 320) } returns 43
        every {
            service.requestScreenshotFrame(43)
        } returns ScreenshotFrame(byteArrayOf(1, 2, 3), System.nanoTime(), false, 720, 1280, 720, 1280, 360, 640)
        val client = VirtualDisplayClient(context, manager)

        assertEquals(byteArrayOf(1, 2, 3).toList(), client.screenshot()?.toList())

        verify(exactly = 1) { service.ensureDisplay(720, 1280, 320) }
        verify(exactly = 1) { service.requestScreenshotFrame(42) }
        verify(exactly = 1) { service.requestScreenshotFrame(43) }
        verify(exactly = 1) { manager.lastDisplayId = 43 }
    }

    @Test
    fun `capture distinguishes a missing display from a temporary screenshot failure`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>(relaxed = true)
        val service = mockk<IVirtualDisplayService>()
        every { manager.lastDisplayId } returns 42
        coEvery { manager.ensureStarted() } returns Result.success(service)
        every { service.requestScreenshotFrame(42) } throws RemoteException("display not found: 42")
        val client = VirtualDisplayClient(context, manager)

        assertEquals(VirtualDisplayClient.ScreenshotResult.DisplayGone, client.capture())

        verify(exactly = 1) { manager.lastDisplayId = -1 }
    }

    @Test
    fun `capture reports stale frames instead of returning the last image forever`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>(relaxed = true)
        val service = mockk<IVirtualDisplayService>()
        every { manager.lastDisplayId } returns 42
        coEvery { manager.ensureStarted() } returns Result.success(service)
        every { service.requestScreenshotFrame(42) } throws RemoteException("no fresh frame: 42 (age=8000ms)")
        val client = VirtualDisplayClient(context, manager)

        assertEquals(VirtualDisplayClient.ScreenshotResult.NoFreshFrame, client.capture())
        assertNull(client.screenshot())
        verify(exactly = 0) { service.requestScreenshot(any()) }
    }

    @Test
    fun `capture carries cached frame age to the caller`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>(relaxed = true)
        val service = mockk<IVirtualDisplayService>()
        every { manager.lastDisplayId } returns 42
        coEvery { manager.ensureStarted() } returns Result.success(service)
        val capturedAt = System.nanoTime() - 1_200_000_000L
        every { service.requestScreenshotFrame(42) } returns ScreenshotFrame(byteArrayOf(1, 2, 3), capturedAt, true, 720, 1280, 720, 1280, 360, 640)
        val client = VirtualDisplayClient(context, manager)

        val result = client.capture()

        assertTrue(result is VirtualDisplayClient.ScreenshotResult.Success)
        val success = result as VirtualDisplayClient.ScreenshotResult.Success
        assertTrue(success.fromCache)
        assertEquals(capturedAt, success.timestampNanos)
        assertEquals(720, success.logicalWidth)
        assertEquals(360, success.encodedWidth)
        assertTrue("缓存年龄应大于 1s，实际 ${success.ageMs}", success.ageMs >= 1_000L)
        assertEquals(byteArrayOf(1, 2, 3).toList(), success.bytes.toList())
    }

    @Test
    fun `openApp recreates compatibility display after service restart`() = runBlocking {
        val manager = mockk<VirtualDisplayServerManager>(relaxed = true)
        val service = mockk<IVirtualDisplayService>()
        every { manager.lastDisplayId } returns 42
        coEvery { manager.existingLiveProxy() } returns service
        coEvery { manager.ensureStarted() } returns Result.success(service)
        every { service.launchApp("com.example.target", 42) } throws RemoteException("display not found: 42")
        every { service.ensureDisplay(720, 1280, 320) } returns 43
        every { service.launchApp("com.example.target", 43) } returns true
        val client = VirtualDisplayClient(context, manager)

        assertTrue(client.openApp("com.example.target"))

        verify(exactly = 1) { service.ensureDisplay(720, 1280, 320) }
        verify(exactly = 1) { service.launchApp("com.example.target", 42) }
        verify(exactly = 1) { service.launchApp("com.example.target", 43) }
        verify(exactly = 1) { manager.lastDisplayId = 43 }
    }
}
