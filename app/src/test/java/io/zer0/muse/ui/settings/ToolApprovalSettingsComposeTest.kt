package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolApprovalSettingsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val mode = MutableStateFlow(SessionPermissionMode.ASK)
    private val policies = MutableStateFlow<Map<String, ToolApprovalPolicy>>(emptyMap())
    private val settings = mockk<SettingsRepository> {
        every { defaultSessionPermissionModeFlow } returns mode
    }

    @After
    fun clearToast() = MuseToast.clear()

    @Test
    fun summaryReadsTheCurrentModeAndAllRulesStayInTheChoicePanel() {
        coEvery { settings.setDefaultSessionPermissionMode(any()) } coAnswers {
            mode.value = firstArg()
        }
        showPage()
        val ask = R.string.settings_chat_tool_approval_ask
        val askRule = R.string.tools_settings_default_approval_ask_rule
        val trusted = R.string.settings_chat_tool_approval_trusted
        val trustedRule = R.string.tools_settings_default_approval_trusted_rule
        val strict = R.string.settings_chat_tool_approval_strict
        val strictRule = R.string.tools_settings_default_approval_strict_rule
        val summary = compose.onNode(hasText(label(R.string.ui106_permissions_default_policy)) and hasText(label(ask)))
        summary.assertIsDisplayed()
        for (rule in listOf(askRule, trustedRule, strictRule, R.string.settings_chat_tool_approval_ask_desc)) {
            compose.onNodeWithText(label(rule)).assertDoesNotExist()
        }
        summary.performClick()
        choice(ask, askRule).performScrollTo().assertIsDisplayed().assertIsSelected()
        choice(trusted, trustedRule).performScrollTo().assertIsDisplayed().assertIsNotSelected()
        choice(strict, strictRule).performScrollTo().assertIsDisplayed().assertIsNotSelected().performClick()

        assertEquals(SessionPermissionMode.STRICT, mode.value)
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.ui106_permissions_default_policy)) and hasText(label(strict)))
            .assertIsDisplayed().performClick()
        choice(strict, strictRule).assertIsSelected()
    }

    @Test
    fun failedSaveRetainsTheCurrentModeAndPolicyReadErrorsAndEmptySearchRemainVisible() {
        policies.value = mapOf(ToolConfigStore.UNREADABLE to ToolApprovalPolicy.ALWAYS_DENY)
        coEvery { settings.setDefaultSessionPermissionMode(SessionPermissionMode.STRICT) } throws IOException("Fixture save failure")
        showPage()
        compose.onNodeWithText(label(R.string.tools_policy_unreadable)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.ui106_permissions_default_policy)).performClick()
        val strict = choice(R.string.settings_chat_tool_approval_strict, R.string.tools_settings_default_approval_strict_rule)
        strict.performScrollTo().performClick()
        compose.waitUntil(5_000) { MuseToast.message.value?.text == label(R.string.tools_policy_save_failed) }
        strict.assertIsNotSelected()
        choice(R.string.settings_chat_tool_approval_ask, R.string.tools_settings_default_approval_ask_rule).assertIsSelected()
        compose.onNode(hasText(label(R.string.common_cancel)) and hasAnyAncestor(isDialog())).performClick()

        assertEquals(SessionPermissionMode.ASK, mode.value)
        compose.onNodeWithText(label(R.string.tools_policy_unreadable)).assertIsDisplayed()
        policies.value = emptyMap()
        compose.onNode(hasSetTextAction()).performTextReplacement("fixture with no matching tool")
        compose.onNodeWithText(label(R.string.tools_settings_empty)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.tools_policy_unreadable)).assertDoesNotExist()
    }

    private fun showPage() {
        val registry = ToolRegistry(compose.activity)
        val services = koinApplication {
            modules(
                module {
                    single { settings }
                    single {
                        mockk<McpRegistry> { every { servers } returns MutableStateFlow(emptyList()) }
                    }
                    single {
                        mockk<ToolConfigStore> { every { policiesFlow } returns policies }
                    }
                },
            )
        }
        compose.setContent {
            KoinIsolatedContext(services) {
                MuseTheme { ToolsSettingsPage(onBack = {}, toolRegistry = registry) }
            }
        }
    }

    private fun choice(title: Int, rule: Int) = compose.onNode(
        hasText(label(title)) and hasText(label(rule)) and hasAnyAncestor(isDialog()) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
    )

    private fun label(id: Int) = compose.activity.getString(id)
}
