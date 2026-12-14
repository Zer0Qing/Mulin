package io.zer0.muse.ui.groupchat

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatListEntry
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.schedule.GroupGenerationProgress
import io.zer0.muse.schedule.GroupRoundPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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

/**
 * TEST-03: 群聊 ViewModel — state 生成 + 渲染分发关键路径(分页加载 / 切换群聊 / 乐观发送)的 JVM 单测。
 *
 * 全部依赖注入用 MockK mock;GroupChatViewModel 不触碰 Koin/GlobalContext,可直接 mock 跑通。
 * Robolectric 提供 Context;StandardTestDispatcher 控制 viewModelScope 的 Main 调度。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GroupChatViewModelTest {

    private lateinit var testScheduler: TestCoroutineScheduler
    private lateinit var repository: GroupChatRepository
    private lateinit var scheduler: GroupChatScheduler
    private lateinit var assistantRepository: AssistantRepository
    private lateinit var settings: SettingsRepository
    private lateinit var activityHub: GroupChatActivityHub
    private lateinit var viewModel: GroupChatViewModel
    private lateinit var listObservers: CoroutineScope
    private lateinit var composer: GroupChatComposerStore
    private lateinit var progress: MutableStateFlow<Map<String, GroupGenerationProgress>>

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun chat(id: String, name: String, updatedAt: Long = 0L) = GroupChatEntity(
        id = id,
        name = name,
        memberIdsJson = "[]",
        updatedAt = updatedAt,
    )

    private fun msg(id: String, chatId: String, body: String, ts: Long) = GroupChatMessageEntity(
        id = id,
        chatId = chatId,
        senderType = "assistant",
        senderId = "assistant-a",
        senderName = "助手A",
        body = body,
        timestamp = ts,
    )

    private fun buildViewModel() {
        viewModel = GroupChatViewModel(
            groupChatRepository = repository,
            scheduler = scheduler,
            assistantRepository = assistantRepository,
            settings = settings,
            activityHub = activityHub,
            appContext = context,
            composer = composer,
        )
        listObservers.launch { viewModel.activeList.collect {} }
        testScheduler.advanceUntilIdle()
    }

    private fun GroupChatEntity.asListEntry() = GroupChatListEntry(id, name, memberIdsJson, pinned, createdAt, null)

    private val firstHistoryLimit = GroupChatRepository.INITIAL_PAGE_SIZE + 1
    private val olderHistoryLimit = firstHistoryLimit + GroupChatRepository.LOAD_MORE_PAGE_SIZE

    private fun historyRows(chatId: String, count: Int): List<GroupChatMessageEntity> =
        List(count) { index -> msg("m" + index.toString().padStart(3, '0'), chatId, "Message $index", 1L) }

    private fun observeHistory(chatId: String, rows: List<GroupChatMessageEntity>): MutableStateFlow<List<GroupChatMessageEntity>> {
        val history = MutableStateFlow(rows)
        every { repository.getPagedMessages(chatId, any()) } answers {
            val limit = secondArg<Int>()
            history.map { it.takeLast(limit) }
        }
        return history
    }

    @Before
    fun setup() {
        unmockkAll()
        clearAllMocks()
        testScheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        listObservers = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        composer = GroupChatComposerStore(CoroutineScope(Dispatchers.Main), StandardTestDispatcher(testScheduler))

        repository = mockk<GroupChatRepository>(relaxed = true)
        scheduler = mockk<GroupChatScheduler>(relaxed = true)
        progress = MutableStateFlow(emptyMap())
        every { scheduler.generationProgress } returns progress
        assistantRepository = mockk<AssistantRepository>(relaxed = true)
        settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.multiAgentConfigFlow } returns MutableStateFlow(MultiAgentConfig())
        every { settings.chatPreferencesFlow } returns MutableStateFlow(ChatPreferences())

        // GroupChatActivityHub 是纯内存广播层(无 Android 依赖),用真实实例即可。
        activityHub = GroupChatActivityHub()

        // init 里各观察流默认给空值,避免 collect 到 null 崩溃;具体用例再按需覆盖。
        every { repository.observeListEntries(false) } returns MutableStateFlow(emptyList())
        every { assistantRepository.observeAll } returns MutableStateFlow(emptyList())
        every { repository.observeChat(any()) } returns MutableStateFlow<GroupChatEntity?>(null)
        every { repository.getPagedMessages(any(), any()) } returns MutableStateFlow(emptyList())
    }

    @After
    fun teardown() {
        listObservers.cancel()
        Dispatchers.resetMain()
        unmockkAll()
    }

    /** selectChat 切换群聊 → currentChat 更新为选中群聊(渲染分发核心)。 */
    @Test
    fun `selectChat switches current chat and clears old messages`() {
        val chat1 = chat("chat1", "群一")
        val chat2 = chat("chat2", "群二")
        every { repository.observeListEntries(false) } returns MutableStateFlow(listOf(chat1.asListEntry(), chat2.asListEntry()))
        every { repository.observeChat("chat2") } returns MutableStateFlow(chat2)
        buildViewModel()

        viewModel.selectChat("chat2")
        testScheduler.advanceUntilIdle()

        assertEquals(2, viewModel.activeList.value.entries.size)
        assertEquals("chat2", viewModel.state.value.currentChat?.id)
        assertTrue(viewModel.state.value.currentMessages.isEmpty())
    }

    /** 群聊列表加载:列表投影保持排序(数量/保序)。 */
    @Test
    fun `observeChats maps repository list into state`() {
        val chatNew = chat("chat2", "新群", updatedAt = 200L)
        val chatOld = chat("chat1", "旧群", updatedAt = 100L)
        // 仓库已按 updatedAt 降序返回,VM 应原样透传。
        every { repository.observeListEntries(false) } returns MutableStateFlow(listOf(chatNew.asListEntry(), chatOld.asListEntry()))
        buildViewModel()

        assertEquals(listOf(chatNew.asListEntry(), chatOld.asListEntry()), viewModel.activeList.value.entries)
        assertFalse(viewModel.activeList.value.loading)
    }

    @Test
    fun `loaded older history stays live and expands without duplicates`() {
        val chatId = "chat2"
        val rows = historyRows(chatId, firstHistoryLimit + 1)
        val history = observeHistory(chatId, rows)

        buildViewModel()
        viewModel.selectChat(chatId)
        testScheduler.runCurrent()
        assertEquals(rows.drop(2), viewModel.state.value.currentMessages)
        assertTrue(viewModel.state.value.hasMoreHistory)

        viewModel.loadMoreHistory()
        testScheduler.runCurrent()

        assertEquals(rows, viewModel.state.value.currentMessages)
        assertEquals(2, viewModel.state.value.lastHistoryLoadCount)
        assertFalse(viewModel.state.value.hasMoreHistory)

        val newer = msg("new", chatId, "A new message", 2L)
        history.value = (rows - rows[0]) + newer
        testScheduler.runCurrent()
        assertEquals(rows.drop(1) + newer, viewModel.state.value.currentMessages)
    }

    @Test
    fun `partial and empty history remove deleted source and recovery status`() {
        val source = msg("source", "a", "Original", 1).copy(senderType = "user")
        val recovery = msg("recovery", "a", "Recovery", 2).copy(replyToId = source.id, messageType = "missing_reply")
        val newer = msg("newer", "a", "Newer message", 3)
        val history = observeHistory("a", listOf(source, recovery, newer))
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        viewModel.startSelection(recovery.id)

        history.value = listOf(newer)
        testScheduler.runCurrent()
        assertEquals(listOf(newer), viewModel.state.value.currentMessages)
        assertTrue(viewModel.state.value.selectedMessageIds.isEmpty())

        history.value = emptyList()
        testScheduler.runCurrent()
        assertTrue(viewModel.state.value.currentMessages.isEmpty())
        assertTrue(viewModel.state.value.historyReady)
        assertFalse(viewModel.state.value.hasMoreHistory)

        history.value = listOf(newer)
        testScheduler.runCurrent()
        assertEquals(listOf(newer), viewModel.state.value.currentMessages)
        coVerify(exactly = 0) { repository.getRecentMessagesPaged(any(), any()) }
    }

    @Test
    fun `full history distinguishes deleted rows from displaced rows at the same timestamp`() {
        val rows = historyRows("a", firstHistoryLimit + 4)
        val initial = rows.take(firstHistoryLimit)
        val history = observeHistory("a", initial)
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        assertEquals(initial.drop(1), viewModel.state.value.currentMessages)

        val deleted = listOf(rows[1], rows[15])
        history.value = rows - deleted
        testScheduler.runCurrent()
        assertEquals(rows.drop(1) - deleted, viewModel.state.value.currentMessages)
        assertTrue(viewModel.state.value.hasMoreHistory)
        verify(exactly = 1) { repository.getPagedMessages("a", olderHistoryLimit) }

        history.value = listOf(rows.first())
        testScheduler.runCurrent()
        assertEquals(listOf(rows.first()), viewModel.state.value.currentMessages)
        assertFalse(viewModel.state.value.hasMoreHistory)
    }

    @Test
    fun `a delayed first page cannot replace a newer selection of the same group`() {
        val first = msg("outdated", "a", "Old window", 1)
        val refreshed = msg("current", "a", "Current window", 2)
        var aRequests = 0
        every { repository.getPagedMessages("a", firstHistoryLimit) } answers {
            aRequests += 1
            if (aRequests == 1) {
                flow {
                    withContext(NonCancellable) { delay(1_000) }
                    emit(listOf(first))
                }
            } else {
                MutableStateFlow(listOf(refreshed))
            }
        }
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        viewModel.selectChat("b")
        testScheduler.runCurrent()
        viewModel.selectChat("a")
        testScheduler.advanceUntilIdle()

        assertEquals("a", viewModel.state.value.historyChatId)
        assertTrue(viewModel.state.value.historyReady)
        assertEquals(listOf(refreshed), viewModel.state.value.currentMessages)
    }

    @Test
    fun `switching groups discards a delayed older page`() {
        val historyA = historyRows("a", firstHistoryLimit)
        val messageB = msg("b-latest", "b", "B latest", 3)
        observeHistory("a", historyA)
        observeHistory("b", listOf(messageB))
        every { repository.getPagedMessages("a", olderHistoryLimit) } returns flow {
            withContext(NonCancellable) { delay(1_000) }
            emit(historyA)
        }
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        viewModel.loadMoreHistory()
        testScheduler.runCurrent()
        assertTrue(viewModel.state.value.isLoadingMore)

        viewModel.selectChat("b")
        testScheduler.advanceUntilIdle()

        assertEquals("b", viewModel.state.value.historyChatId)
        assertEquals(listOf(messageB), viewModel.state.value.currentMessages)
        assertFalse(viewModel.state.value.isLoadingMore)
        assertFalse(viewModel.state.value.historyLoadFailed)
    }

    @Test
    fun `failed older request leaves its earlier page available for retry`() {
        val rows = historyRows("a", firstHistoryLimit)
        observeHistory("a", rows)
        every { repository.getPagedMessages("a", olderHistoryLimit) } returns flow {
            throw java.io.IOException("Read failed")
        }
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        viewModel.loadMoreHistory()
        testScheduler.runCurrent()

        assertTrue(viewModel.state.value.hasMoreHistory)
        assertTrue(viewModel.state.value.historyLoadFailed)
        assertFalse(viewModel.state.value.isLoadingMore)
        assertEquals(rows.drop(1), viewModel.state.value.currentMessages)

        every { repository.getPagedMessages("a", olderHistoryLimit) } returns MutableStateFlow(rows)
        viewModel.loadMoreHistory()
        testScheduler.runCurrent()

        assertEquals(rows, viewModel.state.value.currentMessages)
        assertFalse(viewModel.state.value.historyLoadFailed)
        assertFalse(viewModel.state.value.hasMoreHistory)
    }

    /** 状态重置:切换群聊后旧群聊消息被清空(防跨群聊串扰)。 */
    @Test
    fun `switching chat resets previous chat messages`() {
        val chat2 = chat("chat2", "群二")
        val chat3 = chat("chat3", "群三")
        every { repository.observeListEntries(false) } returns MutableStateFlow(listOf(chat2.asListEntry(), chat3.asListEntry()))
        every { repository.observeChat(any()) } returns MutableStateFlow<GroupChatEntity?>(null)

        observeHistory("chat2", listOf(msg("a", "chat2", "hi", 100L), msg("b", "chat2", "yo", 200L)))

        buildViewModel()
        viewModel.selectChat("chat2")
        testScheduler.advanceUntilIdle()
        assertEquals(2, viewModel.state.value.currentMessages.size)

        viewModel.selectChat("chat3")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.currentMessages.isEmpty())
        assertFalse(viewModel.state.value.hasMoreHistory)
    }

    @Test
    fun `old search completions cannot replace newer results or reopen dismissed results`() {
        val current = msg("latest", "chat2", "new search", 2)
        coEvery { repository.searchMessages("chat2", "old", any()) } coAnswers {
            withContext(NonCancellable) { delay(1000) }
            listOf(msg("old", "chat2", "old search", 1))
        }
        coEvery { repository.searchMessages("chat2", "new", any()) } returns listOf(current)
        buildViewModel()
        viewModel.selectChat("chat2")
        testScheduler.advanceUntilIdle()

        viewModel.searchMessages("old")
        testScheduler.advanceTimeBy(300)
        viewModel.searchMessages("new")
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(current), viewModel.state.value.searchResults)
        assertFalse(viewModel.state.value.isSearching)

        viewModel.searchMessages("old")
        testScheduler.advanceTimeBy(300)
        viewModel.clearSearch()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.searchResults.isEmpty())
        assertFalse(viewModel.state.value.isSearching)
    }

    @Test
    fun `search failures are distinguishable from no matches and clear on retry`() {
        coEvery { repository.searchMessages("chat2", "term", any()) } throws java.io.IOException("Unavailable")
        buildViewModel()
        viewModel.selectChat("chat2")
        testScheduler.advanceUntilIdle()

        viewModel.searchMessages("term")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.searchFailed)
        assertFalse(viewModel.state.value.isSearching)

        coEvery { repository.searchMessages("chat2", "term", any()) } returns emptyList()
        viewModel.searchMessages("term")
        testScheduler.advanceUntilIdle()
        assertFalse(viewModel.state.value.searchFailed)
        assertTrue(viewModel.state.value.searchResults.isEmpty())
    }

    @Test
    fun `composer stays intact while saving and clears only after a single acknowledgement`() {
        val chatId = "chat2"
        val file = FileAttachment("Report.txt", "text/plain", storageId = "report")
        val images = listOf("test-image")
        val saved = CompletableDeferred<Boolean>()
        coEvery { scheduler.submitUserMessage(chatId, "  你好呀  ", images, listOf(file), any(), any()) } coAnswers { saved.await() }
        buildViewModel()
        viewModel.selectChat(chatId)
        testScheduler.runCurrent()
        composer.update(chatId) { it.copy(images = images, files = listOf(file)) }
        viewModel.updateInput(chatId, "  你好呀  ")

        assertTrue(viewModel.sendMessage(chatId))
        assertFalse(viewModel.sendMessage(chatId))
        testScheduler.runCurrent()
        assertTrue(viewModel.state.value.sendingMessage)
        assertEquals("  你好呀  ", viewModel.state.value.inputText)
        assertEquals(listOf(file), viewModel.state.value.pendingFileAttachments)
        assertTrue(viewModel.state.value.currentMessages.isEmpty())

        saved.complete(true)
        testScheduler.advanceUntilIdle()
        assertFalse(viewModel.state.value.sendingMessage)
        assertEquals("", viewModel.state.value.inputText)
        assertTrue(viewModel.state.value.pendingFileAttachments.isEmpty())
        coVerify(exactly = 1) { scheduler.submitUserMessage(chatId, "  你好呀  ", images, listOf(file), any(), any()) }
        coVerify(exactly = 0) { repository.removeDraftAttachment(any(), any()) }
    }

    @Test
    fun `a selected file is sent once to the group after its import finishes`() {
        val uri = Uri.parse("content://documents/recording")
        val file = FileAttachment("Recording.wav", "audio/wav", storageId = "recording")
        val imported = CompletableDeferred<FileAttachment>()
        coEvery { repository.importAttachment("a", uri, any()) } coAnswers { imported.await() }
        coEvery { scheduler.submitUserMessage("a", "Group draft", emptyList(), listOf(file), any(), any()) } returns true
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        val recipient = checkNotNull(viewModel.visualAttachmentRecipient("a"))
        viewModel.updateInput("a", "Group draft")
        viewModel.addSelectedFile(recipient, uri)
        viewModel.addSelectedFile(recipient, uri)
        testScheduler.runCurrent()

        assertTrue(viewModel.state.value.readingAttachment)
        assertFalse(viewModel.sendMessage("a"))
        assertNull(viewModel.addSelectedMedia(recipient, listOf(uri)))
        imported.complete(file)
        testScheduler.runCurrent()

        assertFalse(viewModel.state.value.readingAttachment)
        assertEquals(listOf(file), viewModel.state.value.pendingFileAttachments)
        assertTrue(viewModel.sendMessage("a"))
        assertFalse(viewModel.sendMessage("a"))
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.pendingFileAttachments.isEmpty())
        coVerify(exactly = 1) { repository.importAttachment("a", uri, any()) }
        coVerify(exactly = 1) { scheduler.submitUserMessage("a", "Group draft", emptyList(), listOf(file), any(), any()) }
    }

    @Test
    fun `distinct files queue in selection order while repeated URIs are skipped`() {
        val firstUri = Uri.parse("content://documents/first")
        val secondUri = Uri.parse("content://documents/second")
        val first = FileAttachment("First.txt", "text/plain", storageId = "first")
        val second = FileAttachment("Second.txt", "text/plain", storageId = "second")
        val firstImport = CompletableDeferred<FileAttachment>()
        val secondImport = CompletableDeferred<FileAttachment>()
        coEvery { repository.importAttachment("a", firstUri, any()) } coAnswers { firstImport.await() }
        coEvery { repository.importAttachment("a", secondUri, any()) } coAnswers { secondImport.await() }
        coEvery { scheduler.submitUserMessage("a", "Group draft", emptyList(), listOf(first, second), any(), any()) } returns true
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        val recipient = checkNotNull(viewModel.visualAttachmentRecipient("a"))
        viewModel.updateInput("a", "Group draft")

        viewModel.addSelectedFile(recipient, firstUri)
        viewModel.addSelectedFile(recipient, secondUri)
        viewModel.addSelectedFile(recipient, secondUri)
        testScheduler.runCurrent()
        coVerify(exactly = 1) { repository.importAttachment("a", firstUri, any()) }
        coVerify(exactly = 0) { repository.importAttachment("a", secondUri, any()) }

        firstImport.complete(first)
        testScheduler.runCurrent()
        assertTrue(viewModel.state.value.readingAttachment)
        assertEquals(listOf(first), viewModel.state.value.pendingFileAttachments)
        assertFalse(viewModel.sendMessage("a"))

        secondImport.complete(second)
        testScheduler.runCurrent()
        assertFalse(viewModel.state.value.readingAttachment)
        assertEquals(listOf(first, second), viewModel.state.value.pendingFileAttachments)
        assertTrue(viewModel.sendMessage("a"))
        assertFalse(viewModel.sendMessage("a"))
        testScheduler.advanceUntilIdle()
        coVerify(exactly = 1) { repository.importAttachment("a", firstUri, any()) }
        coVerify(exactly = 1) { repository.importAttachment("a", secondUri, any()) }
        coVerify(exactly = 1) { scheduler.submitUserMessage("a", "Group draft", emptyList(), listOf(first, second), any(), any()) }
    }

    @Test
    fun `attachments from an old picker are discarded across group switches`() {
        val uri = Uri.parse("content://documents/report")
        val file = FileAttachment("Report.txt", "text/plain", storageId = "report")
        val imported = CompletableDeferred<FileAttachment>()
        coEvery { repository.importAttachment("a", uri, any()) } coAnswers { imported.await() }
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        val originalRecipient = checkNotNull(viewModel.visualAttachmentRecipient("a"))
        viewModel.addSelectedFile(originalRecipient, uri)
        testScheduler.runCurrent()

        viewModel.selectChat("b")
        testScheduler.runCurrent()
        assertFalse(viewModel.state.value.readingAttachment)
        viewModel.addSelectedFile(originalRecipient, uri)
        assertNull(viewModel.addSelectedMedia(originalRecipient, listOf(uri)))
        imported.complete(file)
        testScheduler.runCurrent()
        assertTrue(viewModel.state.value.pendingFileAttachments.isEmpty())
        assertTrue(composer.read("a").files.isEmpty())

        viewModel.selectChat("a")
        testScheduler.runCurrent()
        assertNull(viewModel.addSelectedMedia(originalRecipient, listOf(uri)))
        coVerify(exactly = 1) { repository.importAttachment("a", uri, any()) }
        coVerify(exactly = 1) { repository.removeDraftAttachment("a", file) }
        coVerify(exactly = 0) { repository.importAttachment("b", any(), any()) }
    }

    @Test
    fun `failed send stays with its original group when the page changes`() {
        val file = FileAttachment("Report.txt", "text/plain", storageId = "report")
        val saved = CompletableDeferred<Boolean>()
        coEvery { scheduler.submitUserMessage("a", any(), any(), any(), any(), any()) } coAnswers { saved.await() }
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        composer.update("a") { it.copy(files = listOf(file), images = listOf("test-image")) }
        viewModel.updateInput("a", "Draft A")
        assertTrue(viewModel.sendMessage("a"))
        testScheduler.runCurrent()

        viewModel.selectChat("b")
        assertEquals("", viewModel.state.value.inputText)
        assertTrue(viewModel.state.value.pendingFileAttachments.isEmpty())
        testScheduler.runCurrent()
        viewModel.updateInput("b", "Draft B")
        saved.complete(false)
        testScheduler.advanceUntilIdle()
        assertEquals("Draft B", viewModel.state.value.inputText)
        assertFalse(viewModel.state.value.sendFailed)

        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        assertEquals("Draft A", viewModel.state.value.inputText)
        assertEquals(listOf(file), viewModel.state.value.pendingFileAttachments)
        assertEquals(listOf("test-image"), viewModel.state.value.pendingImages)
        assertTrue(viewModel.state.value.sendFailed)
        assertFalse(viewModel.state.value.sendingMessage)
        coVerify(exactly = 0) { repository.removeDraftAttachment(any(), any()) }

        coEvery { scheduler.submitUserMessage("a", "Draft A", listOf("test-image"), listOf(file), any(), any()) } returns true
        assertTrue(viewModel.sendMessage("a"))
        testScheduler.advanceUntilIdle()
        assertEquals("", viewModel.state.value.inputText)
        assertFalse(viewModel.state.value.sendFailed)
    }

    @Test
    fun `sending a card does not include or clear the open composer draft`() {
        val file = FileAttachment("Report.txt", "text/plain", storageId = "report")
        coEvery { scheduler.submitUserMessage("a", "Confirm card", emptyList(), emptyList(), any(), any()) } returns true
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        composer.update("a") { it.copy(text = "Unsent text", files = listOf(file)) }

        assertTrue(viewModel.sendCardMessage("a", "Confirm card"))
        testScheduler.advanceUntilIdle()

        assertEquals("Unsent text", viewModel.state.value.inputText)
        assertEquals(listOf(file), viewModel.state.value.pendingFileAttachments)
        assertFalse(viewModel.state.value.sendFailed)
        coVerify(exactly = 1) { scheduler.submitUserMessage("a", "Confirm card", emptyList(), emptyList(), any(), any()) }
    }

    @Test
    fun `a spoken turn preserves the group draft and cannot cross a group switch`() {
        val file = FileAttachment("Report.txt", "text/plain", storageId = "report")
        every { repository.observeChat("a") } returns MutableStateFlow(chat("a", "Group A"))
        every { repository.observeChat("b") } returns MutableStateFlow(chat("b", "Group B"))
        coEvery { scheduler.submitUserMessage("a", "Spoken message", emptyList(), emptyList(), any(), any()) } returns true
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.advanceUntilIdle()
        composer.update("a") { it.copy(text = "Unsent text", images = listOf("draft-image"), files = listOf(file)) }
        val recipient = checkNotNull(viewModel.composerSpeechRecipient("a"))

        assertTrue(viewModel.sendComposerSpeech("a", recipient, " Spoken message "))
        testScheduler.advanceUntilIdle()
        assertEquals("Unsent text", viewModel.state.value.inputText)
        assertEquals(listOf("draft-image"), viewModel.state.value.pendingImages)
        assertEquals(listOf(file), viewModel.state.value.pendingFileAttachments)
        coVerify(exactly = 1) { scheduler.submitUserMessage("a", "Spoken message", emptyList(), emptyList(), any(), any()) }

        val abandoned = checkNotNull(viewModel.composerSpeechRecipient("a"))
        viewModel.selectChat("b")
        testScheduler.advanceUntilIdle()
        assertFalse(viewModel.sendComposerSpeech("a", abandoned, "Late transcript"))
        assertFalse(viewModel.sendComposerSpeech("b", abandoned, "Late transcript"))
        viewModel.selectChat("a")
        testScheduler.advanceUntilIdle()
        assertFalse(viewModel.sendComposerSpeech("a", abandoned, "Late transcript"))
        coVerify(exactly = 0) { scheduler.submitUserMessage(any(), "Late transcript", any(), any(), any(), any()) }
    }

    @Test
    fun `a queued send that crossed database restore leaves its draft unsent`() {
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.runCurrent()
        viewModel.updateInput("a", "Keep this draft")
        assertTrue(viewModel.sendMessage("a"))
        assertTrue(ProcessWriteGate.begin())
        ProcessWriteGate.end()

        testScheduler.advanceUntilIdle()

        assertEquals("Keep this draft", viewModel.state.value.inputText)
        assertTrue(viewModel.state.value.sendFailed)
        coVerify(exactly = 0) { scheduler.submitUserMessage(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `the cleared live draft stays until history arrives and never follows the next speaker`() {
        val history = MutableStateFlow<List<GroupChatMessageEntity>>(emptyList())
        every { repository.getPagedMessages("a", any()) } returns history
        val run = GroupGenerationProgress("a", "a:round", currentSpeakerId = "assistant-a")
        buildViewModel()
        viewModel.selectChat("a")
        progress.value = mapOf("round-a" to run)
        testScheduler.advanceUntilIdle()
        assertEquals(GroupLiveReplyPhase.WAITING, viewModel.state.value.liveReplyFor("a")?.phase)

        activityHub.updateStreamingContent("a", "First response")
        testScheduler.runCurrent()
        activityHub.clearStreamingContent("a")
        testScheduler.runCurrent()
        assertEquals("First response", viewModel.state.value.liveReplyFor("a")?.content)

        history.value = listOf(msg("first", "a", "First response", System.currentTimeMillis()))
        testScheduler.runCurrent()
        assertEquals(null, viewModel.state.value.liveReplyFor("a"))

        progress.value = mapOf("round-a" to run.copy(currentSpeakerId = "assistant-b"))
        testScheduler.runCurrent()
        val second = viewModel.state.value.liveReplyFor("a")
        assertEquals(GroupLiveReplyPhase.WAITING, second?.phase)
        assertEquals("assistant-b", second?.speakerId)
        assertEquals(null, second?.content)
    }

    @Test
    fun `overlapping runs cannot relabel a private draft as a public reply`() {
        val whisper = GroupGenerationProgress("a", "a:whisper", currentSpeakerId = "assistant-a", whisper = true)
        val discussion = GroupGenerationProgress("a", "a:round", currentSpeakerId = "assistant-b")
        buildViewModel()
        viewModel.selectChat("a")
        progress.value = mapOf("whisper" to whisper)
        activityHub.updateStreamingContent("a", "Private response")
        testScheduler.advanceUntilIdle()
        assertEquals("Private response", viewModel.state.value.liveReplyFor("a")?.content)

        progress.value = mapOf("whisper" to whisper, "public" to discussion)
        testScheduler.runCurrent()
        assertEquals(null, viewModel.state.value.liveReplyFor("a")?.content)

        progress.value = mapOf("public" to discussion)
        testScheduler.runCurrent()
        assertEquals(null, viewModel.state.value.liveReplyFor("a")?.content)
        assertEquals("assistant-b", viewModel.state.value.liveReplyFor("a")?.speakerId)

        activityHub.updateStreamingContent("a", "Public response")
        testScheduler.runCurrent()
        assertEquals("Public response", viewModel.state.value.liveReplyFor("a")?.content)
    }

    @Test
    fun `switching and reopening groups binds controls to each current run`() {
        progress.value = mapOf(
            "round-a" to GroupGenerationProgress(
                "a", "a:round", upcomingSpeakerNames = listOf("Next"),
                roundPhase = GroupRoundPhase.PAUSED,
            ),
            "summary-b" to GroupGenerationProgress("b", "b:summary"),
        )
        activityHub.updateStreamingContent("b", "Reply in group B")
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.isAgentResponding)
        assertEquals("round-a", viewModel.state.value.roundId)
        assertEquals(GroupRoundPhase.PAUSED, viewModel.state.value.roundPhase)
        viewModel.resumeRound("a", "round-a")
        verify(exactly = 1) { scheduler.resumeRound("a", "round-a") }

        viewModel.selectChat("b")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.state.value.isAgentResponding)
        assertEquals("Reply in group B", viewModel.state.value.streamingContent)
        assertEquals(setOf("summary-b"), viewModel.state.value.activeGenerationIds)
        assertEquals(null, viewModel.state.value.roundPhase)
        viewModel.stopGeneration("a", setOf("round-a"))
        verify(exactly = 0) { scheduler.stopVisibleGenerations("a", any()) }
        viewModel.stopGeneration("b", setOf("summary-b"))
        verify(exactly = 1) { scheduler.stopVisibleGenerations("b", setOf("summary-b")) }

        progress.value = progress.value - "summary-b"
        buildViewModel()
        viewModel.selectChat("a")
        testScheduler.advanceUntilIdle()
        assertEquals(GroupRoundPhase.PAUSED, viewModel.state.value.roundPhase)
        assertEquals(listOf("Next"), viewModel.state.value.upcomingSpeakers)
        assertEquals(null, viewModel.state.value.streamingContent)
    }
}
