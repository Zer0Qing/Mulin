package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.screen.SearchScreen
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onAllNodesWithTag
import io.mockk.verify
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.ui.navigation.SettingsMediaRoute
import io.zer0.muse.ui.navigation.SettingsTaskRoutingRoute
import io.zer0.muse.ui.navigation.SettingsDataRoute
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
import androidx.compose.ui.test.assertTextContains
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
import io.zer0.memory.ai.MemoryAutoSaveScheduler
import io.zer0.memory.compile.MemoryCompiler
import io.zer0.memory.compile.MemoryFileWriter
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.reflection.MemoryContradictionStore
import io.zer0.memory.summary.MemoryDb
import io.zer0.memory.summary.SessionSummaryManager
import io.zer0.memory.ticker.MemoryConfig
import io.zer0.muse.R
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.CloudBackupConfig
import io.zer0.muse.backup.CloudBackupService
import io.zer0.muse.data.AccountState
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.ProxyConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ShareTemplateConfig
import io.zer0.muse.data.ThemeScheduleConfig
import io.zer0.muse.data.groupchat.GroupChatMemoryRepository
import io.zer0.muse.data.plugin.ToolPkgProviderService
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.feedback.AndroidFeedbackAttachmentStore
import io.zer0.muse.feedback.FeedbackController
import io.zer0.muse.feedback.FeedbackControllers
import io.zer0.muse.feedback.FeedbackType
import io.zer0.muse.feedback.FeedbackUiState
import io.zer0.muse.rag.EmbeddingService
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.navigation.AccountRoute
import io.zer0.muse.ui.navigation.ChatDetailRoute
import io.zer0.muse.ui.navigation.DataManagementRoute
import io.zer0.muse.ui.navigation.FeedbackRoute
import io.zer0.muse.ui.navigation.HomeRoute
import io.zer0.muse.ui.navigation.SettingsAboutRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.navigation.SettingsCloudBackupRoute
import io.zer0.muse.ui.navigation.SettingsDeviceBackupRoute
import io.zer0.muse.ui.navigation.SettingsDirectoryGroupRoute
import io.zer0.muse.ui.navigation.SettingsLiquidGlassRoute
import io.zer0.muse.ui.navigation.SettingsMemoryConfigRoute
import io.zer0.muse.ui.navigation.SettingsModelRoute
import io.zer0.muse.ui.navigation.SettingsNewProviderRoute
import io.zer0.muse.ui.navigation.SettingsProviderPickerRoute
import io.zer0.muse.ui.navigation.SettingsRagRoute
import io.zer0.muse.ui.navigation.SettingsRoute
import io.zer0.muse.ui.navigation.SettingsSearchRoute
import io.zer0.muse.ui.navigation.SettingsSecurityRoute
import io.zer0.muse.ui.navigation.SettingsTutorialTopicRoute
import io.zer0.muse.ui.navigation.SettingsWebSearchRoute
import io.zer0.muse.ui.navigation.StatsRoute
import io.zer0.muse.ui.navigation.navigateSingleTop
import io.zer0.muse.ui.navigation.settingsNavGraph
import io.zer0.muse.ui.navigation.toolsNavGraph
import io.zer0.muse.ui.speech.PlaybackState
import io.zer0.muse.ui.speech.TtsManager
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
import io.zer0.muse.update.AppUpdateDownloadState
import io.zer0.muse.update.AppUpdateManager
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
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
    private val sessions = mockk<SessionRepository>(relaxed = true)
    private val facts = mockk<FactStore>(relaxed = true)
    private val services = koinApplication {
        modules(
            module {
                single { settings }
                single {
                    mockk<TtsManager>(relaxUnitFun = true) {
                        every { playbackState } returns MutableStateFlow(PlaybackState())
                        every { isReady } returns MutableStateFlow(false)
                        every { initFailedState } returns MutableStateFlow(false)
                    }
                }
                single { sessions }
                single { facts }
                single { mockk<SessionSummaryManager>(relaxed = true) }
                single { mockk<MemoryCompiler>(relaxed = true) }
                single { mockk<FactDbProvider>(relaxed = true) }
                single { mockk<MemoryFileWriter>(relaxed = true) }
                single { mockk<PinnedMemoryStore>(relaxed = true) }
                single { mockk<MemoryDb>(relaxed = true) }
                single { mockk<MemoryAutoSaveScheduler>(relaxed = true) }
                single { mockk<GroupChatMemoryRepository>(relaxed = true) }
                single { mockk<MemoryContradictionStore>(relaxed = true) }
                single {
                    mockk<AppUpdateManager> {
                        every { state } returns MutableStateFlow(AppUpdateDownloadState.Idle)
                    }
                }
                single { mockk<AndroidFeedbackAttachmentStore>() }
                single {
                    val controller = mockk<FeedbackController>(relaxUnitFun = true) {
                        every { state } returns MutableStateFlow(FeedbackUiState(loaded = true))
                    }
                    mockk<FeedbackControllers>().also { controllers -> every { controllers[any()] } returns controller }
                }
                single { mockk<ThemeScheduler>() }
                single { mockk<UpdateNotifier>() }
                single { presets }
                single { mockk<ToolPkgProviderService>() }
                single { backup }
                single { mockk<io.zer0.muse.data.stats.AutoBackupHelper>() }
                single { mockk<io.zer0.muse.data.audit.AuditLogger>() }
                single {
                    mockk<io.zer0.muse.data.stats.AutoBackupLogDao> {
                        every { observeRecent(20) } returns flowOf(emptyList())
                    }
                }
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
            every { drawerTitleModelName } returns flowOf(false)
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
        val service = label(R.string.settings_web_search_provider_list_title)
        compose.onNode(hasSetTextAction()).performTextInput(engine)
        compose.onNode(hasText(service) and !hasSetTextAction()).performClick()
        assertRoute<SettingsWebSearchRoute>()
        compose.onNode(hasTestTag("settings-search-target-Engine") and hasText(service) and hasText("Bing"))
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

    @Test
    fun directoryOpensBothNetworkGroupsAndPreservesTheFourOriginalDestinations() {
        every { settings.piiGuardEnabledFlow } returns flowOf(true)
        every { settings.proxyConfigFlow } returns flowOf(ProxyConfig())
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        for (group in SettingsNetworkGroup.entries) {
            val label = label(group.titleRes)
            compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performScrollTo().performClick()
            assertRoute<SettingsDirectoryGroupRoute>()
            compose.runOnIdle { assertEquals(group.name, navigation.currentBackStackEntry?.toRoute<SettingsDirectoryGroupRoute>()?.kind) }
            val target = SettingsDirectoryRow.Group(SettingsGroupKind.CONNECTION, group)
            for (entry in SettingsDirectory.sections(target).single().entries) {
                compose.onNode(hasTestTag(SETTINGS_ENTRY_ROW_TAG) and hasText(label(SettingsDirectory.title(entry.id)))).assertIsDisplayed()
            }
            toolbarBack()
            assertRoute<SettingsRoute>()
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        compose.runOnIdle { navigation.navigateSingleTop(SettingsDirectory.route(SettingsGroupKind.CONNECTION)) }
        listOf(SettingsEntryId.PROXY, SettingsEntryId.BROWSER, SettingsEntryId.CONNECTOR, SettingsEntryId.CONNECTION_SERVICE).forEach {
            compose.onNodeWithText(label(SettingsDirectory.title(it))).performScrollTo().assertIsDisplayed()
        }
        systemBack()
        assertRoute<SettingsRoute>()
    }

    @Test
    fun memoryConfigurationOpensInTwoTapsAndReturnsWithoutWriting() {
        every { settings.piiGuardEnabledFlow } returns flowOf(true)
        every { settings.proxyConfigFlow } returns flowOf(ProxyConfig())
        every { settings.memoryConfigFlow } returns flowOf(MemoryConfig())
        every { settings.memoryEnabledFlow } returns flowOf(true)
        every { settings.experienceEnabledFlow } returns flowOf(false)
        every { settings.floorLimiterEnabledFlow } returns flowOf(false)
        every { settings.floorLimitFlow } returns flowOf(16)
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        val category = label(R.string.settings_group_memory)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(category))
        compose.onNodeWithText(category).performScrollTo().performClick()
        assertRoute<SettingsDirectoryGroupRoute>()
        val config = label(R.string.settings_memory_page_title)
        compose.onNodeWithText(config).performScrollTo().performClick()
        assertRoute<SettingsMemoryConfigRoute>()
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(label(R.string.memory_space_manage_title)))
        compose.onNodeWithText(label(R.string.memory_space_manage_title)).performScrollTo().assertIsDisplayed()
        toolbarBack()
        assertRoute<SettingsDirectoryGroupRoute>()
        compose.onNodeWithText(config).assertIsDisplayed()
        systemBack()
        assertRoute<SettingsRoute>()
        coVerify(exactly = 0) { settings.saveMemoryEnabled(any()) }
    }

    @Test
    fun profileCacheEntryPreservesDraftAndDeletingRequiresSeparateConfirmation() {
        every { settings.accountStateFlow } returns flowOf(AccountState(profileName = "Sample"))
        start()
        compose.runOnIdle { navigation.navigateSingleTop(AccountRoute) }
        compose.onNodeWithText(label(R.string.account_shared_name_disclosure)).assertIsDisplayed()
        compose.onNodeWithTag("ui106_about_display_name").assertIsDisplayed()
        val nameField = compose.onNode(hasSetTextAction())
        nameField.performTextReplacement("Draft")
        nameField.assertTextContains("Draft")
        compose.onNodeWithText(label(R.string.settings_nav_manage_cache)).performScrollTo().performClick()
        assertRoute<DataManagementRoute>()
        compose.onNodeWithText(label(R.string.data_management_clear_cache)).assertIsDisplayed()
        compose.onNode(isDialog()).assertDoesNotExist()
        for ((action, warning) in listOf(
            R.string.data_management_clear_chats to R.string.storage_chats_confirm,
            R.string.data_management_reset_memory to R.string.data_management_reset_memory_confirm,
        )) {
            val item = hasText(label(action)) and hasClickAction()
            compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(item)
            compose.onNode(item).performScrollTo().performClick()
            compose.onNodeWithText(label(warning)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.common_cancel)).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
        }
        coVerify(exactly = 0) { sessions.clearConversations(any()) }
        coVerify(exactly = 0) { facts.clearAllWithLinks() }
        coVerify(exactly = 0) { settings.logout() }
        toolbarBack()
        assertRoute<AccountRoute>()
        compose.onNodeWithTag("ui106_about_display_name").performScrollTo().assertIsDisplayed()
        nameField.assertTextContains("Draft")
        toolbarBack()
        compose.onNodeWithText(label(R.string.common_cancel)).performClick()
        nameField.assertTextContains("Draft")
        toolbarBack()
        compose.onNodeWithText(label(R.string.settings_unsaved_discard)).performClick()
        assertRoute<HomeRoute>()
        coVerify(exactly = 0) { settings.updateUserProfile(any()) }
    }

    @Test
    fun feedbackLinksOpenTheRightFormAndReturnToHelp() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsAboutRoute) }
        for ((title, type) in listOf(
            R.string.ui106_settings_feedback to FeedbackType.EXPERIENCE,
            R.string.settings_about_feedback to FeedbackType.ISSUE,
        )) {
            val link = hasText(label(title)) and hasClickAction()
            compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(link)
            compose.onNode(link).performScrollTo().performClick()
            assertRoute<FeedbackRoute>()
            compose.runOnIdle { assertEquals(type.wireName, navigation.currentBackStackEntry?.toRoute<FeedbackRoute>()?.type) }
            toolbarBack()
            assertRoute<SettingsAboutRoute>()
            compose.onNode(link).assertIsDisplayed()
        }
    }

    @Test
    fun searchRoutesAreReadOnlyUntilTheSelectedControlIsInvoked() {
        val saved = ChatPreferences(use24Hour = true, showTimestamp = false, showReasoning = true, forceReasoning = false)
        every { settings.chatPreferencesFlow } returns flowOf(saved)
        start()
        val checks = listOf(
            Triple("24 小时制", SettingsSearchFocus.TimeFormat, true),
            Triple("聊天 时间戳", SettingsSearchFocus.Timestamp, false),
            Triple("强制返回思考", SettingsSearchFocus.ForceReasoning, false),
            Triple("思考过程", SettingsSearchFocus.Thinking, true),
            Triple("思考档位", SettingsSearchFocus.ReasoningLevel, false),
        )
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        checks.forEachIndexed { index, (query, focus, checked) ->
            selectFirstResult(query)
            assertRoute<SettingsChatRoute>()
            val control = fullyVisible(focus)
            if (checked) control.assertIsOn() else control.assertIsOff()
            coVerify(exactly = 0) { settings.updateChatPreferences(any()) }
            if (index % 2 == 0) systemBack() else toolbarBack()
            assertRoute<SettingsSearchRoute>()
            compose.onNode(hasSetTextAction() and hasText(query)).assertIsDisplayed()
            compose.onAllNodesWithTag("ui106-settings-result")[0].assertIsDisplayed()
        }
    }

    @Test
    fun goingBackRestoresANonFirstResultAtTheSameOffset() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement("模型")
        field.performImeAction()
        val row = compose.onNode(hasTestTag("ui106-settings-result") and hasText(label(R.string.settings_chat_show_model)))
        row.performScrollTo().assertIsDisplayed()
        val before = row.fetchSemanticsNode().positionInRoot.y
        row.performClick()
        assertRoute<SettingsChatRoute>()
        fullyVisible(SettingsSearchFocus.ChatModel)
        coVerify(exactly = 0) { settings.updateChatPreferences(any()) }
        toolbarBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText("模型")).assertIsDisplayed()
        assertEquals(before, row.assertIsDisplayed().fetchSemanticsNode().positionInRoot.y, 1f)
    }

    @Test
    fun defaultThinkingWaitsForProvidersAndDoesNotForceReasoning() {
        val providers = kotlinx.coroutines.flow.MutableSharedFlow<List<io.zer0.ai.core.ProviderConfig>>(replay = 1)
        every { settings.providersFlow } returns providers
        every { settings.chatPreferencesFlow } returns flowOf(ChatPreferences(defaultDeepThinking = true, forceReasoning = false))
        every { settings.selectedModelIdFlow } returns flowOf(null)
        every { settings.defaultChatBindingFlow } returns flowOf(null)
        every { settings.utilityModelBindingFlow } returns flowOf(null)
        every { settings.utilityLargeModelBindingFlow } returns flowOf(null)
        every { settings.visionSelectionFlow } returns flowOf(null to null)
        every { settings.customCompressPromptFlow } returns flowOf(null)
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        selectFirstResult("默认深度思考")
        assertRoute<SettingsTaskRoutingRoute>()
        compose.onNodeWithTag("settings-search-target-DefaultThinking").assertDoesNotExist()
        compose.runOnIdle { providers.tryEmit(emptyList()) }
        fullyVisible(SettingsSearchFocus.DefaultThinking).assertIsOn()
        compose.onNodeWithText(label(R.string.settings_chat_force_reasoning)).assertDoesNotExist()
        coVerify(exactly = 0) { settings.updateChatPreferences(any()) }
        toolbarBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText("默认深度思考")).assertIsDisplayed()
    }

    @Test
    fun similarityOpensAdvancedWithoutEditingThresholdAndKeepsResultPosition() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        val top = selectFirstResult("相似度")
        assertRoute<SettingsRagRoute>()
        fullyVisible(SettingsSearchFocus.Similarity)
        compose.onNodeWithText(label(R.string.settings_rag_similarity_threshold)).assertIsDisplayed()
        coVerify(exactly = 0) { settings.updateRagConfig(any()) }
        systemBack()
        assertRoute<SettingsSearchRoute>()
        assertEquals(top, compose.onAllNodesWithTag("ui106-settings-result")[0].fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNode(hasSetTextAction() and hasText("相似度")).assertIsDisplayed()
    }

    @Test
    fun restoringTargetsTheLocalImportButtonWithoutLaunchingAPicker() {
        every { sessions.observeSessionCount() } returns flowOf(0)
        every { sessions.observeMessageCount() } returns flowOf(0)
        every { sessions.observeExportableSessions() } returns flowOf(emptyList())
        every { settings.cloudBackupConfigFlow } returns flowOf(CloudBackupConfig())
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        selectFirstResult("恢复数据")
        assertRoute<SettingsDataRoute>()
        fullyVisible(SettingsSearchFocus.ImportBackup).assertHasClickAction().assertTextContains(label(R.string.settings_backup_import))
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(null, shadowOf(compose.activity).nextStartedActivityForResult)
        systemBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText("恢复数据")).assertIsDisplayed()
    }

    @Test
    fun chatShortcutsOpenTheSharedEditorsWithoutChangingTheSavedPreferences() {
        every { settings.shareTemplateFlow } returns flowOf(ShareTemplateConfig())
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsChatRoute) }
        val list = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG)
        val appearanceLink = hasText(label(R.string.settings_directory_chat_style)) and hasClickAction()
        list.performScrollToNode(appearanceLink)
        compose.onNode(appearanceLink).performScrollTo().performClick()
        assertRoute<SettingsAppearanceSectionRoute>()
        compose.runOnIdle {
            assertEquals(AppearanceSection.CHAT_STYLE.name, navigation.currentBackStackEntry?.toRoute<SettingsAppearanceSectionRoute>()?.section)
        }
        toolbarBack()
        assertRoute<SettingsChatRoute>()
        compose.onNode(appearanceLink).assertIsDisplayed()

        val shareLink = hasText(label(R.string.settings_security_share_template_section)) and hasClickAction()
        list.performScrollToNode(shareLink)
        compose.onNode(shareLink).performScrollTo().assertIsDisplayed()
        val originalOffset = compose.onNode(shareLink).fetchSemanticsNode().positionInRoot.y
        compose.onNode(shareLink).performClick()
        assertRoute<SettingsSecurityRoute>()
        compose.onNodeWithText(label(R.string.settings_security_share_template_section)).assertIsDisplayed()
        systemBack()
        assertRoute<SettingsChatRoute>()
        compose.onNode(shareLink).assertIsDisplayed()
        assertEquals(originalOffset, compose.onNode(shareLink).fetchSemanticsNode().positionInRoot.y, 1f)
        coVerify(exactly = 0) { settings.updateShareTemplate(any()) }
        coVerify(exactly = 0) { settings.updateChatPreferences(any()) }
    }

    @Test
    fun memorySearchWaitsForTheStoredSwitchAndPreservesAnOffValue() {
        val enabled = kotlinx.coroutines.flow.MutableSharedFlow<Boolean>(replay = 1)
        every { settings.memoryConfigFlow } returns flowOf(MemoryConfig())
        every { settings.memoryEnabledFlow } returns enabled
        every { settings.experienceEnabledFlow } returns flowOf(false)
        every { settings.floorLimiterEnabledFlow } returns flowOf(false)
        every { settings.floorLimitFlow } returns flowOf(16)
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        selectFirstResult(label(R.string.settings_assistant_memory_enable))
        assertRoute<SettingsMemoryConfigRoute>()
        compose.onNodeWithTag("settings-search-target-MemoryEnabled").assertDoesNotExist()
        compose.runOnIdle { assertTrue(enabled.tryEmit(false)) }
        fullyVisible(SettingsSearchFocus.MemoryEnabled).assertIsOff()
        systemBack()
        assertRoute<SettingsSearchRoute>()
        coVerify(exactly = 0) { settings.saveMemoryEnabled(any()) }
    }

    @Test
    fun automaticModelModeAndAutomaticServiceChangeOnlyTheirOwnField() {
        val original = WebSearchConfig(providerName = "Bing", mode = io.zer0.muse.web.WebSearchMode.LOCAL, enabled = true)
        val config = MutableStateFlow(original)
        every { settings.webSearchConfigFlow } returns config
        coEvery { settings.updateWebSearchConfig(any()) } coAnswers {
            config.value = firstArg<(WebSearchConfig) -> WebSearchConfig>()(config.value)
        }
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        selectFirstResult(label(R.string.settings_web_search_mode_auto))
        assertRoute<SettingsWebSearchRoute>()
        fullyVisible(SettingsSearchFocus.WebMode)
        coVerify(exactly = 0) { settings.updateWebSearchConfig(any()) }
        compose.onNodeWithText(label(R.string.settings141_scope_service_mode)).performClick()
        compose.onNodeWithText(label(R.string.settings_web_search_mode_auto)).performClick()
        compose.runOnIdle {
            assertEquals(original.copy(mode = io.zer0.muse.web.WebSearchMode.AUTO), config.value)
            config.value = original
        }
        toolbarBack()
        selectFirstResult(label(R.string.settings_search_auto_provider))
        assertRoute<io.zer0.muse.ui.navigation.SettingsWebSearchProviderRoute>()
        compose.runOnIdle {
            assertEquals("Auto", navigation.currentBackStackEntry?.toRoute<io.zer0.muse.ui.navigation.SettingsWebSearchProviderRoute>()?.providerKey)
        }
        val toggle = fullyVisible(SettingsSearchFocus.AutoService).assertIsOff()
        coVerify(exactly = 1) { settings.updateWebSearchConfig(any()) }
        toggle.performClick()
        compose.runOnIdle { assertEquals(original.copy(providerName = "Auto"), config.value) }
        coVerify(exactly = 2) { settings.updateWebSearchConfig(any()) }
        systemBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText(label(R.string.settings_search_auto_provider))).assertIsDisplayed()
    }

    @Test
    fun disabledWebSearchExplainsTheModeWithoutTurningItOn() {
        every { settings.webSearchConfigFlow } returns flowOf(
            WebSearchConfig(enabled = false, mode = io.zer0.muse.web.WebSearchMode.OFF, providerName = "Bing"),
        )
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        selectFirstResult("自动优先模型搜索")
        fullyVisible(SettingsSearchFocus.WebMode)
        compose.onNodeWithText(label(R.string.settings_search_mode_off)).assertIsDisplayed()
        coVerify(exactly = 0) { settings.updateWebSearchConfig(any()) }
    }

    @Test
    fun delayedChatPreferenceWaitsWithoutWritingAndFailureCanBeRetried() {
        val deferred = kotlinx.coroutines.flow.MutableSharedFlow<Int>(replay = 1)
        var reads = 0
        every { settings.sessionCacheSizeFlow } returns kotlinx.coroutines.flow.flow {
            reads++
            if (reads == 1) throw java.io.IOException("fixture unavailable")
            emit(deferred.first())
        }
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsChatRoute) }
        compose.onNodeWithText(label(R.string.settings_chat_loading_failed)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_retry)).performClick()
        compose.onNodeWithText(label(R.string.settings_chat_show_timestamp)).assertDoesNotExist()
        compose.runOnIdle { assertTrue(deferred.tryEmit(8)) }
        compose.onNodeWithText(label(R.string.settings_chat_show_timestamp)).performScrollTo().assertIsDisplayed()
        coVerify(exactly = 0) { settings.updateChatPreferences(any()) }
        coVerify(exactly = 0) { settings.saveSessionCacheSize(any()) }
        toolbarBack()
        assertRoute<HomeRoute>()
    }

    @Test
    fun delayedBindingDoesNotExposeASyntheticDefaultModel() {
        val binding = kotlinx.coroutines.flow.MutableSharedFlow<io.zer0.muse.data.routing.UtilityModelBinding?>(replay = 1)
        every { settings.selectedModelIdFlow } returns flowOf(null)
        every { settings.defaultChatBindingFlow } returns binding
        every { settings.utilityModelBindingFlow } returns flowOf(null)
        every { settings.utilityLargeModelBindingFlow } returns flowOf(null)
        every { settings.visionSelectionFlow } returns flowOf(null to null)
        every { settings.customCompressPromptFlow } returns flowOf(null)
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        selectFirstResult("默认模型")
        compose.onNodeWithTag("settings-search-target-ShareDefault").assertDoesNotExist()
        compose.runOnIdle { assertTrue(binding.tryEmit(null)) }
        fullyVisible(SettingsSearchFocus.ShareDefault)
        val guidance = label(R.string.settings_agent_no_models_hint).trimEnd('.', '。')
        val subtitle = compose.activity.getString(R.string.settings141_scope_shared_model, guidance)
        assertTrue(label(R.string.settings_paper_providers) in subtitle)
        assertTrue(".." !in subtitle && "。。" !in subtitle)
        compose.onNodeWithText(subtitle, useUnmergedTree = true).assertIsDisplayed()
        coVerify(exactly = 0) { settings.updateChatPreferences(any()) }
    }

    private class DelayedPreference<T : Any>(private val failures: Int = 0) {
        private val values = MutableSharedFlow<T>(replay = 1)
        var attempts = 0
        var active = 0
        var peak = 0
        val source = flow {
            attempts++
            active++
            peak = maxOf(peak, active)
            try {
                if (attempts <= failures) throw java.io.IOException("synthetic preference read")
                emitAll(values)
            } finally {
                active--
            }
        }

        fun publish(value: T) = assertTrue(values.tryEmit(value))
    }

    @Test
    fun messageFontWaitsEightSecondsThenRecoversFromTheOriginalStream() {
        checkFirstPreference(SettingsSearchFocus.MessageFontSize, failures = 0)
    }

    @Test
    fun messageFontRecoversAfterAnExplicitRetryFailsAndAnotherSucceeds() {
        checkFirstPreference(SettingsSearchFocus.MessageFontSize, failures = 2)
    }

    @Test
    fun pitchWaitsEightSecondsThenRecoversFromTheOriginalStream() {
        checkFirstPreference(SettingsSearchFocus.Pitch, failures = 0)
    }

    @Test
    fun pitchRecoversAfterAnExplicitRetryFailsAndAnotherSucceeds() {
        checkFirstPreference(SettingsSearchFocus.Pitch, failures = 2)
    }

    private fun checkFirstPreference(focus: SettingsSearchFocus, failures: Int) {
        val chatSource = DelayedPreference<ChatPreferences>(failures)
        val speechSource = DelayedPreference<MediaConfig>(failures)
        val speech = focus == SettingsSearchFocus.Pitch
        val source = if (speech) speechSource else chatSource
        val query = if (speech) "Pitch" else "消息字号"
        if (speech) every { settings.mediaConfigFlow } returns speechSource.source
        else every { settings.chatPreferencesFlow } returns chatSource.source
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        val offset = selectFirstResult(query)
        if (speech) {
            assertRoute<SettingsMediaRoute>()
        } else {
            assertRoute<SettingsAppearanceSectionRoute>()
            compose.runOnIdle {
                assertEquals(AppearanceSection.CHAT_STYLE.name, navigation.currentBackStackEntry?.toRoute<SettingsAppearanceSectionRoute>()?.section)
            }
        }
        val tag = "settings-search-target-${focus.name}"
        val title = label(if (speech) R.string.settings_media_pitch else R.string.settings_chat_message_font_size)
        val control = compose.onNodeWithTag(tag)
        val retry = compose.onNodeWithText(label(R.string.common_retry))
        val error = compose.onNodeWithText(label(R.string.common_load_failed))
        control.assertDoesNotExist()
        compose.onNodeWithText(title).assertDoesNotExist()
        if (failures == 0) {
            compose.mainClock.advanceTimeBy(7_000)
            retry.assertDoesNotExist()
            error.assertDoesNotExist()
            compose.mainClock.advanceTimeBy(1_500)
            error.assertIsDisplayed()
            retry.assertIsDisplayed()
            control.assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(1, source.attempts)
                assertEquals(1, source.active)
            }
        } else {
            repeat(failures) { index ->
                error.assertIsDisplayed()
                compose.runOnIdle { assertEquals(index + 1, source.attempts) }
                retry.assertIsDisplayed().performClick()
                control.assertDoesNotExist()
            }
            retry.assertDoesNotExist()
        }
        compose.runOnIdle {
            assertEquals(failures + 1, source.attempts)
            assertEquals(1, source.active)
            if (speech) speechSource.publish(MediaConfig(ttsPitch = 1.4f, ttsSpeechRate = 0.8f))
            else chatSource.publish(ChatPreferences(messageFontScale = 1.2f))
        }
        error.assertDoesNotExist()
        retry.assertDoesNotExist()
        val node = fullyVisible(focus)
        val inside = hasAnyAncestor(hasTestTag(tag))
        compose.onNode(inside and hasText(title)).assertIsDisplayed()
        compose.onNode(inside and hasText(if (speech) "1.4x" else "120%")).assertIsDisplayed()
        val before = node.fetchSemanticsNode().positionInRoot.y
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(before, fullyVisible(focus).fetchSemanticsNode().positionInRoot.y, 1f)
        compose.runOnIdle {
            assertEquals(1, source.peak)
            assertEquals(failures + 1, source.attempts)
        }
        if (failures == 0) toolbarBack() else systemBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText(query)).assertIsDisplayed()
        assertEquals(offset, compose.onAllNodesWithTag("ui106-settings-result")[0].fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.runOnIdle { assertEquals(0, source.active) }
        assertNoSpeechOrChatWrites()
    }

    private fun assertNoSpeechOrChatWrites() {
        coVerify(exactly = 0) {
            settings.updateChatPreferences(any())
            settings.updateMediaConfig(any())
            settings.saveMediaConfig(any())
        }
        verify(exactly = 0) {
            settings.saveSpeechControls(rate = any())
            settings.saveSpeechControls(pitch = any())
        }
    }

    @Test
    fun backFromEmptyChatAndTimedOutSpeechCancelsTheRetryWithoutWrites() {
        val speech = DelayedPreference<MediaConfig>()
        every { settings.chatPreferencesFlow } returns emptyFlow()
        every { settings.mediaConfigFlow } returns speech.source
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
        selectFirstResult("消息字号")
        assertRoute<SettingsAppearanceSectionRoute>()
        compose.onNodeWithText(label(R.string.common_load_failed)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_retry)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.settings_chat_message_font_size)).assertDoesNotExist()
        toolbarBack()
        assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText("消息字号")).assertIsDisplayed()
        selectFirstResult("Pitch")
        assertRoute<SettingsMediaRoute>()
        compose.mainClock.advanceTimeBy(8_500)
        compose.onNodeWithText(label(R.string.common_retry)).assertIsDisplayed().performClick()
        compose.onNodeWithText(label(R.string.common_retry)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.settings_media_pitch)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2, speech.attempts)
            assertEquals(1, speech.active)
            assertEquals(1, speech.peak)
        }
        systemBack()
        assertRoute<SettingsSearchRoute>()
        compose.runOnIdle {
            assertEquals(0, speech.active)
            speech.publish(MediaConfig(ttsPitch = 1.4f))
        }
        compose.onNode(hasSetTextAction() and hasText("Pitch")).assertIsDisplayed()
        compose.onNodeWithTag("settings-search-target-Pitch").assertDoesNotExist()
        assertNoSpeechOrChatWrites()
    }

    @Test
    fun mediaRefreshPreservesAnEditedFieldAndTheBackGuard() {
        val initial = MediaConfig(ttsEngine = "openai", ttsFollowProvider = false, ttsEndpoint = "fixture-start")
        val source = DelayedPreference<MediaConfig>()
        every { settings.mediaConfigFlow } returns flow {
            emitAll(source.source.take(2))
            throw java.io.IOException("synthetic refresh error")
        }
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsMediaRoute) }
        compose.runOnIdle { source.publish(initial) }
        compose.onNode(hasSetTextAction() and hasText("fixture-start")).performTextReplacement("fixture-draft")
        compose.runOnIdle { source.publish(initial.copy(ttsVoice = "fixture-voice", ttsPitch = 1.4f)) }
        compose.runOnIdle { assertEquals(0, source.active) }
        compose.onNodeWithText(label(R.string.common_retry)).assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("fixture-draft")).assertExists()
        systemBack()
        compose.onNodeWithText(label(R.string.settings_unsaved_changes_title)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_cancel)).performClick()
        compose.onNode(hasSetTextAction() and hasText("fixture-draft")).assertExists()
        toolbarBack()
        compose.onNodeWithText(label(R.string.settings_unsaved_discard)).performClick()
        assertRoute<HomeRoute>()
        compose.runOnIdle {
            assertEquals(1, source.attempts)
            assertEquals(0, source.active)
        }
        assertNoSpeechOrChatWrites()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w760dp-h840dp-mdpi")
    fun settingsResultFollowsWindowChangesUntilTheReaderScrolls() = checkResize(global = false, scale = 1.3f)

    @Test
    @Config(qualifiers = "zh-rCN-w760dp-h840dp-mdpi")
    fun globalResultFollowsWindowChangesUntilTheReaderScrolls() = checkResize(global = true, scale = 1.6f)

    @Test
    @Config(qualifiers = "zh-rCN-w760dp-h840dp-mdpi")
    fun settingsResultRetainsTheActualControlWithExtraLargeText() = checkResize(global = false, scale = 1.6f)

    @Test
    @Config(qualifiers = "zh-rCN-w760dp-h840dp-mdpi")
    fun globalResultRetainsTheActualControlWithLargeText() = checkResize(global = true, scale = 1.3f)

    private fun checkResize(global: Boolean, scale: Float) {
        val query = "强制返回思考"
        val wide = mutableStateOf(false)
        val search = mockk<ChatViewModel>(relaxed = true)
        every { search.state } returns MutableStateFlow(ChatUiState(searchQuery = query, searchTab = 0))
        compose.setContent {
            val controller = rememberNavController()
            SideEffect { navigation = controller }
            KoinIsolatedContext(services) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    MuseTheme {
                        Box(if (wide.value) Modifier.size(700.dp, 320.dp) else Modifier.size(400.dp, 700.dp)) {
                            NavHost(controller, startDestination = HomeRoute) {
                                composable<HomeRoute> {
                                    if (global) {
                                        SearchScreen(
                                            onBack = {},
                                            onOpenSession = { false },
                                            onOpenMessage = { _, _, _ -> false },
                                            onConversationOpened = {},
                                            onOpenKnowledge = { _, _ -> },
                                            onOpenPlugin = {},
                                            onOpenTask = {},
                                            onOpenSetting = { record ->
                                                val destination = requireNotNull(record.action as? SettingsEntryAction.Navigate)
                                                controller.openSettingsResult(destination, record.focus)
                                            },
                                            viewModel = search,
                                        )
                                    }
                                }
                                settingsNavGraph(controller, chat)
                            }
                        }
                    }
                }
            }
        }
        val tag = if (global) "settings-global-result" else "ui106-settings-result"
        val results = compose.onAllNodesWithTag(tag)
        if (!global) {
            compose.runOnIdle { navigation.navigateSingleTop(SettingsSearchRoute) }
            compose.onNode(hasSetTextAction()).performTextReplacement(query)
        }
        val original = results[0].assertIsDisplayed().fetchSemanticsNode().positionInRoot.y
        results[0].performClick()
        assertRoute<SettingsChatRoute>()
        val target = SettingsSearchFocus.ForceReasoning
        fullyVisible(target).assertIsOff()
        compose.runOnIdle { wide.value = true }
        val rotated = fullyVisible(target).assertIsOff().fetchSemanticsNode().positionInRoot.y
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(rotated, fullyVisible(target).fetchSemanticsNode().positionInRoot.y, 1f)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performTouchInput { swipeUp() }
        val row = compose.onNodeWithTag("settings-search-target-${target.name}")
        row.assertIsNotDisplayed()
        compose.runOnIdle { wide.value = false }
        row.assertIsNotDisplayed()
        systemBack()
        if (global) assertRoute<HomeRoute>() else assertRoute<SettingsSearchRoute>()
        compose.onNode(hasSetTextAction() and hasText(query)).assertIsDisplayed()
        assertEquals(original, results[0].assertIsDisplayed().fetchSemanticsNode().positionInRoot.y, 1f)
        coVerify(exactly = 0) { settings.updateChatPreferences(any()) }
    }

    private fun selectFirstResult(query: String): Float {
        compose.onNode(hasSetTextAction()).performTextReplacement(query)
        val row = compose.onAllNodesWithTag("ui106-settings-result")[0].assertIsDisplayed()
        val top = row.fetchSemanticsNode().boundsInRoot.top
        row.performClick()
        return top
    }

    private fun fullyVisible(target: SettingsSearchFocus): androidx.compose.ui.test.SemanticsNodeInteraction {
        val row = compose.onNodeWithTag("settings-search-target-${target.name}").assertIsDisplayed()
        val viewport = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).fetchSemanticsNode().boundsInRoot
        val node = row.fetchSemanticsNode()
        val top = node.positionInRoot.y
        assertTrue(target.name, top >= viewport.top - 1 && top + node.size.height <= viewport.bottom + 1)
        return row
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
