package io.zer0.muse.ui.groupchat

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatListEntry
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.schedule.GroupGenerationProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 群聊 ViewModel 的 UI 状态流异常收敛回归。
 *
 * 背景：init 里的 `viewModelScope.launch { flow.collect { } }` 此前没有任何异常防线。
 * 上游（Room/DataStore）抛错、或 collect 块自身抛错，都会变成未捕获协程异常：
 * 真机可能崩进程；测试里会泄漏成下一个用例的 `UncaughtExceptionsBeforeTest`
 * （WorkspaceBoundaryTest 因此 flaky）。
 *
 * 这里用 StandardTestDispatcher 跑真实的 viewModelScope：如果异常没被收敛，
 * 测试调度器会把它当成未捕获异常抛出来，用例直接红。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GroupChatUpstreamGuardTest {

    private lateinit var testScheduler: TestCoroutineScheduler
    private lateinit var repository: GroupChatRepository
    private lateinit var scheduler: GroupChatScheduler
    private lateinit var assistantRepository: AssistantRepository
    private lateinit var settings: SettingsRepository
    private lateinit var activityHub: GroupChatActivityHub
    private lateinit var listObservers: CoroutineScope

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun msg(id: String, chatId: String, body: String, ts: Long) = GroupChatMessageEntity(
        id = id,
        chatId = chatId,
        senderType = "assistant",
        senderId = "assistant-a",
        senderName = "助手A",
        body = body,
        timestamp = ts,
    )

    @Before
    fun setup() {
        unmockkAll()
        clearAllMocks()
        testScheduler = TestCoroutineScheduler()
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        listObservers = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        repository = mockk(relaxed = true)
        scheduler = mockk(relaxed = true)
        assistantRepository = mockk(relaxed = true)
        settings = mockk(relaxed = true)
        every { settings.multiAgentConfigFlow } returns MutableStateFlow(MultiAgentConfig())
        every { settings.chatPreferencesFlow } returns MutableStateFlow(ChatPreferences())
        activityHub = GroupChatActivityHub()

        // 默认全部流正常，具体用例再覆盖成会抛错的流。
        every { repository.observeListEntries(false) } returns MutableStateFlow(emptyList())
        every { assistantRepository.observeAll } returns MutableStateFlow(emptyList())
        every { repository.observeChat(any()) } returns MutableStateFlow<GroupChatEntity?>(null)
        every { repository.getPagedMessages(any(), any()) } returns MutableStateFlow(emptyList())
        // relaxed mock 的 StateFlow 取值会抛 KotlinNothingValueException，这里给真 StateFlow。
        every { scheduler.generationProgress } returns MutableStateFlow(emptyMap())
    }

    @After
    fun teardown() {
        listObservers.cancel()
        Dispatchers.resetMain()
        unmockkAll()
    }

    private fun buildViewModel(): GroupChatViewModel {
        val vm = GroupChatViewModel(
            groupChatRepository = repository,
            scheduler = scheduler,
            assistantRepository = assistantRepository,
            settings = settings,
            activityHub = activityHub,
            appContext = context,
            composer = GroupChatComposerStore(CoroutineScope(Dispatchers.Main), Dispatchers.Main),
        )
        listObservers.launch { vm.activeList.collect {} }
        testScheduler.advanceUntilIdle()
        return vm
    }

    /** 上游直接抛错：整条收集流被收敛，进程/测试都不该收到未捕获异常。 */
    @Test
    fun `throwing upstream flow does not leak an uncaught exception`() {
        every { repository.observeListEntries(false) } returns flow { throw IllegalStateException("room exploded") }

        val vm = buildViewModel()

        // 收集器已结束，state 保持默认值而不是崩掉。
        assertTrue(vm.activeList.value.entries.isEmpty())
    }

    /** 一条流挂掉不能连累其他流：助手列表仍能正常刷进 state。 */
    @Test
    fun `one failing collector does not stop the others`() {
        every { repository.observeListEntries(false) } returns flow { throw IllegalStateException("room exploded") }
        every { assistantRepository.observeAll } returns MutableStateFlow(
            listOf(AssistantEntity(id = "assistant-a", name = "助手A")),
        )

        val vm = buildViewModel()

        assertEquals("群聊列表流失败不影响助手列表流", 1, vm.state.value.assistants.size)
        assertTrue(vm.activeList.value.failed)
        assertEquals(false, vm.activeList.value.loading)

        val recovered = GroupChatListEntry("restored", "Recovered", "[]", false, 1L, null)
        every { repository.observeListEntries(false) } returns MutableStateFlow(listOf(recovered))
        vm.retryGroupList(archived = false)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(recovered), vm.activeList.value.entries)
        assertEquals(false, vm.activeList.value.failed)
    }

    @Test
    fun `a failed initial observation can be retried and continues observing deletions`() {
        val chatId = "chat1"
        every { repository.observeListEntries(false) } returns MutableStateFlow(listOf(GroupChatListEntry(chatId, "群一", "[]", false, 1L, null)))
        every { repository.getPagedMessages(chatId, any()) } returns flow {
            throw IllegalStateException("paged query failed")
        }

        val vm = buildViewModel()
        vm.selectChat(chatId)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.state.value.historyLoadFailed)
        assertTrue(vm.state.value.currentMessages.isEmpty())

        val message = msg("m1", chatId, "hello", 1L)
        val observed = MutableStateFlow(listOf(message))
        every { repository.getPagedMessages(chatId, any()) } returns observed
        vm.retryInitialHistory()
        testScheduler.runCurrent()
        assertEquals(listOf(message), vm.state.value.currentMessages)
        assertEquals(false, vm.state.value.historyLoadFailed)

        observed.value = emptyList()
        testScheduler.runCurrent()
        assertTrue(vm.state.value.currentMessages.isEmpty())
    }

    @Test
    fun `throwing generation projection does not leak an uncaught exception`() {
        val broken = mockk<GroupGenerationProgress>()
        every { broken.chatId } returns "a"
        every { broken.stopping } throws IllegalStateException("progress unavailable")
        every { scheduler.generationProgress } returns MutableStateFlow(mapOf("run" to broken))
        every { assistantRepository.observeAll } returns MutableStateFlow(
            listOf(AssistantEntity(id = "assistant-a", name = "助手A")),
        )
        val vm = buildViewModel()
        vm.selectChat("a")
        testScheduler.advanceUntilIdle()

        assertEquals(1, vm.state.value.assistants.size)
        assertEquals(false, vm.state.value.isAgentResponding)
    }
}
