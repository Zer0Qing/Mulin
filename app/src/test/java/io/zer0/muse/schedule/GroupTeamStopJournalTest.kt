package io.zer0.muse.schedule

import io.zer0.muse.tools.WorkflowJournal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GroupTeamStopJournalTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun coldReadKeepsCancellationBoundToTheOriginalRun() = runBlocking {
        GroupTeamWorkflowJournal(WorkflowJournal(temp.root)).markCancelled("run-a")
        val reopened = GroupTeamWorkflowJournal(WorkflowJournal(temp.root))
        assertTrue(reopened.isCancelled("run-a"))
        assertFalse(reopened.isCancelled("run-b"))
    }
}
