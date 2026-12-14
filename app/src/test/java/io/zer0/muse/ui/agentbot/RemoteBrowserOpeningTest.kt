package io.zer0.muse.ui.agentbot

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.R
import io.zer0.muse.computenode.BrowserFrame
import io.zer0.muse.computenode.BrowserSession
import io.zer0.muse.computenode.BrowserSessionInfo
import io.zer0.muse.computenode.MuseNodeClient
import io.zer0.muse.computenode.MuseNodeError
import io.zer0.muse.computenode.MuseNodeException
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteBrowserOpeningTest {
    @Test
    fun aLateOpenClosesTheOldSessionAndKeepsTheNewNodesLoadingState() = runTest {
        val first = RemoteComputeNodeEntity("node-one")
        val client = mockk<MuseNodeClient>()
        val pending = CompletableDeferred<Continuation<BrowserSession>>()
        coEvery { client.openBrowser(first, any(), any(), any()) } coAnswers {
            suspendCoroutine { pending.complete(it) }
        }
        val controller = RemoteBrowserLiveController(client, this)
        controller.open(first)
        runCurrent()

        controller.showLoading("node-two")
        val stale = mockk<BrowserSession>(relaxed = true)
        pending.await().resume(stale)
        runCurrent()

        verify(exactly = 1) { stale.close() }
        assertEquals("node-two", controller.state.value?.nodeId)
        assertTrue(controller.state.value?.loading == true)
        controller.close()
    }

    @Test
    fun missingPrivateKeySkipsDeletionAndCannotReportSuccess() = runTest {
        var calls = 0
        assertEquals(R.string.remote_profile_no_key, forgetProfileWithKey(null) { calls++ })
        assertEquals(0, calls)
        assertEquals(R.string.remote_browser_profile_forgotten, forgetProfileWithKey("key") { calls++ })
        assertEquals(1, calls)
        val failure = runCatching {
            forgetProfileWithKey("key") { throw MuseNodeException(MuseNodeError.NETWORK, message = "offline") }
        }
        assertTrue(failure.exceptionOrNull() is MuseNodeException)
    }

    @Test
    fun rejectedSocketWriteAndErrorFrameDoNotReportAcceptedText() = runTest {
        val node = RemoteComputeNodeEntity("node")
        val client = mockk<MuseNodeClient>()
        val session = mockk<BrowserSession>(relaxed = true)
        val frames = MutableSharedFlow<BrowserFrame>()
        every { session.sid } returns "one"
        every { session.info } returns BrowserSessionInfo("one")
        every { session.frames } returns frames
        every { session.type("draft") } returnsMany listOf(false, true)
        coEvery { client.openBrowser(node, any(), any(), any()) } returns session
        val controller = RemoteBrowserLiveController(client, this)
        controller.open(node)
        runCurrent()
        controller.setTakeover(true)
        assertFalse(controller.type("draft"))
        assertTrue(controller.type("draft"))
        frames.emit(BrowserFrame.Error("error", "disconnected"))
        runCurrent()
        assertFalse(controller.type("draft"))
        verify(exactly = 2) { session.type("draft") }
        controller.close()
    }

    @Test
    fun nodeFailureReleasesBrowserLoading() = runTest {
        val client = mockk<MuseNodeClient>()
        coEvery { client.openBrowser(any(), any(), any(), any()) } throws MuseNodeException(MuseNodeError.NETWORK, message = "lost")
        val controller = RemoteBrowserLiveController(client, this)
        controller.open(RemoteComputeNodeEntity("node"))
        runCurrent()
        val state = requireNotNull(controller.state.value)
        assertFalse(state.loading)
        assertFalse(state.connected)
        assertTrue(state.error.isNotBlank())
        controller.close()
    }

    @Test
    fun onlyImagePixelsProduceRemoteTaps() {
        val square = Size(400f, 400f)
        val wide = Size(400f, 200f)
        assertNull(mapRemoteBrowserTap(Offset(120f, 50f), square, wide))
        assertNull(mapRemoteBrowserTap(Offset(120f, 300f), square, wide))
        assertNull(mapRemoteBrowserTap(Offset(12f, 200f), square, Size(200f, 400f)))
        assertNull(mapRemoteBrowserTap(Offset.Zero, Size.Zero, wide))
        assertEquals(120f to 0f, mapRemoteBrowserTap(Offset(120f, 100f), square, wide))
        assertEquals(200f to 100f, mapRemoteBrowserTap(Offset(100f, 100f), Size(200f, 200f), wide))
    }
}
