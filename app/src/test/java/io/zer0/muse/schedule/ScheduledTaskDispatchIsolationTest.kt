package io.zer0.muse.schedule

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.AutomationConfig.Action
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.explicitScheduledAssistantId
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScheduledTaskDispatchIsolationTest {
    private lateinit var context: Context
    private lateinit var db: MuseDb
    private lateinit var serverA: MockWebServer
    private lateinit var serverB: MockWebServer
    private lateinit var providers: List<ProviderConfig>
    private lateinit var assistants: AssistantRepository
    private lateinit var sessions: SessionRepository
    private var clock = 200_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        serverA = MockWebServer().apply { start(InetAddress.getLoopbackAddress(), 0) }
        serverB = MockWebServer().apply { start(InetAddress.getLoopbackAddress(), 0) }
        providers = listOf(provider("a", serverA), provider("b", serverB))
        val botA = AssistantEntity("a", "A", modelId = "model-a", providerId = "provider-a")
        val botB = AssistantEntity("b", "B", modelId = "model-b", providerId = "provider-b")
        assistants = mockk()
        every { assistants.observeAll } returns flowOf(listOf(botB, botA))
        coEvery { assistants.getById(any()) } answers {
            listOf(botA, botB).firstOrNull { it.id == firstArg<String>() }
        }
        sessions = mockk()
        coEvery { sessions.getSessionById("b-session") } returns SessionEntity("b-session", "B", clock, clock, assistantId = "b")
        coEvery { sessions.createSession("a") } returns "a-session"
        coEvery { sessions.renameSession(any(), any()) } returns Unit
        coEvery { sessions.appendMessagePair("a-session", any(), any()) } returns true
        coEvery { sessions.appendMessagePair("b-session", any(), any()) } returns true
    }

    @After
    fun tearDown() {
        db.close()
        serverA.shutdown()
        serverB.shutdown()
    }

    @Test
    fun explicitRoutesUseTheirOwnModelCredentialsAndSession() = runBlocking {
        serverA.enqueue(completion("reply from A"))
        serverB.enqueue(completion("reply from B"))
        val first = task("A", "a").copy(dedicatedSessionId = "b-session")
        val second = task("B", "b").copy(dedicatedSessionId = "b-session")
        listOf(first, second).forEach { db.scheduledTaskDao().upsert(it) }
        val resultA = runner(this).executeTask(first)
        val resultB = runner(this).executeTask(second)
        assertEquals("a-session", resultA?.resultSessionId)
        assertEquals("b-session", resultB?.resultSessionId)
        assertEquals("reply from A", resultA?.replySummary)
        assertEquals("reply from B", resultB?.replySummary)
        for ((id, server) in listOf("a" to serverA, "b" to serverB)) {
            val wire = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("Bearer fixture-$id", wire.getHeader("Authorization"))
            assertTrue(wire.body.readUtf8().contains("\"model\":\"model-$id\""))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun explicitDeletionMissingCredentialsAndDisabledModelFailWithoutFallback() = runBlocking {
        providers = listOf(providers[0].copy(apiKey = ""), providers[1])
        val cases =
            listOf(task("missing", "deleted"), task("credentials", "a"), task("explicit-default", explicitScheduledAssistantId("default")))
        for (scheduled in cases) {
            db.scheduledTaskDao().upsert(scheduled)
            assertEquals(scheduled.id, ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED, runner(this).executeTask(scheduled)?.status)
        }
        providers = listOf(provider("a", serverA).copy(enabled = false), providers[1])
        val disabled = task("disabled", "a")
        db.scheduledTaskDao().upsert(disabled)
        assertEquals(ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED, runner(this).executeTask(disabled)?.status)
        assertEquals(0, serverA.requestCount)
        assertEquals(0, serverB.requestCount)
        serverB.enqueue(completion("historical default"))
        val inherited = task("historical", "default").copy(dedicatedSessionId = "b-session")
        db.scheduledTaskDao().upsert(inherited)
        assertEquals("b", runner(this).executeTask(inherited)?.resultAssistantId)
        assertEquals(1, serverB.requestCount)
    }

    @Test
    fun lightweightTailCommitsWhileModelWaitsAndPauseBeforeDispatchStopsTheOccurrence() = runBlocking {
        val preparing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = task("slow", "a")
        db.scheduledTaskDao().upsert(slow)
        repeat(12) { index ->
            db.scheduledTaskDao().upsert(
                task("note-$index", "a").copy(actionType = Action.CREATE_QUICK_NOTE, nextRunAt = slow.nextRunAt + 1),
            )
        }
        val runner = runner(this) {
            preparing.complete(Unit)
            release.await()
            it
        }
        val worker = async { runner.tickOnceForWorker() }
        try {
            withTimeout(10_000) {
                preparing.await()
                while (db.quickNoteDao().getAll().size != 12) delay(15)
            }
            assertFalse(worker.isCompleted)
            assertNull(runner.executeTask(slow))
            runner.tickOnceForWorker()
            assertEquals(1, db.scheduledTaskDao().setEnabled(slow.id, false, clock))
        } finally {
            release.complete(Unit)
        }
        worker.await()
        assertEquals(ScheduledTaskRunner.STATUS_STOPPED, db.scheduledTaskExecutionDao().queryByTaskId(slow.id).single().status)
        assertEquals(false, db.scheduledTaskDao().getById(slow.id)?.enabled)
        assertEquals(0, serverA.requestCount)
        assertEquals(12, db.quickNoteDao().getAll().size)
    }

    @Test
    fun aConfirmedReplyAfterPauseKeepsItsResultAndDoesNotRunDownstream() = runBlocking {
        val allowReply = CountDownLatch(1)
        serverA.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (allowReply.await(5, TimeUnit.SECONDS)) completion("completed") else MockResponse().setResponseCode(504)
        }
        val dao = db.scheduledTaskDao()
        val history = db.scheduledTaskExecutionDao()
        val parent = task("parent", "a").copy(nextTaskIdsJson = """["child"]""")
        val child = task("child", "a").copy(actionType = Action.CREATE_QUICK_NOTE, nextRunAt = clock + 60_000L)
        dao.upsert(parent)
        dao.upsert(child)
        val running = async { runner(this).executeTask(parent, requireEnabled = true) }
        val dispatch = try {
            val wire = withContext(Dispatchers.IO) { serverA.takeRequest(3, TimeUnit.SECONDS) }
            assertTrue(wire != null)
            val record = history.getAll().single()
            assertEquals("tool_dispatched", record.status)
            assertEquals(1, dao.setEnabled(parent.id, false, clock))
            val paused = requireNotNull(dao.getById(parent.id))
            assertFalse(dao.saveConfiguration(paused.copy(prompt = "edit"), paused))
            assertFalse(dao.deleteWithHistory(parent.id))
            record
        } finally {
            allowReply.countDown()
        }
        val receipt = running.await()
        assertEquals(dispatch.id, receipt?.id)
        assertEquals("success", receipt?.status)
        assertEquals("a-session", receipt?.resultSessionId)
        assertEquals("completed", receipt?.replySummary)
        assertTrue(db.quickNoteDao().getAll().isEmpty())
        assertEquals(child, dao.getById(child.id))
        assertEquals(1, serverA.requestCount)
        assertEquals(0, serverB.requestCount)
    }

    private fun provider(id: String, server: MockWebServer) = ProviderConfig(
        id = "provider-$id",
        displayName = "Fixture $id",
        type = ProviderType.OPENAI,
        baseUrl = server.url("/v1/").toString(),
        apiKey = "fixture-$id",
        models = listOf(Model("model-$id", providerId = "provider-$id")),
    )

    private fun task(id: String, assistantId: String) = ScheduledTaskEntity(
        id,
        "Task $id",
        prompt = "Synthetic input",
        assistantId = assistantId,
        interval = "once",
        nextRunAt = clock - 10,
        maxRetries = 0,
    )

    private fun completion(content: String) = MockResponse().setHeader("Content-Type", "application/json")
        .setBody(
            """{"id":"fixture","object":"chat.completion","created":1,"model":"fixture","choices":[{"index":0,"message":{"role":"assistant","content":"$content"},"finish_reason":"stop"}]}""",
        )

    private fun runner(scope: CoroutineScope, prepare: suspend (ProviderConfig) -> ProviderConfig = { it }): ScheduledTaskRunner {
        val store = object : ProviderConfigStore {
            override suspend fun get() = providers.last()
            override suspend fun getAllProviders() = providers
            override suspend fun prepareProviderForRequest(config: ProviderConfig) = prepare(config)
        }
        return ScheduledTaskRunner(
            dao = db.scheduledTaskDao(), chatService = ChatService(store), sessionRepository = sessions,
            assistantRepository = assistants, context = context, database = db, appScope = scope,
            quickNoteDao = db.quickNoteDao(), configStore = store, clock = { clock }, readScheduleEnabled = { true },
        )
    }
}
