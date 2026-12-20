package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.assistant.AgentDirectiveStore
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.moment.MomentContentMode
import io.zer0.muse.data.proactive.ProactiveOutcomeRepository
import io.zer0.muse.data.proactive.ProactiveRelationEntity
import io.zer0.muse.data.proactive.ProactiveRelationRepository
import io.zer0.muse.data.proactive.ProactiveThoughtRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.proactive.ProactiveCycleRunner
import io.zer0.muse.proactive.ProactiveScheduler
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.navigation.HomeRoute
import io.zer0.muse.ui.navigation.SettingsAgentDirectivesRoute
import io.zer0.muse.ui.navigation.SettingsProactiveRoute
import io.zer0.muse.ui.navigation.SettingsReminderDirectivesRoute
import io.zer0.muse.ui.navigation.settingsNavGraph
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w320dp-h680dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReminderSettingsNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val first = AssistantEntity("first", "甲", createdAt = 1)
    private val default = AssistantEntity("default-task", "乙", createdAt = 2)
    private val sender = AssistantEntity("sender", "丙", createdAt = 3)
    private val visible = MutableStateFlow(listOf(first, default, sender))
    private val initial = ProactiveMessageConfig(agentId = sender.id, enabled = false)
    private val config = MutableStateFlow(initial)
    private val slots = MutableSharedFlow<List<Int>>(replay = 1)
    private val scheduler = mockk<ProactiveScheduler>(relaxed = true)
    private val relations = mockk<ProactiveRelationRepository> {
        coEvery { preview(any(), any()) } coAnswers { ProactiveRelationEntity(assistantId = firstArg()) }
    }
    private val assistants = mockk<AssistantRepository> {
        every { observeAll } returns visible
        coEvery { getById(any()) } coAnswers { visible.value.find { it.id == firstArg<String>() } }
    }
    private val settings = mockk<SettingsRepository> {
        every { defaultAssistantIdFlow } returns flowOf(default.id)
        every { proactiveMessageConfigFlow } returns config
        every { showBotExecutionDetailsFlow } returns flowOf(false)
        every { dailySummaryEnabledFlow } returns flowOf(false)
        every { dailySummarySlotsFlow } returns slots
        every { dailyMomentCountFlow } returns flowOf(0)
        every { momentContentModeFlow } returns flowOf(MomentContentMode.REAL)
        every { scheduleWorkEnabledFlow } returns flowOf(true)
        every { multiAgentConfigFlow } returns flowOf(MultiAgentConfig())
        every { chatPreferencesFlow } returns flowOf(ChatPreferences())
        coEvery { updateReminder(any(), any(), any()) } coAnswers {
            val update = thirdArg<(ProactiveMessageConfig) -> ProactiveMessageConfig>()
            config.value = update(config.value)
        }
    }
    private val chat = mockk<ChatViewModel>(relaxed = true)
    private lateinit var nav: NavHostController
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val services = koinApplication {
        modules(module {
            single { settings }
            single { appScope }
            single { assistants }
            single { scheduler }
            single { relations }
            single { mockk<ProactiveThoughtRepository>(relaxed = true) }
            single { mockk<ProactiveOutcomeRepository>(relaxed = true) }
            single { mockk<MuseNotificationManager>(relaxed = true) }
            single { mockk<SessionRepository>(relaxed = true) }
            single { mockk<AgentDmRepository>(relaxed = true) }
        })
    }
    private fun start(scale: Float = 1f, dark: Boolean = false): StateRestorationTester {
        AgentDirectiveStore.resetForTests()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val controller = rememberNavController()
            SideEffect { nav = controller }
            KoinIsolatedContext(services) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    MuseTheme(darkTheme = dark) {
                        NavHost(controller, startDestination = HomeRoute) {
                            composable<HomeRoute> {}
                            settingsNavGraph(controller, chat)
                        }
                    }
                }
            }
        }
        compose.runOnIdle { nav.navigate(SettingsProactiveRoute) }
        return restoration
    }

    private fun text(id: Int) = compose.activity.getString(id)
    private fun reveal(id: Int) = hasText(text(id)).let { row ->
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(row)
        compose.onNode(row).performScrollTo().assertIsDisplayed()
    }
    private fun back() = compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
    private fun noChanges() {
        assertEquals(initial, config.value)
        coVerify(exactly = 0) {
            settings.updateReminder(any(), any(), any())
            settings.saveProactiveMessageConfig(any())
            scheduler.refreshWakeUpForOpenThoughts()
            scheduler.runCycle(any(), any(), any(), any())
            relations.getOrCreate(any(), any())
        }
    }
    @After fun close() {
        appScope.cancel()
        services.close()
        AgentDirectiveStore.resetForTests()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h680dp-mdpi")
    fun narrowLightDeliveryShowsTheFullChoiceAndSharedScope() = checkDeliveryRow(dark = false)

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h680dp-mdpi")
    fun narrowDarkDeliveryShowsTheFullChoiceAndSharedScope() = checkDeliveryRow(dark = true)

    private fun checkDeliveryRow(dark: Boolean) {
        val longName = "合成丙·提醒长名称测试·末尾标识"
        visible.value = listOf(first, default, sender.copy(name = longName))
        start(scale = 1.6f, dark = dark)
        val store = AgentDirectiveStore.of(compose.activity)
        val original = store.delivery.value
        val title = text(R.string.ui107_rolebook_delivery_channel)
        val value = text(R.string.ui107_rolebook_delivery_both)
        val scope = text(R.string.settings141_scope_delivery_shared)
        val row = reveal(R.string.ui107_rolebook_delivery_channel)
        row.assertHasClickAction().assertTextContains(value).assertTextContains(scope)
        fun assertFull(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)
            .assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(get(layouts))
                assertTrue(
                    "$text ${layouts.map { "${it.size} lines=${it.lineCount} overflow=${it.didOverflowWidth}/${it.didOverflowHeight}" }}",
                    layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow },
                )
            }.fetchSemanticsNode().boundsInRoot
        val heading = assertFull(title)
        val current = assertFull(value)
        assertTrue(current.top >= heading.bottom - 1f)
        assertFull(scope)
        row.performClick()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        assertEquals(original, store.delivery.value)
        val owner = reveal(R.string.settings_nav_directives)
        owner.assertTextContains(longName).assertHasClickAction()
        val ownerBounds = owner.fetchSemanticsNode().boundsInRoot
        val names = compose.onAllNodes(hasText(longName), useUnmergedTree = true)
        val index = names.fetchSemanticsNodes().indexOfFirst { ownerBounds.contains(it.boundsInRoot.center) }
        assertTrue(index >= 0)
        names[index].assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(get(layouts))
            assertTrue(layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
        }
        owner.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.settings141_scope_editing, longName)).assertIsDisplayed()
        back()
        noChanges()
    }

    @Test
    fun deletedSenderAndReorderingCannotRedirectTheSenderSetting() {
        visible.value = listOf(first, default)
        val state = start()
        reveal(R.string.ux89_settings_allow_proactive_reminders).assertIsNotEnabled()
        reveal(R.string.settings_nav_directives).performClick()
        compose.runOnIdle { assertTrue(nav.currentDestination?.hasRoute<SettingsAgentDirectivesRoute>() == true) }
        compose.onNodeWithText(text(R.string.settings141_scope_choose_owner)).assertIsDisplayed()
        compose.onNodeWithText(default.name).performClick()
        val owner = compose.activity.getString(R.string.settings141_scope_editing, default.name)
        compose.onNodeWithText(owner).assertIsDisplayed()
        compose.runOnIdle { visible.value = listOf(default, first) }
        state.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(owner).assertIsDisplayed()
        reveal(R.string.agent_directives_add_forbidden).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("synthetic rule")
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        back()
        noChanges()
        assertTrue(AgentDirectiveStore.of(compose.activity).all.value.isEmpty())
    }

    @Test
    fun disabledSenderMayBeTurnedOffButOnlyTheSenderRowChangesItsIdentity() {
        visible.value = listOf(first, default, sender.copy(enabled = false))
        config.value = initial.copy(enabled = true)
        start()
        reveal(R.string.settings_nav_directives).performClick()
        compose.onNodeWithText(default.name).performClick()
        back()
        assertEquals(initial.copy(enabled = true), config.value)
        reveal(R.string.ux89_settings_allow_proactive_reminders).assertIsOn().performClick()
        assertEquals(initial, config.value)
        reveal(R.string.ux89_settings_reminder_sender).performClick()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        assertEquals(initial, config.value)
        reveal(R.string.ux89_settings_reminder_sender).performClick()
        compose.onNodeWithText(default.name).performClick()
        compose.runOnIdle { assertEquals(initial.copy(agentId = default.id), config.value) }
        coVerify(exactly = 0) { scheduler.runCycle(any(), any(), any(), any()) }
    }

    @Test
    fun choosingARuleOwnerWritesOnlyTheSelectedAssistantsRuleOnConfirmation() {
        visible.value = listOf(first, default)
        start()
        val store = AgentDirectiveStore.of(compose.activity)
        val previous = store.all.value
        reveal(R.string.settings_nav_directives).performClick()
        compose.onNodeWithText(default.name).performClick()
        reveal(R.string.agent_directives_add_forbidden).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("fixture for selected owner")
        noChanges()
        assertEquals(previous, store.all.value)
        compose.onNodeWithText(text(R.string.common_save)).performClick()
        compose.waitUntil(5_000) { store.all.value.size == previous.size + 1 }
        val added = (store.all.value - previous.toSet()).single()
        assertEquals(default.id, added.agentId)
        assertEquals("fixture for selected owner", added.text)
        noChanges()
    }

    @Test
    fun noAssistantsOrBuiltInDefaultLeavesOnlyAReadOnlyChoice() {
        config.value = initial.copy(agentId = "")
        visible.value = emptyList()
        start()
        reveal(R.string.settings_nav_directives).performClick()
        compose.onNodeWithText(text(R.string.settings141_scope_no_owner)).assertIsDisplayed()
        back()
        assertEquals(initial.copy(agentId = ""), config.value)
        coVerify(exactly = 0) { settings.updateReminder(any(), any(), any()) }
    }

    @Test
    fun senderDraftNeverTransfersToAnAssistantRecreatedUnderTheSameId() {
        val state = start()
        reveal(R.string.settings_nav_directives).performClick()
        compose.runOnIdle {
            assertEquals(sender.id, nav.currentBackStackEntry?.toRoute<SettingsReminderDirectivesRoute>()?.assistantId)
        }
        reveal(R.string.agent_directives_add_forbidden).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("draft 141")
        state.emulateSavedInstanceStateRestore()
        compose.runOnIdle { visible.value = listOf(first, default, sender.copy(createdAt = 44)) }
        compose.onNodeWithText("draft 141").assertExists()
        compose.onNodeWithText(text(R.string.common_save)).assertIsNotEnabled()
        noChanges()
    }

    @Test
    fun slotsWaitForStoredValueAndManualTestRequiresOneExplicitTap() {
        coEvery { scheduler.runCycle(any(), any(), any(), any()) } returns
            ProactiveCycleRunner.Outcome(null, false, false, "fixture stopped")
        start()
        reveal(R.string.daily_briefing_times).assertIsNotEnabled()
        compose.runOnIdle { slots.tryEmit(listOf(17)) }
        reveal(R.string.daily_briefing_times).assertTextContains("17:00").performClick()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        coVerify(exactly = 0) { settings.saveDailySummarySlots(any()) }
        val notice = compose.activity.getString(R.string.settings_reminder_test_effect, sender.name)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(notice))
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        noChanges()
        reveal(R.string.proactive_status_test_now).performClick()
        compose.waitForIdle()
        coVerify(exactly = 1) {
            scheduler.runCycle(ProactiveScheduler.TRIGGER_MANUAL, true, null, match { it.id == sender.id && it.createdAt == 3L })
        }
        assertEquals(initial, config.value)
    }
}
