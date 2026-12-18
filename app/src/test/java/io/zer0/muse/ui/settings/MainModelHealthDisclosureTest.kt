package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.data.routing.UtilityModelHealth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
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
@Config(sdk = [33], application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainModelHealthDisclosureTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val providerId = "model-health-fixture"
    private val main = Model("chat-main", "Current chat model", providerId)
    private val alternate = Model("helper-model", "Replacement model", providerId)
    private val binding = UtilityModelBinding(providerId, main.id)
    private val provider = ProviderConfig(
        id = providerId,
        displayName = "Fixture provider",
        baseUrl = "https://example.invalid/v1",
        apiKey = "fixture",
        models = listOf(main, alternate),
    )
    private val providers = MutableStateFlow(listOf(provider))
    private val utility = MutableStateFlow<UtilityModelBinding?>(null)
    private val settings = mockk<SettingsRepository> {
        every { providersFlow } returns providers
        every { activeProviderIdFlow } returns flowOf(providerId)
        every { selectedModelIdFlow } returns flowOf(main.id)
        every { defaultChatBindingFlow } returns flowOf(binding)
        every { utilityModelBindingFlow } returns utility
        every { utilityLargeModelBindingFlow } returns flowOf(null)
        every { visionSelectionFlow } returns flowOf(null to null)
        every { customCompressPromptFlow } returns flowOf(null)
        every { chatPreferencesFlow } returns flowOf(ChatPreferences())
    }
    private val services = koinApplication {
        modules(
            module {
                single { settings }
                single { mockk<PresetProviders>() }
            },
        )
    }

    @After
    fun cleanUp() {
        ModelCallHealthStore.clearForProvider(providerId)
        services.close()
    }

    @Test
    fun noRecordsHideHealthAndAListCheckIsOnlyVisibleAfterExpanding() {
        show()
        modelRow(mainLabel()).assertIsDisplayed()
        details().assertDoesNotExist()
        compose.onNodeWithText(text(R.string.model_call_health_unchecked)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.settings_provider_last_check_none)).assertDoesNotExist()

        compose.runOnIdle {
            ModelCallHealthStore.recordSuccess(providerId, "__list__", ModelCallRole.PROVIDER_TEST, checkKind = "LIST")
        }
        val listSuccess = result(R.string.settings_main_model_list_check_result, text(R.string.settings_main_model_check_success))
        compose.onNodeWithText(listSuccess).assertDoesNotExist()
        details().performClick()
        compose.onNodeWithText(listSuccess).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.model_call_health_unchecked)).assertDoesNotExist()
        details().performClick()
        compose.onNodeWithText(listSuccess).assertDoesNotExist()
    }

    @Test
    fun failedChatStaysVisibleWhenTheProviderReplyTestPassed() {
        val reason = ProviderProbeFailure.TIMEOUT
        ModelCallHealthStore.recordFailure(providerId, main.id, ModelCallRole.CHAT, errorKind = reason.name)
        show()
        val failed = context.getString(R.string.settings_main_model_check_failed, text(reason.messageRes()))
        val callFailure = result(R.string.settings_main_model_call_result, failed)
        compose.onNodeWithText(callFailure).assertIsDisplayed()
        details().assertDoesNotExist()

        compose.runOnIdle {
            ModelCallHealthStore.recordSuccess(providerId, alternate.id, ModelCallRole.PROVIDER_TEST, checkKind = "CHAT")
        }
        val replySuccess = result(R.string.settings_main_model_reply_check_result, text(R.string.settings_main_model_check_success))
        compose.onNodeWithText(replySuccess).assertDoesNotExist()
        details().performClick()
        compose.onNodeWithText(replySuccess).assertIsDisplayed()
        compose.onNodeWithText(callFailure).assertIsDisplayed()

        val listReason = ProviderProbeFailure.AUTH
        compose.runOnIdle {
            ModelCallHealthStore.recordFailure(
                providerId, alternate.id, ModelCallRole.PROVIDER_TEST, errorKind = listReason.name, checkKind = "LIST",
            )
        }
        details().assertDoesNotExist()
        val listFailure = context.getString(R.string.settings_main_model_check_failed, text(listReason.messageRes()))
        compose.onNodeWithText(result(R.string.settings_main_model_list_check_result, listFailure)).assertIsDisplayed()
        compose.onNodeWithText(callFailure).assertIsDisplayed()
        modelRow(mainLabel(), canSwitch = true).performClick()
        compose.onNodeWithContentDescription(text(R.string.common_close)).assertIsDisplayed()
    }

    @Test
    fun unavailableBindingDropsOldHealthAndStillOffersAReplacementAndAuxiliaryFailure() {
        ModelCallHealthStore.recordFailure(providerId, main.id, ModelCallRole.CHAT, errorKind = ProviderProbeFailure.TIMEOUT.name)
        ModelCallHealthStore.recordSuccess(providerId, "__list__", ModelCallRole.PROVIDER_TEST, checkKind = "LIST")
        utility.value = UtilityModelBinding(providerId, alternate.id)
        UtilityModelHealth.record(providerId, alternate.id, ProviderProbeFailure.NETWORK.name)
        show()
        details().assertIsDisplayed()

        compose.runOnIdle {
            providers.value = listOf(provider.copy(models = listOf(main.copy(catalogUnavailable = true), alternate)))
        }
        details().assertDoesNotExist()
        val failed = context.getString(R.string.settings_main_model_check_failed, text(ProviderProbeFailure.TIMEOUT.messageRes()))
        compose.onNodeWithText(result(R.string.settings_main_model_call_result, failed)).assertDoesNotExist()
        val auxiliaryFailure = context.getString(
            R.string.provider_utility_failure, alternate.id, text(ProviderProbeFailure.NETWORK.messageRes()),
        )
        compose.onNodeWithText(auxiliaryFailure).assertIsDisplayed()
        modelRow(text(R.string.provider_edit_model_unavailable), canSwitch = true).performClick()
        compose.onNodeWithContentDescription(text(R.string.common_close)).assertIsDisplayed()
    }

    private fun show() {
        compose.setContent {
            KoinIsolatedContext(services) {
                MaterialTheme { TaskRoutingSettingsPage(onBack = {}) }
            }
        }
    }

    private fun modelRow(subtitle: String, canSwitch: Boolean = false): SemanticsNodeInteraction {
        val model = hasText(text(R.string.settings_shared_default_model)) and hasText(subtitle) and hasClickAction()
        val matcher = if (canSwitch) model and hasText(text(R.string.settings_main_model_switch)) else model
        return compose.onNode(matcher)
    }

    private fun mainLabel() = "${main.name} · ${provider.displayName}"

    private fun details() =
        compose.onNode(hasText(text(R.string.settings_main_model_health_details)) and hasClickAction())

    private fun result(resource: Int, status: String) = context.getString(resource, status)

    private fun text(resource: Int) = context.getString(resource)
}
