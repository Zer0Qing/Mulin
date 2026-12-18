package io.zer0.muse.miniphone.ui.chat

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.zer0.muse.miniphone.api.MiniPhoneHost
import io.zer0.muse.miniphone.data.chat.MpChatModel
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.api.MpChatTurn
import io.zer0.muse.miniphone.api.MpProfile
import io.zer0.muse.miniphone.api.MpReplyEvent
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import io.zer0.muse.miniphone.data.db.MpActorType
import io.zer0.muse.miniphone.data.db.MpMessageStatus
import io.zer0.muse.miniphone.data.db.MpMessageType
import io.zer0.muse.miniphone.data.db.dao.MpMessageDao
import io.zer0.muse.miniphone.data.db.entity.MpThreadEntity
import io.zer0.muse.miniphone.data.media.MpImageStore
import io.zer0.muse.miniphone.newInMemoryMiniPhoneDb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 发送控制器的四条边界（细化路线 P2）。
 *
 * 覆盖的都是"错了直接伤到用户"的分支：
 *  1. 第一轮未回时重复提交同一句 —— 只落库，不再问一次角色（否则连点两下会收到两条相同回复）；
 *  2. 群里没人可接 —— 定稿成「已发出」，不能永远挂着「发送中」；
 *  3. 页面正在销毁（队列已关）—— 标成「发送失败」，界面才能指着它重发；
 *  4. 已认领过的一轮 —— `resend` 不能再跑一遍。
 *
 * 不套 ViewModel 那套 `GatedHost`：它只为"挡住第一次请求"一个场景设计，
 * 第二句 `send` 之后什么都等不到。
 *
 * 作用域配方是踩过坑才定下来的（上一轮四条全红，其中一条报 `UncaughtExceptionsBeforeTest`）：
 * **不能用自带虚拟时间的 TestDispatcher** —— 落库走 Room 的 `withContext(Dispatchers.IO)`，
 * 恢复要送回作用域自己的队列，而 `runCurrent()` 排的是 `runTest` 那条队列，
 * 于是永远不落库。这里用 `Dispatchers.Unconfined + Job + CoroutineExceptionHandler`：
 * 真实派发、异常有地方落，`settleUntil` 轮询代替靠虚拟时间推进。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatSendControllerTest {

    private companion object {
        const val THREAD_ID = "thread-1"
        const val CHARACTER_ID = "char-1"
        const val PEER = "小美"
        const val SETTLE_TIMEOUT_MS = 3_000L
    }

    private lateinit var db: MiniPhoneDb
    private var clock = 1_700_000_000_000L
    private var idCounter = 0
    private val errors = mutableListOf<Throwable>()
    private val scope = CoroutineScope(
        Dispatchers.Unconfined + Job() + CoroutineExceptionHandler { _, error -> errors += error },
    )

    @Before
    fun seedThread() = runBlocking {
        db = newInMemoryMiniPhoneDb()
        db.threadDao().upsert(
            MpThreadEntity(
                id = THREAD_ID,
                characterId = CHARACTER_ID,
                unreadCount = 0,
                lastMessageAt = clock,
            ),
        )
    }

    @After
    fun closeDb() {
        scope.coroutineContext[Job]?.cancel()
        db.close()
    }

    /** 计调用次数的宿主；`gate` 非空时第一次应答挂住不返回。 */
    private class RecordingHost(
        private val gate: CompletableDeferred<Unit>? = null,
        private val reply: suspend (Int, FlowCollector<MpReplyEvent>) -> Unit = { _, out ->
            out.emit(MpReplyEvent.Text("好的"))
        },
    ) : MiniPhoneHost {
        var respondCalls = 0
            private set

        /** 每次应答问的是哪个角色：群里选人要看这个，光数次数看不出选错人。 */
        val asked = mutableListOf<String>()

        override fun observeCharacters(): Flow<List<MpCharacter>> = flowOf(emptyList())

        override fun observeProfile(): Flow<MpProfile> = flowOf(MpProfile(nickname = "我"))

        override fun respond(characterId: String, history: List<MpChatTurn>): Flow<MpReplyEvent> = flow {
            respondCalls += 1
            asked += characterId
            gate?.await()
            reply(respondCalls, this)
        }

        override suspend fun composeMoment(characterId: String, hint: String?): String? = null

        override suspend fun composeProactiveMessage(characterId: String, hint: String?): String? = null

        override suspend fun synthesizeVoice(text: String, emotion: String?): Pair<String, Long>? = null

        override suspend fun transcribeVoice(wavBytes: ByteArray): String? = null

        override suspend fun supportsVoiceTranscription(): Boolean = false

        override fun appVersionName(): String = "test"
    }

    private class Box(
        val state: MutableStateFlow<ChatUiState>,
        val controller: ChatSendController,
    )

    private fun box(
        host: MiniPhoneHost,
        group: Boolean = false,
        groupMembers: List<GroupResponderCandidate> = emptyList(),
        recentSpeakers: List<String> = emptyList(),
        messageDao: MpMessageDao = db.messageDao(),
        segment: ChatSegment? = null,
    ): Box {
        val state = MutableStateFlow(
            ChatUiState(
                threadId = THREAD_ID,
                characterId = CHARACTER_ID,
                peerName = PEER,
                isGroup = group,
            ),
        )
        val writer = ChatMessageWriter(
            db = db,
            threadId = THREAD_ID,
            messageDao = messageDao,
            threadDao = db.threadDao(),
            now = { ++clock },
            newId = { "m${++idCounter}" },
            onStored = { ui -> state.value = state.value.copy(messages = state.value.messages + ui) },
            onStatusChanged = { id, status ->
                val current = state.value
                state.value = current.copy(
                    messages = current.messages.map { if (it.id == id) it.copy(status = status) else it },
                )
            },
        )
        val media = ChatMediaWriter(
            imageStore = MpImageStore(
                directory = File(System.getProperty("java.io.tmpdir"), "mp-controller-images"),
                openStream = { null },
            ),
            writer = writer,
            threadId = THREAD_ID,
        )
        return Box(
            state,
            ChatSendController(
                threadId = THREAD_ID,
                writer = writer,
                threadDao = db.threadDao(),
                host = host,
                media = media,
                state = state,
                scope = scope,
                pauseBetweenResponders = { },
                segment = segment,
                groupContext = { GroupResponderContext(members = groupMembers, recentSpeakers = recentSpeakers) },
            ),
        )
    }

    /** 等真实线程把链跑完；到点还不满足就直接用后面的断言报出实际状态。 */
    private fun settleUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
    }

    private fun assertNoSwallowedErrors() {
        assertTrue(
            "作用域里有被吞的异常：" + errors.map { "${it.javaClass.name}: ${it.message}" },
            errors.isEmpty(),
        )
    }

    @Test
    fun settlementFailureKeepsTheConsumerAliveWithoutRepeatingGeneration() {
        val firstReplyStarted = CompletableDeferred<Unit>()
        val releaseFirstReply = CompletableDeferred<Unit>()
        val host = RecordingHost { call, out ->
            if (call == 1) {
                firstReplyStarted.complete(Unit)
                releaseFirstReply.await()
            }
            out.emit(MpReplyEvent.Text("回复 $call"))
        }
        val realDao = db.messageDao()
        var rejected = 0
        val messageDao = object : MpMessageDao by realDao {
            override suspend fun updateStatus(messageId: String, status: MpMessageStatus) {
                if (messageId == "m1" && status == MpMessageStatus.SENT && rejected++ == 0) {
                    throw IllegalStateException("合成单次写入故障")
                }
                realDao.updateStatus(messageId, status)
            }
        }
        val box = box(host, messageDao = messageDao)
        box.controller.start()
        box.controller.send("甲")
        settleUntil { firstReplyStarted.isCompleted }
        assertTrue(firstReplyStarted.isCompleted)
        box.controller.send("乙")
        settleUntil { box.state.value.messages.any { it.content == "乙" } }
        assertTrue(box.state.value.messages.any { it.content == "乙" })
        releaseFirstReply.complete(Unit)
        settleUntil { box.state.value.messages.size == 4 && !box.state.value.isGenerating }
        assertEquals(2, host.respondCalls)
        assertEquals(listOf("甲", "乙", "回复 1", "回复 2"), box.state.value.messages.map { it.content })
        assertTrue(box.state.value.messages.filter { it.isMine }.all { it.status == MpMessageStatus.SENT })
        assertNoSwallowedErrors()
    }

    @Test
    fun partialReplyStaysSentIfTheModelStreamFails() {
        val host = RecordingHost { _, out ->
            out.emit(MpReplyEvent.Text("已落库的回复"))
            throw IllegalStateException("合成弱网")
        }
        val box = box(host)
        box.controller.start()
        box.controller.send("问题")
        settleUntil { box.state.value.messages.size == 2 && !box.state.value.isGenerating }
        assertEquals(1, host.respondCalls)
        assertEquals(MpMessageStatus.SENT, box.state.value.messages.first().status)
        assertEquals(listOf("问题", "已落库的回复"), box.state.value.messages.map { it.content })
        assertNoSwallowedErrors()
    }

    @Test
    fun customVoiceReplyRetainsItsMediaAndSettlesBeforeTheNextRole() {
        val host = RecordingHost { call, out ->
            if (call == 1) {
                out.emit(MpReplyEvent.Voice("content://synthetic-pet/voice", 320))
            } else {
                out.emit(MpReplyEvent.Text("后一位角色"))
            }
        }
        val box = box(
            host,
            group = true,
            groupMembers = listOf(
                GroupResponderCandidate("custom-character", "乙"),
                GroupResponderCandidate("existing-character", "甲"),
            ),
        )
        box.controller.start()
        box.controller.send("乙、甲")
        settleUntil { box.state.value.messages.size == 3 && !box.state.value.isGenerating }
        val voice = checkNotNull(runBlocking { db.messageDao().getMessage("m2") })
        assertEquals(MpMessageType.VOICE, voice.type)
        assertEquals("content://synthetic-pet/voice", voice.mediaUri)
        assertEquals(320L, voice.voiceDurationMs)
        assertEquals(2, host.respondCalls)
        assertEquals(MpMessageStatus.SENT, box.state.value.messages.first().status)
        assertNoSwallowedErrors()
    }

    @Test
    fun cancellingAfterTheFirstGroupReplyDoesNotAskTheNextCharacter() {
        val firstReplyStored = CompletableDeferred<Unit>()
        val host = RecordingHost { _, out ->
            out.emit(MpReplyEvent.Text("已经回复"))
            firstReplyStored.complete(Unit)
            awaitCancellation()
        }
        val box = box(
            host,
            group = true,
            groupMembers = listOf(
                GroupResponderCandidate("existing-character", "甲"),
                GroupResponderCandidate("custom-character", "乙"),
            ),
        )
        box.controller.start()
        box.controller.send("甲、乙")
        settleUntil { firstReplyStored.isCompleted }
        assertTrue(firstReplyStored.isCompleted)
        val firstUserMessage = box.state.value.messages.first()
        box.controller.resend(firstUserMessage.id)
        assertEquals(1, host.respondCalls)
        scope.coroutineContext[Job]?.cancel()
        settleUntil { !box.state.value.isGenerating }
        assertEquals(1, host.respondCalls)
        assertEquals(listOf("甲、乙", "已经回复"), box.state.value.messages.map { it.content })
        assertEquals(MpMessageStatus.SENT, runBlocking { db.messageDao().getMessage("m1") }?.status)
        assertNoSwallowedErrors()
    }

    @Test
    fun duplicateDuringResponseDoesNotPoisonNextTurn() = checkDuplicate(startFirst = true)

    @Test
    fun duplicateBeforeFirstBindingIsLocalOnly() = checkDuplicate(startFirst = false)

    private fun checkDuplicate(startFirst: Boolean) {
        val prefs = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                transform(data.value).also { data.value = it }
        }
        val firstRequest = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val original = MpChatModel("p", "x", "fixture-x")
        var selected = original
        val routes = java.util.concurrent.CopyOnWriteArrayList<MpChatModel>()
        val histories = java.util.concurrent.CopyOnWriteArrayList<List<MpChatTurn>>()
        val host = object : MiniPhoneHost by RecordingHost() {
            override suspend fun selectedChatModel() = selected

            override fun respondInSegment(
                characterId: String,
                history: List<MpChatTurn>,
                model: MpChatModel,
                retry: Boolean,
                verify: suspend () -> Unit,
            ) = flow {
                verify()
                routes.add(model)
                histories.add(history)
                firstRequest.complete(Unit)
                gate.await()
                emit(MpReplyEvent.Text("reply"))
            }
        }
        val box = box(host, segment = ChatSegment(db.messageDao(), prefs, db.threadDao()))
        if (startFirst) box.controller.start()
        box.controller.send("same")
        settleUntil { box.state.value.isGenerating && (!startFirst || firstRequest.isCompleted) }
        assertTrue(box.state.value.isGenerating)
        if (startFirst) assertTrue(firstRequest.isCompleted) else assertTrue(prefs.data.value.asMap().isEmpty())
        box.controller.send("same")
        settleUntil { box.state.value.messages.getOrNull(1)?.status == MpMessageStatus.SENT }
        assertEquals(listOf("same", "same"), box.state.value.messages.map { it.content })
        assertEquals(MpMessageStatus.SENT, box.state.value.messages[1].status)
        if (!startFirst) box.controller.start()
        settleUntil { firstRequest.isCompleted }
        assertEquals(listOf(original), routes)
        selected = MpChatModel("other", "y", "fixture-y")
        box.controller.send("different")
        settleUntil { box.state.value.messages.any { it.content == "different" } }
        gate.complete(Unit)
        settleUntil { !box.state.value.isGenerating }
        assertEquals(listOf(original, original), routes)
        assertEquals(listOf("same", "different"), histories.last().filter { it.sender == MpActorType.USER }.map { it.content })
        assertEquals(2, box.state.value.messages.count { it.content == "same" })
        assertTrue(box.state.value.messages.filter { it.isMine }.all { it.status == MpMessageStatus.SENT })
        runBlocking {
            val messages = db.messageDao().pageMessages(THREAD_ID, 20, 0)
            assertEquals(2, messages.count { it.content == "same" })
            val duplicate = messages.single { it.id == "m2" }.toChatMessageUi()
            assertEquals(listOf(ChatMenuAction.COPY, ChatMenuAction.DELETE), chatMenuActionsFor(duplicate))
            val latest = messages.single { it.content == "different" }
            val context = db.messageDao().dialogue(THREAD_ID, CHARACTER_ID, latest.id, latest.createdAt)
            assertEquals(1, context.count { it.content == "same" })
            assertTrue(db.offlineMessageDao().listByThread(THREAD_ID).isEmpty())
        }
        assertNoSwallowedErrors()
    }

    @Test
    fun rollbackOnDisk() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "mp-" + java.util.UUID.randomUUID().toString().take(12) + ".db"
        fun open() = androidx.room.Room.databaseBuilder(context, MiniPhoneDb::class.java, name)
            .allowMainThreadQueries()
            .build()
        db.close()
        db = open()
        try {
            runBlocking { db.threadDao().upsert(MpThreadEntity(id = THREAD_ID, characterId = CHARACTER_ID)) }
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER stop_settlement BEFORE UPDATE OF status ON mp_message " +
                    "WHEN NEW.status = 0 BEGIN SELECT RAISE(ABORT, 'synthetic'); END",
            )
            val host = RecordingHost()
            val box = box(host)
            box.controller.start()
            box.controller.send("fixture")
            settleUntil { host.respondCalls == 1 && !box.state.value.isGenerating }
            assertEquals(1, host.respondCalls)
            assertTrue(!box.state.value.isGenerating)
            db.close()
            db = open()
            runBlocking {
                val messages = db.messageDao().pageMessages(THREAD_ID, 10, 0)
                assertEquals(listOf("fixture"), messages.map { it.content })
                assertEquals(MpMessageStatus.FAILED, messages.single().status)
                assertEquals("fixture", db.threadDao().getThread(THREAD_ID)?.lastMessagePreview)
                assertTrue(db.offlineMessageDao().listByThread(THREAD_ID).isEmpty())
                assertEquals(listOf("fixture"), box.state.value.messages.map { it.content })
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun doubleTapOnSentRowCreatesOneNewRound() {
        val gate = CompletableDeferred<Unit>()
        val host = RecordingHost { call, out ->
            if (call == 2) gate.await()
            out.emit(MpReplyEvent.Text("reply"))
        }
        val box = box(host)
        box.controller.start()
        box.controller.send("fixture")
        settleUntil { box.state.value.messages.size == 2 && !box.state.value.isGenerating }
        val id = box.state.value.messages.first().id
        box.controller.resend(id)
        box.controller.resend(id)
        settleUntil { host.respondCalls == 2 }
        assertEquals(2, host.respondCalls)
        gate.complete(Unit)
        settleUntil { !box.state.value.isGenerating }
        assertEquals(2, host.respondCalls)
        assertEquals(1, box.state.value.messages.count { it.isMine })
        assertEquals(3, box.state.value.messages.size)
        assertNoSwallowedErrors()
    }

    @Test
    fun settledMessageCanBeRequestedAgainWithoutDuplicatingTheUserText() {
        val host = RecordingHost()
        val box = box(host)
        box.controller.start()
        box.controller.send("再试一次")
        settleUntil { box.state.value.messages.size == 2 && !box.state.value.isGenerating }
        box.controller.resend(box.state.value.messages.first().id)
        settleUntil { box.state.value.messages.size == 3 && !box.state.value.isGenerating }
        assertEquals(2, host.respondCalls)
        assertEquals(1, box.state.value.messages.count { it.isMine })
        assertEquals(MpMessageStatus.SENT, box.state.value.messages.first().status)
    }

    @Test
    fun missingThreadReportsAnUnstoredDraft() {
        runBlocking { db.threadDao().delete(THREAD_ID) }
        val receipt = CompletableDeferred<Boolean>()
        val box = box(RecordingHost())
        box.controller.send("保留草稿") { receipt.complete(it) }
        settleUntil { receipt.isCompleted }
        assertTrue(receipt.isCompleted)
        assertEquals(false, runBlocking { receipt.await() })
        assertTrue(box.state.value.messages.isEmpty())
    }

    @Test
    fun `重复提交的第二句只落库，不再问一次角色`() {
        val gate = CompletableDeferred<Unit>()
        val host = RecordingHost(gate)
        val box = box(host)
        box.controller.start()

        box.controller.send("在吗")
        settleUntil { host.respondCalls == 1 }
        box.controller.send("在吗")
        settleUntil { box.state.value.messages.size == 2 }

        val messages = box.state.value.messages
        assertEquals("两条都该在（用户敲过的字不能凭空消失）", 2, messages.size)
        assertEquals("第一轮还没回，只该问过一次角色", 1, host.respondCalls)
        assertEquals(MpMessageStatus.SENDING, messages.first().status)
        assertEquals(
            "重复的那句要立刻定稿，不该挂着「发送中」",
            MpMessageStatus.SENT,
            messages.last().status,
        )
        assertNoSwallowedErrors()
    }

    @Test
    fun `群里最近发言的人按库算 不等界面画出来`() {
        // 不挡闸门：两个人是**串行**应答的，第一句没结束就不会问第二个，
        // 挡着只能看到一次调用，选没选对人反而看不出来。
        val host = RecordingHost()
        // 界面状态里一条消息都没有（刚进会话就发第一句的时序），库里却有 c4 刚说过话
        val box = box(
            host,
            group = true,
            groupMembers = listOf(
                GroupResponderCandidate(characterId = "c2", name = "小美"),
                GroupResponderCandidate(characterId = "c4", name = "阿力"),
                GroupResponderCandidate(characterId = "c5", name = "大毛"),
            ),
            recentSpeakers = listOf("c4"),
        )
        box.controller.start()

        box.controller.send("小美你怎么看")
        settleUntil { host.asked.size == 2 }

        assertEquals("点名的在前，刚说过话的补上", listOf("c2", "c4"), host.asked)
    }

    @Test
    fun `库里也没有最近发言时由其余成员补位`() {
        val host = RecordingHost()
        val box = box(
            host,
            group = true,
            groupMembers = listOf(
                GroupResponderCandidate(characterId = "c2", name = "小美"),
                GroupResponderCandidate(characterId = "c4", name = "阿力"),
            ),
        )
        box.controller.start()

        box.controller.send("小美你说")
        settleUntil { host.asked.size == 2 }

        assertEquals("点名的人一定在", "c2", host.asked.first())
        assertEquals("两个名额填满且不重复", 2, host.asked.distinct().size)
    }

    @Test
    fun `群里没人可接时消息定稿而不是卡住`() {
        val host = RecordingHost()
        // 群状态里没有成员，库里也补不到候选 → 没人可接
        val box = box(host, group = true)
        box.controller.start()

        box.controller.send("随便说点什么")
        settleUntil { box.state.value.messages.firstOrNull()?.status == MpMessageStatus.SENT }

        assertEquals("没人接就不该去问角色", 0, host.respondCalls)
        val stored = box.state.value.messages
        assertEquals(1, stored.size)
        assertEquals("不能永远停在「发送中」", MpMessageStatus.SENT, stored.single().status)
        assertEquals(MpActorType.USER, stored.single().sender)
        assertNoSwallowedErrors()
    }

    @Test
    fun `页面正在销毁时那一条标成发送失败`() {
        val host = RecordingHost()
        val box = box(host)
        box.controller.close()

        box.controller.send("在吗")
        settleUntil { box.state.value.messages.firstOrNull()?.status == MpMessageStatus.FAILED }

        assertEquals("队列都关了就不该再请求角色", 0, host.respondCalls)
        assertEquals(
            "必须落到「发送失败」，界面上才能指着它重发",
            MpMessageStatus.FAILED,
            box.state.value.messages.single().status,
        )
        assertNoSwallowedErrors()
    }

    @Test
    fun `已经认领过的一轮不会因为重发再跑一次`() {
        val gate = CompletableDeferred<Unit>()
        val host = RecordingHost(gate)
        val box = box(host)
        box.controller.start()

        box.controller.send("在吗")
        settleUntil { host.respondCalls == 1 }
        val first = box.state.value.messages.first()
        assertEquals(1, host.respondCalls)

        // 真实路径是"网络失败 → 用户点重发"；本条测的是认领集合，
        // 失败状态怎么产生由上一条管，不在这里重复造。
        val current = box.state.value
        box.state.value = current.copy(
            messages = current.messages.map {
                if (it.id == first.id) it.copy(status = MpMessageStatus.FAILED) else it
            },
        )

        box.controller.resend(first.id)
        box.controller.resend(first.id)
        // 认领还挂在上一轮上（gate 没放，回复没结算），所以两次重发都不该有下文：
        // 既不再问一次角色，也不该把那条从「发送失败」改回「发送中」看着像在工作。
        Thread.sleep(200)

        assertEquals("已认领的一轮不能被 resend 再跑一次", 1, host.respondCalls)
        assertEquals(
            "状态不能被改回「发送中」，否则用户会以为它在重发",
            MpMessageStatus.FAILED,
            box.state.value.messages.first().status,
        )
        assertNoSwallowedErrors()
    }
}
