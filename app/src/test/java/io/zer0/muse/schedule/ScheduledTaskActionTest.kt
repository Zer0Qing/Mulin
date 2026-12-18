package io.zer0.muse.schedule

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.AutomationConfig.Action
import io.zer0.muse.data.schedule.ScheduleRunStage
import io.zer0.muse.data.schedule.ScheduledTaskAction
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.decodeActionForExecution
import io.zer0.muse.data.schedule.scheduleErrorDetail
import io.zer0.muse.data.schedule.scheduleStage
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.ScheduledTaskToolsImpl
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScheduledTaskActionTest {
    @Test
    fun createReplayKeepsOneTaskAndItsOriginalSettingsEvenAfterDeletion() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val args = mapOf("name" to "Fixture", "prompt" to "Write a note")
            val origin = ToolExecutionContext(
                scope = "main",
                spaceId = "default",
                sessionId = "session",
                requestUserMessageId = "message",
                messageId = "reply",
                toolCallId = "first",
            )
            val tool = ScheduledTaskToolsImpl(context, database = { db })
            val starts = listOf(
                async { tool.execScheduledTaskCreate(args, origin) },
                async { tool.execScheduledTaskCreate(args, origin.copy(toolCallId = "concurrent")) },
            ).awaitAll()
            assertTrue(starts.none { it.isError })
            assertEquals(1, starts.count { it.details["replayed"] == true })
            val dao = db.scheduledTaskDao()
            val id = dao.getAll().single().id
            assertEquals(setOf(id), starts.map { it.details["taskId"] }.toSet())
            assertEquals(1, dao.setEnabled(id, false))

            val replay = (1..7).map { attempt ->
                async {
                    ScheduledTaskToolsImpl(context, database = { db }).execScheduledTaskCreate(
                        args + ("interval" to "daily"),
                        origin.copy(messageId = "regenerated-$attempt", toolCallId = "next-$attempt"),
                    )
                }
            }.awaitAll()
            assertTrue(replay.all { !it.isError && it.details["taskId"] == id && it.details["replayed"] == true })
            assertEquals(false, dao.getAll().single().enabled)
            assertTrue(dao.deleteWithHistory(id))
            val lateReplay = tool.execScheduledTaskCreate(args, origin.copy(toolCallId = "late"))
            assertEquals(id, lateReplay.details["taskId"])
            assertEquals(true, lateReplay.details["replayed"])
            assertTrue(dao.getAll().isEmpty())

            val newRequest = tool.execScheduledTaskCreate(args, origin.copy(requestUserMessageId = "new-message"))
            assertNotEquals(id, newRequest.details["taskId"])
            assertEquals(newRequest.details["taskId"], dao.getAll().single().id)
        } finally {
            db.close()
        }
    }

    @Test
    fun createKeepsDifferentSchedulesAssistantsAndRequestsIndependent() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        val previousZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val tool = ScheduledTaskToolsImpl(context, database = { db })
            val args = mapOf("name" to "Fixture", "prompt" to "Write a note", "interval" to "cron", "cron_expr" to "0 9 * * *")
            val origin = ToolExecutionContext(
                scope = "main",
                spaceId = "default",
                sessionId = "session",
                requestUserMessageId = "message",
            )
            val first = tool.execScheduledTaskCreate(args, origin)
            val sameCron = tool.execScheduledTaskCreate(args + ("cron_expr" to "0  9  * * *"), origin)
            assertEquals(first.details["taskId"], sameCron.details["taskId"])
            val distinct = mutableListOf(
                first,
                tool.execScheduledTaskCreate(args + ("cron_expr" to "0 10 * * *"), origin),
                tool.execScheduledTaskCreate(args + ("assistant_id" to "other"), origin),
                tool.execScheduledTaskCreate(args, origin.copy(assistantId = "another-caller")),
                tool.execScheduledTaskCreate(args, origin.copy(sessionId = "different-session")),
                tool.execScheduledTaskCreate(args),
                tool.execScheduledTaskCreate(args),
            )
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Singapore"))
            distinct += tool.execScheduledTaskCreate(args, origin)
            assertTrue(distinct.all { !it.isError })
            val ids = distinct.map { it.details["taskId"] }.toSet()
            assertEquals(distinct.size, ids.size)
            assertEquals(ids, db.scheduledTaskDao().getAll().map { it.id }.toSet())
        } finally {
            TimeZone.setDefault(previousZone)
            db.close()
        }
    }

    @Test
    fun actionEditsKeepUnspecifiedValuesAndLegacyRowsUseTheirOriginalText() {
        val body = "One line\nA \"quoted\" line"
        val note = task("note", mapOf("action_type" to Action.CREATE_QUICK_NOTE, "note_content" to body, "note_tags" to "day, memo"))
        val changed = ScheduledTaskToolsImpl.resolveAction(mapOf("note_title" to "Updated"), "Renamed task", "Prompt", note)
        assertEquals(
            ScheduledTaskAction.QuickNote("Updated", body, listOf("day", "memo")),
            note.copy(actionConfigJson = changed.json).decodeActionForExecution(),
        )
        assertEquals(
            ScheduledTaskAction.QuickNote(note.name, note.prompt, emptyList()),
            note.copy(actionConfigJson = "").decodeActionForExecution(),
        )
        assertEquals(
            ScheduledTaskAction.Notification(note.name, note.prompt),
            note.copy(actionType = Action.NOTIFY, actionConfigJson = "").decodeActionForExecution(),
        )
        assertTrue(
            runCatching {
                task("invalid", mapOf("action_type" to Action.CALL_TOOL, "tool_id" to "calculator", "tool_params" to "[]"))
            }.isFailure,
        )
        assertTrue(runCatching { note.copy(actionType = "unknown").decodeActionForExecution() }.isFailure)
    }

    @Test
    fun noteAndExecutionRollbackTogetherAndRetryWritesOneNote() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
        try {
            val note = task("note", mapOf("action_type" to Action.CREATE_QUICK_NOTE, "note_content" to "line 1\nline 2"))
            val dao = db.scheduledTaskDao()
            dao.upsert(note)
            val runner = runner(context, db, backgroundScope)
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_schedule_history BEFORE INSERT ON scheduled_task_executions " +
                    "BEGIN SELECT RAISE(ABORT, 'test write failure'); END",
            )

            assertNull(runner.executeTask(note))
            assertTrue(db.quickNoteDao().getAll().isEmpty())
            assertTrue(db.scheduledTaskExecutionDao().queryByTaskId(note.id).isEmpty())

            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_schedule_history")
            dao.recoverStuckClaim(Long.MAX_VALUE, staleBefore = Long.MAX_VALUE, now = 1)
            assertEquals("success", runner.executeTask(note)?.status)
            assertEquals("line 1\nline 2", db.quickNoteDao().getAll().single().content)
            assertEquals(1, db.scheduledTaskExecutionDao().queryByTaskId(note.id).size)
        } finally {
            db.close()
        }
    }

    @Test
    fun runningEarlyKeepsTheFutureOneTimeScheduleAndStoresTheManualResult() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val planned = System.currentTimeMillis() + 3_600_000L
            val note = task("early-note", mapOf("action_type" to Action.CREATE_QUICK_NOTE)).copy(nextRunAt = planned)
            val dao = db.scheduledTaskDao()
            dao.upsert(note)
            val runner = runner(context, db, backgroundScope)

            val run = runner.runNow(note)
            val waitingScreen = launch(start = CoroutineStart.UNDISPATCHED) { run.await() }
            waitingScreen.cancelAndJoin()
            assertEquals("success", run.await()?.status)
            assertEquals(1, db.quickNoteDao().getAll().size)
            assertEquals(1, db.scheduledTaskExecutionDao().queryByTaskId(note.id).size)
            assertEquals(planned, dao.getById(note.id)?.nextRunAt)
            assertEquals(true, dao.getById(note.id)?.enabled)

            val broken = note.copy(id = "broken-note", actionConfigJson = "{}")
            dao.upsert(broken)
            assertEquals("failed", runner.runNow(broken).await()?.status)
            assertEquals(planned, dao.getById(broken.id)?.nextRunAt)
            assertEquals(0, dao.getById(broken.id)?.retryCount)
        } finally {
            db.close()
        }
    }

    @Test
    fun toolActionsKeepNestedArgumentsAndRecordFailuresOrDeniedCalls() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        val name = "scheduled_local_payload"
        val policies = mockk<ToolConfigStore>()
        var policy: ToolApprovalPolicy? = null
        coEvery { policies.getConfiguredPolicy(name) } answers { policy }
        var calls = 0
        try {
            val registry = ToolRegistry(context)
            val definition = ToolRegistry.ToolDef(
                name,
                "Read a local test value",
                mapOf("payload" to "object"),
                required = setOf("payload"),
                parameterTypes = mapOf("payload" to "object"),
                riskLevel = ToolRiskLevel.SAFE,
            )
            registry.registerJson(definition) { args ->
                calls++
                check(args["payload"] is JsonObject)
                "read ok"
            }
            val runner = runner(context, db, this, registry, policies)
            val first =
                task("first", mapOf("action_type" to Action.CALL_TOOL, "tool_id" to name, "tool_params" to """{"payload":{"count":2}}"""))
            db.scheduledTaskDao().upsert(first)
            val firstReceipt = runner.executeTask(first)
            assertEquals(firstReceipt?.errorMessage.orEmpty(), "read ok", firstReceipt?.replySummary)

            val failing = first.copy(id = "failing")
            registry.registerOutcome(definition.copy(parameterTypes = emptyMap())) { ToolOutcome.error("test error") }
            db.scheduledTaskDao().upsert(failing)
            assertEquals("failed", runner.executeTask(failing)?.status)
            val failure = db.scheduledTaskExecutionDao().queryByTaskId(failing.id).single()
            assertEquals(ScheduleRunStage.TOOL, failure.scheduleStage)
            assertEquals("test error", failure.scheduleErrorDetail)
            assertEquals(ScheduleRunStage.TOOL.encode("test error"), failure.errorMessage)
            val legacyFailure = failure.copy(errorMessage = "test error")
            assertNull(legacyFailure.scheduleStage)
            assertEquals("test error", legacyFailure.scheduleErrorDetail)

            registry.registerJson(definition) {
                calls++
                "unexpected tool execution"
            }
            policy = ToolApprovalPolicy.ALWAYS_DENY
            val denied = first.copy(id = "denied")
            db.scheduledTaskDao().upsert(denied)
            assertEquals(ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED, runner.executeTask(denied)?.status)
            assertEquals(ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED, db.scheduledTaskExecutionDao().queryByTaskId(denied.id).single().status)
            assertEquals(1, calls)

            policy = null
            val interrupted = first.copy(id = "interrupted")
            registry.registerJson(definition) { throw java.io.IOException("synthetic interruption after dispatch") }
            db.scheduledTaskDao().upsert(interrupted)
            assertEquals(ScheduledTaskRunner.STATUS_UNKNOWN, runner.executeTask(interrupted)?.status)
            assertEquals(0L, db.scheduledTaskDao().getById(interrupted.id)?.nextRunAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun pausedDownstreamTaskIsNotClaimedByAChain() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val dao = db.scheduledTaskDao()
            val parent = task("parent", mapOf("action_type" to Action.CREATE_QUICK_NOTE))
                .copy(nextTaskIdsJson = """["child"]""")
            val child = task("child", mapOf("action_type" to Action.CREATE_QUICK_NOTE))
                .copy(enabled = false, nextRunAt = 42L)
            dao.upsert(parent)
            dao.upsert(child)

            assertEquals("success", runner(context, db, backgroundScope).executeTask(parent)?.status)
            assertEquals(1, db.quickNoteDao().getAll().size)
            assertTrue(db.scheduledTaskExecutionDao().queryByTaskId(child.id).isEmpty())
            assertEquals(child, dao.getById(child.id))
        } finally {
            db.close()
        }
    }

    @Test
    fun toolDispatchedBeforeFailedCommitIsNotReplayedByRecovery() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val registry = ToolRegistry(context)
            val name = "scheduled_test_write_once"
            var dispatches = 0
            registry.registerJson(
                ToolRegistry.ToolDef(name, "Test write", emptyMap(), emptySet(), riskLevel = ToolRiskLevel.NORMAL),
            ) {
                dispatches++
                "committed externally"
            }
            val now = System.currentTimeMillis()
            val scheduled = task("write-once", mapOf("action_type" to Action.CALL_TOOL, "tool_id" to name))
                .copy(interval = "hourly", nextRunAt = now - 3_000)
            val dao = db.scheduledTaskDao()
            val history = db.scheduledTaskExecutionDao()
            dao.upsert(scheduled)
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_final_history BEFORE INSERT ON scheduled_task_executions " +
                    "WHEN NEW.status != 'tool_dispatched' BEGIN SELECT RAISE(ABORT, 'interrupted'); END",
            )
            assertNull(runner(context, db, this, registry).executeTask(scheduled))
            val receiptId = history.getAll().single().id
            assertEquals("tool_dispatched", history.getAll().single().status)

            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_final_history")
            val restarted = runner(context, db, this, registry)
            val recoveryTime = now + 15 * 60_000L
            restarted.recoverStuckClaimNow(recoveryTime)

            val recovered = history.queryByTaskId(scheduled.id).single()
            assertEquals(receiptId, recovered.id)
            assertEquals(ScheduledTaskRunner.STATUS_UNKNOWN, recovered.status)
            val unconfirmed = context.getString(R.string.schedule_result_unconfirmed)
            assertEquals(ScheduleRunStage.TOOL, recovered.scheduleStage)
            assertEquals(unconfirmed, recovered.scheduleErrorDetail)
            assertEquals(ScheduleRunStage.TOOL.encode(unconfirmed), recovered.errorMessage)
            assertEquals(scheduled.nextRunAt + 3_600_000L, dao.getById(scheduled.id)?.nextRunAt)
            assertTrue(dao.getDueTasks(recoveryTime).isEmpty())
            assertEquals(1, dispatches)
        } finally {
            db.close()
        }
    }

    @Test
    fun toolRejectsInvalidSchedulesAndDoesNotRunMalformedLegacyRows() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val dao = db.scheduledTaskDao()
            val runner = runner(context, db, backgroundScope)
            val tools = ScheduledTaskToolsImpl(context, { db }, { runner })
            val args = mapOf("name" to "fixture", "prompt" to "text", "interval" to "cron", "cron_expr" to "0 9")
            assertTrue(tools.execScheduledTaskCreate(args).isError)
            assertTrue(tools.execScheduledTaskCreate(args + ("interval" to "unknown")).isError)
            assertTrue(dao.getAll().isEmpty())
            val note = task("invalid", mapOf("action_type" to Action.CREATE_QUICK_NOTE))
                .copy(interval = "weekly", cronExpr = "0 9 * * 1")
            dao.upsert(note)
            assertTrue(tools.execScheduledTaskUpdate(args + ("id" to note.id)).isError)
            assertEquals(note, dao.getById(note.id))
            val malformed = note.copy(interval = "cron", cronExpr = "bad")
            dao.upsert(malformed)
            assertEquals("failed", runner.executeTask(malformed)?.status)
            assertTrue(db.quickNoteDao().getAll().isEmpty())
            assertEquals(false, dao.getById(note.id)?.enabled)
        } finally {
            db.close()
        }
    }

    @Test
    fun toolRunPreservesFutureOnceAndFixedPeriodAndSwitchClearsOldRule() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val dao = db.scheduledTaskDao()
            val runner = runner(context, db, backgroundScope, scheduleEnabled = true)
            val tools = ScheduledTaskToolsImpl(context, { db }, { runner })
            val due = System.currentTimeMillis() + 7_200_000L
            val original = task("early", mapOf("action_type" to Action.CREATE_QUICK_NOTE)).copy(nextRunAt = due)
            val args = mapOf("id" to original.id)
            for (interval in listOf("once", "hourly")) {
                dao.upsert(original.copy(interval = interval))
                assertTrue(tools.execScheduledTaskExecute(args).startsWith("已执行"))
                assertEquals(due, dao.getById(original.id)?.nextRunAt)
                assertEquals(true, dao.getById(original.id)?.enabled)
            }
            assertEquals(2, db.quickNoteDao().getAll().size)
            dao.upsert(original.copy(interval = "cron", cronExpr = "0 10 * * *"))
            assertTrue(!tools.execScheduledTaskUpdate(args + ("interval" to "hourly")).isError)
            val changed = requireNotNull(dao.getById(original.id))
            assertEquals("", changed.cronExpr)
            assertEquals(changed.updatedAt + 3_600_000L, changed.nextRunAt)
            assertEquals(0, dao.rescheduleWallClock(original.id, due, original.updatedAt, "0 10 * * *", "cron", 1L))
        } finally {
            db.close()
        }
    }

    private fun task(id: String, config: Map<String, String>): ScheduledTaskEntity {
        val action = ScheduledTaskToolsImpl.resolveAction(config, "Task name", "Task text", existing = null)
        return ScheduledTaskEntity(
            id,
            "Task name",
            prompt = "Task text",
            assistantId = "assigned",
            interval = "once",
            nextRunAt = 1,
            actionType = action.type,
            actionConfigJson = action.json,
        )
    }

    private fun runner(
        context: Context,
        db: MuseDb,
        scope: CoroutineScope,
        registry: ToolRegistry? = null,
        policies: ToolConfigStore? = null,
        scheduleEnabled: Boolean = false,
    ): ScheduledTaskRunner {
        val assistants = mockk<AssistantRepository>()
        coEvery { assistants.getById("assigned") } returns AssistantEntity("assigned", "Assigned")
        return ScheduledTaskRunner(
            db.scheduledTaskDao(), mockk(), mockk(), assistants, context, db, scope,
            readScheduleEnabled = { scheduleEnabled },
            toolRegistry = registry, quickNoteDao = db.quickNoteDao(), toolConfigStore = policies, configStore = mockk(),
        )
    }
}
