package io.zer0.muse.data.agentbot

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.runtime.DefaultMemoryUseCases
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.AgentToolsRegistrar
import io.zer0.muse.tools.MemoryActions
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class BotAfterBoundTest {
    @get:Rule val files = TemporaryFolder()

    private val owner = AssistantEntity(id = "default", name = "Fixture", useGlobalMemory = true)
    private val savedCipher = PendingToolCallStore.persistenceCipher
    private var savedDirectory: java.io.File? = null
    private var actionStoreBound = false
    private var applicationDbMocked = false
    private lateinit var db: MuseDb
    private lateinit var provider: FactDbProvider
    private lateinit var settings: SettingsRepository
    private lateinit var publication: PublicationService
    private lateinit var dependencies: AgentStreamCoordinatorDependencies
    private lateinit var session: String
    private val requests = mutableSetOf<String>()
    private var revision = 0L
    private var sequence = 1L
    private var foreground = true
    private var leftAfterApproval = false

    @Before
    fun setUp() = runBlocking {
        // The action journal inspects this directory before asking for approval.
        savedDirectory = PendingToolCallStore.swapStorageDirectory(files.newFolder("action-journal"))
        actionStoreBound = true
        PendingToolCallStore.persistenceCipher = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String) = "fixture:" + plain.reversed()
            override suspend fun decrypt(stored: String) = stored.removePrefix("fixture:").reversed()
        }

        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .allowMainThreadQueries()
            .build()
        // The production policy store must read this fixture's current assistant through Room.
        mockkObject(MuseDb.Companion)
        applicationDbMocked = true
        every { MuseDb.get(app.applicationContext) } returns db

        val repo = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            database = db,
        )
        val sessions = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = app,
            messageImageStore = MessageImageStore(files.newFolder("images")),
        )
        publication = PublicationService(db = db, repository = repo, sessionRepository = sessions)
        db.assistantDao().upsert(owner)
        provider = FactDbProvider(app)
        val cases = DefaultMemoryUseCases(provider::getFactStore, PinnedMemoryStore(files.newFolder("pins")))
        settings = SettingsRepository(app, mockk(relaxed = true))
        settings.saveCurrentSpaceId("default")
        settings.setDefaultSessionPermissionMode(SessionPermissionMode.ASK)
        val config = ToolConfigStore(app)
        config.setPolicy("save_memory", null)
        val registry = ToolRegistry(app)
        AgentToolsRegistrar(
            registry, mockk(), cases, settings, mockk(), app, mockk(), mockk(), mockk(), this, mockk(),
            assistantRepository = mockk(),
        )
        dependencies = AgentStreamCoordinatorDependencies(
            toolRegistry = registry,
            toolConfigStore = config,
            settings = settings,
            agentBotRepository = repo,
            foregroundMcpApprovalTimeoutMs = 5_000L,
        )
        session = sessions.createAgentSession(owner.id)
        assertNoFacts()
    }

    @After
    fun tearDown() {
        try {
            if (::settings.isInitialized) settings.shutdown()
        } finally {
            try {
                if (applicationDbMocked) unmockkObject(MuseDb.Companion)
            } finally {
                if (actionStoreBound) {
                    PendingToolCallStore.persistenceCipher = savedCipher
                    PendingToolCallStore.swapStorageDirectory(savedDirectory)
                }
                try {
                    if (::provider.isInitialized) provider.releaseAll()
                } finally {
                    if (::db.isInitialized) db.close()
                }
            }
        }
    }

    @Test
    fun newerUserInputDuringApprovalDoesNotPersistMemory() = runBlocking {
        turn { sequence++ }
        provider.release(owner.id)
        assertNoFacts()
    }

    @Test
    fun foregroundSwitchDuringSecondApprovalDoesNotPersistMemory() = runBlocking {
        turn { sequence++ }
        assertNoFacts()
        turn {
            check(foreground)
            leftAfterApproval = true
        }
        provider.release(owner.id)
        assertNoFacts()
    }

    private suspend fun assertNoFacts() {
        assertTrue(provider.getFactStore(owner.id).getByScopeAndSpace("main", "work").isEmpty())
    }

    private suspend fun turn(afterApproval: () -> Unit) {
        revision++
        var toolResult = ""
        var approvals = 0
        var round = 0
        val coordinator = AgentStreamCoordinator(
            streamingClient = { messages, tools, _, _, _ ->
                if (round++ == 0) {
                    val input = messages.last { it.role == MessageRole.USER }.content
                    val selected = checkNotNull(MemoryActions.preferred(input))
                    assertEquals("save_memory", selected)
                    check(tools.any { it.name == selected }) { selected }
                    flowOf(
                        ChatStreamEvent.ToolCallDelta(
                            index = 0,
                            id = "same",
                            name = selected,
                            argumentsDelta = """{"content":"用户不吃花生"}""",
                        ),
                        ChatStreamEvent.Done("tool_calls"),
                    )
                } else {
                    toolResult = messages.last { it.role == MessageRole.TOOL }.content
                    flowOf(ChatStreamEvent.ContentDelta("已保存"), ChatStreamEvent.Done("stop"))
                }
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = dependencies,
        )
        val outcome = coordinator.runStreamingTurn(
            identity = AgentTurnIdentity(owner.id, session, "user$revision", revision),
            systemPrompt = "",
            history = emptyList(),
            userText = "记住我不吃花生",
            assistant = owner,
            currentRequestRevision = {
                if (leftAfterApproval) foreground = false
                sequence
            },
            foregroundCurrent = { foreground },
            memorySpaceId = "work",
            memoryAuthorization = ConversationMemoryAuthorization.capture(owner.id, session),
            memorySourcesCurrent = provider.captureMemorySources(owner.id, "work", true),
            onMcpApproval = { request ->
                approvals++
                check(requests.add(request.requestId) && request.requireFreshApproval && request.serverId == null)
                afterApproval()
                true
            },
        )
        assertEquals("Approval count for synthetic turn $revision", 1, approvals)
        assertFalse(toolResult.startsWith("Saved"))
        assertFalse(outcome.text.contains("已保存"))
        assertTrue(outcome.requestSuperseded)
    }
}
