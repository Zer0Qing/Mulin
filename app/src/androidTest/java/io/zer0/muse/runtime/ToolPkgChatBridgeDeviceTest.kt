package io.zer0.muse.runtime

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.plugin.PluginChatBridge
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgChatApproval
import io.zer0.muse.data.plugin.ToolPkgChatBridge
import io.zer0.muse.data.plugin.ToolPkgChatModel
import io.zer0.muse.data.plugin.string
import io.zer0.muse.data.session.FolderRepository
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.session.ConversationSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class ToolPkgChatBridgeDeviceTest {
    @Test
    fun confirmedRoomReceiptsAndStreamReachTheDatabase() = runBlocking {
        fixture { f ->
            val invocation = f.invocation(this)
            val scope = invocation.handle(request("list"))
            assertEquals(1, (scope["chats"] as? JsonArray)?.size)
            val unrelated = runCatching { invocation.handle(request("history", "chatId" to f.unrelated)) }
            assertTrue(unrelated.isFailure)
            val created = approved(f) {
                invocation.handle(
                    buildJsonObject {
                        put("op", "create")
                        put("group", "Synthetic rooms")
                        put("setAsCurrentChat", false)
                    },
                )
            }
            val chat = checkNotNull(created.string("chatId"))
            assertNotNull(f.sessions.getSessionById(chat)?.folderId)
            val rename = approved(f) { invocation.handle(request("rename", "chatId" to chat, "title" to "Synthetic room")) }
            assertEquals("Synthetic room", rename.string("title"))
            val start = approved(f) {
                invocation.handle(
                    buildJsonObject {
                        put("op", "send")
                        put("chatId", chat)
                        put("message", "Synthetic message")
                        put("streaming", true)
                    },
                )
            }
            val streamId = checkNotNull(start.string("streamId"))
            val next = request("next", "streamId" to streamId)
            val events = mutableListOf<JsonObject>()
            var receipt: JsonObject? = null
            repeat(4) {
                val frame = invocation.handle(next)
                val data = frame["event"] as? JsonObject
                if (data != null) events += data else receipt = frame["receipt"] as? JsonObject
            }
            assertEquals(listOf("start", "chunk", "chunk"), events.map { it.string("type") })
            assertEquals("Fixture reply", receipt?.string("aiResponse"))
            val rows = f.sessions.getRecentMessages(chat, 10)
            assertEquals(listOf("Synthetic message", "Fixture reply"), rows.map { it.content })
            val first = invocation.handle(
                buildJsonObject {
                    put("op", "history")
                    put("chatId", chat)
                    put("start", 0)
                    put("end", 0)
                    put("order", "asc")
                },
            )
            assertEquals(rows.first().content, ((first["messages"] as? JsonArray)?.single() as? JsonObject)?.string("content"))
            val deleted = approved(f) { invocation.handle(request("delete", "chatId" to chat)) }
            assertEquals(chat, deleted.string("chatId"))
            assertNotNull(f.sessions.getSessionById(chat)?.deletedAt)
            val switched = approved(f) { invocation.handle(request("switch", "chatId" to f.unrelated)) }
            assertEquals(f.unrelated, switched.string("chatId"))
            assertEquals(f.unrelated, f.anchor.chatId)
        }
    }

    @Test
    fun missingSurfaceRevocationAndUserStopLeaveNoMessagePair() = runBlocking {
        fixture { f ->
            val request = request("send", "message" to "Synthetic pending message")
            withContext(Dispatchers.Main) { f.bridge.approval.detach(f.surface) }
            val unavailable = runCatching { f.invocation(this).handle(request) }.exceptionOrNull()
            assertTrue(unavailable?.message.orEmpty().contains("approval is unavailable", ignoreCase = true))
            withContext(Dispatchers.Main) { f.bridge.approval.attach(f.surface) }

            val revoked = async { runCatching { f.invocation(this).handle(request) } }
            val first = withTimeout(5_000) { f.bridge.approval.requests.filterNotNull().first() }
            f.authorized.set(false)
            assertTrue(revoked.await().isFailure)
            f.authorized.set(true)
            withContext(Dispatchers.Main) { f.bridge.approval.decide(first, true) }
            assertEquals(0, f.sessions.getRecentMessages(f.source, 10).size)

            f.blockModel.set(true)
            val running = async { runCatching { f.invocation(this).handle(request) } }
            val second = withTimeout(5_000) { f.bridge.approval.requests.filterNotNull().first() }
            withContext(Dispatchers.Main) { f.bridge.approval.decide(second, true) }
            withTimeout(5_000) { f.modelStarted.await() }
            val active = checkNotNull(f.bridge.approval.active.value)
            withContext(Dispatchers.Main) { f.bridge.approval.stop(active) }
            assertTrue(running.await().isFailure)
            assertEquals(0, f.sessions.getRecentMessages(f.source, 10).size)
        }
    }

    private suspend fun <T> CoroutineScope.approved(f: Fixture, run: suspend () -> T): T {
        val call = async { run() }
        val pending = withTimeout(5_000) { f.bridge.approval.requests.filterNotNull().first() }
        withContext(Dispatchers.Main) { f.bridge.approval.decide(pending, true) }
        return call.await()
    }

    private suspend fun CoroutineScope.fixture(run: suspend (Fixture) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val useFts5 = MessageFtsRuntime.useFts5
                    db.execSQL(MessageFtsDdl.createSql(useFts5))
                    if (useFts5) MessageFtsDdl.fts5TriggerSqls.forEach(db::execSQL)
                }
            })
            .build()
        try {
            db.assistantDao().upsert(AssistantEntity(id = "default", name = "Fixture assistant"))
            val assistants = AssistantRepository(db.assistantDao(), context)
            val sessions = SessionRepository(
                sessionDao = db.sessionDao(),
                messageDao = db.messageDao(),
                database = db,
                context = context,
                messageImageStore = MessageImageStore(File(context.cacheDir, "toolpkg-chat-device-fixture")),
            )
            val folders = FolderRepository(db.folderDao(), db.sessionDao(), db, context)
            val source = sessions.createSession()
            val unrelated = sessions.createSession()
            sessions.appendMessage(unrelated, UIMessage(role = MessageRole.USER, content = "Unrelated synthetic message"))
            val fakeModel = Model(id = "fixture-model", providerId = "fixture-provider")
            val provider = ProviderConfig(id = fakeModel.providerId, displayName = "Fixture provider", models = listOf(fakeModel))
            val block = AtomicBoolean(false)
            val started = CompletableDeferred<Unit>()
            val model = ToolPkgChatModel(
                { _, _, _ -> ToolPkgChatModel.Route(fakeModel, provider) },
                { false },
            ) { _, messages, _ ->
                flow {
                    assertTrue(messages.last().content.startsWith("Synthetic"))
                    if (block.get()) {
                        started.complete(Unit)
                        kotlinx.coroutines.awaitCancellation()
                    }
                    emit(ChatStreamEvent.ContentDelta("Fixture "))
                    emit(ChatStreamEvent.ContentDelta("reply"))
                    emit(ChatStreamEvent.Done("stop"))
                }
            }
            val generations = ChatGenerationManager(this, ConversationSessionManager(this))
            val bridge = ToolPkgChatBridge(
                sessions,
                db,
                assistants,
                folders,
                { "fixture-space" },
                generations,
                model,
                PluginChatBridge(sessions, assistants),
            )
            val f = Fixture(bridge, sessions, source, unrelated, block, started)
            withContext(Dispatchers.Main) {
                bridge.approval.attach(f.surface)
                bridge.approval.present(true)
            }
            try {
                run(f)
            } finally {
                withContext(Dispatchers.Main) {
                    bridge.approval.present(false)
                    bridge.approval.detach(f.surface)
                }
            }
        } finally {
            db.close()
        }
    }

    private class Fixture(
        val bridge: ToolPkgChatBridge,
        val sessions: SessionRepository,
        val source: String,
        val unrelated: String,
        val blockModel: AtomicBoolean,
        val modelStarted: CompletableDeferred<Unit>,
    ) {
        val authorized = AtomicBoolean(true)

        @Volatile var anchor = ToolPkgChatApproval.Anchor(source, "default", 1)
        val surface = ToolPkgChatApproval.Surface(
            current = { anchor },
            open = { id ->
                anchor = anchor.copy(chatId = id, switchToken = anchor.switchToken + 1)
                true
            },
        )

        fun invocation(scope: CoroutineScope) = bridge.Invocation(
            scope,
            ToolPkgChatBridge.Owner("toolpkg-fixture", "synthetic-signature", "Fixture plugin", 1),
            PluginSessionContext(source),
            true,
            checkPackage = { check(authorized.get()) { "Fixture permission revoked" } },
            verifyPackage = { check(authorized.get()) { "Fixture signature changed" } },
        )
    }

    private fun request(op: String, vararg fields: Pair<String, String>) =
        JsonObject(fields.associate { it.first to JsonPrimitive(it.second) } + ("op" to JsonPrimitive(op)))
}
