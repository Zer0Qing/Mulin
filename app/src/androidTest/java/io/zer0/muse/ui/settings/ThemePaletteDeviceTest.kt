package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.findPresetTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ThemePaletteDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()
    private val appearance get() = settings.appearance

    @SdkSuppress(minSdkVersion = 31)
    @Test
    fun systemAndManualChoicesMatchTheRenderedPaletteAndFitLargeText() {
        val previousTheme = runBlocking { appearance.themeIdFlow.first() }
        val previousDynamic = runBlocking { appearance.dynamicColorFlow.first() }
        val mono = findPresetTheme("mono")
        val manual = findPresetTheme("forest")
        val fallback = findPresetTheme("missing_theme_id")
        val systemColors = dynamicLightColorScheme(compose.activity)
        var primary = Color.Unspecified
        var userBubble = Color.Unspecified
        var bubbleText = Color.Unspecified
        var accent = Color.Unspecified
        var monoBubble = false
        try {
            runBlocking { appearance.selectManualTheme(mono.id) }
            compose.setContent {
                val theme by appearance.themeIdFlow.collectAsStateWithLifecycle(initialValue = mono.id)
                val dynamic by appearance.dynamicColorFlow.collectAsStateWithLifecycle(initialValue = false)
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    MuseTheme(darkTheme = false, themeId = theme, dynamicColor = dynamic, fontSizeScale = "xlarge") {
                        val activePrimary = MaterialTheme.colorScheme.primary
                        val usesMono = MuseBubbleStyles.isMonoBubbleTheme()
                        val activeBubble = MuseBubbleStyles.userSurfaceColor()
                        val activeBubbleText = MuseBubbleStyles.userContentColor()
                        val activeAccent = MaterialTheme.accentColors.accent
                        SideEffect {
                            primary = activePrimary
                            userBubble = activeBubble
                            bubbleText = activeBubbleText
                            accent = activeAccent
                            monoBubble = usesMono
                        }
                        Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                            ThemePaletteSection(saveSystemPalette = settings::saveDynamicColor)
                            SettingsAccentAndMaterials(settings, onOpenMaterials = {})
                        }
                    }
                }
            }
            awaitSelected(mono.nameResId)
            compose.runOnIdle { assertTrue(monoBubble) }

            click(R.string.settings_theme_dynamic_color)
            awaitText(R.string.settings_theme_dynamic_color_active)
            compose.onNodeWithText(label(mono.nameResId)).assertIsNotSelected()
            assertEquals(mono.id, runBlocking { appearance.themeIdFlow.first() })
            compose.runOnIdle {
                assertEquals(systemColors.primary, primary)
                assertEquals(systemColors.primary, userBubble)
                assertEquals(systemColors.onPrimary, bubbleText)
                assertEquals(systemColors.primary, accent)
                assertFalse(monoBubble)
            }

            click(R.string.settings_theme_dynamic_color)
            awaitSelected(mono.nameResId)
            compose.runOnIdle { assertTrue(monoBubble) }

            click(R.string.settings_theme_dynamic_color)
            awaitText(R.string.settings_theme_dynamic_color_active)
            val manualLabel = label(manual.nameResId)
            val layout = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(manualLabel, useUnmergedTree = true).performScrollTo()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { readLayout -> assertTrue(readLayout(layout)) }
            val text = layout.single()
            val lines = 0 until text.lineCount
            assertEquals(manualLabel.length, text.getLineEnd(lines.last, visibleEnd = true))
            assertTrue(
                "$manualLabel should fit in ${text.size}: paragraph ${text.multiParagraph.width}×${text.multiParagraph.height}",
                lines.all { line ->
                    !text.isLineEllipsized(line) &&
                        text.getLineLeft(line) >= -1f && text.getLineRight(line) <= text.size.width + 1f &&
                        text.getLineBottom(line) <= text.size.height + 1f
                },
            )
            click(manual.nameResId)
            awaitSelected(manual.nameResId)
            assertFalse(runBlocking { appearance.dynamicColorFlow.first() })
            compose.runOnIdle {
                assertEquals(manual.lightScheme.primary, primary)
                assertEquals(manual.lightScheme.primary, userBubble)
                assertEquals(manual.lightScheme.onPrimary, bubbleText)
                assertEquals(manual.lightAccent.accent, accent)
                assertTrue(monoBubble)
            }

            runBlocking { appearance.saveThemeId("missing_theme_id") }
            awaitSelected(fallback.nameResId)
            compose.runOnIdle { assertEquals(fallback.lightScheme.primary, primary) }
        } finally {
            runBlocking {
                appearance.saveThemeId(previousTheme)
                appearance.saveDynamicColor(previousDynamic)
            }
        }
    }

    private fun click(resource: Int) = compose.onNodeWithText(label(resource)).performScrollTo().performClick()

    private fun awaitText(resource: Int) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(label(resource)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitSelected(resource: Int) {
        val selected = hasText(label(resource)) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.waitUntil(10_000) { compose.onAllNodes(selected).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun label(resource: Int) = context.getString(resource)
}
