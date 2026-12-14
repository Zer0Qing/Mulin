package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.MuseTypography
import io.zer0.muse.ui.theme.scaled
import kotlinx.coroutines.CompletableDeferred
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
class InterfaceFontSizeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun sliderAndResetKeepTheCustomFontVisibleAtLargeSystemScale() {
        val previous = readSize()
        try {
            runBlocking { settings.saveFontSizeScale("1.2") }
            compose.setContent {
                val scale by settings.fontSizeScaleFlow.collectAsStateWithLifecycle(initialValue = "medium")
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    MuseTheme(fontSizeScale = scale, bodyFontFamily = FontFamily.Serif) {
                        Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                            InterfaceFontSizeSection(scale, settings::saveFontSizeScale)
                        }
                    }
                }
            }

            val slider = compose.onNodeWithContentDescription(context.getString(R.string.settings_theme_font_size))
            compose.waitUntil(10_000) {
                textLayout(R.string.settings_theme_font_preview_body).layoutInput.style.fontSize ==
                    MuseTypography.scaled("1.2").bodyLarge.fontSize
            }
            val samples = mutableListOf<Pair<String, TextLayoutResult>>()
            for (factor in listOf(0.845f, 1.237f, 1.59f)) {
                slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(factor)) }
                compose.waitUntil(10_000) { readSize().toFloatOrNull() == factor }
                val typography = MuseTypography.scaled(factor.toString())
                compose.waitUntil(10_000) {
                    textLayout(R.string.settings_theme_font_preview_body).layoutInput.style.fontSize ==
                        typography.bodyLarge.fontSize
                }
                val examples = listOf(
                    R.string.settings_theme_font_preview_title to typography.titleMedium,
                    R.string.settings_theme_font_preview_body to typography.bodyLarge,
                )
                examples.forEach { (sample, expected) ->
                    val layout = textLayout(sample)
                    val style = layout.layoutInput.style
                    assertEquals(expected.fontSize, style.fontSize)
                    assertEquals(expected.lineHeight, style.lineHeight)
                    assertEquals(expected.letterSpacing, style.letterSpacing)
                    assertEquals(FontFamily.Serif, style.fontFamily)
                    samples += "${context.resources.getResourceEntryName(sample)} at $factor" to layout
                }
            }
            compose.onNodeWithText(context.getString(R.string.settings_font_reset_size)).performScrollTo().performClick()
            compose.waitUntil(10_000) { readSize().toFloatOrNull() == 1f }
            val reset = MuseTypography.scaled("1.0").bodyLarge
            compose.waitUntil(10_000) {
                textLayout(R.string.settings_theme_font_preview_body).layoutInput.style.fontSize == reset.fontSize
            }
            assertEquals(FontFamily.Serif, textLayout(R.string.settings_theme_font_preview_body).layoutInput.style.fontFamily)
            samples.forEach { (sample, layout) ->
                assertFalse(
                    "$sample overflows ${layout.size}: paragraph ${layout.multiParagraph.width}×${layout.multiParagraph.height}",
                    layout.hasVisualOverflow,
                )
            }
        } finally {
            runBlocking { settings.saveFontSizeScale(previous) }
        }
    }

    @Test
    fun confirmedSizeFinishesSavingAfterLeavingAppearance() {
        val previous = readSize()
        val allowSave = CompletableDeferred<Unit>()
        var showingSection by mutableStateOf(true)
        try {
            runBlocking { settings.saveFontSizeScale("medium") }
            compose.setContent {
                MuseTheme {
                    if (showingSection) {
                        InterfaceFontSizeSection("medium") { size ->
                            allowSave.await()
                            settings.saveFontSizeScale(size)
                        }
                    }
                }
            }
            val option = compose.onNodeWithContentDescription(context.getString(R.string.settings_theme_font_size))
            option.performSemanticsAction(SemanticsActions.SetProgress) { update -> assertTrue(update(1.23f)) }
            compose.runOnIdle { showingSection = false }
            option.assertDoesNotExist()
            assertEquals("medium", readSize())
            allowSave.complete(Unit)
            compose.waitUntil(10_000) { readSize().toFloatOrNull() == 1.23f }
        } finally {
            allowSave.cancel()
            runBlocking { settings.saveFontSizeScale(previous) }
        }
    }

    private fun textLayout(resource: Int): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(context.getString(resource), useUnmergedTree = true)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        return layouts.single()
    }

    private fun readSize() = runBlocking { settings.fontSizeScaleFlow.first() }
}
