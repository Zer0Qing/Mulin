package io.zer0.muse.ui.common

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.memory.ticker.MemoryConfig
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.KeepAlivePolicy
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.schedule.DailySummaryService
import io.zer0.muse.schedule.Ui107WebFeed
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.navigation.DailyBriefingRoute
import io.zer0.muse.ui.navigation.KeepAliveSettingsRoute
import io.zer0.muse.ui.navigation.SettingsMemoryConfigRoute
import io.zer0.muse.ui.navigation.chatNavGraph
import io.zer0.muse.ui.navigation.settingsNavGraph
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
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
@Config(sdk = [35], application = Application::class, qualifiers = "en-w390dp-h760dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DailyBriefingRecoveryComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val memory = MutableStateFlow(false)
    private val scheduling = MutableStateFlow(false)
    private val records = MutableStateFlow<List<DailyBriefingRecord>>(emptyList())
    private val settings = mockk<SettingsRepository> {
        every { memoryEnabledFlow } returns memory
        every { scheduleWorkEnabledFlow } returns scheduling
        every { dailyBriefingsFlow } returns records
        every { currentSpaceIdFlow } returns flowOf("default")
        every { memoryConfigFlow } returns flowOf(MemoryConfig())
        every { experienceEnabledFlow } returns flowOf(false)
        every { floorLimiterEnabledFlow } returns flowOf(false)
        every { floorLimitFlow } returns flowOf(16)
        every { chatPreferencesFlow } returns flowOf(ChatPreferences())
        every { keepAlivePolicyFlow } returns flowOf(KeepAlivePolicy(false, false, "", ""))
        every { keepAwakeFlow } returns flowOf(false)
        every { autoLaunchFlow } returns flowOf(false)
    }
    private val summary = mockk<DailySummaryService>()
    private val chat = mockk<ChatViewModel>()
    private val services = koinApplication {
        modules(module {
            single { settings }
            single { summary }
            single { mockk<BriefingConversations>() }
            single {
                mockk<AssistantRepository> {
                    every { observeAll } returns flowOf(emptyList())
                }
            }
        })
    }
    private lateinit var navigation: NavHostController

    @Before
    fun provideCachedPublicUpdates() {
        val webFeed = mockk<Ui107WebFeed> {
            every { observeCached("default", emptyList()) } returns flowOf(emptyList())
        }
        // The feed uses an application singleton outside the isolated navigation container.
        mockkObject(Ui107WebFeed.Companion)
        every { Ui107WebFeed.get(any()) } returns webFeed
    }

    @After
    fun closeServices() {
        unmockkObject(Ui107WebFeed.Companion)
        services.close()
    }

    @Test
    fun blockedFeedOpensExistingSettingsInPriorityOrderAndReturnsToFeed() {
        render()
        assertText(R.string.daily_briefing_memory_disabled)
        button(R.string.ux91_daily_schedule_settings).assertDoesNotExist()

        modeSwitch(R.string.ui106_daily_feed_tab).performClick()
        modeSwitch(R.string.ui106_daily_digest_tab).assertIsDisplayed()
        button(R.string.ux91_daily_memory_settings).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(navigation.currentDestination?.hasRoute<SettingsMemoryConfigRoute>() == true) }
        compose.onNodeWithText(label(R.string.settings_assistant_memory_enable)).assertIsOff()
        returnToBriefing()
        assertText(R.string.daily_briefing_memory_disabled)

        compose.runOnIdle { memory.value = true }
        assertText(R.string.daily_briefing_schedule_paused)
        button(R.string.ux91_daily_memory_settings).assertDoesNotExist()
        button(R.string.ux91_daily_schedule_settings).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(navigation.currentDestination?.hasRoute<KeepAliveSettingsRoute>() == true) }
        compose.onNodeWithText(label(R.string.settings_agent_schedule_work_title)).assertIsOff()
        returnToBriefing()
        assertText(R.string.daily_briefing_schedule_paused)
        modeSwitch(R.string.ui106_daily_digest_tab).assertIsDisplayed()

        val existing = DailyBriefingRecord("2026-12-12", "Notes from Saturday", read = true)
        compose.runOnIdle { records.value = listOf(existing) }
        button(R.string.ux91_daily_schedule_settings).assertDoesNotExist()
        compose.onNode(hasText(existing.text) and hasClickAction()).assertIsDisplayed().performClick()
        compose.onNodeWithText(existing.text, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        modeSwitch(R.string.ui106_daily_digest_tab).performClick()
        compose.onNodeWithText(existing.text, useUnmergedTree = true).assertIsDisplayed()

        coVerify(exactly = 0) {
            settings.saveMemoryEnabled(any())
            settings.saveScheduleWorkEnabled(any())
            summary.refreshLocalFeed(any())
        }
    }

    @Test
    fun retryClearsReadFailureAndEachModeHasItsOwnNormalEmptyState() {
        memory.value = true
        scheduling.value = true
        var attempts = 0
        coEvery { summary.refreshLocalFeed(any()) } coAnswers {
            if (++attempts == 1) throw IllegalStateException("read failed")
        }
        render()

        assertText(R.string.ui106_daily_load_failed)
        button(R.string.ux91_daily_memory_settings).assertDoesNotExist()
        button(R.string.ux91_daily_schedule_settings).assertDoesNotExist()
        button(R.string.common_retry).assertIsDisplayed().performClick()

        assertText(R.string.ui110_daily_digest_empty)
        button(R.string.common_retry).assertDoesNotExist()
        modeSwitch(R.string.ui106_daily_feed_tab).performClick()
        assertText(R.string.ui107_interests_local_empty)
        modeSwitch(R.string.ui106_daily_digest_tab).assertIsDisplayed()
        coVerify(exactly = 2) { summary.refreshLocalFeed(any()) }
    }

    private fun render() {
        compose.activity.getSharedPreferences("daily_briefing_ui", Context.MODE_PRIVATE)
            .edit().putBoolean("show_feed", false).commit()
        compose.setContent {
            KoinIsolatedContext(services) {
                MuseTheme {
                    MuseMotion.WithAnimatorScale(0f) {
                        val controller = rememberNavController()
                        SideEffect { navigation = controller }
                        NavHost(navController = controller, startDestination = DailyBriefingRoute) {
                            chatNavGraph(controller, chat)
                            settingsNavGraph(controller, chat)
                        }
                    }
                }
            }
        }
    }

    private fun returnToBriefing() {
        compose.runOnIdle { assertTrue(navigation.popBackStack()) }
        modeSwitch(R.string.ui106_daily_digest_tab).assertIsDisplayed()
        compose.runOnIdle { assertTrue(navigation.currentDestination?.hasRoute<DailyBriefingRoute>() == true) }
    }

    private fun assertText(resId: Int) = compose.onNodeWithText(label(resId)).assertIsDisplayed()

    private fun modeSwitch(resId: Int) =
        compose.onNodeWithContentDescription(label(resId)).assertHasClickAction()

    private fun button(resId: Int) = compose.onNode(
        hasText(label(resId)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasClickAction(),
    )

    private fun label(resId: Int) = compose.activity.getString(resId)
}
