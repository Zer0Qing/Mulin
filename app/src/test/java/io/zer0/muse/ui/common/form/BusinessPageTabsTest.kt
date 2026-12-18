package io.zer0.muse.ui.common.form

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.memory.summary.MemoryDbArchiveRecovery
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotScopeState
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentConnectorHealthSnapshot
import io.zer0.muse.data.agentbot.AgentGoalEntity
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.data.agentbot.AgentRoutineEngine
import io.zer0.muse.data.agentbot.AgentTeachRecorder
import io.zer0.muse.data.milestone.MilestoneDao
import io.zer0.muse.ui.agentbot.AboutYouProfile
import io.zer0.muse.ui.agentbot.AgentApprovalFeedback
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.AgentReconnectFeedback
import io.zer0.muse.ui.agentbot.AgentWatcherFeedback
import io.zer0.muse.ui.agentbot.AgentWorkbenchSheet
import io.zer0.muse.ui.agentbot.AgentWorkbenchTab
import io.zer0.muse.ui.agentbot.TeachOverlayController
import io.zer0.muse.ui.memory.MemoryScreen
import io.zer0.muse.ui.memory.MemoryUiState
import io.zer0.muse.ui.memory.MemoryViewModel
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BusinessPageTabsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val captureDirectory = System.getenv("MULIN_BUSINESS_TABS_CAPTURE")

    @Test
    fun memoryKeepsItsSubviewAcrossTabSwitchAndReturnsToTheParent() {
        val model = mockk<MemoryViewModel>(relaxed = true) {
            every { state } returns MutableStateFlow(
                MemoryUiState(isLoading = false, compiledMarkdown = "Project notes and personal preferences"),
            )
            every { availableScopes } returns MutableStateFlow(emptyList())
            every { availableSpaces } returns MutableStateFlow(emptyList())
            every { selectedScope } returns MutableStateFlow(null)
            every { selectedSpaceId } returns MutableStateFlow("default")
            every { importanceFilter } returns MutableStateFlow(null)
            every { timeRangeFilter } returns MutableStateFlow(null)
            every { organizeRunning } returns MutableStateFlow(false)
            every { organizeStage } returns MutableStateFlow(null)
            every { organizeResult } returns MutableStateFlow(null)
            every { dreamStatus } returns MutableStateFlow(null)
            every { dreamRunning } returns MutableStateFlow(false)
            every { dreamResult } returns MutableStateFlow(null)
            every { mergeDraft } returns MutableStateFlow(null)
            every { mergeRunning } returns MutableStateFlow(false)
            every { mergeError } returns MutableStateFlow(null)
            every { factRevisions } returns MutableStateFlow(null)
        }
        val recovery = mockk<MemoryDbArchiveRecovery> {
            coEvery { availableArchives() } returns emptyList()
        }
        val milestones = mockk<io.zer0.muse.data.milestone.MilestoneDao> {
            every { observeAll() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        }
        val koin = koinApplication {
            modules(
                module {
                    single { recovery }
                    single { milestones }
                },
            )
        }
        try {
            compose.setContent {
                KoinIsolatedContext(koin) {
                    MuseTheme(darkTheme = false) {
                        var memoryOpen by remember { mutableStateOf(true) }
                        if (memoryOpen) {
                            MemoryScreen(viewModel = model, onBack = { memoryOpen = false })
                        } else {
                            Text("Parent")
                        }
                    }
                }
            }
            compose.onNodeWithText(label(R.string.memory_hub_tab_memories)).assertIsDisplayed()
            capture("memory")

            select(R.string.memory_hub_view_timeline)
            select(R.string.memory_hub_tab_group)
            compose.onNodeWithText(label(R.string.memory_group_chat_empty_title)).assertIsDisplayed()
            select(R.string.memory_hub_tab_memories)
            tab(R.string.memory_hub_view_timeline).assertIsSelected()
            compose.onNodeWithContentDescription(label(R.string.action_back)).performTouchInput { click() }
            compose.onNodeWithText("Parent").assertIsDisplayed()
        } finally {
            koin.close()
        }
    }

    @Test
    fun workbenchSwitchesViewsAndDismissesOnBack() {
        checkWorkbench("workbench", fontScale = 1f)
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h740dp-mdpi")
    fun workbenchTabsAreReachableOnANarrowScreenWithLargeText() {
        checkWorkbench("workbench-narrow-large", fontScale = 1.7f)
    }

    private fun checkWorkbench(name: String, fontScale: Float) {
        val settings = mockk<SettingsRepository> {
            every { scheduleWorkEnabledFlow } returns MutableStateFlow(true)
            every { multiAgentConfigFlow } returns MutableStateFlow(MultiAgentConfig())
        }
        val model = mockk<AgentBotViewModel>(relaxed = true) {
            every { teachControlState } returns MutableStateFlow(TeachOverlayController.UiState())
            every { composer } returns MutableStateFlow(AgentBotUiState.Composer(botId = "fixture-bot"))
            every { scopeState } returns MutableStateFlow<AgentBotScopeState>(AgentBotScopeState.Empty)
            every { spacesFlow } returns MutableStateFlow(emptyList())
            every { refreshingSpaceIds } returns MutableStateFlow(emptySet())
            every { spaceRefreshFailures } returns MutableStateFlow(emptyMap())
            every { chatPreferencesFlow } returns MutableStateFlow(ChatPreferences())
        }
        val koin = koinApplication {
            modules(
                module {
                    single { settings }
                    single { mockk<io.zer0.muse.data.agentbot.AgentSquadIdentityStore>() }
                    single { mockk<AgentRoutineEngine>() }
                    single { mockk<AgentBotRepository>() }
                    single { mockk<MilestoneDao> { every { observeAll() } returns MutableStateFlow(emptyList()) } }
                },
            )
        }
        try {
            compose.setContent {
                val density = LocalDensity.current
                KoinIsolatedContext(koin) {
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                        MuseTheme(darkTheme = false) {
                            var workbenchOpen by remember { mutableStateOf(true) }
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                Text("Parent")
                                if (workbenchOpen) FixtureWorkbench(model) { workbenchOpen = false }
                            }
                        }
                    }
                }
            }
            compose.onNodeWithText(label(R.string.agent_hub_tab_follow_up)).assertIsDisplayed()
            capture(name, dialog = true)
            if (fontScale == 1f) {
                val lastTab = tab(R.string.agent_hub_tab_about_you).fetchSemanticsNode()
                assertEquals(lastTab.size.width.toFloat(), lastTab.boundsInRoot.width, 1f)
            }

            select(R.string.agent_hub_tab_spaces)
            select(R.string.agent_hub_tab_about_you)
            compose.onNodeWithText(label(R.string.agent_about_you_empty)).assertIsDisplayed()
            if (fontScale > 1f) capture("$name-selected", dialog = true)
            select(R.string.agent_hub_tab_follow_up)
            compose.onNodeWithText(label(R.string.agent_follow_up_goals_title)).assertIsDisplayed()
            compose.runOnIdle {
                val dialog = requireNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog)
                dialog.onBackPressedDispatcher.onBackPressed()
            }
            compose.onNodeWithText(label(R.string.agent_hub_tab_follow_up)).assertDoesNotExist()
            compose.onNodeWithText("Parent").assertIsDisplayed()
        } finally {
            koin.close()
        }
    }

    private fun label(id: Int) = compose.activity.getString(id)

    private fun tab(label: Int) = compose.onNode(tabRole and hasText(label(label)))

    private fun select(label: Int) {
        tab(label).performScrollTo().performTouchInput { click() }
        tab(label).assertIsSelected()
    }

    private fun capture(name: String, dialog: Boolean = false) {
        val directory = captureDirectory ?: return
        val bitmap = compose.runOnIdle {
            val activityContent = compose.activity.findViewById<View>(android.R.id.content)
            val dialogDecor = if (dialog) ShadowDialog.getLatestDialog()?.window?.decorView else null
            Bitmap.createBitmap(activityContent.width, activityContent.height, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                activityContent.draw(canvas)
                dialogDecor?.draw(canvas)
            }
        }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable
    private fun FixtureWorkbench(model: AgentBotViewModel, onDismiss: () -> Unit) {
        AgentWorkbenchSheet(
            initialTab = AgentWorkbenchTab.FOLLOW_UP,
            showExecutionDetails = true,
            currentBotId = "fixture-bot",
            projection = null,
            sandboxLogs = emptyList(),
            activeVirtualDisplays = emptyList(),
            modelRoutes = AgentModelRouter.Snapshot(),
            providers = emptyList(),
            routines = emptyList(),
            teachState = AgentTeachRecorder.State(),
            assistants = emptyList(),
            channels = emptyList(),
            squadIdentities = emptyMap(),
            artifacts = emptyList(),
            watchers = emptyList(),
            goals = listOf(
                AgentGoalEntity(
                    goalId = "fixture-goal",
                    botId = "fixture-bot",
                    title = "Finish the accessibility review",
                ),
            ),
            aboutYouProfile = AboutYouProfile(),
            connectorHealth = AgentConnectorHealthSnapshot(),
            computeNodes = emptyList(),
            computeNodeSnapshots = emptyMap(),
            onDeleteMemoryFact = {},
            onTogglePinMemoryFact = {},
            onCorrectFactInChat = {},
            onFixConnector = {},
            onOpenComputeNodeSetup = {},
            onRefreshComputeNode = {},
            onInstallComputeBrowserPack = {},
            onRepairComputeNode = {},
            onDeleteComputeNode = {},
            onOpenComputeTerminal = {},
            onOpenComputeFiles = {},
            onOpenComputeBrowser = {},
            onOpenComputeAgent = null,
            onOpenA2aDispatch = null,
            onDismiss = onDismiss,
            onOpenTask = {},
            onSteerTask = { _, _ -> false },
            onOpenSteeringQueue = {},
            onVoiceSteerTask = {},
            onSaveTaskAsRoutine = {},
            onContinueTask = {},
            onRetryTask = {},
            onCancelTask = {},
            approvalFeedback = AgentApprovalFeedback(),
            onDismissApprovalReceipt = {},
            onDecideApproval = { _, _ -> },
            onClearSandboxLogs = {},
            onSetModelRoute = { _, _, _ -> },
            onClearModelRoute = {},
            onCreateRoutine = { _, _, _, _, _, _ -> false },
            onRunRoutine = { _, _ -> },
            onToggleRoutine = { _, _ -> },
            onDeleteRoutine = { true },
            onStartTeach = {},
            onUpdateTeachTitle = {},
            onAddTeachStep = { false },
            onFinishTeach = {},
            onCancelTeach = {},
            onSwitchAssistant = {},
            onRefreshChannels = {},
            onOpenGroupChats = null,
            onOpenCandidate = {},
            onDiscardCandidate = { true },
            watcherFeedback = AgentWatcherFeedback(),
            onWatcherAction = { _, _ -> },
            onDismissEndedWatcher = {},
            onToggleGoalMilestone = { _, _, _ -> },
            onRefineGoalInChat = { _, _ -> },
            reconnectFeedback = AgentReconnectFeedback(),
            reconnectFixActions = emptyMap(),
            onRetryReconnect = {},
            onDismissReconnect = {},
            onDismissReconnectReceipt = {},
            onOpenLiveDisplay = {},
            viewModel = model,
        )
    }
}
