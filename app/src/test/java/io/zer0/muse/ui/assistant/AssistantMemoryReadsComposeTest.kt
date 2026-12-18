package io.zer0.muse.ui.assistant

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.settings.SETTINGS_SCROLL_CONTAINER_TAG
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h880dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantMemoryReadsComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val currentAssistant = mutableStateOf("a")
    private val currentSpace = MutableStateFlow("home")
    private val firstOwner = MemoryScopeKey("a", "a", "home")
    private val facts = mockk<FactStore>()
    private val pins = mockk<PinnedMemoryStore>()

    @Test
    fun loadingAndSwitchingScopesNeverDisplayAnOldCountOrFalseEmptyState() {
        val firstFacts = CompletableDeferred<List<FactStore.Fact>>()
        val firstPins = CompletableDeferred<List<PinnedMemoryStore.PinnedEntry>>()
        val workFacts = CompletableDeferred<List<FactStore.Fact>>()
        val otherFacts = CompletableDeferred<List<FactStore.Fact>>()
        coEvery { facts.getByScopeAndSpace("a", "home", true) } coAnswers { firstFacts.await() }
        coEvery { facts.getByScopeAndSpace("a", "work", true) } coAnswers { workFacts.await() }
        coEvery { facts.getByScopeAndSpace("b", "work", true) } coAnswers { otherFacts.await() }
        coEvery { pins.getForScope(firstOwner, false, true) } coAnswers { firstPins.await() }
        coEvery { pins.getForScope(firstOwner.copy(spaceId = "work"), false, true) } returns emptyList()
        coEvery { pins.getForScope(MemoryScopeKey("b", "b", "work"), false, true) } returns emptyList()
        showPage()

        scrollTo("assistant_pinned_memories")
        compose.onNodeWithText(label(R.string.assistant_detail_pinned_memory_heading)).assertIsDisplayed()
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText(label(R.string.assistant_detail_saved_memory_heading)).assertIsDisplayed()
        compose.onAllNodes(hasText(label(R.string.assistant_detail_loading)))[0].assertExists()
        compose.onNodeWithText(label(R.string.assistant_detail_no_memory)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.assistant_detail_saved_memory_count, 0)).assertDoesNotExist()

        compose.runOnIdle {
            firstFacts.complete(emptyList())
            firstPins.complete(listOf(pin("Home pin")))
        }
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText(label(R.string.assistant_detail_no_memory)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.assistant_detail_saved_memory_count, 0)).assertIsDisplayed()
        scrollTo("assistant_pinned_memories")
        compose.onNodeWithText("Home pin").assertIsDisplayed()

        compose.runOnIdle { currentSpace.value = "work" }
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText("Home pin").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.assistant_detail_no_memory)).assertDoesNotExist()
        compose.runOnIdle { workFacts.complete(listOf(FactStore.Fact(id = 1, fact = "Work fact"))) }
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText("Work fact").assertIsDisplayed()

        compose.runOnIdle { currentAssistant.value = "b" }
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText("Work fact").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.assistant_detail_saved_memory_count, 1)).assertDoesNotExist()
        compose.runOnIdle { otherFacts.complete(listOf(FactStore.Fact(id = 2, fact = "Other assistant fact"))) }
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText("Other assistant fact").assertIsDisplayed()
    }

    @Test
    fun retryingPinnedFailureOnlyRereadsPins() {
        coEvery { pins.getForScope(firstOwner, false, true) } throws IOException("pin fixture") andThen listOf(pin("Recovered pin"))
        coEvery { facts.getByScopeAndSpace("a", "home", true) } returns listOf(FactStore.Fact(id = 1, fact = "Saved fact"))
        showPage()
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText("Saved fact").assertIsDisplayed()
        retry("assistant_pinned_memories")
        scrollTo("assistant_pinned_memories")
        compose.onNodeWithText("Recovered pin").assertIsDisplayed()
        coVerify(exactly = 2) { pins.getForScope(firstOwner, false, true) }
        coVerify(exactly = 1) { facts.getByScopeAndSpace("a", "home", true) }
        verifyReadOnly()
    }

    @Test
    fun retryingSavedFailureOnlyRereadsSavedMemories() {
        coEvery { pins.getForScope(firstOwner, false, true) } returns listOf(pin("Existing pin"))
        coEvery { facts.getByScopeAndSpace("a", "home", true) } throws IOException("fact fixture") andThen emptyList()
        showPage()
        scrollTo("assistant_pinned_memories")
        compose.onNodeWithText("Existing pin").assertIsDisplayed()
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText(label(R.string.assistant_detail_no_memory)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.assistant_detail_saved_memory_count, 0)).assertDoesNotExist()
        retry("assistant_saved_memories")
        scrollTo("assistant_saved_memories")
        compose.onNodeWithText(label(R.string.assistant_detail_no_memory)).assertIsDisplayed()
        coVerify(exactly = 1) { pins.getForScope(firstOwner, false, true) }
        coVerify(exactly = 2) { facts.getByScopeAndSpace("a", "home", true) }
        verifyReadOnly()
    }

    private fun showPage() {
        val settings = mockk<SettingsRepository> {
            every { currentSpaceIdFlow } returns currentSpace
        }
        val assistants = mockk<AssistantRepository> {
            every { observeById(any()) } answers {
                val id = firstArg<String>()
                flowOf(AssistantEntity(id, "Assistant $id", useGlobalMemory = false))
            }
            every { extensionIds(any(), any()) } returns emptyList()
        }
        val provider = mockk<FactDbProvider> {
            every { getFactStore(any()) } returns facts
        }
        val services = koinApplication {
            modules(module {
                single { settings }
                single { assistants }
                single { provider }
                single { pins }
            })
        }
        compose.setContent {
            KoinIsolatedContext(services) {
                MuseTheme { AssistantMemoryPage(currentAssistant.value, onBack = {}) }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(label(R.string.assistant_detail_add_memory))).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun retry(group: String) {
        scrollTo(group)
        val error = compose.onNodeWithText(label(R.string.assistant_detail_memory_load_failed)).assertIsDisplayed()
        val button = compose.onNode(hasText(label(R.string.common_retry)) and hasClickAction()).assertIsDisplayed()
        check(error.fetchSemanticsNode().boundsInRoot.bottom <= button.fetchSemanticsNode().boundsInRoot.top)
        button.performClick()
    }

    private fun verifyReadOnly() {
        coVerify(exactly = 0) { pins.removeVisible(any(), any(), any()) }
        coVerify(exactly = 0) {
            facts.add(any(), any(), any(), any())
            facts.delete(any(), any(), any(), any())
            facts.update(any(), any(), any(), any())
        }
    }

    private fun scrollTo(key: String) = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToKey(key)
    private fun label(res: Int, vararg args: Int) = compose.activity.getString(res, *args.toTypedArray())
    private fun pin(content: String) = PinnedMemoryStore.PinnedEntry("pin", content, "date", "date")
}
