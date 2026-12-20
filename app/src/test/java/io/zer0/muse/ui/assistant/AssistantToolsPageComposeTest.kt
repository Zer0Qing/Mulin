package io.zer0.muse.ui.assistant

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantDao
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantToolsPageComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val id = "tools-assistant-fixture"
    private val dao = mockk<AssistantDao> {
        every { observeAll() } returns flowOf(emptyList())
    }

    @Test
    fun retryReobservesTheSameAssistantAndClearsTheFailureState() {
        val initialRead = CompletableDeferred<Unit>()
        val retriedRead = CompletableDeferred<Unit>()
        val subscriptions = AtomicInteger()
        val toolId = "unregistered_fixture_from_retry"
        val assistant = AssistantEntity(id = id, name = "Recovered assistant", toolIdsJson = "[\"$toolId\"]")
        every { dao.observeById(id) } returns flow {
            if (subscriptions.incrementAndGet() == 1) {
                initialRead.await()
                throw IOException("Fixture read failure")
            }
            retriedRead.await()
            emit(assistant)
        }
        showPage()
        node(R.string.assistant_detail_loading).assertIsDisplayed()
        node(R.string.common_retry).assertDoesNotExist()
        node(R.string.assistant_tool_missing).assertDoesNotExist()
        initialRead.complete(Unit)

        node(R.string.common_load_failed).assertIsDisplayed()
        node(R.string.common_retry).assertIsDisplayed().performClick()
        node(R.string.assistant_detail_loading).assertIsDisplayed()
        node(R.string.common_retry).assertDoesNotExist()
        assertEquals(2, subscriptions.get())
        retriedRead.complete(Unit)

        node(R.string.assistant_tool_custom).assertIsDisplayed()
        compose.onNodeWithText(toolId).assertIsOn()
        node(R.string.common_load_failed).assertDoesNotExist()
        node(R.string.common_retry).assertDoesNotExist()
    }

    @Test
    fun aPersistentFailureOffersRetryAgainWhileMissingOffersBack() {
        val subscriptions = AtomicInteger()
        val onBackCalls = AtomicInteger()
        every { dao.observeById(id) } returns flow<AssistantEntity?> {
            if (subscriptions.incrementAndGet() <= 2) throw IOException("Fixture read failure")
            emit(null)
        }
        showPage(onBack = { onBackCalls.incrementAndGet() })
        node(R.string.common_retry).assertIsDisplayed().performClick()
        node(R.string.common_load_failed).assertIsDisplayed()
        node(R.string.common_retry).assertIsDisplayed()
        assertEquals(2, subscriptions.get())

        node(R.string.common_retry).performClick()
        node(R.string.assistant_tool_missing).assertIsDisplayed()
        node(R.string.common_load_failed).assertDoesNotExist()
        node(R.string.common_retry).assertDoesNotExist()
        node(R.string.common_save).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        assertEquals(3, subscriptions.get())
        assertEquals(1, onBackCalls.get())
    }

    @Test
    fun savingDisablesTheScopeAndTheSeparateApprovalButton() {
        val tool = "fixture_save_gate"
        val title = "Fixture Save Gate"
        val stored = "[]"
        val started = CompletableDeferred<Unit>()
        val save = CompletableDeferred<Unit>()
        val assistant = AssistantEntity(id = id, name = "Save fixture", toolIdsJson = stored)
        every { dao.observeById(id) } returns MutableStateFlow<AssistantEntity?>(assistant)
        coEvery { dao.getById(id) } returns assistant
        coEvery { dao.updateToolIdsIfCurrent(id, stored, any()) } coAnswers {
            started.complete(Unit)
            save.await()
            0
        }
        val registry = ToolRegistry(compose.activity).apply {
            register(ToolRegistry.ToolDef(tool, "Save gate fixture", emptyMap(), riskLevel = ToolRiskLevel.SAFE)) { "fixture" }
        }
        showPage(registry)
        node(R.string.assistant_tool_custom).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement(tool)
        val scope = compose.onNodeWithText(title).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        scope.performClick().assertIsOn()
        node(R.string.common_save).performClick()

        compose.waitUntil(5000) { started.isCompleted }
        scope.assertIsOn().assertIsNotEnabled()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.ui107_assistant_open_tool_approval, title))
            .assertIsNotEnabled()
        save.complete(Unit)
        node(R.string.assistant_tool_changed).assertIsDisplayed()
        scope.assertIsOn().assertIsNotEnabled()
    }

    @Test
    fun damagedSelectionRequiresExplicitRepairBeforeInheriting() {
        val raw = """["search_memory","""
        val assistant = AssistantEntity(id = id, name = "Repair fixture", toolIdsJson = raw)
        every { dao.observeById(id) } returns MutableStateFlow<AssistantEntity?>(assistant)
        coEvery { dao.getById(id) } returns assistant
        coEvery { dao.updateToolIdsIfCurrent(id, raw, "[]") } returns 1
        val exits = AtomicInteger()
        showPage(onBack = { exits.incrementAndGet() })
        node(R.string.common_load_failed).assertIsDisplayed()
        node(R.string.common_save).assertIsNotEnabled()
        node(R.string.assistant_tool_defaults).performClick()
        node(R.string.common_save).performClick()
        compose.waitUntil(5000) { exits.get() == 1 }
        io.mockk.coVerify(exactly = 1) { dao.updateToolIdsIfCurrent(id, raw, "[]") }
    }

    private fun showPage(registry: ToolRegistry = ToolRegistry(compose.activity), onBack: () -> Unit = {}) {
        val repository = AssistantRepository(dao, compose.activity)
        val services = koinApplication {
            modules(
                module {
                    single {
                        mockk<McpRegistry> { every { servers } returns MutableStateFlow(emptyList()) }
                    }
                    single {
                        mockk<ToolConfigStore> { every { policiesFlow } returns flowOf(emptyMap()) }
                    }
                },
            )
        }
        compose.setContent {
            KoinIsolatedContext(services) {
                MuseTheme { AssistantToolsPage(id, onBack, repository, registry) }
            }
        }
    }

    private fun node(id: Int) = compose.onNodeWithText(label(id))

    private fun label(id: Int) = compose.activity.getString(id)
}
