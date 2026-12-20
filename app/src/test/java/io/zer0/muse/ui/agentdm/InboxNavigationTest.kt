package io.zer0.muse.ui.agentdm

import io.zer0.muse.data.agentdm.AgentMessageEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxNavigationTest {
    @Test fun bothOpeningOrdersAreExclusiveUntilResume() = runBlocking {
        val nav = InboxNavigation()
        nav.resume()
        for (first in listOf("execution", "conversation")) {
            var opened = ""
            assertTrue(nav.open({
                assertFalse(nav.open({ true }) { error("overlap") })
                true
            }) {
                opened = first
                true
             })
            assertTrue(opened == first)
            assertFalse(nav.open({ true }) { error("accepted twice") })
            nav.leave()
            nav.resume()
        }
    }

    @Test fun rejectionUnlocksButLateValidationCannotOpenAfterReturn() = runBlocking {
        val nav = InboxNavigation()
        nav.resume()
        assertFalse(nav.open({ true }) { false })
        assertTrue(nav.available)
        assertFalse(nav.open({
            nav.leave()
            nav.resume()
            true
         }) { error("stale") })
        assertTrue(nav.open({ true }) { true })
    }

    @Test fun executionAndOriginalCanChangeIndependently() = runBlocking {
        val nav = InboxNavigation()
        nav.resume()
        val receipt = UserInboxSource(true, true, false, true)
        val withoutOriginal = receipt.copy(hasOriginalMessage = false)
        var executions = 0
        repeat(2) {
            nav.open({ InboxSourceAction.EXECUTION.available(withoutOriginal) }) {
                executions++
                true
            }
        }
        assertEquals(1, executions)
        nav.leave()
        nav.resume()
        val withoutExecution = receipt.copy(canOpenScheduledExecution = false)
        assertFalse(nav.open({ InboxSourceAction.EXECUTION.available(withoutExecution) }) { error("expired") })
        assertTrue(nav.open({ InboxSourceAction.ORIGINAL.available(withoutExecution) }) { true })
        assertFalse(InboxSourceAction.TASK.available(withoutExecution))
        assertTrue(InboxSourceAction.ORIGINAL.available(receipt.copy(canOpenTask = false)))
        assertFalse(InboxSourceAction.ORIGINAL.available(withoutOriginal))
        assertTrue(InboxSourceAction.CONVERSATION.available(withoutOriginal))
        for (action in InboxSourceAction.entries) assertFalse(action.available(receipt.copy(hasSession = false)))
    }

    @Test fun changedMessageOrOwnerIsNeverAccepted() {
        val row = AgentMessageEntity(
            id = "letter", fromAgentId = "author", toAgentId = "local", content = "fixture",
            originSessionId = "origin", sourceMessageId = "message", scheduledExecutionId = "receipt",
            taskId = "scheduled", localUserDelivery = true,
        )
        val execution = InboxSourceAction.EXECUTION
        assertTrue(execution.matches(row, row.copy(isRead = true, sourceMessageId = "")))
        assertFalse(execution.matches(row, row.copy(id = "another")))
        assertFalse(execution.matches(row, row.copy(originSessionId = "foreign")))
        assertFalse(execution.matches(row, row.copy(fromAgentId = "another")))
        assertFalse(execution.matches(row, row.copy(localUserDelivery = false)))
        assertFalse(execution.matches(row, row.copy(scheduledExecutionId = "another")))
        assertFalse(execution.matches(row, null))
        assertTrue(InboxSourceAction.ORIGINAL.matches(row, row.copy(taskId = "", scheduledExecutionId = "")))
        assertFalse(InboxSourceAction.ORIGINAL.matches(row, row.copy(sourceMessageId = "")))
    }
}
