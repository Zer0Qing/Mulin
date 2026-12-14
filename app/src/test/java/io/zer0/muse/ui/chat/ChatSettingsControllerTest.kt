package io.zer0.muse.ui.chat

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatSettingsControllerTest {

    private class ScopedAccessor(
        initial: ChatUiState,
        override val coroutineScope: CoroutineScope,
    ) : ChatStateAccessor {
        private val state = MutableStateFlow(initial)
        override val snapshot: ChatUiState get() = state.value
        override fun update(transform: (ChatUiState) -> ChatUiState) = state.update(transform)
        override val messagesSnapshot: List<UIMessage> get() = emptyList()
        override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) = Unit
    }

    private fun controller(
        scope: CoroutineScope,
        state: ChatUiState = ChatUiState(),
        settings: SettingsRepository = mockk(relaxed = true),
    ): Pair<ChatSettingsController, ScopedAccessor> {
        val accessor = ScopedAccessor(state, scope)
        return ChatSettingsController(
            accessor, settings, mockk(relaxed = true), mockk<SessionModelSelectionStore>(relaxed = true),
        ) to accessor
    }

    @Test
    fun exactSelectionRejectsRevokedOriginBeforePersisting() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val original = ChatUiState().copy(currentSessionId = "a", activeProviderId = "old", selectedModelId = "shared")
        val (controller, accessor) = controller(this, original, settings)

        assertFalse(controller.saveExactSessionModel("a", ModelReference("chosen", "shared")) { false })
        coVerify(exactly = 0) { settings.saveSessionModelPair(any(), any(), any()) }
        assertEquals("old", accessor.snapshot.activeProviderId)
    }

    @Test
    fun exactSelectionCommitsOnlyTheValidatedSessionPair() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val original = ChatUiState().copy(currentSessionId = "a", activeProviderId = "old", selectedModelId = "shared")
        val (controller, accessor) = controller(this, original, settings)

        assertTrue(controller.saveExactSessionModel("a", ModelReference("chosen", "shared")) { true })
        coVerify(exactly = 1) { settings.saveSessionModelPair("a", "chosen", "shared") }
        coVerify(exactly = 0) { settings.saveDefaultChatModel(any(), any()) }
        assertEquals("chosen", accessor.snapshot.activeProviderId)
        assertEquals("shared", accessor.snapshot.selectedModelId)
    }

    @Test
    fun inheritAssistantClearsBothSessionOverrides() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val original = ChatUiState().copy(currentSessionId = "a", activeProviderId = "old", selectedModelId = "shared")
        val (controller, accessor) = controller(this, original, settings)
        controller.setSelectedModel(null, null)
        advanceUntilIdle()
        coVerify(exactly = 1) { settings.saveSessionModelPair("a", null, null) }
        assertEquals(null, accessor.snapshot.activeProviderId)
        assertEquals(null, accessor.snapshot.selectedModelId)
    }

    @Test
    fun disabledProviderCannotReplaceSessionOverrides() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val model = io.zer0.ai.core.Model("same", providerId = "disabled")
        val disabled = io.zer0.ai.core.ProviderConfig("disabled", "Disabled", enabled = false, models = listOf(model))
        val state = ChatUiState().copy(currentSessionId = "session", providers = listOf(disabled))
        val (controller, accessor) = controller(this, state, settings)
        controller.setActiveProvider(disabled.id)
        controller.setSelectedModel(model.id, disabled.id)
        advanceUntilIdle()
        coVerify(exactly = 0) { settings.saveSessionModelPair(any(), any(), any()) }
        assertEquals(state.activeProviderId, accessor.snapshot.activeProviderId)
    }

    @Test
    fun aDelayedModelWriteCannotChangeTheNextConversation() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val saved = CompletableDeferred<Unit>()
        coEvery { settings.saveSessionModelPair("a", "pa", "ma") } coAnswers { saved.await() }
        val (controller, accessor) = controller(
            this,
            ChatUiState().copy(
                currentSessionId = "a",
                providers = listOf(
                    io.zer0.ai.core.ProviderConfig("pa", "pa", models = listOf(io.zer0.ai.core.Model("ma", providerId = "pa"))),
                ),
            ),
            settings,
        )
        controller.setSelectedModel("ma", "pa")
        advanceUntilIdle()
        accessor.update { it.copy(currentSessionId = "b", activeProviderId = "pb", selectedModelId = "mb") }
        saved.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { settings.saveSessionModelPair("a", "pa", "ma") }
        assertEquals("mb", accessor.snapshot.selectedModelId)
        assertEquals("pb", accessor.snapshot.activeProviderId)
    }

    @Test
    fun failedModelSaveKeepsBothOriginalValues() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.saveSessionModelPair("a", "new", "new") } throws IllegalStateException("write")
        val original = ChatUiState().copy(
            currentSessionId = "a",
            providers = listOf(
                io.zer0.ai.core.ProviderConfig("new", "new", models = listOf(io.zer0.ai.core.Model("new", providerId = "new"))),
            ),
            activeProviderId = "p",
            selectedModelId = "m",
        )
        val (controller, accessor) = controller(this, original, settings)
        controller.setSelectedModel("new", "new")
        advanceUntilIdle()
        assertEquals("p", accessor.snapshot.activeProviderId)
        assertEquals("m", accessor.snapshot.selectedModelId)
    }

    @Test
    fun selectingThePromotedModelStoresItsExactProviderEvenWhenTheIdIsShared() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val providers = listOf("old", "chosen").map { id ->
            io.zer0.ai.core.ProviderConfig(id, id, models = listOf(io.zer0.ai.core.Model("shared", providerId = id)))
        }
        val state = ChatUiState().copy(
            isAgentMode = true,
            agentSessionId = "agent",
            activeProviderId = "old",
            selectedModelId = "shared",
            providers = providers,
        )
        val (controller, accessor) = controller(this, state, settings)
        controller.setSelectedModel("shared", "chosen")
        advanceUntilIdle()
        coVerify(exactly = 1) { settings.saveSessionModelPair("agent", "chosen", "shared") }
        assertEquals("chosen", accessor.snapshot.activeProviderId)
        assertEquals("shared", accessor.snapshot.selectedModelId)
    }

    @Test
    fun `toggleDrawer sets drawer open`() = runTest {
        val (c, accessor) = controller(this)
        c.toggleDrawer(true)
        assertTrue(accessor.snapshot.isDrawerOpen)
    }

    @Test
    fun `toggleDrawMode toggles draw mode`() = runTest {
        val (c, accessor) = controller(this)
        c.toggleDrawMode()
        assertTrue(accessor.snapshot.isDrawMode)
        c.toggleDrawMode()
        assertFalse(accessor.snapshot.isDrawMode)
    }

    @Test
    fun `clearToast clears toast`() = runTest {
        val (c, accessor) = controller(this, ChatUiState().copy(toast = "hi"))
        c.clearToast()
        assertTrue(accessor.snapshot.toast == null)
    }

    @Test
    fun `setToolModel delegates to settings`() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val (c, _) = controller(this, settings = settings)
        c.setToolModel("m1")
        advanceUntilIdle()
        coVerify { settings.saveToolModel("m1") }
    }

    @Test
    fun `web search switch saves both requested values`() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val off = WebSearchConfig(enabled = false, mode = WebSearchMode.OFF)
        val (controller, accessor) = controller(this, ChatUiState().copy(webSearchConfig = off), settings)

        controller.setWebSearchEnabled(true)
        advanceUntilIdle()
        val on = off.copy(enabled = true, mode = WebSearchMode.AUTO)
        coVerify(exactly = 1) { settings.updateWebSearchConfig(match { it(off) == on }) }
        assertTrue(accessor.snapshot.webSearchEnabled)
        assertEquals(on, accessor.snapshot.webSearchConfig)

        controller.setWebSearchEnabled(false)
        advanceUntilIdle()
        coVerify(exactly = 1) { settings.updateWebSearchConfig(match { it(on) == off }) }
        assertFalse(accessor.snapshot.webSearchEnabled)
        assertEquals(off, accessor.snapshot.webSearchConfig)
    }

    @Test
    fun `failed web search save keeps the previous setting`() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.updateWebSearchConfig(any()) } throws IllegalStateException("write failed")
        val off = WebSearchConfig(enabled = false, mode = WebSearchMode.OFF)
        val (controller, accessor) = controller(this, ChatUiState().copy(webSearchConfig = off), settings)

        controller.setWebSearchEnabled(true)
        advanceUntilIdle()

        assertFalse(accessor.snapshot.webSearchEnabled)
        assertEquals(off, accessor.snapshot.webSearchConfig)
    }
}
