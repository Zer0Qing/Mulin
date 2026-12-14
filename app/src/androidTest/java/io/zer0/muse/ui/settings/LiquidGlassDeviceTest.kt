package io.zer0.muse.ui.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.ChatGradient
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.navigation.SettingsRoute
import io.zer0.muse.ui.navigation.settingsNavGraph
import io.zer0.muse.ui.screen.HomeScreen
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.LocalLayerBackdrop
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.conversationGlassBackdrop
import io.zer0.muse.ui.theme.glassSurfaceModifier
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.recordGlassBackdrop
import io.zer0.muse.ui.theme.rememberGlassBackdrop
import io.zer0.muse.util.RuntimeLocaleProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File

@RunWith(AndroidJUnit4::class)
class LiquidGlassDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @SdkSuppress(minSdkVersion = 26)
    @Test
    fun localizedThemeKeepsSystemBarsInSyncAcrossModeChanges() {
        var dark by mutableStateOf(false)
        compose.setContent {
            RuntimeLocaleProvider(lang = "en") {
                MuseTheme(darkTheme = dark) { Box(Modifier.fillMaxSize()) }
            }
        }

        fun assertBars(light: Boolean) = compose.runOnIdle {
            val window = compose.activity.window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            assertEquals(light, controller.isAppearanceLightStatusBars)
            assertEquals(light, controller.isAppearanceLightNavigationBars)
        }

        assertBars(light = true)
        repeat(5) {
            compose.runOnIdle { dark = true }
            assertBars(light = false)
            compose.runOnIdle { dark = false }
            assertBars(light = true)
        }
    }

    @Test
    fun livePreviewSavesIndependentTuningAndHonorsHighContrast() {
        val initial = runBlocking { settings.liquidGlassFlow.first() }
        val opacityLabel = context.getString(R.string.settings_glass_opacity)
        try {
            runBlocking {
                settings.saveLiquidGlassMode(LiquidGlassConfig.MODE_OFF)
                settings.resetLiquidGlassTuning()
                settings.saveHighContrast(false)
            }
            var dark by mutableStateOf(false)
            compose.setContent {
                val highContrast by settings.highContrastFlow.collectAsStateWithLifecycle(initialValue = false)
                MuseTheme(darkTheme = dark, highContrast = highContrast) {
                    Column(Modifier.testTag(PREVIEW_CAPTURE).verticalScroll(rememberScrollState())) { LiquidGlassSection(settings) }
                }
            }
            selectStyle(R.string.settings_glass_off, R.string.settings_glass_clear)
            assertEquals(LiquidGlassConfig.MODE_WATER, runBlocking { settings.liquidGlassModeFlow.first() })
            val slider = compose.onNodeWithContentDescription(opacityLabel)
            slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(37f)) }
            compose.waitUntil(10_000) { runBlocking { settings.liquidGlassStrengthFlow.first() } == 37 }
            click(R.string.settings_glass_details)
            val blur = compose.onNodeWithContentDescription(context.getString(R.string.settings_glass_blur))
            blur.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(18f)) }
            compose.waitUntil(10_000) { runBlocking { settings.liquidGlassFlow.first().blurStrength } == 18 }
            assertEquals(37, runBlocking { settings.liquidGlassStrengthFlow.first() })
            captureSettings("clear-light")
            click(R.string.settings_glass_refraction)
            compose.waitUntil(10_000) { runBlocking { !settings.liquidGlassRefractionFlow.first() } }
            click(R.string.settings_glass_highlights)
            compose.waitUntil(10_000) { runBlocking { !settings.liquidGlassFlow.first().highlightsEnabled } }

            compose.runOnIdle { dark = true }
            selectStyle(R.string.settings_glass_clear, R.string.settings_glass_soft)
            assertEquals(LiquidGlassConfig.MODE_FROST, runBlocking { settings.liquidGlassModeFlow.first() })
            assertEquals(37, runBlocking { settings.liquidGlassStrengthFlow.first() })
            assertEquals(false, runBlocking { settings.liquidGlassRefractionFlow.first() })
            assertEquals(18, runBlocking { settings.liquidGlassFlow.first().blurStrength })
            assertEquals(false, runBlocking { settings.liquidGlassFlow.first().highlightsEnabled })
            captureSettings("soft-dark")

            slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(100f)) }
            val opaqueStatus = context.getString(R.string.settings_glass_refraction_opaque)
            compose.onNodeWithText(opaqueStatus).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.settings_glass_refraction)).assertIsNotEnabled()

            click(R.string.settings_glass_reset)
            compose.waitUntil(10_000) {
                val reset = runBlocking { settings.liquidGlassFlow.first() }
                reset.opacityPercent == LiquidGlassConfig.DEFAULT_STRENGTH &&
                    reset.blurStrength == LiquidGlassConfig.DEFAULT_BLUR && reset.refractionEnabled && reset.highlightsEnabled
            }
            runBlocking { settings.saveHighContrast(true) }
            val contrastStatus = context.getString(R.string.settings_glass_disabled_by_contrast)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(contrastStatus)).fetchSemanticsNodes().isNotEmpty() }
            slider.assertDoesNotExist()
            compose.assertAppearanceOption(context.getString(R.string.settings_glass_soft), context.getString(R.string.common_close))
            assertEquals(LiquidGlassConfig.MODE_FROST, runBlocking { settings.liquidGlassModeFlow.first() })

            runBlocking { settings.saveHighContrast(false) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(opacityLabel)).fetchSemanticsNodes().isNotEmpty() }
            selectStyle(R.string.settings_glass_soft, R.string.settings_glass_off)
            slider.assertDoesNotExist()
        } finally {
            runBlocking {
                settings.saveLiquidGlassMode(initial.mode)
                settings.saveLiquidGlassStrength(initial.opacityPercent)
                settings.saveLiquidGlassBlur(initial.blurStrength)
                settings.saveLiquidGlassRefraction(initial.refractionEnabled)
                settings.appearance.saveLiquidGlassHighlights(initial.highlightsEnabled)
                settings.saveHighContrast(initial.highContrast)
            }
        }
    }

    @Test
    fun floatingChromeSamplesMessageLayerUntilFullOpacity() {
        var opacity by mutableStateOf(0f)
        var highContrast by mutableStateOf(false)
        var chromeShape by mutableStateOf<Shape>(MuseShapes.pill)
        compose.setContent {
            MuseTheme(darkTheme = false) {
                val config = LiquidGlassConfig(
                    mode = LiquidGlassConfig.MODE_WATER,
                    strength = opacity,
                    highContrast = highContrast,
                )
                val background = rememberGlassBackdrop(config)
                val messages = rememberGlassBackdrop(config)
                val source = conversationGlassBackdrop(background, messages)
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.matchParentSize().recordGlassBackdrop(background).background(Color.Green))
                    CompositionLocalProvider(LocalLayerBackdrop provides source) {
                        MusePageScaffold(
                            topBar = {
                                Box(
                                    Modifier.fillMaxWidth().height(64.dp)
                                        .then(glassSurfaceModifier(chromeShape, Color.White, config))
                                        .testTag("sampled-toolbar"),
                                )
                            },
                            containerColor = Color.Transparent,
                            contentBackdrop = messages,
                        ) {
                            Row(Modifier.fillMaxWidth().height(64.dp)) {
                                Box(Modifier.weight(1f).fillMaxSize().background(Color.Red))
                                Box(Modifier.weight(1f).fillMaxSize().background(Color.Blue))
                            }
                        }
                    }
                }
            }
        }
        val toolbar = compose.onNodeWithTag("sampled-toolbar")
        val tinted = toolbar.captureToImage().asAndroidBitmap()
        val left = tinted.getPixel(tinted.width / 4, tinted.height / 2)
        val right = tinted.getPixel(tinted.width * 3 / 4, tinted.height / 2)
        assertTrue(android.graphics.Color.red(left) > android.graphics.Color.blue(left) + 20)
        assertTrue(android.graphics.Color.blue(right) > android.graphics.Color.red(right) + 20)

        compose.runOnIdle { chromeShape = RectangleShape }
        val rectangular = toolbar.captureToImage().asAndroidBitmap()
        val rectangularLeft = rectangular.getPixel(rectangular.width / 4, rectangular.height / 2)
        val rectangularRight = rectangular.getPixel(rectangular.width * 3 / 4, rectangular.height / 2)
        assertTrue(android.graphics.Color.red(rectangularLeft) > android.graphics.Color.blue(rectangularLeft) + 20)
        assertTrue(android.graphics.Color.blue(rectangularRight) > android.graphics.Color.red(rectangularRight) + 20)

        compose.runOnIdle { opacity = 1f }
        val solid = toolbar.captureToImage().asAndroidBitmap()
        assertEquals(android.graphics.Color.WHITE, solid.getPixel(solid.width / 4, solid.height / 2))
        assertEquals(android.graphics.Color.WHITE, solid.getPixel(solid.width * 3 / 4, solid.height / 2))

        compose.runOnIdle {
            opacity = 0f
            highContrast = true
        }
        val contrast = toolbar.captureToImage().asAndroidBitmap()
        assertEquals(android.graphics.Color.WHITE, contrast.getPixel(contrast.width * 3 / 4, contrast.height / 2))
    }

    @Test
    fun classicHomeCanSwitchToAgentWithTheBackdropRecording() {
        val appearance = settings.appearance
        val before = runBlocking { appearance.homeLaunchPreferencesFlow.first() }
        val background = runBlocking { settings.chatGradientFlow.first() }
        try {
            runBlocking {
                appearance.saveHomeLayoutMode(HomeLayoutMode.CLASSIC)
                appearance.saveDefaultHomePage(0)
                settings.saveChatGradient(ChatGradient(0xFF203370, 0xFFC87944))
            }
            compose.setContent {
                MuseTheme(darkTheme = true) {
                    CompositionLocalProvider(LocalLiquidGlass provides LiquidGlassConfig(mode = LiquidGlassConfig.MODE_WATER)) {
                        HomeScreen(onOpenSettings = {})
                    }
                }
            }
            val home = context.getString(R.string.home_drawer_navigation_title)
            val agent = context.getString(R.string.home_classic_tab_bot)
            val chat = GlobalContext.get().get<ChatViewModel>()
            compose.awaitClassicHomeTab(home)
            compose.onNode(classicHomeTab(agent)).assertIsDisplayed().performClick()
            compose.awaitClassicHomeTab(agent)
            compose.waitUntil(10_000) { chat.snapshot.isAgentMode }
            capture("agent-dark")
            compose.onNode(classicHomeTab(home)).assertIsDisplayed().performClick()
            compose.awaitClassicHomeTab(home)
            compose.waitUntil(10_000) { !chat.snapshot.isAgentMode }
        } finally {
            runBlocking {
                appearance.saveHomeLayoutMode(before.layout)
                appearance.saveDefaultHomePage(before.defaultPage)
                settings.saveChatGradient(background)
            }
        }
    }

    @Test
    fun pinnedSettingsSearchHasOneControlAndOpensSearch() {
        val search = context.getString(R.string.settings_paper_search)
        val hint = context.getString(R.string.settings_search_hint)
        val chat = GlobalContext.get().get<ChatViewModel>()
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalLiquidGlass provides LiquidGlassConfig(mode = LiquidGlassConfig.MODE_WATER)) {
                    val navigation = rememberNavController()
                    NavHost(navigation, startDestination = SettingsRoute) {
                        settingsNavGraph(navigation, chat)
                    }
                }
            }
        }
        compose.onAllNodes(hasContentDescription(search)).assertCountEquals(1)
        compose.onNode(hasScrollAction()).performScrollToIndex(3)
        compose.onAllNodes(hasContentDescription(search)).assertCountEquals(1)
        val pinnedSearch = compose.onNodeWithContentDescription(search).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(250)
        writeScreenshot("settings-pinned-search-control", pinnedSearch.captureToImage().asAndroidBitmap())
        capture("settings-pinned-search")
        pinnedSearch.performClick()
        compose.onNode(hasSetTextAction() and hasContentDescription(hint)).assertIsDisplayed()
    }

    private fun selectStyle(current: Int, next: Int) = compose.selectAppearanceOption(
        context.getString(current),
        context.getString(next),
        context.getString(R.string.common_close),
    )

    private fun click(resource: Int) = compose.onNodeWithText(context.getString(resource)).performScrollTo().performClick()

    private fun capture(name: String) {
        compose.waitForIdle()
        val screenshot = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        writeScreenshot(name, screenshot)
    }

    private fun captureSettings(name: String) {
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val preview = hasText(context.getString(R.string.settings_glass_preview))
        compose.onNode(preview and hasAnyAncestor(heading), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.mainClock.advanceTimeBy(250)
        writeScreenshot(name, compose.onNodeWithTag(PREVIEW_CAPTURE).captureToImage().asAndroidBitmap())
    }

    private fun writeScreenshot(name: String, screenshot: Bitmap) {
        File(context.cacheDir, "muse-glass-$name.png").outputStream().use {
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private companion object {
        const val PREVIEW_CAPTURE = "glass-settings-capture"
    }
}
