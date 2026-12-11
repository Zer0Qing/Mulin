package io.zer0.muse.ui.agentbot

import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.computenode.BrowserSession
import io.zer0.muse.computenode.MuseNodeClient
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
