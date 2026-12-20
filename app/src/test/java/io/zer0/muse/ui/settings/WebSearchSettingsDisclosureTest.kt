package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.web.CustomSearchEngine
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchCoordinator
import io.zer0.muse.web.WebSearchMode
import io.zer0.muse.web.WebSearchResponse
import io.zer0.muse.web.WebSearchResult
import io.zer0.muse.web.WebSearchStatus
import io.zer0.muse.web.orderKey
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebSearchSettingsDisclosureTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val config = MutableStateFlow(WebSearchConfig())
    private val lastSearch = MutableStateFlow<WebSearchResponse?>(null)
    private val repository = mockk<SettingsRepository> {
        coEvery { updateWebSearchConfig(any()) } coAnswers {
            config.value = firstArg<(WebSearchConfig) -> WebSearchConfig>()(config.value)
        }
    }
    private val services = koinApplication {
        modules(
            module {
                single<WebSearchCoordinator> {
                    mockk<WebSearchCoordinator> {
                        every { lastResponse } returns lastSearch
                    }
                }
                single(named("webSearch")) { OkHttpClient() }
            },
        )
    }

    @After
    fun closeServices() {
        services.close()
    }

    @Test
    fun searchServicesModePersistsAndTheServiceRowReportsTheConfiguredService() {
        config.value = WebSearchConfig(mode = WebSearchMode.LOCAL, enabled = true, providerName = " tavily ")
        var openings = 0
        showSection { openings++ }
        val serviceMode = text(R.string.settings141_scope_service_mode)
        val nativeMode = text(R.string.settings_web_search_mode_native)
        val automaticMode = text(R.string.settings_web_search_mode_auto)
        val serviceRow = hasText(text(R.string.settings_web_search_provider_list_title)) and hasClickAction()
        compose.onNode(serviceRow and hasText("Tavily")).performClick()
        compose.runOnIdle {
            assertEquals(1, openings)
            config.value = config.value.copy(providerName = "Auto")
        }
        compose.onNode(serviceRow and hasText(text(R.string.settings_search_auto_provider))).assertIsDisplayed()
        assertEquals(WebSearchMode.LOCAL, config.value.mode)

        compose.onNodeWithText(serviceMode).performClick()
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.onNode(hasText(serviceMode) and selected).assertIsSelected()
        compose.onNodeWithText(nativeMode).performClick()
        compose.onNodeWithText(nativeMode).assertIsDisplayed()
        compose.runOnIdle { assertEquals(WebSearchMode.NATIVE, config.value.mode) }

        compose.onNodeWithText(nativeMode).performClick()
        compose.onNodeWithText(automaticMode).performClick()
        compose.onNodeWithText(automaticMode).assertIsDisplayed()
        compose.runOnIdle { assertEquals(WebSearchMode.AUTO, config.value.mode) }

        val searchSwitch = compose.onNode(hasText(text(R.string.settings_web_search_enable)) and isToggleable())
        searchSwitch.performClick().assertIsOff()
        compose.runOnIdle { assertEquals(WebSearchMode.OFF, config.value.mode) }
    }

    @Test
    fun advancedShowsEditableOrderAndLatestResultsWithTheActualSource() {
        val custom = CustomSearchEngine(name = "Fixture search", endpoint = "https://example.invalid/search", enabled = true)
        config.value = WebSearchConfig(
            mode = WebSearchMode.LOCAL,
            enabled = true,
            fallbackEnabled = false,
            customEngines = listOf(custom),
            providerOrder = listOf(custom.orderKey, "Bing"),
        )
        lastSearch.value = WebSearchResponse(
            query = "fixture query",
            normalizedQuery = "fixture query",
            provider = custom.name,
            results = listOf(WebSearchResult("Fixture result", "https://example.invalid/result", "", custom.name)),
            status = WebSearchStatus.RESULTS,
        )
        showSection()
        val fallback = compose.onNode(hasText(text(R.string.settings_web_search_fallback)) and isToggleable())
        fallback.performScrollTo().assertIsOff().performClick().assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText(text(R.string.settings_common_advanced)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.settings_web_search_default_path)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.settings_web_search_default_path_desc)).assertDoesNotExist()

        compose.onNodeWithText(text(R.string.settings_web_search_diagnosis)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.settings_web_search_diagnostic_status, WebSearchStatus.RESULTS, custom.name))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.settings_web_search_diagnostic_results, 1))
            .performScrollTo().assertIsDisplayed()

        compose.onNode(
            hasText(text(R.string.settings_web_search_order_title)) and hasText(custom.name) and hasClickAction(),
        ).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.settings_web_search_order_without_fallback)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.ui106_searchmodel_move_up, custom.name))
            .assertIsNotEnabled()
        compose.onNodeWithContentDescription(context.getString(R.string.ui106_searchmodel_move_down, custom.name))
            .assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("Bing", custom.orderKey), config.value.providerOrder.take(2)) }
        compose.onNodeWithText(text(R.string.settings_web_search_order_reset)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), config.value.providerOrder) }
    }

    @Test
    fun explicitQueryTestNamesTheDestinationBeforeTheSearchActionIsAvailable() {
        compose.setContent {
            MaterialTheme {
                WebSearchProviderTypeSection(
                    providerKey = "Bing",
                    config = WebSearchConfig(),
                    settings = repository,
                    scope = rememberCoroutineScope(),
                    webSearchClient = OkHttpClient(),
                    onBack = {},
                )
            }
        }
        val notice = context.getString(R.string.ui107_searchmodel_query_notice, "Bing")
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        val search = compose.onNodeWithText(text(R.string.ui107_searchmodel_search))
        search.assertIsNotEnabled().assertHasNoClickAction()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("fixture query")
        search.assertIsEnabled().assertHasClickAction()
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
    }

    private fun showSection(onOpenProviderList: () -> Unit = {}) {
        compose.setContent {
            val current by config.collectAsState()
            KoinIsolatedContext(services) {
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        WebSearchSection(current, repository, onOpenProviderList)
                    }
                }
            }
        }
    }

    private fun text(resource: Int) = context.getString(resource)
}
