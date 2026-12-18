package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.tools.SubagentRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Hana127ContractTest {

    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private var clock = 10_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        repository = repository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun previewHasNoWriteAndRepeatedConfirmationCreatesOneTask() = runTest {
        val draft = requireNotNull(BotGoalPlanDraft.read("plan-message", PLAN_TEXT))
        assertTrue(draft.scope.contains(NOTES[0]))
        assertTrue(draft.scope.contains(NOTES[1]))
        assertTrue(draft.scope.contains(NOTES[2]))
        assertTrue(repository.listTasks(ASSISTANT_ID).isEmpty())

        val input = repository.appendEvent(
            botId = ASSISTANT_ID,
            originSessionId = SESSION_ID,
            taskId = "",
            runId = "",
            kind = BotEventKind.USER_INPUT_RECEIVED,
            dedupeKey = "input:$REQUEST_ID",
        )
        assertTrue(repository.listTasks(ASSISTANT_ID).isEmpty())
        val identity = AgentTurnIdentity(ASSISTANT_ID, SESSION_ID, REQUEST_ID, input.sequence)
        suspend fun confirm(): BotTaskEntity? = repository.createTaskForInput(
            identity = identity,
            goal = draft.plan.title,
            acceptanceCriteria = draft.executionBrief,
            resourceScope = draft.scope,
            dedupeKey = "handoff:$REQUEST_ID",
        )

        val first = requireNotNull(confirm())
        val repeated = requireNotNull(confirm())
        assertEquals(first.taskId, repeated.taskId)
        assertEquals(1, repository.listTasks(ASSISTANT_ID).size)
        assertEquals(1, repository.pendingEvents(ASSISTANT_ID).count { it.kind == BotEventKind.TASK_ACCEPTED })
    }

    @Test
    fun sameNamedTasksKeepDistinctIdsAndOriginalMessageAnchors() = runTest {
        val first = newTask("same-name-a")
        val second = newTask("same-name-b")

        assertEquals(MEETING_TITLE, first.goal)
        assertEquals(MEETING_TITLE, second.goal)
        assertNotEquals(first.taskId, second.taskId)
        assertNotEquals(first.requestMessageId, second.requestMessageId)
        assertEquals(2, repository.listTasks(ASSISTANT_ID).size)
    }

    @Test
    fun explicitlyNamingAnotherTaskWhileOneIsSelectedRequiresClarification() = runTest {
        val selected = newTask("selected")
        val named = newTask("named")

        val intent = BotLiveIntents.parse(
            text = "暂停任务 #${named.taskId}",
            tasks = listOf(selected, named),
            selectedTaskId = selected.taskId,
        )

        assertTrue(intent.needsClarification)
        assertNull(intent.targetTaskId)
        assertTrue(intent.holdWrites)
        assertEquals(BotTaskStatus.QUEUED, repository.getTask(selected.taskId)?.status)
        assertEquals(BotTaskStatus.QUEUED, repository.getTask(named.taskId)?.status)
    }

    @Test
    fun queuedSupplementIsAdoptedOnlyAfterTheRunningAttemptClaimsIt() = runTest {
        val task = newTask("supplement")
        val (_, run) = requireNotNull(repository.claimAndOpenRun(task.taskId))
        val bus = LiveMissionProgressBus()
        val scheduler = BotTaskScheduler(
            repository,
            mockk<SubagentRunner>(),
            this,
            BotTaskSchedulerDependencies(
                integrations = BotTaskSchedulerDependencies.Integrations(progressBus = bus),
            ),
        )
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation

        assertTrue(scheduler.steerTask(target, SUPPLEMENT, generation, expectedRunId = run.runId))
        assertEquals(SUPPLEMENT, requireNotNull(bus.currentSteering(target, generation)).instructions.single().text)
        assertTrue(receivedCount(task) == 0)

        assertEquals(listOf(SUPPLEMENT), scheduler.pollTaskSteering(target, generation, run.runId))
        repository.observeTaskHistory(task.taskId).first { history ->
            history?.entries?.any { it.event == TaskHistoryEvent.InstructionsReceived } == true
        }
        assertEquals(1, receivedCount(task))
        assertEquals(BotTaskStatus.RUNNING, repository.getTask(task.taskId)?.status)
        assertEquals(1, repository.listTasks(ASSISTANT_ID).size)
    }

    @Test
    fun expiredPermissionCannotAuthorizeThePendingWrite() = runTest {
        val task = newTask("approval")
        val (_, run) = requireNotNull(repository.claimAndOpenRun(task.taskId))
        val approval = repository.createApproval(
            botId = ASSISTANT_ID,
            originSessionId = SESSION_ID,
            taskId = task.taskId,
            runId = run.runId,
            stepId = "step-1",
            taskRevision = task.revision,
            toolCallId = "write-1",
            toolName = "workspace_write",
            argumentsRef = "synthetic-write",
            argumentsHash = "synthetic-arguments",
            resourceVersion = "v1",
            risk = "WRITE",
            ttlMs = 100L,
        )
        clock += 101L

        val outcome = ApprovalService(repository, now = { clock }).approve(
            approvalId = approval.approvalId,
            currentArgumentsHash = approval.argumentsHash,
            currentResourceVersion = approval.resourceVersion,
        )

        assertTrue(outcome is ApprovalService.Outcome.Expired)
        assertEquals(ApprovalStatus.EXPIRED, repository.getApproval(approval.approvalId)?.status)
        assertTrue(repository.listSteps(run.runId).isEmpty())
    }

    @Test
    fun restartKeepsTaskAndCardAnchoredToTheOriginalConversation() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "hana127-contract-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        var fileDb: MuseDb? = null
        try {
            val originalDb = Room.databaseBuilder(context, MuseDb::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            fileDb = originalDb
            originalDb.assistantDao().upsert(AssistantEntity(ASSISTANT_ID, "Synthetic assistant"))
            originalDb.sessionDao().insert(
                SessionEntity(
                    id = SESSION_ID,
                    title = "Meeting notes",
                    createdAt = 2_000L,
                    updatedAt = 2_000L,
                    assistantId = ASSISTANT_ID,
                    isAgentSession = true,
                ),
            )
            originalDb.messageDao().upsert(
                MessageEntity(
                    id = REQUEST_ID,
                    sessionId = SESSION_ID,
                    role = "USER",
                    content = "整理这三份本地纪要",
                    createdAt = 2_000L,
                    seq = 1L,
                ),
            )
            val before = repository(originalDb)
            val task = before.createTask(
                botId = ASSISTANT_ID,
                originSessionId = SESSION_ID,
                requestMessageId = REQUEST_ID,
                goal = MEETING_TITLE,
                acceptanceCriteria = "只使用三份本地合成材料",
                resourceScope = NOTES.joinToString(","),
                dedupeKey = "meeting:restart",
            )
            assertTrue(
                before.insertMessageCardIfAbsent(
                    BotMessageCardEntity(
                        cardId = "mission:${task.taskId}",
                        botId = ASSISTANT_ID,
                        originSessionId = SESSION_ID,
                        anchorMessageId = REQUEST_ID,
                        taskId = task.taskId,
                        cardKind = BotCardKind.MISSION,
                        title = MEETING_TITLE,
                    ),
                ),
            )

            originalDb.close()
            fileDb = null
            val reopenedDb = Room.databaseBuilder(context, MuseDb::class.java, databaseName)
                .allowMainThreadQueries()
                .build()
            fileDb = reopenedDb
            val after = repository(reopenedDb)
            val restored = requireNotNull(reopenedDb.botTaskDao().getById(task.taskId))
            val card = requireNotNull(after.getMessageCard("mission:${task.taskId}"))

            assertEquals(ASSISTANT_ID, reopenedDb.sessionDao().getById(SESSION_ID)?.assistantId)
            assertEquals(SESSION_ID, reopenedDb.messageDao().getById(SESSION_ID, REQUEST_ID)?.sessionId)
            assertEquals(ASSISTANT_ID, restored.botId)
            assertEquals(SESSION_ID, restored.originSessionId)
            assertEquals(REQUEST_ID, restored.requestMessageId)
            assertEquals(task.taskId, card.taskId)
            assertEquals(SESSION_ID, card.originSessionId)
            assertEquals(REQUEST_ID, card.anchorMessageId)
        } finally {
            fileDb?.close()
            context.deleteDatabase(databaseName)
        }
    }

    private suspend fun newTask(marker: String): BotTaskEntity = repository.createTask(
        botId = ASSISTANT_ID,
        originSessionId = SESSION_ID,
        requestMessageId = "request-$marker",
        goal = MEETING_TITLE,
        acceptanceCriteria = "只使用三份本地合成纪要",
        resourceScope = NOTES.joinToString(","),
        dedupeKey = "meeting:$marker",
    )

    private suspend fun receivedCount(task: BotTaskEntity): Int =
        db.botEventDao().listHistoryEvents(task.taskId, task.botId, task.originSessionId)
            .count { it.kind == BotEventKind.TASK_STEERING_RECEIVED }

    private fun repository(database: MuseDb): AgentBotRepository = AgentBotRepository(
        taskDao = database.botTaskDao(),
        runDao = database.taskRunDao(),
        stepDao = database.taskStepDao(),
        eventDao = database.botEventDao(),
        approvalDao = database.approvalRequestDao(),
        publicationDao = database.publicationOutboxDao(),
        bindingDao = database.botBindingDao(),
        cardDao = database.botMessageCardDao(),
        database = database,
        now = { clock },
    )

    private companion object {
        const val ASSISTANT_ID = "hana-127-assistant"
        const val SESSION_ID = "hana-127-session"
        const val REQUEST_ID = "hana-127-request"
        const val MEETING_TITLE = "整理会议纪要"
        const val SUPPLEMENT = "补充：只整理行动项，不生成外部通知"
        val NOTES = listOf(
            "materials/kickoff.md",
            "materials/decisions.md",
            "materials/actions.md",
        )
        val PLAN_TEXT = """
            ```bot-goal-plan
            {"schema":1,"title":"整理会议纪要","objective":"合并三份本地会议纪要","scope":"仅处理 materials/kickoff.md、materials/decisions.md、materials/actions.md","steps":["核对三份纪要中的决定与行动项","整理为一份纪要"],"deliverable":"一份 Markdown 纪要","acceptance":["决定和行动项都能追溯到三份材料"],"workspaceMarkdownPath":"meeting-summary.md"}
            ```
        """.trimIndent()
    }
}
