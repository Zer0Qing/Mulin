package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.tools.AcceptedExplicitDelegation
import io.zer0.muse.tools.DelegationContract
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.ExplicitDelegationOrigin
import io.zer0.muse.tools.ExplicitDelegationTarget
import io.zer0.muse.tools.TeamDelegationHistory
import io.zer0.muse.tools.TeamReplayEvidence
import io.zer0.muse.tools.TeamReplyKey
import io.zer0.muse.tools.TeamRetryScope
import io.zer0.muse.tools.TeamRetrySelection
import io.zer0.muse.tools.WorkflowJournal
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class TeamMemberRetryRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val dbName = "retry.db"
    private val origin = ExplicitDelegationOrigin("bot", "session", "turn", "branch", "message", "default")
    private val sourceTaskId = explicitDelegationTaskId(origin.messageId)
    private val sourceRunId = "source-run"
    private val sourceRequestId = "explicit:$sourceRunId"
    private val selection = TeamRetrySelection(sourceRequestId, "review")
    private val target = ExplicitDelegationTarget(
        DelegationContract.DelegationRequest.TargetType.TEAM,
        "team",
        "Fixture team",
        "revision",
    )
    private val goal = "Check the fixture"
    private val assignee = "reviewer"
    private val sourceScope = checkNotNull(
        TeamRetryScope.from(
            DelegationContract.DelegationRequest(
                sourceRequestId,
                goal,
                target.type,
                target.id,
                origin = DelegationOrigin(
                    DelegationOrigin.Surface.AGENT,
                    origin.sessionId,
                    origin.botId,
                    origin.turnId,
                    origin.messageId,
                    sourceRunId,
                    origin.branchId,
                ),
            ),
            checkNotNull(target.teamRevision),
            goal,
        ),
    )
    private lateinit var source: TeamMemberRetrySource
    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private lateinit var journalDir: File
    private lateinit var journal: WorkflowJournal
    private lateinit var history: TeamDelegationHistory

    @Before
    fun setUp() = runBlocking {
        journalDir = folder.newFolder()
        reopen()
        source = TeamMemberRetrySource(sourceTaskId, sourceRequestId, origin.botId, origin.sessionId, ProcessWriteGate.generation)
        db.assistantDao().upsert(AssistantEntity(origin.botId, "Fixture bot"))
        db.sessionDao().insert(SessionEntity(origin.sessionId, "Fixture session", 1, 1, assistantId = origin.botId, isAgentSession = true))
        db.messageDao().upsert(MessageEntity(origin.messageId, origin.sessionId, "USER", goal, createdAt = 1))
        db.botTaskDao().upsert(
            BotTaskEntity(sourceTaskId, origin.botId, origin.sessionId, origin.messageId, goal, status = BotTaskStatus.FAILED),
        )
        db.botEventDao().upsert(
            BotEventEntity(
                eventId = "source-accepted",
                botId = origin.botId,
                originSessionId = origin.sessionId,
                taskId = sourceTaskId,
                kind = BotEventKind.EXPLICIT_DELEGATION,
                dedupeKey = sourceTaskId,
                payloadRef = AppJson.encodeToString(AcceptedExplicitDelegation.serializer(), AcceptedExplicitDelegation(target, origin)),
            ),
        )
        db.taskRunDao().upsert(TaskRunEntity(sourceRunId, sourceTaskId, status = TaskRunStatus.FAILED))
        recordWorkflow(sourceTaskId, sourceRunId, sourceRequestId, success = false)
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun doubleTapKeepsOneQueuedTask() = runBlocking {
        assertEquals(TeamMemberRetryStatus.Available(setOf(selection.nodeId)), repository.observeTeamMemberRetry(source, history).first())
        val submissions = List(2) { async { queue() } }.awaitAll()
        val only = submissions.filterNotNull().single()
        db.close()
        reopen()
        assertNull(history.readRetryClaim(sourceRequestId))
        val accepted = recorded(TeamMemberRetryProgress.ACCEPTED)
        assertEquals(only.taskId, accepted.route.taskId)
        assertEquals(selection.nodeId, accepted.route.nodeId)
        assertTrue(repository.listRuns(only.taskId).isEmpty())
        assertNull(queue())
    }

    @Test
    fun reopenPreservesClaimAndAttempt() = runBlocking {
        val task = checkNotNull(queue())
        val (_, run) = checkNotNull(repository.claimAndOpenRun(task.taskId))
        val attemptId = "explicit:${run.runId}"
        assertTrue(history.claimRetry(selection, attemptId))
        val active = repository.readTeamMemberRetry(source, history) { it == task.taskId }
        assertEquals(TeamMemberRetryProgress.PROCESSING, (active as? TeamMemberRetryStatus.Recorded)?.progress)
        val claimFile = journal.pathOf("team-retry-${Hashing.sha256Hex(sourceRequestId)}")
        val originalBytes = claimFile.readBytes().toList()
        db.close()
        reopen()

        val pending = recorded(TeamMemberRetryProgress.UNCONFIRMED)
        assertEquals(task.taskId, pending.route.taskId)
        assertNull(history.read(attemptId))
        assertTrue(repository.reconcileInterruptedRun(run, ProcessWriteGate.generation, "fixture_restart"))
        assertEquals(pending, recorded(TeamMemberRetryProgress.UNCONFIRMED))
        assertNull(queue())
        assertFalse(history.claimRetry(selection, "explicit:replacement"))
        assertEquals(originalBytes, claimFile.readBytes().toList())
        assertEquals(listOf(run.runId), repository.listRuns(task.taskId).map { it.runId })
    }

    @Test
    fun matchingResultCompletesSameTask() = runBlocking {
        val task = checkNotNull(queue())
        val (_, run) = checkNotNull(repository.claimAndOpenRun(task.taskId))
        val attemptId = "explicit:${run.runId}"
        assertTrue(history.claimRetry(selection, attemptId))
        assertEquals(task.taskId, recorded(TeamMemberRetryProgress.UNCONFIRMED).route.taskId)
        recordWorkflow(task.taskId, run.runId, attemptId, success = true)
        assertEquals(task.taskId, recorded(TeamMemberRetryProgress.COMPLETED).route.taskId)
        assertNull(queue())
    }

    @Test
    fun wrongScopeOrClaimIsUnavailable() = runBlocking {
        val task = checkNotNull(queue())
        assertEquals(TeamMemberRetryStatus.Unavailable, repository.readTeamMemberRetry(source.copy(botId = "other"), history))
        assertEquals(TeamMemberRetryStatus.Unavailable, repository.readTeamMemberRetry(source.copy(sessionId = "other"), history))
        assertEquals(TeamMemberRetryStatus.Unavailable, repository.readTeamMemberRetry(source.copy(requestId = "other"), history))
        db.botTaskDao().upsert(task.copy(botId = "other"))
        assertUnavailable()
        db.botTaskDao().upsert(task.copy(originSessionId = "other"))
        assertUnavailable()
        db.botTaskDao().upsert(task)
        val (_, run) = checkNotNull(repository.claimAndOpenRun(task.taskId))
        val claimFile = journal.pathOf("team-retry-${Hashing.sha256Hex(sourceRequestId)}")
        val attemptId = "explicit:${run.runId}"
        assertTrue(history.claimRetry(selection.copy(nodeId = "different-member"), attemptId))
        assertUnavailable()
        claimFile.writeText("{incomplete")
        assertUnavailable()
        assertFalse(history.claimRetry(selection, attemptId))
    }

    @Test
    fun restoreAndDeletionInvalidateRoute() = runBlocking {
        checkNotNull(queue())
        val accepted = recorded(TeamMemberRetryProgress.ACCEPTED)
        assertTrue(ProcessWriteGate.begin())
        try {
            assertUnavailable()
        } finally {
            ProcessWriteGate.end()
        }
        assertUnavailable()
        source = source.copy(restoreGeneration = ProcessWriteGate.generation)
        assertUnavailable()
        // 只有在恢复后的授权范围内重新确认，才能再次定位原任务。
        val verified = sourceScope.copy(authorizationScope = io.zer0.muse.tools.TeamRetryRevision.authorization())
        history.saveScope(sourceRequestId, verified)
        assertEquals(accepted.route.taskId, recorded(TeamMemberRetryProgress.ACCEPTED).route.taskId)
        db.messageDao().deleteById(origin.messageId)
        assertUnavailable()
    }

    @Test
    fun olderSnapshotCannotRelabelClaim() = runBlocking {
        val queued = checkNotNull(queue())
        val (_, run) = checkNotNull(repository.claimAndOpenRun(queued.taskId))
        assertTrue(history.claimRetry(selection, "explicit:${run.runId}"))
        db.taskRunDao().deleteByTask(queued.taskId)
        db.botTaskDao().upsert(queued)
        assertUnavailable()
        assertNull(queue())
    }

    @Test
    fun deletedQueuedTaskStaysUnavailable() = runBlocking {
        val queued = checkNotNull(queue())
        db.botTaskDao().deleteById(queued.taskId)
        assertUnavailable()
    }

    private fun reopen() {
        db = Room.databaseBuilder(context, MuseDb::class.java, dbName).allowMainThreadQueries().build()
        repository = AgentBotRepository(
            db.botTaskDao(), db.taskRunDao(), db.taskStepDao(), db.botEventDao(),
            db.approvalRequestDao(), db.publicationOutboxDao(), db.botBindingDao(), db,
        )
        val cipher = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String) = "fixture:$plain"
            override suspend fun decrypt(stored: String) = decryptOrNull(stored).orEmpty()
            override suspend fun decryptOrNull(stored: String): String? =
                stored.takeIf { it.startsWith("fixture:") }?.removePrefix("fixture:")
        }
        journal = WorkflowJournal(journalDir, cipher)
        history = TeamDelegationHistory(journal)
    }

    private suspend fun recorded(progress: TeamMemberRetryProgress): TeamMemberRetryStatus.Recorded {
        val status = repository.observeTeamMemberRetry(source, history).first()
        val record = checkNotNull(status as? TeamMemberRetryStatus.Recorded) { "Expected a verified locator, got $status" }
        assertEquals(progress, record.progress)
        return record
    }

    private suspend fun assertUnavailable() {
        assertEquals(TeamMemberRetryStatus.Unavailable, repository.readTeamMemberRetry(source, history))
    }

    private suspend fun queue(): BotTaskEntity? =
        repository.queueTeamMemberRetry(sourceTaskId, origin.sessionId, selection, ProcessWriteGate.generation)

    private suspend fun recordWorkflow(taskId: String, runId: String, requestId: String, success: Boolean) {
        val workflow = checkNotNull(repository.beginDelegatedRun(taskId, runId, requestId, 1, goal))
        val step = checkNotNull(repository.beginDelegatedStep(workflow.runId, 0, selection.nodeId, assignee, goal))
        val memberId = TeamReplyKey.nodeRequest(requestId, selection.nodeId)
        val member = DelegationContract.DelegationResult(
            memberId,
            success,
            resultText = if (success) "Fixture done" else "",
            metadata = DelegationContract.DelegationResult.ResultMetadata(
                assistantId = assignee,
                replayEvidence = TeamReplayEvidence.REQUEST_REJECTED.takeUnless { success },
            ),
        )
        history.saveScope(requestId, sourceScope)
        history.save(member)
        history.save(
            DelegationContract.DelegationResult(
                requestId,
                success,
                subResults = listOf(member),
                subResultTree = listOf(
                    DelegationContract.SubResultNode(
                        memberId,
                        assignee,
                        "Fixture reviewer",
                        goal,
                        if (success) "success" else "failed",
                    ),
                ),
            ),
        )
        repository.finishDelegatedStep(
            step.stepId,
            if (success) StepExecutionStatus.SUCCEEDED else StepExecutionStatus.FAILED,
            summary = member.resultText,
            childThreadId = "",
        )
        repository.finishDelegatedRun(
            workflow.runId,
            if (success) TaskRunStatus.COMPLETED else TaskRunStatus.FAILED,
            summary = "",
            error = "",
        )
    }
}
