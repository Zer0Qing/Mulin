package io.zer0.muse.ui.onboarding

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.LocaleList
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.OnboardingProgress
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.ui.theme.CustomTheme
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.AppLocales
import io.zer0.muse.util.RuntimeLocaleProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingWelcomeLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun effectiveLocalesPickTheirOwnWordAndRetainTheirScript() {
        val context = compose.activity
        val cases = mapOf(
            "zh-CN" to "你好",
            "zh-Hant-TW" to "你好",
            "en-GB" to "Hello",
            "ja-JP" to "こんにちは",
            "ko-KR" to "안녕하세요",
            "ru-RU" to "Привет",
            "es-MX" to "Hola",
            "pt-PT" to "Olá",
            "fr-CA" to "Bonjour",
            "de-DE" to "Hallo",
        )
        cases.forEach { (tag, word) ->
            val locale = Locale.forLanguageTag(tag)
            val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val sequence = welcomeLocaleSequence(config)
            assertEquals(locale, sequence.first())
            assertEquals(cases.size - 1, sequence.map(Locale::getLanguage).distinct().size)
            val resources = context.createConfigurationContext(config).resources
            assertEquals(word, resources.getString(R.string.onboarding_first_run_hello))
        }
        assertEquals(
            "繼續",
            context.createConfigurationContext(
                Configuration(context.resources.configuration).apply { setLocale(Locale.TAIWAN) },
            ).getString(R.string.onboarding_first_run_continue),
        )
        val unsupported = Configuration(context.resources.configuration).apply {
            setLocales(LocaleList(Locale.forLanguageTag("ar"), Locale.JAPAN))
        }
        assertEquals(Locale.JAPAN, welcomeLocaleSequence(unsupported).first())
        unsupported.setLocale(Locale.forLanguageTag("ar"))
        assertEquals(Locale.SIMPLIFIED_CHINESE, welcomeLocaleSequence(unsupported).first())
    }

    @Test
    fun firstTouchAdvancesOnceAndBackupReturnRestoresPreferences() {
        setAnimatorScale(0f)
        val settings = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        val koin = onboardingServices(settings)
        var restoring by mutableStateOf(false)
        var completed = false
        compose.setContent {
            KoinIsolatedContext(context = koin) {
                MuseTheme(darkTheme = false) {
                    if (restoring) {
                        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            androidx.compose.material3.Text("Backup fixture")
                        }
                    } else {
                        OnboardingScreen(onComplete = { completed = true }, onRestoreBackup = { restoring = true })
                    }
                }
            }
        }
        compose.waitUntil(10_000) {
            runCatching { welcome().fetchSemanticsNode() }.isSuccess
        }
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        capture("hello-paper-light-initial")
        welcome().performTouchInput { doubleClick() }
        awaitText(R.string.onboarding_paper_preferences)
        assertEquals(OnboardingProgress.PREFERENCES, runBlocking { settings.readOnboardingPage() })
        assertEquals(AppLocales.SYSTEM, runBlocking { settings.languageFlow.first() })
        assertFalse(completed)
        node(R.string.settings_home_layout_classic)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        capture("preferences-paper-light")

        val previousMode = runBlocking { settings.homeLayoutModeFlow.first() }
        val changedMode = if (previousMode == HomeLayoutMode.DRAWER) HomeLayoutMode.CLASSIC else HomeLayoutMode.DRAWER
        val changedLayout = if (changedMode == HomeLayoutMode.DRAWER) {
            R.string.settings_home_layout_drawer
        } else {
            R.string.settings_home_layout_classic
        }
        node(changedLayout).performClick().assertIsSelected()
        node(R.string.onboarding_paper_restore).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { restoring }
        compose.onNodeWithText("Backup fixture").assertExists()
        compose.runOnIdle { restoring = false }
        awaitText(R.string.onboarding_paper_preferences)
        assertEquals(changedMode, runBlocking { settings.homeLayoutModeFlow.first() })
        node(changedLayout).assertIsSelected()
        node(R.string.onboarding_first_run_continue).performClick()
        awaitText(R.string.settings_paper_providers)
        awaitText(R.string.ux89_first_no_provider)
        assertEquals(OnboardingProgress.PROVIDER, runBlocking { settings.readOnboardingPage() })
        capture("model-paper-light")
        node(R.string.settings_provider_add).performClick()
        awaitText(R.string.settings_preset_select_provider)
        node(R.string.settings_preset_custom).performClick()
        awaitText(R.string.settings_provider_new)
        goBack()
        awaitText(R.string.settings_paper_providers)
        assertTrue(runBlocking { settings.providersFlow.first().isEmpty() })
        node(R.string.onboarding_paper_defer).performClick()
        awaitText(R.string.onboarding_local_title)
        node(R.string.onboarding_button_open_home).assertIsDisplayed()
        capture("local-downloads-paper-light")
        goBack()
        awaitText(R.string.settings_paper_providers)
        goBack()
        awaitText(R.string.onboarding_paper_preferences)
        goBack()
        compose.waitUntil(5_000) { runCatching { welcome().fetchSemanticsNode() }.isSuccess }
        visibleWord("你好")
        welcome().performClick()
        awaitText(R.string.onboarding_paper_preferences)
        node(R.string.onboarding_skip_setup).performClick()
        compose.waitUntil(5_000) { completed }
        assertTrue(runBlocking { settings.onboardingShownFlow.first() })
    }

    @Test
    fun welcomeKeepsOneNamedButtonAndAnnouncesAProgressSaveFailure() {
        setAnimatorScale(0f)
        var attempts = 0
        var saveFailed by mutableStateOf(false)
        compose.setContent {
            MuseTheme {
                StepWelcome(
                    onContinue = {
                        attempts++
                        saveFailed = true
                    },
                    saveFailed = saveFailed,
                )
            }
        }

        val buttonLabel = compose.activity.getString(R.string.onboarding_first_run_continue)
        visibleWord(buttonLabel)
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText("你好", useUnmergedTree = true)
            .performTouchInput { click() }
        compose.runOnIdle { assertEquals(0, attempts) }
        node(R.string.onboarding_progress_save_failed).assertDoesNotExist()
        welcome().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        node(R.string.onboarding_progress_save_failed)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText(buttonLabel, useUnmergedTree = true).assertIsDisplayed()
            .performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, attempts) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun reducedMotionUsesTheActualAppLanguageAndContinuesByKeyboard() {
        setAnimatorScale(0f)
        var advances = 0
        var language by mutableStateOf("ja")
        compose.setContent {
            RuntimeLocaleProvider(language) {
                MuseTheme {
                    StepWelcome(onContinue = { advances++ })
                }
            }
        }
        dispatchWindowFocus(true)
        visibleWord("こんにちは")
        compose.mainClock.advanceTimeBy(WELCOME_WORD_INTERVAL_MS * 2)
        visibleWord("こんにちは")
        compose.runOnIdle { language = "ko" }
        visibleWord("안녕하세요")
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        val action = compose.onNodeWithContentDescription("계속")
        action.performSemanticsAction(SemanticsActions.RequestFocus)
        action.assertIsFocused()
        action.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(1, advances) }
    }

    @Config(qualifiers = "zh-rCN-w320dp-h540dp-mdpi")
    @Test
    fun everyReducedMotionGreetingFitsOneLineAtDoubleFontScale() {
        setAnimatorScale(0f)
        val localeChoices = welcomeLocaleSequence(compose.activity.resources.configuration)
        var locale by mutableStateOf(localeChoices.first())
        compose.setContent {
            val platform = LocalConfiguration.current
            val localized = remember(platform, locale) { Configuration(platform).apply { setLocale(locale) } }
            CompositionLocalProvider(
                LocalConfiguration provides localized,
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
            ) {
                MuseTheme {
                    StepWelcome(onContinue = {})
                }
            }
        }
        localeChoices.forEach { choice ->
            compose.runOnIdle { locale = choice }
            val config = Configuration(compose.activity.resources.configuration).apply { setLocale(choice) }
            val text = compose.activity.createConfigurationContext(config).getString(R.string.onboarding_first_run_hello)
            val result = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
                    assertTrue(read(result))
                }
            val layout = result.single()
            // Paragraph metrics are fractional while Compose allocates whole pixels.
            assertTrue("$text clips at start", layout.getLineLeft(0) >= -1f)
            assertTrue("$text clips at end", layout.getLineRight(0) <= layout.size.width + 1)
            assertTrue("$text exceeds the measured height", layout.multiParagraph.height <= layout.size.height + 1)
            assertEquals(text, 1, layout.lineCount)
            assertEquals(30f, layout.layoutInput.style.fontSize.value, 0.01f)
            assertEquals(37f, layout.layoutInput.style.lineHeight.value, 0.01f)
        }
    }

    @Test
    fun rotationKeepsASingleActionAndStopsWhenWindowLosesFocusOrActivityPauses() {
        setAnimatorScale(1f)
        compose.mainClock.autoAdvance = false
        val screenOwner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        compose.runOnIdle { screenOwner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides screenOwner) {
                MuseTheme(themeId = "ocean", darkTheme = true) {
                    StepWelcome(onContinue = {})
                }
            }
        }
        dispatchWindowFocus(true)
        compose.mainClock.advanceTimeBy(650)
        visibleWord("你好")
        capture("hello-ocean-dark-initial")

        compose.mainClock.advanceTimeBy(WELCOME_WORD_INTERVAL_MS)
        visibleWord("Hello")
        welcome().assertIsDisplayed()
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        capture("hello-ocean-dark-rotated")

        dispatchWindowFocus(false)
        compose.mainClock.advanceTimeBy(WELCOME_WORD_INTERVAL_MS * 2)
        visibleWord("你好")
        dispatchWindowFocus(true)
        val resumedWord = compose.onNodeWithText("Hello", useUnmergedTree = true)
        compose.mainClock.advanceTimeUntil(WELCOME_WORD_INTERVAL_MS + 1_000) { resumedWord.isDisplayed() }
        visibleWord("Hello")
        compose.runOnIdle { screenOwner.lifecycle.currentState = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeBy(WELCOME_WORD_INTERVAL_MS * 2)
        visibleWord("你好")
    }

    @Config(qualifiers = "ar-w320dp-h540dp-mdpi")
    @Test
    fun narrowRtlLargeTextKeepsTheWordAndBothPreferenceActionsReachable() {
        setAnimatorScale(0f)
        val settings = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        val koin = onboardingServices(settings)
        var restored = false
        var skipped = false
        val custom = CustomTheme(id = "fixture-mauve", primaryColorArgb = 0xFF8B4B77)
        compose.setContent {
            KoinIsolatedContext(koin) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    MuseTheme(darkTheme = true, themeId = custom.id, fontSizeScale = "1.2", customThemes = listOf(custom)) {
                        OnboardingScreen(onComplete = { skipped = true }, onRestoreBackup = { restored = true })
                    }
                }
            }
        }
        compose.waitUntil(10_000) { runCatching { welcome().fetchSemanticsNode() }.isSuccess }
        visibleWord("你好")
        capture("hello-custom-dark-rtl-large")
        compose.onNodeWithText("你好", useUnmergedTree = true).performTouchInput { click(Offset(15f, 15f)) }
        compose.runOnIdle { assertTrue(runBlocking { settings.readOnboardingPage() == OnboardingProgress.WELCOME }) }
        awaitText(R.string.onboarding_first_run_continue)
        welcome().performClick()
        awaitText(R.string.onboarding_paper_preferences)
        capture("preferences-custom-dark-rtl-large")
        node(R.string.onboarding_paper_language).performScrollTo().performClick()
        node(R.string.app_language_zh).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.common_close)).performClick()
        node(R.string.settings_home_layout_classic).performScrollTo().assertIsDisplayed()
        capture("preferences-custom-dark-rtl-large-layout")
        node(R.string.onboarding_paper_restore).performScrollTo().assertIsDisplayed().performClick()
        node(R.string.onboarding_first_run_continue).performClick()
        awaitText(R.string.settings_paper_providers)
        capture("model-custom-dark-rtl-large")
        node(R.string.settings_provider_add).assertIsDisplayed()
        node(R.string.onboarding_paper_defer).performClick()
        awaitText(R.string.onboarding_local_title)
        node(R.string.onboarding_button_open_home).assertIsDisplayed()
        capture("local-downloads-custom-dark-rtl-large")
        goBack()
        awaitText(R.string.settings_paper_providers)
        goBack()
        awaitText(R.string.onboarding_paper_preferences)
        node(R.string.onboarding_skip_setup).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { restored && skipped }
    }

    @Test
    fun savedProviderWithoutCredentialsCanBeDeferredFromOptionalDownloads() {
        val settings = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        runBlocking {
            settings.saveOnboardingPage(OnboardingProgress.PROVIDER)
            settings.saveHomeLayoutMode(HomeLayoutMode.DRAWER)
        }
        var completed = false
        val koin = onboardingServices(settings)
        compose.setContent {
            KoinIsolatedContext(koin) {
                MuseTheme(darkTheme = true) {
                    OnboardingScreen(onComplete = { completed = true }, onRestoreBackup = {})
                }
            }
        }
        awaitText(R.string.settings_paper_providers)
        node(R.string.settings_provider_add).performClick()
        awaitText(R.string.settings_preset_select_provider)
        node(R.string.settings_preset_custom).performClick()
        awaitText(R.string.settings_provider_new)
        compose.onAllNodes(hasSetTextAction())[0].performScrollTo().performTextInput("Fixture provider")
        compose.onAllNodes(hasSetTextAction())[1].performScrollTo().performTextInput("https://fixture.invalid/v1")
        node(R.string.common_save).performClick()
        awaitText(R.string.provider_edit_test_needs_key)
        compose.waitUntil(10_000) {
            runBlocking { settings.providersFlow.first().any { it.displayName == "Fixture provider" } }
        }
        goBack()
        awaitText(R.string.ux89_first_provider_needs_setup)
        node(R.string.ux89_first_open_provider).assertIsDisplayed()
        node(R.string.onboarding_first_run_continue).assertDoesNotExist()
        assertFalse(completed)
        assertEquals("Fixture provider", runBlocking { settings.providersFlow.first().single().displayName })
        node(R.string.onboarding_paper_defer).performClick()
        awaitText(R.string.onboarding_local_title)
        node(R.string.onboarding_button_open_home).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { completed }
        assertEquals(HomeLayoutMode.DRAWER, runBlocking { settings.homeLayoutModeFlow.first() })
        assertTrue(runBlocking { settings.onboardingShownFlow.first() })
        assertEquals(null, runBlocking { settings.defaultChatBindingFlow.first() })
    }

    @Test
    fun discoveredModelsOpenDefaultChooserAndCancelKeepsSelectionUnset() {
        val settings = SettingsRepository(compose.activity.applicationContext, mockk(relaxed = true))
        val model = Model(id = "onboarding-fixture", name = "Fixture chat model", providerId = "onboarding-provider")
        val provider = ProviderConfig(
            id = model.providerId,
            displayName = "Fixture provider",
            baseUrl = "https://fixture.invalid/v1",
            allowMissingApiKey = true,
            allowImplicitChatSelection = false,
            models = listOf(model),
        )
        runBlocking {
            settings.saveOnboardingPage(OnboardingProgress.PROVIDER)
            settings.addProvider(provider)
        }
        val koin = onboardingServices(settings)
        compose.setContent {
            KoinIsolatedContext(koin) {
                MuseTheme {
                    OnboardingScreen(onComplete = {}, onRestoreBackup = {})
                }
            }
        }

        awaitText(R.string.ux89_first_model_not_selected)
        node(R.string.ux89_first_choose_model).performClick()
        awaitText(R.string.provider_edit_default_model)
        node(R.string.provider_edit_choose_later).performClick()
        node(R.string.provider_edit_default_model).assertDoesNotExist()
        assertEquals(null, runBlocking { settings.defaultChatBindingFlow.first() })
        goBack()
        awaitText(R.string.ux89_first_model_not_selected)

        node(R.string.ux89_first_choose_model).performClick()
        awaitText(R.string.provider_edit_default_model)
        val modelChoice = SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.RadioButton,
        )
        compose.onNode(hasText(model.name) and modelChoice).performScrollTo().performClick()
        compose.onNode(hasText(compose.activity.getString(R.string.provider_edit_confirm_default)) and hasAnyAncestor(isDialog()))
            .performClick()
        awaitText(R.string.onboarding_first_run_continue)
        node(R.string.provider_edit_default_model).assertDoesNotExist()
        node(R.string.ux89_first_model_ready).assertDoesNotExist()
        node(R.string.onboarding_first_run_continue).assertIsDisplayed()
        compose.onNodeWithText(model.name).assertIsDisplayed()
        assertEquals(model.id, runBlocking { settings.defaultChatBindingFlow.first()?.modelId })
    }

    @Test
    fun modelSetupAnnouncesRecoveryThenTheSelectedNameAndContinues() {
        var setup by mutableStateOf<FirstChatModelSetup?>(null)
        var continued = false
        val model = Model(id = "fixture-model", name = "Selected fixture model", providerId = "fixture")
        val provider = ProviderConfig(id = "fixture", displayName = "Fixture provider", allowMissingApiKey = true, models = listOf(model))
        val live = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.setContent {
            MuseTheme {
                Ui106OnboardModelPage(
                    setup = setup,
                    enabled = true,
                    error = null,
                    onBack = {},
                    onAdvance = { useLocal -> continued = !useLocal },
                    onOpenProvider = { _, _ -> },
                    onAdd = {},
                )
            }
        }
        node(R.string.onboarding_first_run_continue).assertDoesNotExist()
        val recoveryStates = listOf(
            FirstChatModelSetup(FirstChatModelStatus.NO_PROVIDER) to R.string.ux89_first_no_provider,
            FirstChatModelSetup(FirstChatModelStatus.MODEL_NOT_SELECTED, providerWithChoices = provider) to
                R.string.ux89_first_model_not_selected,
            FirstChatModelSetup(FirstChatModelStatus.PROVIDER_DISABLED, providerToEdit = provider) to
                R.string.ux89_first_provider_disabled,
            FirstChatModelSetup(FirstChatModelStatus.MODEL_DISABLED, providerToEdit = provider) to R.string.ux89_first_model_disabled,
            FirstChatModelSetup(FirstChatModelStatus.MODEL_UNAVAILABLE) to R.string.ux89_first_model_unavailable,
            FirstChatModelSetup(FirstChatModelStatus.STORAGE_UNREADABLE) to R.string.provider_storage_unreadable,
        )
        for ((state, message) in recoveryStates) {
            compose.runOnIdle { setup = state }
            node(message).assert(live).assertIsDisplayed()
            node(R.string.onboarding_first_run_continue).assertDoesNotExist()
        }
        compose.runOnIdle { setup = FirstChatModelSetup(FirstChatModelStatus.READY, selectedModel = model) }
        compose.onNode(hasText(model.name) and live).assertIsDisplayed()
        node(R.string.ux89_first_model_ready).assertDoesNotExist()
        node(R.string.onboarding_first_run_continue).performClick()
        compose.runOnIdle { assertTrue(continued) }
    }

    private fun onboardingServices(settings: SettingsRepository) = koinApplication {
        modules(
            module {
                single { settings }
                single { PresetProviders(compose.activity.applicationContext) }
            },
        )
    }

    private fun setAnimatorScale(value: Float) {
        val resolver = compose.activity.contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, value)
    }

    private fun welcome() = compose.onNodeWithContentDescription(
        compose.activity.getString(R.string.onboarding_first_run_continue),
    )

    private fun visibleWord(text: String) {
        compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun node(resource: Int) = compose.onNodeWithText(compose.activity.getString(resource))

    private fun goBack() = compose.onNodeWithContentDescription(compose.activity.getString(R.string.action_back)).performClick()

    private fun awaitText(resource: Int) = awaitText(compose.activity.getString(resource))

    private fun awaitText(label: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun dispatchWindowFocus(focused: Boolean) {
        compose.runOnIdle {
            val controller = ReflectionHelpers.getField<ActivityController<ComponentActivity>>(
                shadowOf(compose.activity),
                "controller",
            )
            controller.windowFocusChanged(focused)
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun capture(name: String) {
        val destination = System.getenv("MULIN_ONBOARDING_CAPTURE_DIR") ?: return
        val bitmap = compose.runOnIdle {
            val content = compose.activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888).also {
                content.draw(Canvas(it))
            }
        }
        File(destination).mkdirs()
        File(destination, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
