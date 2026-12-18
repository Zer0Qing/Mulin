package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.provider.ProviderProbeFailure
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProviderCatalogRecoveryControlsTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val setup = ProviderSetupState()
    private var retries = 0
    private var manualEntries = 0

    @Test
    fun unauthorizedAndNetworkFailuresRetainRetryWithoutSuggestingManualEntry() {
        setup.catalogFailure = ProviderProbeFailure.AUTH
        showControls()
        assertFailure(context.getString(ProviderProbeFailure.AUTH.messageRes()))
        manualButton().assertDoesNotExist()
        retryButton().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            setup.catalogFailure = ProviderProbeFailure.NETWORK
        }
        assertFailure(context.getString(ProviderProbeFailure.NETWORK.messageRes()))
        manualButton().assertDoesNotExist()
        retryButton().assertIsEnabled()
    }

    @Test
    fun unavailableEndpointAndEmptyListOfferAnActionEvenWithAnExistingModel() {
        setup.catalogFailure = ProviderProbeFailure.ENDPOINT
        showControls(hasTestTarget = true)
        assertFailure(context.getString(ProviderProbeFailure.ENDPOINT.messageRes()))
        manualButton().assertIsEnabled().performClick()
        retryButton().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, manualEntries)
            assertEquals(1, retries)
            setup.catalogFailure = ProviderProbeFailure.EMPTY_MODELS
        }
        assertFailure(context.getString(R.string.provider_edit_no_listed_models))
        manualButton().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(2, manualEntries) }
    }

    private fun showControls(hasTestTarget: Boolean = false) {
        compose.setContent {
            MaterialTheme {
                ProviderSetupControls(
                    setup = setup,
                    needsSave = false,
                    savedNew = false,
                    enabled = true,
                    missingCredentials = false,
                    needsAuthorization = false,
                    canStart = true,
                    hasTestTarget = hasTestTarget,
                    canList = true,
                    canChooseDefault = hasTestTarget,
                    onChooseDefault = {},
                    onFindTestModel = {},
                    onAddModel = { manualEntries++ },
                    onRetry = { retries++ },
                )
            }
        }
    }

    private fun assertFailure(reason: String) {
        compose.onNodeWithText(context.getString(R.string.provider_edit_model_list_failed, reason)).assertIsDisplayed()
    }

    private fun manualButton() =
        compose.onNode(hasText(context.getString(R.string.provider_edit_add_model_manually)) and hasClickAction())

    private fun retryButton() =
        compose.onNode(hasText(context.getString(R.string.provider_edit_retry_model_list)) and hasClickAction())
}
