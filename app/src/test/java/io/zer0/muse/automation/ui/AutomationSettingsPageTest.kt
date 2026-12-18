package io.zer0.muse.automation.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.R
import io.zer0.muse.automation.AutomationInitializationState
import io.zer0.muse.automation.AutomationRuntime
import io.zer0.muse.automation.capability.AutomationReadiness
import io.zer0.muse.automation.capability.readiness
import io.zer0.muse.automation.capability.virtualDisplayReadiness
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.automation.core.ScreenInfo
import io.zer0.muse.automation.core.UiNode
import io.zer0.muse.automation.vdisplay.VirtualDisplayHandoffRegistry
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.permission.PermissionCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * UI 自动化权限页顶栏测试。
 *
 * 回归锁定:页面必须渲染带返回键的二级页顶栏,且返回键真的调用 [AutomationSettingsPage] 的
 * `onBack`(此前导航图传了 onBack 但页面没有使用)。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutomationSettingsPageTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Before
    fun startModelRouting() {
        startKoin {
            modules(module { single { AgentModelRouter(context) } })
        }
    }

    @After
    fun stopModelRouting() = stopKoin()

    @Test
    fun secondDisplayRowSelectsThatRecordWithoutReleasingTheFirst() {
        val now = System.currentTimeMillis()
        val first = VirtualDisplayHandoffRegistry.Handoff(1, "one", now, now + 30_000)
        val second = first.copy(displayId = 2, packageName = "two")
        var selected: VirtualDisplayHandoffRegistry.Handoff? = null
        AutomationRuntime.install(
            screenshot = { null },
            tap = { _, _, _ -> false },
            destroy = { error("Selecting a screen must not close another one") },
        )
        try {
            composeTestRule.setContent {
                MaterialTheme {
                    VirtualDisplayHandoffSection(
                        handoffs = listOf(first, second),
                        selected = null,
                        onExpand = { selected = it },
                        onClose = { error("Unexpected close") },
                    )
                }
            }
            val label = context.getString(R.string.automation_vdisplay_title_with_pkg, 2, "two")
            composeTestRule.onNodeWithText(label).performClick()
            assertEquals(second, selected)
        } finally {
            AutomationRuntime.resetForTests()
        }
    }

    @Test
    fun initializationFailureExposesRetryAndRetainsBack() {
        var retry = 0
        var back = 0
        composeTestRule.setContent {
            MaterialTheme {
                AutomationInitializationFeedback(AutomationInitializationState.Failed, { back++ }, { retry++ })
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.automation_setup_failed)).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.common_retry)).performClick()
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
        assertEquals(1, retry)
        assertEquals(1, back)
    }

    @Test
    fun deviceFactsDistinguishVirtualConnectionAndPartialOrProtectedRead() {
        val permissions = AutomationManager.PermissionState(shellEnabled = true)
        assertEquals(AutomationReadiness.STARTS_ON_DEMAND, virtualDisplayReadiness(permissions, configured = true, connected = false))
        assertEquals(AutomationReadiness.CONNECTED, virtualDisplayReadiness(permissions, configured = true, connected = true))
        assertEquals(AutomationReadiness.FAILED, ScreenInfo(source = "shizuku").readiness())
        assertEquals(AutomationReadiness.PARTIAL, ScreenInfo(incompleteReason = "fixture").readiness())
        assertEquals(AutomationReadiness.PROTECTED, ScreenInfo(nodes = listOf(UiNode(isProtectedInput = true))).readiness())
        assertEquals(AutomationReadiness.READABLE, ScreenInfo(nodes = listOf(UiNode(text = "fixture"))).readiness())
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun managerMock(accessibilityEnabled: Boolean = false): AutomationManager = mockk<AutomationManager>(relaxed = true).apply {
        val state = AutomationManager.PermissionState(accessibilityEnabled = accessibilityEnabled)
        every { permissionState } returns MutableStateFlow(state)
        coEvery { refreshPermissions() } returns state
    }

    @Test
    fun `automation settings exposes the Tasker trigger toggle wiring`() {
        val source = File("src/main/java/io/zer0/muse/automation/ui/AutomationSettingsPage.kt").readText()
        assertTrue(source.contains("taskerTriggerEnabledFlow"))
        assertTrue(source.contains("saveTaskerTriggerEnabled"))
        assertTrue(source.contains("automation_tasker_title"))
        assertTrue(source.contains("automation_tasker_desc"))
    }

    @Test
    fun `top bar back key invokes onBack`() {
        var backCount = 0
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(
                    manager = managerMock(),
                    onBack = { backCount++ },
                )
            }
        }

        composeTestRule
            .onNodeWithContentDescription(context.getString(R.string.action_back))
            .performClick()

        assertEquals(1, backCount)
    }

    @Test
    fun `permission wizard entry invokes onOpenPermissionWizard`() {
        var wizardCount = 0
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(
                    manager = managerMock(),
                    onBack = {},
                    onOpenPermissionWizard = { wizardCount++ },
                )
            }
        }

        // 25: 向导入口收进「权限与接入」子页 — 先滚到菜单项点进子页，再点向导入口验证接线。
        composeTestRule
            .onNodeWithTag("settings-scroll-container")
            .performScrollToNode(hasText(context.getString(R.string.automation_sub_access)))
        composeTestRule
            .onNodeWithText(context.getString(R.string.automation_sub_access))
            .performClick()
        composeTestRule
            .onNodeWithText(context.getString(R.string.permission_wizard_title))
            .performClick()

        assertEquals(1, wizardCount)
    }

    private fun settingsMock(automationEnabled: Boolean): SettingsRepository = mockk<SettingsRepository>(relaxed = true).apply {
        every { automationEnabledFlow } returns MutableStateFlow(automationEnabled)
        every { taskerTriggerEnabledFlow } returns MutableStateFlow(false)
    }

    @Test
    fun connectedLandingShowsTheMasterSwitchAndKeepsTaskerAndTheSelfTestReachable() {
        val settings = settingsMock(automationEnabled = true)
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(
                    manager = managerMock(accessibilityEnabled = true),
                    onBack = {},
                    settings = settings,
                )
            }
        }

        val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        val master = composeTestRule.onNode(hasText(context.getString(R.string.automation_master_title)) and switchRole)
        master.assertIsDisplayed().assertIsOn()
        composeTestRule.onNodeWithText(context.getString(R.string.automation_readiness_title)).assertIsDisplayed()
        master.performClick()
        composeTestRule.runOnIdle { coVerify { settings.saveAutomationEnabled(false) } }

        val scrollContainer = composeTestRule.onNodeWithTag("settings-scroll-container")
        val taskerTitle = context.getString(R.string.automation_tasker_title)
        scrollContainer.performScrollToNode(hasText(taskerTitle))
        composeTestRule.onNode(
            hasText(taskerTitle) and hasText(context.getString(R.string.automation_tasker_desc)) and switchRole,
        ).assertHasClickAction()

        val orchestration = context.getString(R.string.automation_sub_orchestration)
        scrollContainer.performScrollToNode(hasText(orchestration))
        composeTestRule.onNodeWithText(orchestration).performClick()
        val selfTest = context.getString(R.string.automation_selftest_action)
        scrollContainer.performScrollToNode(hasText(selfTest))
        composeTestRule.onNodeWithText(selfTest).assertHasClickAction()
    }

    @Test
    fun authorizedButStoppedServiceShowsTheRecoveryAction() {
        val manager = managerMock(accessibilityEnabled = true)
        every { manager.openSystemSettings(AutomationManager.SystemSettingsTarget.ACCESSIBILITY) } returns true
        val coordinator = mockk<PermissionCoordinator>()
        every { coordinator.snapshot } returns MutableStateFlow(
            PermissionCoordinator.PermissionSnapshot(accessibilityEnabled = true, accessibilityServiceDead = true),
        )
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(manager = manager, onBack = {}, permissionCoordinator = coordinator)
            }
        }

        composeTestRule.onNodeWithText(context.getString(R.string.automation_a11y_dead_banner)).assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.automation_a11y_off_action)).performClick()
        verify(exactly = 1) { manager.openSystemSettings(AutomationManager.SystemSettingsTarget.ACCESSIBILITY) }
    }

    @Test
    fun `master switch off shows the disabled banner`() {
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(
                    manager = managerMock(),
                    onBack = {},
                    settings = settingsMock(automationEnabled = false),
                )
            }
        }
        composeTestRule
            .onNodeWithText(context.getString(R.string.automation_master_off_banner))
            .assertExists()
    }

    @Test
    fun `master switch on hides the disabled banner`() {
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(
                    manager = managerMock(),
                    onBack = {},
                    settings = settingsMock(automationEnabled = true),
                )
            }
        }
        composeTestRule
            .onNodeWithText(context.getString(R.string.automation_master_off_banner))
            .assertDoesNotExist()
    }

    @Test
    fun `a11y off banner shows when automation is on but service is disconnected`() {
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(manager = managerMock(accessibilityEnabled = false), onBack = {})
            }
        }
        composeTestRule
            .onNodeWithText(context.getString(R.string.automation_a11y_off_banner))
            .assertExists()
    }

    @Test
    fun `a11y off banner is hidden when accessibility is connected`() {
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(manager = managerMock(accessibilityEnabled = true), onBack = {})
            }
        }
        composeTestRule
            .onNodeWithText(context.getString(R.string.automation_a11y_off_banner))
            .assertDoesNotExist()
    }

    /**
     * 两条横幅**不能同时出现**。
     *
     * 各自单独存在都有测试了，但"总闸关着 + 服务也断了"这一格才是互斥规则真正管的情形：
     * 这时候只该说「总闸关着，所以现在什么都不跑」，
     * 不该同时催用户去开无障碍（两句放一起只会让人以为开了无障碍就能用）。
     */
    @Test
    fun `master off and a11y off never light up together`() {
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(
                    manager = managerMock(accessibilityEnabled = false),
                    onBack = {},
                    settings = settingsMock(automationEnabled = false),
                )
            }
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.automation_master_off_banner))
            .assertExists()
        composeTestRule
            .onNodeWithText(context.getString(R.string.automation_a11y_off_banner))
            .assertDoesNotExist()
    }

    @Test
    fun `a11y off banner action opens system accessibility settings`() {
        val manager = managerMock(accessibilityEnabled = false)
        every { manager.openSystemSettings(AutomationManager.SystemSettingsTarget.ACCESSIBILITY) } returns false
        io.zer0.muse.ui.common.feedback.MuseToast.clear()
        composeTestRule.setContent {
            MaterialTheme {
                AutomationSettingsPage(manager = manager, onBack = {})
            }
        }
        composeTestRule
            .onNodeWithText(context.getString(R.string.automation_a11y_off_action))
            .performClick()
        verify {
            manager.openSystemSettings(AutomationManager.SystemSettingsTarget.ACCESSIBILITY)
        }
        assertEquals(
            context.getString(R.string.automation_guard_settings_failed),
            io.zer0.muse.ui.common.feedback.MuseToast.message.value?.text,
        )
        io.zer0.muse.ui.common.feedback.MuseToast.clear()
    }
}
