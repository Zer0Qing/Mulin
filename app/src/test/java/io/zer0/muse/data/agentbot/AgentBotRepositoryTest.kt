package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 任务账本仓储的并发与幂等契约。
 *
 * 断言的是"出错时会发生什么"，不是"顺利时能存进去"：
 *  - 迟到事件不得改写终态；
 *  - 重复派发只产生一个任务；
 *  - 审批只结算一次；
 *  - 取消顺序反了会伪造"已完成"。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AgentBotRepositoryTest {

    private lateinit var db: MuseDb
    private lateinit var repo: AgentBotRepository
    private var clock = 1_000L

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        repo = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            cardDao = db.botMessageCardDao(),
            database = db,
            now = { clock },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun foregroundAndDelegatedSkillsStayWithinOriginSession() = runTest {
        val rules = io.zer0.muse.tools.ToolSchemaRules
        val base = io.zer0.muse.tools.ToolSchemaRules.Criteria(configuredSkillIds = setOf("a", "b"))
        db.sessionDao().insert(SessionEntity("source", "Test", 1, 1, skillIdsJson = """["b","c"]"""))
        val scoped = repo.restrictSessionSkills("source", base)
        assertTrue(rules.skillSelected("b", emptySet(), scoped))
        assertFalse(rules.skillSelected("a", emptySet(), scoped))
        assertFalse(rules.skillSelected("c", emptySet(), scoped))
        val missing = repo.restrictSessionSkills("gone", base)
        assertFalse(rules.skillSelected("b", emptySet(), missing))
    }

    private suspend fun newTask(idempotency: String = "") = repo.createTask(
        botId = "bot-1",
        originSessionId = "agent-session-1",
        requestMessageId = "msg-1",
        goal = "把这份文本里的错别字改掉",
        acceptanceCriteria = "只改错字，不改语气",
        resourceScope = "workspace/notes.md",
        dedupeKey = idempotency,
    )

    private suspend fun seedSteeringSource(
        messageId: String = "steer-1",
        sessionId: String = "agent-session-1",
        botId: String = "bot-1",
        role: String = "USER",
        deleted: Boolean = false,
    ) {
        db.assistantDao().upsert(AssistantEntity(id = botId, name = "Fixture"))
        db.botBindingDao().upsert(
            BotBindingEntity(
                botId = botId,
                assistantId = botId,
                canonicalAgentSessionId = sessionId,
                enabled = true,
            ),
        )
        db.sessionDao().insert(SessionEntity(sessionId, "Fixture", 1, 1, assistantId = botId, isAgentSession = true))
        db.messageDao().upsert(
            MessageEntity(
                id = messageId,
                sessionId = sessionId,
                role = role,
                content = "please keep the tone",
                createdAt = 1,
                deletedAt = if (deleted) 2L else null,
            ),
        )
    }

    private fun steeringKey(taskId: String, sourceMessageId: String, revision: Int = 1) =
        "task-steered:bot-1:agent-session-1:$taskId:$revision:$sourceMessageId"

    @Test
    fun `create task emits an accepted event`() = runTest {
        val task = newTask()
        assertEquals(BotTaskStatus.QUEUED, task.status)
        val events = repo.pendingEvents("bot-1")
        assertEquals(1, events.size)
        assertEquals(BotEventKind.TASK_ACCEPTED, events.single().kind)
        assertEquals(task.taskId, events.single().taskId)
    }

    @Test
    fun `steering queues only for the original revision and owner without storing draft text`() = runTest {
        val task = newTask()
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation
        val bus = LiveMissionProgressBus()
        suspend fun enqueue(expected: TaskSteeringTarget, text: String, restoreGeneration: Long = generation): Boolean =
            repo.enqueueTaskSteering(expected, text, restoreGeneration) { bus.enqueueSteer(expected, restoreGeneration, text) }

        assertFalse(enqueue(target.copy(botId = "another-bot"), "Wrong assistant"))
        assertFalse(enqueue(target.copy(sessionId = "another-chat"), "Wrong conversation"))
        assertFalse(enqueue(target, "Old database", generation - 1))
        assertTrue(enqueue(target, "Review only"))

        val revised = requireNotNull(repo.bumpRevision(task.taskId))
        assertFalse(enqueue(target, "Late transcript"))
        val pending = requireNotNull(bus.currentSteering(target, generation)).instructions.single()
        assertNull(repo.withTaskSteeringTarget(target, generation) { bus.updateSteer(target, generation, pending, "Late edit") })
        assertNull(repo.withTaskSteeringTarget(target, generation) { bus.drainSteer(target, generation) })
        db.botTaskDao().upsert(revised.copy(status = BotTaskStatus.CANCEL_REQUESTED))
        assertFalse(enqueue(TaskSteeringTarget.from(revised), "Cancellation underway"))
        db.botTaskDao().upsert(revised.copy(status = BotTaskStatus.SUCCEEDED))
        assertFalse(enqueue(TaskSteeringTarget.from(revised), "Already completed"))
        db.botTaskDao().upsert(revised.copy(status = BotTaskStatus.REVIEWING))
        assertFalse(enqueue(TaskSteeringTarget.from(revised), "Already reviewing"))
        val history = db.botEventDao().listHistoryEvents(task.taskId, task.botId, task.originSessionId)
        assertTrue(history.none { it.kind == BotEventKind.TASK_STEERED || it.kind == BotEventKind.TASK_STEERING_RECEIVED })
    }

    @Test
    fun `trusted steering source persists one reference event and queues once`() = runTest {
        val task = newTask()
        seedSteeringSource()
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation
        val bus = LiveMissionProgressBus()

        val accepted = repo.enqueueTaskSteering(
            target, "keep the original tone", generation,
            sourceMessageId = "steer-1",
        ) { runId -> bus.enqueueSteer(target, generation, "keep the original tone", runId) }

        assertTrue(accepted)
        val event = requireNotNull(db.botEventDao().findByDedupeKey(steeringKey(task.taskId, "steer-1")))
        assertEquals(BotEventKind.TASK_STEERED, event.kind)
        assertEquals(task.taskId, event.taskId)
        assertEquals("steer-1", event.payloadRef)
        assertFalse("正文不得进入事件载荷", event.payloadRef.contains("tone"))
        assertEquals(1, requireNotNull(bus.currentSteering(target, generation)).instructions.size)
        assertNull(db.botEventDao().latestOfKind(task.taskId, "", BotEventKind.TASK_STEERING_RECEIVED))
    }

    @Test
    fun `repeating the same steering message does not queue or persist twice`() = runTest {
        val task = newTask()
        seedSteeringSource()
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation
        val bus = LiveMissionProgressBus()
        suspend fun submit() = repo.enqueueTaskSteering(
            target, "keep the original tone", generation,
            sourceMessageId = "steer-1",
        ) { runId -> bus.enqueueSteer(target, generation, "keep the original tone", runId) }

        assertTrue(submit())
        assertFalse("同一来源重复提交没有产生新的排队事实", submit())

        val events = db.botEventDao().getAll().filter { it.kind == BotEventKind.TASK_STEERED }
        assertEquals(1, events.size)
        assertEquals(1, requireNotNull(bus.currentSteering(target, generation)).instructions.size)
    }

    @Test
    fun `concurrent steering of one source leaves a single event and queue item`() = runTest {
        val task = newTask()
        seedSteeringSource()
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation
        val bus = LiveMissionProgressBus()

        val results = coroutineScope {
            (1..2).map {
                async {
                    repo.enqueueTaskSteering(
                        target, "keep the original tone", generation,
                        sourceMessageId = "steer-1",
                    ) { runId -> bus.enqueueSteer(target, generation, "keep the original tone", runId) }
                }
            }.awaitAll()
        }

        assertEquals(1, results.count { it })
        assertEquals(1, db.botEventDao().getAll().count { it.kind == BotEventKind.TASK_STEERED })
        assertEquals(1, requireNotNull(bus.currentSteering(target, generation)).instructions.size)
    }

    @Test
    fun `unverifiable steering source is rejected without an event`() = runTest {
        val task = newTask()
        seedSteeringSource()
        seedSteeringSource(messageId = "answer-1", role = "ASSISTANT")
        seedSteeringSource(messageId = "deleted-1", deleted = true)
        seedSteeringSource(messageId = "elsewhere-1", sessionId = "another-session")
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation
        val bus = LiveMissionProgressBus()
        suspend fun submit(source: String?, permission: String? = null): Boolean = repo.enqueueTaskSteering(
            target, "keep the original tone", generation,
            sourceMessageId = source,
            permissionScopeId = permission,
        ) { runId -> bus.enqueueSteer(target, generation, "keep the original tone", runId) }

        assertFalse("助手回复不是用户补充来源", submit("answer-1"))
        assertFalse("已删除消息不能再入队", submit("deleted-1"))
        assertFalse("别的会话里的消息不属于该任务", submit("elsewhere-1"))
        assertFalse("不存在的来源不能入队", submit("missing-1"))
        assertFalse("声明权限与任务不一致时拒绝", submit("steer-1", "another-permission"))
        assertNull(db.botEventDao().findByDedupeKey(steeringKey(task.taskId, "answer-1")))
        assertNull(db.botEventDao().findByDedupeKey(steeringKey(task.taskId, "deleted-1")))
        assertNull(db.botEventDao().findByDedupeKey(steeringKey(task.taskId, "elsewhere-1")))
        assertNull(db.botEventDao().findByDedupeKey(steeringKey(task.taskId, "steer-1")))
        assertNull(bus.currentSteering(target, generation))

        assertTrue("权限范围与任务一致时仍可入队", submit("steer-1", ""))
        assertNotNull(db.botEventDao().findByDedupeKey(steeringKey(task.taskId, "steer-1")))
        assertEquals(1, requireNotNull(bus.currentSteering(target, generation)).instructions.size)
    }

    @Test
    fun `terminal task rejects a trusted steering source`() = runTest {
        val task = newTask()
        seedSteeringSource()
        db.botTaskDao().upsert(task.copy(status = BotTaskStatus.SUCCEEDED))
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation
        val bus = LiveMissionProgressBus()

        assertFalse(
            repo.enqueueTaskSteering(
                target, "too late", generation,
                sourceMessageId = "steer-1",
            ) { runId -> bus.enqueueSteer(target, generation, "too late", runId) },
        )
        assertNull(db.botEventDao().findByDedupeKey(steeringKey(task.taskId, "steer-1")))
        assertNull(bus.currentSteering(target, generation))
    }

    @Test
    fun `failed queue handoff rolls back the steering event`() = runTest {
        val task = newTask()
        seedSteeringSource()
        val target = TaskSteeringTarget.from(task)

        assertFalse(
            repo.enqueueTaskSteering(
                target, "keep the original tone", ProcessWriteGate.generation,
                sourceMessageId = "steer-1",
            ) { false },
        )
        assertNull(db.botEventDao().findByDedupeKey(steeringKey(task.taskId, "steer-1")))
    }

    @Test
    fun `legacy steering without a source still queues in memory only`() = runTest {
        val task = newTask()
        seedSteeringSource()
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation
        val bus = LiveMissionProgressBus()

        assertTrue(
            repo.enqueueTaskSteering(target, "legacy note", generation) { runId ->
                bus.enqueueSteer(target, generation, "legacy note", runId)
            },
        )
        assertEquals(1, requireNotNull(bus.currentSteering(target, generation)).instructions.size)
        assertTrue(db.botEventDao().getAll().none { it.kind == BotEventKind.TASK_STEERED })
    }

    @Test
    fun `voice draft observation detects replacement and terminal task states`() = runTest {
        val task = newTask()
        val original = TaskSteeringTarget.from(task)
        val observed = repo.observeTask(task.taskId)
        assertTrue(original.accepts(requireNotNull(observed.first())))

        val revised = requireNotNull(repo.bumpRevision(task.taskId))
        assertFalse(original.accepts(requireNotNull(observed.first())))

        db.botTaskDao().upsert(revised.copy(status = BotTaskStatus.SUCCEEDED))
        assertFalse(TaskSteeringTarget.from(revised).accepts(requireNotNull(observed.first())))
    }

    @Test
    fun `confirmation card resolution is scoped and consumed once`() = runTest {
        val card = BotMessageCardEntity(
            cardId = "confirm-card",
            botId = "bot-1",
            originSessionId = "session-1",
        )
        assertTrue(repo.insertMessageCardIfAbsent(card))
        assertFalse(repo.insertMessageCardIfAbsent(card))

        assertFalse(repo.resolveActiveMessageCard("confirm-card", "bot-2", "session-1", "approve"))
        assertFalse(repo.resolveActiveMessageCard("confirm-card", "bot-1", "session-2", "approve"))
        assertTrue(repo.resolveActiveMessageCard("confirm-card", "bot-1", "session-1", "approve"))
        assertFalse(repo.resolveActiveMessageCard("confirm-card", "bot-1", "session-1", "approve"))
        assertFalse(repo.insertMessageCardIfAbsent(card))
        assertEquals(BotCardStatus.RESOLVED, repo.getMessageCard("confirm-card")?.status)
    }

    @Test
    fun `confirmation card can be dismissed with scope CAS`() = runTest {
        repo.insertMessageCardIfAbsent(
            BotMessageCardEntity(
                cardId = "dismiss-card",
                botId = "bot-1",
                originSessionId = "session-1",
            ),
        )
        assertFalse(repo.dismissActiveMessageCard("dismiss-card", "bot-2", "session-1"))
        assertTrue(repo.dismissActiveMessageCard("dismiss-card", "bot-1", "session-1"))
        assertFalse(repo.dismissActiveMessageCard("dismiss-card", "bot-1", "session-1"))
        assertEquals(BotCardStatus.DISMISSED, repo.getMessageCard("dismiss-card")?.status)
    }

    @Test
    fun `same idempotency key does not create a second task`() = runTest {
        val a = newTask("input:msg-1")
        val b = newTask("input:msg-1")
        assertEquals("同一次输入只能有一个任务", a.taskId, b.taskId)
        assertEquals(1, repo.listTasks("bot-1").size)
    }

    @Test
    fun `claim and run record commit together and only one claimant wins`() = runTest {
        val task = newTask()
        val claims = kotlinx.coroutines.coroutineScope {
            listOf(
                async { repo.claimAndOpenRun(task.taskId) },
                async { repo.claimAndOpenRun(task.taskId) },
            ).map { it.await() }
        }

        assertEquals(1, claims.count { it != null })
        assertEquals(BotTaskStatus.RUNNING, repo.getTask(task.taskId)?.status)
        assertEquals(1, repo.listRuns(task.taskId).size)
        assertEquals(TaskRunStatus.RUNNING, repo.listRuns(task.taskId).single().status)
    }

    @Test
    fun `run insert failure rolls the task status claim back`() = runTest {
        val task = newTask()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_task_run_insert BEFORE INSERT ON bot_task_runs " +
                "BEGIN SELECT RAISE(ABORT, 'injected run insert failure'); END",
        )

        val failure = runCatching { repo.claimAndOpenRun(task.taskId) }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(BotTaskStatus.QUEUED, repo.getTask(task.taskId)?.status)
        assertTrue(repo.listRuns(task.taskId).isEmpty())
    }

    @Test
    fun `similar but distinct input still creates a new task`() = runTest {
        val a = newTask("input:msg-1")
        val b = newTask("input:msg-2")
        assertTrue("用户再提一次同样的事仍然是一个新任务", a.taskId != b.taskId)
        assertEquals(2, repo.listTasks("bot-1").size)
    }

    @Test
    fun `late failure event cannot overwrite a succeeded task`() = runTest {
        val task = newTask()
        repo.transition(task.taskId, BotTaskStatusMachine.Event.START)
        repo.transition(task.taskId, BotTaskStatusMachine.Event.EXECUTE_DONE)
        repo.transition(task.taskId, BotTaskStatusMachine.Event.REVIEW_ACCEPT)

        val late = repo.transition(task.taskId, BotTaskStatusMachine.Event.MARK_UNKNOWN)
        assertNull("终态必须拒绝迟到事件", late)
        assertEquals(BotTaskStatus.SUCCEEDED, repo.getTask(task.taskId)!!.status)
    }

    @Test
    fun `bumping revision keeps the old run stale`() = runTest {
        val task = newTask()
        val run = repo.openRun(task.taskId)!!
        assertEquals(1, run.taskRevision)

        val bumped = repo.bumpRevision(task.taskId)!!
        assertEquals(2, bumped.revision)
        assertEquals(
            "旧 run 的 taskRevision 不变，审核据此判 stale",
            1,
            repo.listRuns(task.taskId).single().taskRevision,
        )
    }

    @Test
    fun `approval request atomically records the step and pauses its task`() = runTest {
        val task = newTask()
        val run = repo.openRun(task.taskId)!!
        repo.transition(task.taskId, BotTaskStatusMachine.Event.START)
        val step = repo.recordStep(
            runId = run.runId,
            stepIndex = 0,
            toolName = "workspace_write",
            argumentsHash = "hash-1",
            baseHash = "",
            approvalId = "",
            sideEffect = StepSideEffect.RETRY_SAFE,
        )

        val approval = repo.requestApproval(
            taskId = task.taskId,
            runId = run.runId,
            taskRevision = run.taskRevision,
            stepId = step.stepId,
            toolCallId = "call-1",
            toolName = "workspace_write",
            arguments = "{\"path\":\"notes.md\"}",
            argumentsHash = "hash-1",
            baseHash = "base-1",
            sideEffect = StepSideEffect.RETRY_SAFE,
            risk = "NORMAL",
        )

        assertNotNull(approval)
        assertEquals(BotTaskStatus.WAITING_APPROVAL, repo.getTask(task.taskId)?.status)
        val recordedStep = repo.listSteps(run.runId).single()
        assertEquals(approval!!.approvalId, recordedStep.approvalId)
        assertEquals("hash-1", recordedStep.argumentsHash)
        assertEquals(approval.approvalId, repo.getApproval(approval.approvalId)?.approvalId)
        assertTrue(repo.pendingEvents("bot-1").any { it.kind == BotEventKind.APPROVAL_REQUIRED })
    }

    @Test
    fun `stale run cannot create a pending approval`() = runTest {
        val task = newTask()
        val run = repo.openRun(task.taskId)!!
        repo.transition(task.taskId, BotTaskStatusMachine.Event.START)
        val step = repo.recordStep(
            runId = run.runId,
            stepIndex = 0,
            toolName = "workspace_write",
            argumentsHash = "hash-1",
            baseHash = "",
            approvalId = "",
            sideEffect = StepSideEffect.RETRY_SAFE,
        )
        repo.bumpRevision(task.taskId)

        val approval = repo.requestApproval(
            taskId = task.taskId,
            runId = run.runId,
            taskRevision = run.taskRevision,
            stepId = step.stepId,
            toolCallId = "call-1",
            toolName = "workspace_write",
            arguments = "{}",
            argumentsHash = "hash-1",
            baseHash = "base-1",
            sideEffect = StepSideEffect.RETRY_SAFE,
            risk = "NORMAL",
        )

        assertNull(approval)
        assertEquals(BotTaskStatus.RUNNING, repo.getTask(task.taskId)?.status)
        assertEquals("原步骤保持未授权状态", "", repo.listSteps(run.runId).single().approvalId)
        assertTrue(repo.pendingApprovals().isEmpty())
        assertTrue(repo.pendingEvents("bot-1").none { it.kind == BotEventKind.APPROVAL_REQUIRED })
    }

    @Test
    fun `task dispatch rejects a stale input and preserves scope on current input`() = runTest {
        val first = repo.appendEvent(
            botId = "bot-1",
            originSessionId = "agent-session-1",
            taskId = "",
            runId = "",
            kind = BotEventKind.USER_INPUT_RECEIVED,
            dedupeKey = "input:first",
        )
        val firstIdentity = AgentTurnIdentity("bot-1", "agent-session-1", "message-first", first.sequence)
        val latest = repo.appendEvent(
            botId = "bot-1",
            originSessionId = "agent-session-1",
            taskId = "",
            runId = "",
            kind = BotEventKind.USER_INPUT_RECEIVED,
            dedupeKey = "input:latest",
        )

        assertNull(
            repo.createTaskForInput(
                identity = firstIdentity,
                goal = "旧目标",
                acceptanceCriteria = "旧条件",
                resourceScope = "old.md",
                dedupeKey = "task-dispatch:message-first",
            ),
        )
        val current = repo.createTaskForInput(
            TaskCreationInput(
                identity = AgentTurnIdentity("bot-1", "agent-session-1", "message-latest", latest.sequence),
                goal = "新目标",
                acceptanceCriteria = "新条件",
                resourceScope = "new.md",
                permissionScopeId = "permission-a",
            ),
        )

        assertNotNull(current)
        assertEquals("message-latest", current!!.requestMessageId)
        assertEquals("new.md", current.resourceScope)
        assertEquals("新条件", current.acceptanceCriteria)
        assertEquals("permission-a", current.permissionScopeId)
    }

    @Test
    fun `approved tool grant is consumed once only for the exact resumed step`() = runTest {
        val task = newTask()
        repo.transition(task.taskId, BotTaskStatusMachine.Event.START)
        val firstRun = repo.openRun(task.taskId)!!
        repo.attachRunThread(firstRun.runId, "thread-task-a")
        val firstStep = repo.recordStep(
            runId = firstRun.runId,
            stepIndex = 0,
            toolName = "workspace_write",
            argumentsHash = "hash-write",
            baseHash = "base-v1",
            approvalId = "",
            sideEffect = StepSideEffect.NO_BLIND_REPLAY,
        )
        val approval = repo.createApproval(
            botId = task.botId,
            originSessionId = task.originSessionId,
            taskId = task.taskId,
            runId = firstRun.runId,
            stepId = firstStep.stepId,
            taskRevision = firstRun.taskRevision,
            toolCallId = "call-write",
            toolName = "workspace_write",
            argumentsRef = "args",
            argumentsHash = "hash-write",
            resourceVersion = "base-v1",
            risk = "HIGH",
        )
        repo.transition(task.taskId, BotTaskStatusMachine.Event.WAIT_APPROVAL)
        repo.closeRun(firstRun.runId, TaskRunStatus.WAITING_APPROVAL)
        repo.settleApproval(approval.approvalId, ApprovalStatus.APPROVED, "user")
        repo.transition(task.taskId, BotTaskStatusMachine.Event.RESUME_FROM_APPROVAL)
        repo.transition(task.taskId, BotTaskStatusMachine.Event.USER_CONFIRMED_CONTINUE)
        repo.transition(task.taskId, BotTaskStatusMachine.Event.START)
        val resumedRun = repo.openRun(task.taskId)!!
        val resumedStep = repo.recordStep(
            runId = resumedRun.runId,
            stepIndex = 0,
            toolName = "workspace_write",
            argumentsHash = "hash-write",
            baseHash = "base-v1",
            approvalId = "",
            sideEffect = StepSideEffect.NO_BLIND_REPLAY,
        )

        assertEquals("续跑必须沿用原 Agent 线程", "thread-task-a", resumedRun.threadId)
        assertNull(
            repo.consumeApprovedApproval(
                taskId = task.taskId,
                runId = resumedRun.runId,
                taskRevision = resumedRun.taskRevision,
                stepId = resumedStep.stepId,
                toolName = "workspace_write",
                argumentsHash = "changed-hash",
                resourceVersion = "base-v1",
                sideEffect = StepSideEffect.NO_BLIND_REPLAY,
            ),
        )
        val consumed = repo.consumeApprovedApproval(
            taskId = task.taskId,
            runId = resumedRun.runId,
            taskRevision = resumedRun.taskRevision,
            stepId = resumedStep.stepId,
            toolName = "workspace_write",
            argumentsHash = "hash-write",
            resourceVersion = "base-v1",
            sideEffect = StepSideEffect.NO_BLIND_REPLAY,
        )

        assertEquals(approval.approvalId, consumed?.approvalId)
        assertEquals("consumed_for_resume", repo.getApproval(approval.approvalId)?.decisionReason)
        assertEquals(approval.approvalId, repo.listSteps(resumedRun.runId).single().approvalId)
        assertNull(
            "一次性批准不能重复授权",
            repo.consumeApprovedApproval(
                taskId = task.taskId,
                runId = resumedRun.runId,
                taskRevision = resumedRun.taskRevision,
                stepId = resumedStep.stepId,
                toolName = "workspace_write",
                argumentsHash = "hash-write",
                resourceVersion = "base-v1",
                sideEffect = StepSideEffect.NO_BLIND_REPLAY,
            ),
        )
    }

    @Test
    fun `approval settles once and second click is a no-op`() = runTest {
        val task = newTask()
        val run = repo.openRun(task.taskId)!!
        val approval = repo.createApproval(
            botId = "bot-1",
            originSessionId = "agent-session-1",
            taskId = task.taskId,
            runId = run.runId,
            stepId = "step-1",
            taskRevision = 1,
            toolCallId = "call-1",
            toolName = "workspace_write",
            argumentsRef = "artifact://args",
            argumentsHash = "hash-1",
            resourceVersion = "v1",
            risk = "NORMAL",
        )

        assertTrue(repo.settleApproval(approval.approvalId, ApprovalStatus.APPROVED, "user"))
        assertFalse(
            "第二次点击不能再结算一次",
            repo.settleApproval(approval.approvalId, ApprovalStatus.DENIED, "user"),
        )
        assertEquals(
            ApprovalStatus.APPROVED,
            repo.getApproval(approval.approvalId)!!.status,
        )
    }

    @Test
    fun `expired approval is not a denial`() = runTest {
        val task = newTask()
        val run = repo.openRun(task.taskId)!!
        repo.createApproval(
            botId = "bot-1",
            originSessionId = "agent-session-1",
            taskId = task.taskId,
            runId = run.runId,
            stepId = "step-1",
            taskRevision = 1,
            toolCallId = "call-1",
            toolName = "workspace_write",
            argumentsRef = "artifact://args",
            argumentsHash = "hash-1",
            resourceVersion = "v1",
            risk = "NORMAL",
            ttlMs = 100L,
        )

        clock = 10_000L
        assertEquals(1, repo.expireApprovals())
        val expired = repo.pendingApprovals()
        assertTrue("过期的审批不该还挂在待办里", expired.isEmpty())
        val all = repo.getApproval(db.approvalRequestDao().getAll().single().approvalId)!!
        assertEquals(ApprovalStatus.EXPIRED, all.status)
        assertEquals("system-expired", all.decisionActor)
    }

    @Test
    fun `publication supersede never rolls back a committed item`() = runTest {
        val publicationId = repo.enqueuePublication(
            botId = "bot-1",
            originSessionId = "agent-session-1",
            causeEventIds = "e1",
            requestRevision = 1L,
            taskRevision = 1,
            items = listOf(
                PublicationKind.TEXT to "first",
                PublicationKind.TEXT to "second",
            ),
        )

        assertTrue(repo.commitPublication("$publicationId:0", "m-0"))
        assertEquals(1, repo.supersedePublication(publicationId))

        val items = db.publicationOutboxDao().listByPublication(publicationId).associateBy { it.itemIndex }
        assertEquals(
            "已发出的条目不许回滚",
            PublicationStatus.COMMITTED,
            items[0]!!.status,
        )
        assertEquals(PublicationStatus.SUPERSEDED, items[1]!!.status)
    }

    @Test
    fun `unknown publication kind is rejected instead of silently stored`() = runTest {
        var threw = false
        try {
            repo.enqueuePublication(
                botId = "bot-1",
                originSessionId = "agent-session-1",
                causeEventIds = "",
                requestRevision = 0L,
                taskRevision = 1,
                items = listOf("MODEL_RAW_TEXT" to "should not pass"),
            )
        } catch (e: IllegalArgumentException) {
            assertNotNull(e.message)
            threw = true
        }
        assertTrue("模型正文不得进入公共发布通道", threw)
    }

    @Test
    fun `unknown event kind is rejected`() = runTest {
        var threw = false
        try {
            repo.appendEvent(
                botId = "bot-1",
                originSessionId = "s1",
                taskId = "t1",
                runId = "",
                kind = "SomethingElse",
                dedupeKey = "x",
            )
        } catch (e: IllegalArgumentException) {
            assertNotNull(e.message)
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `duplicate event returns the existing row`() = runTest {
        val a = repo.appendEvent("bot-1", "s1", "t1", "", BotEventKind.TASK_PROGRESSED, "k1")
        val b = repo.appendEvent("bot-1", "s1", "t1", "", BotEventKind.TASK_PROGRESSED, "k1")
        assertEquals(a.eventId, b.eventId)
        assertEquals(1, db.botEventDao().getAll().size)
    }

    @Test
    fun `consuming twice only advances once`() = runTest {
        val e = repo.appendEvent("bot-1", "s1", "t1", "", BotEventKind.TASK_PROGRESSED, "k1")
        assertTrue(repo.markConsumed(e.eventId))
        assertFalse(repo.markConsumed(e.eventId))
        assertNotNull("消费后不删行，否则无法对账", db.botEventDao().getById(e.eventId))
    }

    @Test
    fun `execution scope rejects missing origin session`() {
        val scope = ExecutionScope(
            botId = "bot-1",
            assistantId = "default",
            originAgentSessionId = "",
            taskId = "t1",
            runId = "r1",
        )
        val invalid = scope.validate()
        assertNotNull("缺 originAgentSessionId 必须拒绝执行", invalid)
        assertTrue(invalid!!.contains("originAgentSessionId"))
    }

    @Test
    fun `execution scope accepts a complete identity`() {
        val scope = ExecutionScope(
            botId = "bot-1",
            assistantId = "default",
            originAgentSessionId = "agent-session-1",
            taskId = "t1",
            runId = "r1",
        )
        assertNull(scope.validate())
    }

    @Test
    fun `stale lease is visible after restart`() = runTest {
        val task = newTask()
        val run = repo.openRun(task.taskId)!!
        clock = run.leaseUntil + 1
        assertEquals(listOf(run.runId), repo.staleRuns().map { it.runId })
    }

    @Test
    fun `renewing with a stale fence token is refused`() = runTest {
        val task = newTask()
        val run = repo.openRun(task.taskId)!!
        assertTrue(repo.renewLease(run.runId, run.fenceToken))
        assertFalse(
            "旧 worker 拿着过期令牌不能续租",
            repo.renewLease(run.runId, run.fenceToken),
        )
    }
}
