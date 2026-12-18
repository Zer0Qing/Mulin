package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.CloudBackupConfig
import io.zer0.muse.backup.CloudBackupService
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThemeScheduleConfig
import io.zer0.muse.data.plugin.ToolPkgProviderService
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.rag.EmbeddingService
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.navigation.ChatDetailRoute
import io.zer0.muse.ui.navigation.HomeRoute
import io.zer0.muse.ui.navigation.SettingsAboutRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.navigation.SettingsCloudBackupRoute
import io.zer0.muse.ui.navigation.SettingsDeviceBackupRoute
import io.zer0.muse.ui.navigation.SettingsLiquidGlassRoute
import io.zer0.muse.ui.navigation.SettingsModelRoute
import io.zer0.muse.ui.navigation.SettingsNewProviderRoute
import io.zer0.muse.ui.navigation.SettingsProviderPickerRoute
import io.zer0.muse.ui.navigation.SettingsRagRoute
import io.zer0.muse.ui.navigation.SettingsRoute
import io.zer0.muse.ui.navigation.SettingsSearchRoute
import io.zer0.muse.ui.navigation.SettingsTutorialTopicRoute
import io.zer0.muse.ui.navigation.SettingsWebSearchRoute
import io.zer0.muse.ui.navigation.StatsRoute
import io.zer0.muse.ui.navigation.navigateSingleTop
import io.zer0.muse.ui.navigation.settingsNavGraph
import io.zer0.muse.ui.navigation.toolsNavGraph
import io.zer0.muse.ui.stats.StatsViewModel
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.LocalEffectiveThemeDecision
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.PluginSkinSource
import io.zer0.muse.ui.theme.ThemeDecision
import io.zer0.muse.ui.theme.ThemeDecisionSource
import io.zer0.muse.ui.theme.ThemeScheduler
import io.zer0.muse.ui.theme.ThemeSettingsSnapshot
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w320dp-h680dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navigation: NavHostController
    private val settings = mockk<SettingsRepository>()
    private val appearance = mockk<AppearanceSettingsStore>()
    private val chat = mockk<ChatViewModel>()
    private val appScope = CoroutineScope(SupervisorJob())
    private val ragConfig = MutableStateFlow<RagConfig?>(RagConfig())
    private val toolRounds = MutableStateFlow(50)
    private val embedding = mockk<EmbeddingService> {
        every { activeBackend } returns MutableStateFlow(null)
        coEvery { getProvider(any()) } returns mockk()
    }
    private val presets = mockk<PresetProviders>()
    private val backup = mockk<BackupService>()
    private val cloud = mockk<CloudBackupService>()
    private val webSearch = mockk<WebSearchCoordinator> {
        every { lastResponse } returns MutableStateFlow(null)
    }
    private val schedule = ThemeScheduleConfig()
    private val services = koinApplication {
        modules(
            module {
                single { settings }
                single { mockk<ThemeScheduler>() }
                single { mockk<UpdateNotifier>() }
                single { presets }
                single { mockk<ToolPkgProviderService>() }
                single { backup }
                factory {
                    mockk<StatsViewModel>(relaxUnitFun = true) {
                        every { state } returns MutableStateFlow(StatsViewModel.StatsUiState(isLoading = false, hasLoaded = true))
                    }
                }
                single { cloud }
                single { webSearch }
                single {
                    mockk<io.zer0.muse.data.plugin.PluginManager> {
                        every { revisionFlow } returns MutableStateFlow(0)
                        every { list() } returns emptyList()
                    }
                }
                single(named("webSearch")) { mockk<OkHttpClient>() }
                single { appScope }
                single { embedding }
                single<PluginSkinSource> {
                    mockk {
                        every { revisionFlow } returns flowOf(0)
                        every { listInstalledSkins(any()) } returns emptyList()
                    }
                }
            },
        )
    }

    @Before
    fun dependencies() {
        every { settings.appearance } returns appearance
        every { appearance.pageDisplay } returns mockk<PageDisplaySettings> {
            every { briefingUnreadMarkers } returns flowOf(true)
            every { workspaceFileTypeIcons } returns flowOf(true)
            every { settingsAppearanceSummaries } returns flowOf(true)
        }
        every { settings.chatPreferencesFlow } returns flowOf(ChatPreferences())
        every { settings.chatBackgroundFlow } returns flowOf(null)
        every { settings.chatBackgroundDarkFlow } returns flowOf(null)
        every { settings.chatGradientFlow } returns flowOf(null)
        every { settings.fontSizeScaleFlow } returns flowOf("medium")
        every { settings.customTitlePromptFlow } returns flowOf(null)
        every { settings.pasteAsFileThresholdFlow } returns flowOf(2000)
        every { settings.pasteAsFileEnabledFlow } returns flowOf(true)
        every { settings.tokenEstimateEnabledFlow } returns flowOf(false)
        every { settings.notificationPolicyFlow } returns flowOf("when_unfocused")
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        every { settings.sessionCacheSizeFlow } returns flowOf(5)
        every { settings.ragSettingsFlow } returns ragConfig
        every { settings.toolLoopMaxRoundsFlow } returns toolRounds
        coEvery { settings.saveToolLoopMaxRounds(any()) } answers { toolRounds.value = firstArg() }
        every { appearance.baseThemeModeFlow } returns flowOf(BaseThemeMode.SYSTEM)
        every { appearance.themeSettingsFlow } returns flowOf(ThemeSettingsSnapshot(BaseThemeMode.SYSTEM, schedule))
        every { appearance.homeLaunchPreferencesFlow } returns emptyFlow()
        every { appearance.customThemesFlow } returns flowOf(emptyList())
        every { settings.accountStateFlow } returns emptyFlow()
        every { settings.providersFlow } returns flowOf(emptyList())
        every { settings.providerManagementFlow } returns flowOf(emptyList<io.zer0.ai.core.ProviderConfig>() to false)
        every { settings.activeProviderIdFlow } returns flowOf(null)
        every { settings.providerConfigFlow } returns flowOf(null)
        every { settings.updateCheckEnabledFlow } returns flowOf(false)
        every { settings.latestReleaseInfoFlow } returns flowOf(null)
        every { settings.languageFlow } returns flowOf("")
        every { settings.getLanguageSync() } returns ""
        every { settings.highContrastFlow } returns flowOf(false)
        every { settings.liquidGlassFlow } returns flowOf(LiquidGlassConfig())
        every { settings.webSearchConfigFlow } returns flowOf(WebSearchConfig())
        every { settings.themeScheduleFlow } returns flowOf(schedule)
        every { settings.themeScheduleDiagnosticFlow } returns flowOf(null)
        every { presets.all } returns emptyList()
        every { presets.overseas } returns emptyList()
        every { presets.domestic } returns emptyList()
        every { settings.cloudBackupConfigFlow } returns flowOf(
            CloudBackupConfig(type = "webdav", webdavUrl = "fixture", webdavUsername = "fixture"),
        )
        coEvery { cloud.listBackups(any()) } returns emptyList()
        coEvery { backup.usesDeviceBackups(any()) } returns false
        coEvery { backup.deviceBackupVault() } throws IllegalStateException("No device vault in this fixture")
    }

    @After
    fun cleanup() {
        appScope.cancel()
        services.close()
    }

    @Test
    fun nestedAppearancePagesReturnOneLevelForBothBackControls() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        compose.onNodeWithText(label(R.string.settings_screen_appearance_label)).performScrollTo().performClick()
        assertRoute<SettingsAppearanceRoute>()
        compose.onNodeWithText(label(R.string.settings_theme_liquid_glass)).assertDoesNotExist()
        val display = label(R.string.settings_directory_display)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(display))
        compose.onNodeWithText(display).performScrollTo().performClick()
        assertDisplay()
        openGlassFromDisplay()
        toolbarBack()
        assertDisplay()
        openGlassFromDisplay()
        systemBack()
        assertDisplay()
        toolbarBack()
        assertRoute<SettingsAppearanceRoute>()
        systemBack()
        assertRoute<SettingsRoute>()
        toolbarBack()
        assertRoute<HomeRoute>()
    }

    @Test
    fun languageOpensTheSameDialogFromSettingsHomeAndAppearance() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        val language = label(R.string.settings_theme_language)
        val cancel = hasText(label(R.string.common_cancel)) and hasAnyAncestor(isDialog())

        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(language))
        compose.onNodeWithText(language).performClick()
        compose.onNode(hasText(label(R.string.app_language_en)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertRoute<SettingsRoute>()
        compose.onNode(cancel).performClick()

        val appearance = label(R.string.settings_screen_appearance_label)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(appearance))
        compose.onNodeWithText(appearance).performClick()
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(language))
        compose.onNodeWithText(language).performClick()
        compose.onNode(hasText(label(R.string.app_language_en)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertRoute<SettingsAppearanceRoute>()
        compose.onNode(cancel).performClick()
        assertRoute<SettingsAppearanceRoute>()
    }

    @Test
    fun addingProviderReturnsThroughPickerAndProviderList() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        val providers = label(R.string.settings_paper_providers)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(providers))
        compose.onNodeWithText(providers).performScrollTo().performClick()
        assertRoute<SettingsModelRoute>()
        compose.onNodeWithContentDescription(label(R.string.settings_provider_add)).performClick()
        assertRoute<SettingsProviderPickerRoute>()
        compose.onNodeWithText(label(R.string.settings_preset_custom)).performClick()
        assertRoute<SettingsNewProviderRoute>()
        systemBack()
        assertRoute<SettingsProviderPickerRoute>()
        toolbarBack()
        assertRoute<SettingsModelRoute>()
        systemBack()
        assertRoute<SettingsRoute>()
    }

    @Test
    fun deviceBackupReturnsToCloudPageAndDirectCloudEntryReturnsHome() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsCloudBackupRoute()) }
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToIndex(2)
        compose.onNodeWithText(label(R.string.device_backup_title)).performScrollTo().performClick()
        assertRoute<SettingsDeviceBackupRoute>()
        toolbarBack()
        assertRoute<SettingsCloudBackupRoute>()
        systemBack()
        assertRoute<HomeRoute>()
    }

    @Test
    fun webSearchReturnsToTheDirectoryOrTheActiveSearch() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        val title = label(R.string.settings_screen_web_search)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(title))
        compose.onNodeWithText(title).performScrollTo().performClick()
        assertRoute<SettingsWebSearchRoute>()
        toolbarBack()
        assertRoute<SettingsRoute>()

        compose.onNodeWithContentDescription(label(R.string.settings_paper_search)).performClick()
        assertRoute<SettingsSearchRoute>()
        val search = compose.onNode(hasSetTextAction())
        search.performTextInput(title)
        compose.onNode(hasText(title) and !hasSetTextAction()).performClick()
        assertRoute<SettingsWebSearchRoute>()
        systemBack()
        assertRoute<SettingsSearchRoute>()
        search.assertIsDisplayed()
    }

    @Test
    fun searchAndDirectEntryReturnToTheirSource() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        compose.onNodeWithContentDescription(label(R.string.settings_paper_search)).performClick()
        assertRoute<SettingsSearchRoute>()
        val search = compose.onNode(hasSetTextAction())
        val suggestions = compose.onNodeWithText(label(R.string.ui106_settings_search_suggestions))
        suggestions.assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.settings_search_hint)).assertIsDisplayed()
        search.performTextInput("No such setting 7143")
        suggestions.assertDoesNotExist()
        val noResults = compose.onNodeWithText(label(R.string.settings_search_no_results))
        noResults.assertIsDisplayed()
        compose.onNodeWithText(label(R.string.search_try_other)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.settings_search_hint)).assertIsDisplayed()
        val clear = compose.onNodeWithContentDescription(label(R.string.common_clear))
        clear.performClick()
        suggestions.assertIsDisplayed()
        noResults.assertDoesNotExist()
        val provider = label(R.string.settings_paper_providers)
        compose.onNode(hasText(provider) and hasClickAction()).performClick()
        compose.onNode(hasSetTextAction() and hasText(provider)).assertIsDisplayed()
        compose.onNode(hasTestTag("ui106-settings-result") and hasText(provider)).assertHasClickAction()
        suggestions.assertDoesNotExist()
        clear.performClick()
        val query = label(R.string.settings_theme_liquid_glass)
        search.performTextInput(query)
        compose.onNodeWithText(label(R.string.search_tab_message_content)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.search_tab_library)).assertDoesNotExist()
        // The query is also visible in the text field.
        compose.onNode(hasText(query) and !hasSetTextAction()).performClick()
        assertRoute<SettingsLiquidGlassRoute>()
        systemBack()
        assertRoute<SettingsSearchRoute>()
        search.assertIsDisplayed()
        compose.onNode(hasText(query) and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText(query) and !hasSetTextAction()).performClick()
        toolbarBack()
        search.assertIsDisplayed()

        compose.onNodeWithContentDescription(label(R.string.common_clear)).performClick()
        compose.onNode(hasText(query) and !hasSetTextAction()).assertDoesNotExist()
        suggestions.assertIsDisplayed()
        toolbarBack()
        assertRoute<SettingsRoute>()
        systemBack()
        assertRoute<HomeRoute>()
        compose.runOnIdle {
            navigation.navigateSingleTop(SettingsAppearanceSectionRoute(AppearanceSection.MATERIALS.name))
        }
        compose.onNodeWithText(label(R.string.settings_theme_liquid_glass)).assertIsDisplayed()
        toolbarBack()
        assertRoute<HomeRoute>()
    }

    @Test
    fun emptyUsageStatisticsReturnToTheirSettingsAndSearchEntryPoints() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        val usage = label(R.string.settings_directory_usage)
        val entry = hasText(usage) and hasClickAction()
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(entry)
        compose.onNode(entry).performClick()
        assertRoute<StatsRoute>()
        compose.onNodeWithText(label(R.string.stats_empty_title)).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.stats_empty_action)) and hasClickAction()).assertDoesNotExist()
        toolbarBack()
        assertRoute<SettingsRoute>()

        compose.onNodeWithContentDescription(label(R.string.settings_paper_search)).performClick()
        val search = compose.onNode(hasSetTextAction())
        search.performTextInput(usage)
        compose.onNode(hasTestTag("ui106-settings-result") and entry).performClick()
        assertRoute<StatsRoute>()
        compose.onNodeWithText(label(R.string.stats_empty_title)).assertIsDisplayed()
        toolbarBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText(usage)).assertIsDisplayed()
    }

    @Test
    fun aboutOpensTheProjectAndIssueListAsDistinctDestinations() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsAboutRoute) }
        val repo = label(R.string.settings_about_repo_home)
        val issues = label(R.string.settings_about_issues)
        val list = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG)
        val activity = shadowOf(compose.activity)
        for ((title, path) in listOf(repo to "/Zer0Qing/Mulin", issues to "/Zer0Qing/Mulin/issues")) {
            list.performScrollToNode(hasText(title))
            compose.onNode(hasText(title) and hasClickAction()).performClick()
            compose.runOnIdle {
                val intent = activity.nextStartedActivity
                assertEquals(Intent.ACTION_VIEW, intent?.action)
                assertEquals("github.com", intent?.data?.host)
                assertEquals(path, intent?.data?.path)
            }
        }
        list.performScrollToNode(hasText(repo))
        compose.onNodeWithText(label(R.string.settings_about_star)).assertDoesNotExist()
        val feedback = label(R.string.settings_about_feedback)
        list.performScrollToNode(hasText(feedback))
        compose.onNode(hasText(feedback) and hasClickAction()).assertIsDisplayed()
        val support = label(R.string.author_support_title)
        list.performScrollToNode(hasText(support))
        compose.onNode(hasText(support) and hasClickAction()).assertIsDisplayed()
    }

    @Test
    fun firstChatSampleOpensDraftAndReturnsToTheTutorial() {
        val greeting = label(R.string.onboarding_first_run_hello)
        every { chat.createChatDraft(greeting, any()) } answers {
            secondArg<() -> Unit>().invoke()
            kotlinx.coroutines.Job().apply { complete() }
        }
        start()
        compose.runOnIdle {
            navigation.navigateSingleTop(SettingsTutorialTopicRoute(TutorialTopic.FIRST_CHAT.name))
        }
        val sample = label(R.string.quick_task_try_sample)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(sample))
        compose.onNodeWithText(sample).performClick()
        assertRoute<ChatDetailRoute>()
        systemBack()
        assertRoute<SettingsTutorialTopicRoute>()
    }

    @Test
    fun engineSearchBringsTheControlIntoViewWithoutChangingItsValue() {
        every { settings.webSearchConfigFlow } returns flowOf(WebSearchConfig(providerName = "Bing"))
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        val engine = label(R.string.settings_web_search_engine)
        compose.onNode(hasSetTextAction()).performTextInput(engine)
        compose.onNode(hasText(engine) and !hasSetTextAction()).performClick()
        assertRoute<SettingsWebSearchRoute>()
        compose.onNode(hasTestTag("settings-search-target-Engine") and hasText(engine) and hasText("Bing"))
            .assertIsDisplayed()
            .assertHasClickAction()
        systemBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText(engine)).assertIsDisplayed()
        coVerify(exactly = 0) { settings.updateWebSearchConfig(any()) }
    }

    @Test
    fun settingsSearchShowsTheToolRoundControlAndPreservesItsValueUntilEdited() {
        start()
        val title = label(R.string.settings_chat_tool_rounds)
        searchForSetting(title)
        assertRoute<SettingsChatRoute>()
        compose.onNodeWithTag("settings-search-target-ToolRounds").assertIsDisplayed()
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithText("50").assertIsDisplayed()
        coVerify(exactly = 0) { settings.saveToolLoopMaxRounds(any()) }

        compose.onNodeWithText("50").performClick()
        compose.onNodeWithText("25").performClick()
        compose.onNodeWithText("25").assertIsDisplayed()
        coVerify(exactly = 1) { settings.saveToolLoopMaxRounds(25) }
        systemBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText(title)).assertIsDisplayed()
    }

    @Test
    fun pastePromptOptionsShowTheirUnitsAndRestoreSavedChoices() {
        val savedThreshold = MutableStateFlow(3000)
        val enabled = MutableStateFlow(true)
        every { settings.pasteAsFileThresholdFlow } returns savedThreshold
        every { settings.pasteAsFileEnabledFlow } returns enabled
        coEvery { settings.savePasteAsFileThreshold(any()) } answers { savedThreshold.value = firstArg() }
        coEvery { settings.savePasteAsFileEnabled(any()) } answers { enabled.value = firstArg() }
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsChatRoute) }

        val scroll = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG)
        val toggleLabel = label(R.string.settings_chat_paste_as_file)
        val toggle = compose.onNode(hasText(toggleLabel) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        val title = label(R.string.settings_chat_paste_as_file_threshold)
        scroll.performScrollToNode(hasText(title))
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.settings_chat_paste_prompt_boundary)).assertExists()

        val expand = SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        fun choice(value: Int) = compose.activity.resources.getQuantityString(R.plurals.settings_chat_paste_prompt_characters, value, value)

        coVerify(exactly = 0) { settings.savePasteAsFileThreshold(any()) }
        var previous = savedThreshold.value
        for (next in listOf(1000, 2000, 5000)) {
            compose.onNode(hasText(choice(previous)) and expand).performScrollTo().performClick()
            compose.onNode(hasText(choice(previous)) and selected).assertIsDisplayed()
            compose.onNode(hasText(choice(next)) and !expand).assertHasClickAction().performClick()
            coVerify(exactly = 1) { settings.savePasteAsFileThreshold(next) }
            previous = next
        }
        toggle.performScrollTo().performClick()
        compose.onNodeWithText(title).assertDoesNotExist()
        toggle.performClick()
        compose.onNode(hasText(choice(5000)) and expand).assertExists()
    }

    @Test
    fun chunkSearchOpensAdvancedSettingsEvenWithAnExtraErrorCard() {
        ragConfig.value = null
        start()
        val title = label(R.string.settings_rag_chunk_params_section)
        searchForSetting(title)
        assertRoute<SettingsRagRoute>()
        val anchor = compose.onNodeWithTag("settings-search-target-Chunking")
        anchor.assertIsDisplayed()
        compose.onNodeWithText(label(R.string.settings_rag_chunk_size)).assertIsDisplayed()
        compose.runOnIdle { ragConfig.value = RagConfig() }
        anchor.assertIsDisplayed()
        coVerify(exactly = 0) { settings.updateRagConfig(any()) }
        toolbarBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText(title)).assertIsDisplayed()

        compose.runOnIdle { navigation.navigateSingleTop(SettingsRagRoute) }
        val advanced = hasText(label(R.string.settings_common_advanced))
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(advanced)
        compose.onNode(advanced and SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).assertIsDisplayed()
    }

    private fun searchForSetting(title: String) {
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        compose.onNode(hasSetTextAction()).performTextInput(title)
        compose.onNode(hasText(title) and !hasSetTextAction()).performClick()
    }

    private fun start() {
        compose.setContent {
            val controller = rememberNavController()
            SideEffect { navigation = controller }
            val decision = ThemeDecision(false, null, ThemeDecisionSource.BASE_MODE)
            KoinIsolatedContext(services) {
                CompositionLocalProvider(LocalEffectiveThemeDecision provides decision) {
                    MuseTheme {
                        NavHost(controller, startDestination = HomeRoute) {
                            composable<HomeRoute> { Text("Home") }
                            composable<ChatDetailRoute> { Text("Draft") }
                            settingsNavGraph(controller, chat)
                            toolsNavGraph(controller, chat)
                        }
                    }
                }
            }
        }
    }

    private fun openGlassFromDisplay() {
        val glass = label(R.string.settings_theme_liquid_glass)
        compose.onNodeWithText(glass).performScrollTo().performClick()
        assertRoute<SettingsLiquidGlassRoute>()
    }

    private fun assertDisplay() {
        assertRoute<SettingsAppearanceSectionRoute>()
        compose.runOnIdle {
            assertEquals(
                AppearanceSection.DISPLAY.name,
                navigation.currentBackStackEntry?.toRoute<SettingsAppearanceSectionRoute>()?.section,
            )
        }
    }

    private inline fun <reified T : Any> assertRoute() {
        compose.runOnIdle { assertTrue(navigation.currentDestination?.hasRoute<T>() == true) }
    }

    private fun toolbarBack() = compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
    private fun systemBack() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    private fun label(id: Int) = compose.activity.getString(id)
}
