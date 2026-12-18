package io.zer0.muse.ui.chat

import io.zer0.muse.runtime.RuntimeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRuntimeInstallSnapshotTest {
    @Test
    fun onlyTheOriginatingChatAndAcceptedRequestCanResumeOnce() {
        val installed = ChatRuntimeInstallSnapshot(
            "message",
            RuntimeState.Ready("r2", 42),
            null,
            null,
            "r2",
            "chat",
            "request",
            "request",
        )
        assertTrue(installed.canContinue("chat"))
        val pythonRequest = installed.copy(requiresPython = true)
        assertFalse(pythonRequest.canContinue("chat"))
        assertEquals(installed.state, pythonRequest.completedInstallation("chat"))
        assertNull(pythonRequest.completedInstallation("other"))
        assertNull(pythonRequest.copy(error = "failed").completedInstallation("chat"))
        assertNull(pythonRequest.copy(completedRequest = "other").completedInstallation("chat"))
        assertNull(pythonRequest.copy(state = RuntimeState.Broken("fixture")).completedInstallation("chat"))
        assertTrue(installed.copy(requiresPython = true, state = RuntimeState.Ready("r3", 42, true)).canContinue("chat"))
        assertFalse(installed.canContinue("other"))
        assertFalse(installed.copy(requestId = null).canContinue("chat"))
        assertFalse(installed.copy(completedRequest = "other").canContinue("chat"))
        assertFalse(installed.copy(error = "failed").canContinue("chat"))
        assertFalse(installed.copy(state = RuntimeState.NotInstalled).canContinue("chat"))
        assertFalse(installed.copy(messageId = null).canContinue("chat"))
    }
}
