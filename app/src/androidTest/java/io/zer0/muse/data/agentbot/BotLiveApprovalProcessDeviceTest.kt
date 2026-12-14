package io.zer0.muse.data.agentbot

import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.tools.SubagentRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File

@RunWith(AndroidJUnit4::class)
class BotLiveApprovalProcessDeviceTest {
    @Test
    fun commitBeforeWakeAndRecoverAcrossProcessStops() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        val id = checkNotNull(args.getString("approvalFixture")).also {
            check(it.matches(Regex("[a-z0-9-]{12,64}")))
        }
        val phase = checkNotNull(args.getString("approvalPhase"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val directory = app.cacheDir.resolve("approval-process-$id").apply { mkdirs() }
        val receipt = directory.resolve("fixture.txt")
        val context = object : ContextWrapper(app) {
            override fun getDatabasePath(name: String): File = directory.resolve(name)
        }
        val db = Room.databaseBuilder(context, MuseDb::class.java, "approval.db")
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            }).build()
        try {
            val repository = AgentBotRepository(
                AgentBotRepositoryDaos(
                    db.botTaskDao(),
                    db.taskRunDao(),
                    db.taskStepDao(),
                    db.botEventDao(),
                    db.approvalRequestDao(),
                    db.publicationOutboxDao(),
                    db.botBindingDao(),
                ),
                AgentBotRepositoryRuntime(database = db, now = { 1_000L }, currentSpaceId = { SPACE }),
            )

            if (phase == "seed") {
                check(!receipt.exists())
                val bot = "fixture-approval-bot"
                val session = "fixture-approval-session"
                val source = "fixture-approval-user"
                db.assistantDao().upsert(AssistantEntity(id = bot, name = "Fixture"))
                db.sessionDao().insert(
                    SessionEntity(
                        id = session,
                        title = "Fixture",
                        assistantId = bot,
                        isAgentSession = true,
                        createdAt = 1L,
                        updatedAt = 1L,
                    ),
                )
                db.messageDao().upsert(
                    MessageEntity(
                        id = source,
                        sessionId = session,
                        role = "USER",
                        content = "Synthetic approval",
                        seq = 1L,
                        createdAt = 1L,
                    ),
                )
                repository.ensureBinding(bot, session)
                val task = repository.createTask(bot, session, source, "Synthetic task", "Observe the approval")
                val run = requireNotNull(repository.claimAndOpenRun(task.taskId)).second
                val step = repository.recordStep(
                    run.runId,
                    0,
                    "fixture_tool",
                    HASH,
                    VERSION,
                    "",
                    StepSideEffect.NO_BLIND_REPLAY,
                )
                val approval = requireNotNull(
                    repository.requestApproval(
                        task.taskId, run.runId, task.revision, step.stepId, "fixture-call", step.toolName,
                        "{}", HASH, VERSION, step.sideEffect, "NORMAL",
                    ),
                )
                val interrupted = ApprovalService(repository, now = { 1_000L }, onSettled = { _, _, _, _ ->
                    throw CancellationException("fixture CAS committed")
                })
                try {
                    interrupted.approve(approval.approvalId, HASH, VERSION)
                    error("Expected interruption before wake")
                } catch (error: CancellationException) {
                    assertEquals("fixture CAS committed", error.message)
                }
                assertEquals(ApprovalStatus.APPROVED, repository.getApproval(approval.approvalId)?.status)
                assertEquals(BotTaskStatus.WAITING_APPROVAL, repository.getTask(task.taskId)?.status)
                assertNull(db.botEventDao().findByDedupeKey("approval-settled:${approval.approvalId}"))
                receipt.writeText(listOf(Process.myPid(), task.taskId, run.runId, approval.approvalId).joinToString("\n"))
            } else {
                check(phase in setOf("recover", "repeat"))
                val rows = receipt.readLines()
                assertEquals(4, rows.size)
                val task = requireNotNull(repository.getTask(rows[1]))
                val runId = rows[2]
                val approvalId = rows[3]
                assertNotEquals(rows[0].toInt(), Process.myPid())
                if (phase == "recover") {
                    assertEquals(BotTaskStatus.WAITING_APPROVAL, task.status)
                } else {
                    assertNotEquals(directory.resolve("recovery-pid").readText().toInt(), Process.myPid())
                    assertEquals(BotTaskStatus.NEEDS_USER, task.status)
                }
                val runner = GlobalContext.get().get<SubagentRunner>()
                val scheduler = BotTaskScheduler(repository, runner, this)
                scheduler.reconcileAfterRestart()
                assertEquals(BotTaskStatus.NEEDS_USER, repository.getTask(task.taskId)?.status)
                val run = repository.listRuns(task.taskId).single()
                assertEquals(runId, run.runId)
                assertEquals(TaskRunStatus.WAITING_USER, run.status)
                assertEquals(1, repository.pendingEvents(task.botId).count { it.kind == BotEventKind.APPROVAL_RESOLVED })
                assertEquals("approved", db.botEventDao().findByDedupeKey("approval-settled:$approvalId")?.payloadRef)
                assertEquals(1, repository.listSteps(runId).size)
                if (phase == "recover") directory.resolve("recovery-pid").writeText(Process.myPid().toString())
            }
        } finally {
            db.close()
        }
    }

    private companion object {
        const val SPACE = "fixture-approval-space"
        const val HASH = "fixture-approval-arguments"
        const val VERSION = "fixture-approval-resource"
    }
}
