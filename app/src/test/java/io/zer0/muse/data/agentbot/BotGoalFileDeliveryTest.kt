package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.test.runTest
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BotGoalFileDeliveryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private lateinit var sessionRepository: SessionRepository
    private lateinit var workspace: WorkspaceManager
    private lateinit var stageDirectory: File
    private lateinit var staging: StagedArtifactStore
    private lateinit var delivery: BotGoalFileDelivery
    private var previousFtsMode = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        previousFtsMode = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .allowMainThreadQueries()
            .build()
        repository = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            database = db,
        )
        sessionRepository = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = context,
            messageImageStore = MessageImageStore(temporaryFolder.newFolder("images")),
        )
        workspace = WorkspaceManager(context)
        stageDirectory = temporaryFolder.newFolder("staging")
        staging = StagedArtifactStore(stageDirectory)
        delivery = BotGoalFileDelivery(workspace, staging)
    }

    @After
    fun tearDown() {
        try {
            db.close()
        } finally {
            MessageFtsRuntime.useFts5 = previousFtsMode
        }
    }

    @Test
    fun reviewedReportIsWrittenOnlyAtCommitAndOpensFromTheOrigin() = runTest {
        val (task, run) = reviewingTask()
        val otherSession = sessionRepository.createAgentSession("other-bot")
        val path = "调研-${UUID.randomUUID()}/报告.md"
        val prepared = prepare(task, run, path)

        assertEquals(Hashing.sha256Hex(MARKDOWN), prepared.sha256)
        assertEquals(run.runId, staging.read(prepared.stagedId)?.sourceRunId)
        assertNull(workspace.readGeneratedFile(path, workspace.sessionMountIds(task.originSessionId)))
        assertNull(db.botEventDao().latestOfKind(task.taskId, run.runId, BotEventKind.TASK_PUBLICATION_READY))
        val decision = acceptedDecision(task, run, prepared)

        assertEquals(AgentBotRepository.ReviewCommitResult.COMMITTED, commit(task, run, decision, prepared))
        assertEquals(BotTaskStatus.SUCCEEDED, repository.getTask(task.taskId)?.status)
        val event = requireNotNull(db.botEventDao().latestOfKind(task.taskId, run.runId, BotEventKind.TASK_PUBLICATION_READY))
        assertEquals(task.originSessionId, event.originSessionId)
        assertEquals(decision, ReviewDecision.decode(event.payloadRef))

        val applier = BotResultApplier(repository, staging, BotReviewWorker(), workspaceManager = workspace)
        assertEquals(MARKDOWN, applier.readTaskOutput(task.originSessionId, path, maxChars = 2_000))

        val request = requireNotNull(db.messageDao().getById(task.originSessionId, task.requestMessageId)) {
            "The reviewed task's request is missing from the origin conversation"
        }
        assertEquals(MessageRole.USER.name, request.role)
        assertNull(request.deletedAt)
        val publisher = PublicationService(db, repository, sessionRepository)
        val scope = PublicationService.PublicationScope(task.botId, task.originSessionId, task.taskId, run.runId, run.taskRevision)
        val first = publisher.publishReviewed(decision, scope)
        val replay = publisher.publishReviewed(decision, scope)
        assertTrue(first.allCommitted)
        assertEquals(1, first.messageIds.size)
        assertEquals(first.messageIds, replay.messageIds)
        assertEquals(0, db.messageDao().countBySession(otherSession))

        val reply = requireNotNull(db.messageDao().getById(task.originSessionId, first.messageIds.single())) {
            "The published reply is missing from the origin conversation"
        }
        assertEquals(task.requestMessageId, reply.parentMessageId)
        delivery.discard(prepared)
        assertNull(staging.read(prepared.stagedId))
    }

    @Test
    fun reopenedStagingCanVerifyItsOwnWriteAndRejectsChangedFilesOrRunBindings() = runTest {
        val (task, run) = reviewingTask()
        val path = "recovery-${UUID.randomUUID()}.md"
        val prepared = prepare(task, run, path)
        val serialized = AppJson.encodeToString(BotGoalFileDelivery.Prepared.serializer(), prepared)
        val restored = AppJson.decodeFromString(BotGoalFileDelivery.Prepared.serializer(), serialized)
        val resumed = BotGoalFileDelivery(workspace, StagedArtifactStore(stageDirectory))

        assertFalse(resumed.writeAndVerify(task.copy(originSessionId = "unrelated-session"), run, restored, MARKDOWN) { true })
        assertFalse(resumed.writeAndVerify(task, run.copy(runId = "another-attempt"), restored, MARKDOWN) { true })
        assertFalse(resumed.writeAndVerify(task, run.copy(cancelRequestedAt = 1L), restored, MARKDOWN) { true })
        assertFalse(resumed.writeAndVerify(task, run, restored.copy(path = "changed.md"), MARKDOWN) { true })
        assertFalse(resumed.writeAndVerify(task, run, restored, "$MARKDOWN\nUnreviewed edit") { true })
        assertTrue(delivery.writeAndVerify(task, run, prepared, MARKDOWN) { true })
        assertTrue(resumed.writeAndVerify(task, run, restored, MARKDOWN) { true })

        workspace.writeFile(path, "User's edits", workspace.sessionMountIds(task.originSessionId))
        assertFalse(resumed.writeAndVerify(task, run, restored, MARKDOWN) { true })
        assertEquals("User's edits", workspace.readGeneratedFile(path, null)?.decodeToString())
    }

    @Test
    fun preexistingAndLateConflictsKeepTheirBytesAndNeverPermitPublication() = runTest {
        val (task, run) = reviewingTask()
        val path = "conflict-${UUID.randomUUID()}.md"
        val prepared = prepare(task, run, path)
        assertTrue(
            workspace.createGeneratedFile(path, MARKDOWN.encodeToByteArray(), task.originSessionId) is
                WorkspaceManager.GeneratedFileResult.Created,
        )

        assertEquals(BotGoalFileDelivery.Preparation.Blocked, delivery.prepare(task, run, path, MARKDOWN))
        assertEquals(
            AgentBotRepository.ReviewCommitResult.EFFECT_REJECTED,
            commit(task, run, acceptedDecision(task, run, prepared), prepared),
        )
        assertEquals(BotTaskStatus.REVIEWING, repository.getTask(task.taskId)?.status)
        assertEquals(MARKDOWN, workspace.readGeneratedFile(path, null)?.decodeToString())
        assertNull(db.botEventDao().latestOfKind(task.taskId, run.runId, BotEventKind.TASK_PUBLICATION_READY))
        assertTrue(BotGoalFileDelivery.blockedSummary(context, MARKDOWN).endsWith(MARKDOWN.trim()))
    }

    @Test
    fun revocationAtTheWorkspaceWriteBoundaryPreventsTheWriteAndPublication() = runTest {
        val (task, run) = reviewingTask()
        val path = "write-revoked-${UUID.randomUUID()}.md"
        val prepared = prepare(task, run, path)
        val decision = acceptedDecision(task, run, prepared)

        var authorized = true
        assertEquals(
            AgentBotRepository.ReviewCommitResult.EFFECT_REJECTED,
            repository.commitReview(
                task.taskId, run.runId, run.taskRevision, BotTaskStatusMachine.Event.REVIEW_ACCEPT, decision.encode(),
            ) {
                assertTrue(authorized)
                authorized = false
                delivery.writeAndVerify(task, run, prepared, MARKDOWN) { authorized }
            },
        )
        assertNull(workspace.readGeneratedFile(path, null))
        assertNull(db.botEventDao().latestOfKind(task.taskId, run.runId, BotEventKind.TASK_PUBLICATION_READY))
    }

    @Test
    fun revocationAfterWritingKeepsTheFileButRejectsPublication() = runTest {
        val (task, run) = reviewingTask()
        val path = "written-revoked-${UUID.randomUUID()}.md"
        val prepared = prepare(task, run, path)
        val decision = acceptedDecision(task, run, prepared)

        assertEquals(
            AgentBotRepository.ReviewCommitResult.EFFECT_REJECTED,
            repository.commitReview(
                task.taskId, run.runId, run.taskRevision, BotTaskStatusMachine.Event.REVIEW_ACCEPT, decision.encode(),
            ) {
                delivery.writeAndVerify(task, run, prepared, MARKDOWN) {
                    staging.read(prepared.stagedId)?.verificationState != VerificationState.APPLIED_PENDING_COMMIT
                }
            },
        )
        assertEquals(MARKDOWN, workspace.readGeneratedFile(path, null)?.decodeToString())
        assertNull(db.botEventDao().latestOfKind(task.taskId, run.runId, BotEventKind.TASK_PUBLICATION_READY))
    }

    @Test
    fun recoveryCannotClaimAnIdenticalFileWithoutAnAppliedReceipt() = runTest {
        val (task, run) = reviewingTask()
        val path = "unconfirmed-write-${UUID.randomUUID()}.md"
        val prepared = prepare(task, run, path)
        assertEquals(
            VerificationState.VERIFIED,
            staging.updateVerificationState(prepared.stagedId, VerificationState.VERIFIED)?.verificationState,
        )
        assertTrue(
            workspace.createGeneratedFile(path, MARKDOWN.encodeToByteArray(), task.originSessionId) is
                WorkspaceManager.GeneratedFileResult.Created,
        )

        val resumed = BotGoalFileDelivery(workspace, StagedArtifactStore(stageDirectory))
        assertFalse(resumed.writeAndVerify(task, run, prepared, MARKDOWN) { true })
        assertEquals(MARKDOWN, workspace.readGeneratedFile(path, null)?.decodeToString())
        assertNull(db.botEventDao().latestOfKind(task.taskId, run.runId, BotEventKind.TASK_PUBLICATION_READY))
    }

    @Test
    fun mountRevocationAfterPreparationPreventsTheWrite() = runTest {
        val (task, run) = reviewingTask()
        val path = "revoked-${UUID.randomUUID()}.md"
        val prepared = prepare(task, run, path)
        assertTrue(workspace.replaceSessionMountScope(task.originSessionId, emptySet()))

        assertFalse(delivery.writeAndVerify(task, run, prepared, MARKDOWN) { true })
        assertNull(workspace.readGeneratedFile(path, null))
    }

    @Test
    fun unsafePathsAndRequestsWithoutAnAcceptedPathCannotProduceAFile() = runTest {
        val (task, run) = reviewingTask()
        val request = "帮我研究一下目前主流 Android AI 客户端的特点，整理成一份详细的 Markdown 报告，保存到工作区。"
        assertTrue(BotGoalFileDelivery.isWorkspaceMarkdownRequested(request))
        assertTrue(BotGoalFileDelivery.isWorkspaceMarkdownRequested("Save the results as a Markdown report."))
        assertTrue(BotGoalFileDelivery.isWorkspaceMarkdownRequested("把Markdown报告保存到工作区。"))
        assertFalse(BotGoalFileDelivery.isWorkspaceMarkdownRequested("请总结 Markdown 语法。"))
        assertEquals(BotGoalFileDelivery.Preparation.NotRequested, delivery.prepare(task, run, "", MARKDOWN))
        val unsafe = listOf(
            "../report.md", "/report.md", "folder/../report.md", "folder//report.md", "folder/./report.md",
            "drive:/report.md", "folder\\report.md", "folder/ report.md", "report.md ", "a\u202Eb.md",
            "report.md\u0000", ".md", "report.txt",
        )
        for (path in unsafe) {
            assertFalse(path, BotGoalFileDelivery.isWorkspaceMarkdownPath(path))
            assertEquals(BotGoalFileDelivery.Preparation.Blocked, delivery.prepare(task, run, path, MARKDOWN))
        }
        assertTrue(BotGoalFileDelivery.isWorkspaceMarkdownPath("调研/客户端 对比.MD"))
        assertEquals(BotGoalFileDelivery.Preparation.Blocked, delivery.prepare(task, run, "report.md", " "))
        assertTrue(stageDirectory.list().orEmpty().isEmpty())
    }

    private suspend fun prepare(task: BotTaskEntity, run: TaskRunEntity, path: String): BotGoalFileDelivery.Prepared =
        when (val result = delivery.prepare(task, run, path, MARKDOWN)) {
            is BotGoalFileDelivery.Preparation.Ready -> result.file
            BotGoalFileDelivery.Preparation.NotRequested -> error("Expected an explicitly requested report")
            BotGoalFileDelivery.Preparation.Blocked -> error("Report preparation failed")
        }

    private suspend fun reviewingTask(): Pair<BotTaskEntity, TaskRunEntity> {
        val sessionId = sessionRepository.createAgentSession("goal-bot")
        val request = UIMessage(role = MessageRole.USER, content = "Save the reviewed Markdown report to the workspace.")
        val requestId = sessionRepository.appendMessage(sessionId, request)
        requireNotNull(db.messageDao().getById(sessionId, requestId)) {
            "The request was missing immediately after appendMessage"
        }
        val queued = repository.createTask(
            botId = "goal-bot",
            originSessionId = sessionId,
            requestMessageId = requestId,
            goal = "Research and save a Markdown report",
            acceptanceCriteria = "Review and deliver the report",
        )
        val (task, run) = requireNotNull(repository.claimAndOpenRun(queued.taskId))
        assertEquals(sessionId, task.originSessionId)
        assertEquals(requestId, task.requestMessageId)
        assertTrue(repository.finishExecution(task.taskId, run.runId, run.taskRevision, MARKDOWN))
        requireNotNull(db.messageDao().getById(sessionId, requestId)) {
            "The request disappeared during task execution"
        }
        return task to run
    }

    private fun acceptedDecision(task: BotTaskEntity, run: TaskRunEntity, file: BotGoalFileDelivery.Prepared) = ReviewDecision(
        disposition = ReviewDisposition.ACCEPT,
        publicationAllowed = true,
        finalState = BotTaskStatus.SUCCEEDED,
        userVisibleSummary = BotGoalFileDelivery.savedSummary(context, file.path),
        candidateRefs = listOf(file.path),
        publicationKey = PublicationService.publicationKeyFor(task.taskId, run.runId, run.taskRevision),
        taskRevision = run.taskRevision,
        candidateContentHashes = mapOf(file.path to file.sha256),
        generatedFileRefs = setOf(file.path),
    )

    private suspend fun commit(
        task: BotTaskEntity,
        run: TaskRunEntity,
        decision: ReviewDecision,
        prepared: BotGoalFileDelivery.Prepared,
    ): AgentBotRepository.ReviewCommitResult = repository.commitReview(
        taskId = task.taskId,
        runId = run.runId,
        taskRevision = run.taskRevision,
        transition = BotTaskStatusMachine.Event.REVIEW_ACCEPT,
        reviewPayload = decision.encode(),
        applyEffect = { delivery.writeAndVerify(task, run, prepared, MARKDOWN) { true } },
    )

    private companion object {
        const val MARKDOWN = "# Android 客户端比较\n\n- 功能\n- 价格\n"
    }
}
