package io.zer0.muse.ui

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.data.DrawerHistory
import io.zer0.muse.data.HomeLaunchPreferences
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.intent.LaunchRequests
import io.zer0.muse.ui.chat.ChatAgentState
import io.zer0.muse.ui.chat.ChatSessionState
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.screen.DrawerHomeCanvas
import io.zer0.muse.ui.screen.DrawerHomeLaunch
import io.zer0.muse.ui.screen.drawerShortcut
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class DrawerHomeLaunchTest {
    private val helper = AssistantEntity("helper", "Helper", createdAt = 4L)
    private val room = SessionEntity("room", "Agent", 8L, 9L, assistantId = helper.id, isAgentSession = true)
    private val history = DrawerHistory("space", helper.id, helper.createdAt, room.id)
    private val prefs = HomeLaunchPreferences(HomeLayoutMode.DRAWER, 2, "space", history)
    private val task = prefs.copy(drawerHistory = history.copy(agentSessionId = null))
    private val pending = MutableStateFlow<Int?>(null)
    private val state = MutableStateFlow(
        ChatUiState(
            sessionState = ChatSessionState(isSessionsLoading = false, currentSessionId = "prior-task"),
            agentState = ChatAgentState(isAssistantsLoading = false, assistants = listOf(helper)),
        ),
    )
    private val chat = mockk<ChatViewModel> {
        every { this@mockk.state } returns this@DrawerHomeLaunchTest.state
        every { pendingHomeTab } returns pending
        every { createNewSession() } returns Job().apply { complete() }
        coEvery { openDrawerAssistant(helper.id) } returns true
        coEvery { switchToMessageHandoffAssistant(helper.id, room.id) } returns true
    }
    private val sessions = mockk<SessionRepository> {
        coEvery { getSearchConversation(room.id) } returns room
    }
    private val settings = mockk<SettingsRepository> {
        every { proactiveMessageConfigFlow } returns flowOf(ProactiveMessageConfig(agentId = helper.id))
        every { currentSpaceIdFlow } returns flowOf("space")
    }

    private suspend fun DrawerHomeLaunch.resolve(
        launch: HomeLaunchPreferences = prefs,
        recent: Boolean = false,
        requests: LaunchRequests? = null,
    ) = start(launch, chat, settings, sessions, recent, requests)

    @Test
    fun savedAssistantResumesItsExactRoomOnceEvenWhenTheHiddenClassicTabIsGroups() = runBlocking {
        val start = DrawerHomeLaunch()
        start.resolve()
        start.resolve(task)
        assertTrue(start.ready)
        assertEquals(DrawerHomeCanvas.AGENT, start.canvas.value)
        coVerify(exactly = 1) { chat.switchToMessageHandoffAssistant(helper.id, room.id) }
        coVerify(exactly = 0) { chat.openDrawerAssistant(any()) }
        verify(exactly = 0) { chat.createNewSession() }
    }

    @Test
    fun upgradeWithoutHistoryOpensTheConfiguredAssistantViaItsBinding() = runBlocking {
        val start = DrawerHomeLaunch()
        start.resolve(prefs.copy(drawerHistory = null))
        assertEquals(DrawerHomeCanvas.AGENT, start.canvas.value)
        coVerify(exactly = 1) { chat.openDrawerAssistant(helper.id) }
        verify(exactly = 0) { chat.createNewSession() }
    }

    @Test
    fun ordinaryChatCreatesOnceAcrossRecreationEvenWhileTheFirstOpenIsRunning() = runBlocking {
        val creating = Job()
        every { chat.createNewSession() } returns creating
        val start = DrawerHomeLaunch()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { start.resolve(task) }
        assertFalse(start.ready)
        first.cancelAndJoin()
        assertTrue(creating.isActive)
        creating.complete()
        start.resolve(task)
        start.resolve(task)
        assertTrue(start.ready)
        assertEquals(DrawerHomeCanvas.TASK, start.canvas.value)
        verify(exactly = 1) { chat.createNewSession() }
        coVerify(exactly = 0) { chat.openDrawerAssistant(any()) }
    }

    @Test
    fun activeRequestsAndNotificationTargetsWinBeforeAnyAutomaticSwitch() = runBlocking {
        val requests = mockk<LaunchRequests> { every { head } returns mockk() }
        val start = DrawerHomeLaunch()
        start.resolve(task, requests = requests)
        assertFalse(start.ready)
        pending.value = 1
        start.resolve(task)
        assertEquals(DrawerHomeCanvas.AGENT, start.canvas.value)
        pending.value = 0
        val ordinary = DrawerHomeLaunch()
        ordinary.resolve()
        assertEquals(DrawerHomeCanvas.TASK, ordinary.canvas.value)
        pending.value = null
        DrawerHomeLaunch().resolve(recent = true)
        val fromShare = DrawerHomeLaunch()
        fromShare.noteDirectChat(false)
        fromShare.resolve(task)
        assertEquals(DrawerHomeCanvas.TASK, fromShare.canvas.value)
        verify(exactly = 0) { chat.createNewSession() }
        coVerify(exactly = 0) { chat.switchToMessageHandoffAssistant(any(), any()) }
    }

    @Test
    fun changedSpaceDisabledOrRecreatedAssistantAndUnavailableRoomAreNeverResumed() = runBlocking {
        suspend fun fallback(input: HomeLaunchPreferences = prefs) {
            val start = DrawerHomeLaunch()
            start.resolve(input)
            assertTrue(start.ready)
            assertEquals(DrawerHomeCanvas.TASK, start.canvas.value)
        }
        fallback(prefs.copy(spaceId = "another"))
        every { settings.currentSpaceIdFlow } returns flowOf("changed-before-open")
        fallback()
        every { settings.currentSpaceIdFlow } returns flowOf("space")
        state.value = state.value.copy(assistants = emptyList())
        fallback()
        state.value = state.value.copy(assistants = listOf(helper.copy(enabled = false)))
        fallback()
        state.value = state.value.copy(assistants = listOf(helper.copy(createdAt = 99L)))
        fallback()
        state.value = state.value.copy(assistants = listOf(helper))
        coEvery { sessions.getSearchConversation(room.id) } returns null
        fallback()
        coEvery { sessions.getSearchConversation(room.id) } returns room.copy(archived = true)
        fallback()
        coEvery { sessions.getSearchConversation(room.id) } returns room.copy(assistantId = "other")
        fallback()
        verify(exactly = 8) { chat.createNewSession() }
        coVerify(exactly = 0) { chat.switchToMessageHandoffAssistant(any(), any()) }
    }

    @Test
    fun shortcutUsesVisibleEnabledOwnersOnlyAndPrefersTheActiveChat() {
        val primary = AssistantEntity("default", "Primary")
        val visible = listOf(primary, helper)
        assertEquals(helper, drawerShortcut(visible, helper.id, primary.openingOwner))
        assertEquals(helper, drawerShortcut(visible, null, helper.openingOwner))
        assertEquals(primary, drawerShortcut(visible, null, helper.copy(createdAt = 10L).openingOwner))
        assertEquals(primary, drawerShortcut(listOf(primary), helper.id, helper.openingOwner))
        assertNull(drawerShortcut(listOf(helper.copy(enabled = false)), helper.id, helper.openingOwner))
    }
}
