package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-w360dp-h760dp-xhdpi")
class ReadingPreviewCardTest {
    @get:Rule
    val compose = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun previewShowsParagraphCodeQuoteAndFoldedToolWithPlainMotionFeedback() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MuseTheme(darkTheme = true, highContrast = true) {
                    MuseMotion.WithAnimatorScale(0f) {
                        ReadingPreviewCard(prefs = ChatPreferences())
                    }
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.reading_preview_paragraph)).assertExists()
        compose.onNodeWithText(context.getString(R.string.reading_preview_code)).assertExists()
        compose.onNodeWithText(context.getString(R.string.reading_preview_quote)).assertExists()
        compose.onNodeWithText(
            "${context.getString(R.string.reading_preview_motion_plain)} · " +
                context.getString(R.string.reading_preview_tool_collapsed),
        ).assertExists()
    }

    @Test
    fun approveButtonStaysReachableAtLargeFontAndDarkHighContrast() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MuseTheme(darkTheme = true, highContrast = true) {
                    ReadingPreviewCard(prefs = ChatPreferences())
                }
            }
        }
        val approve = compose.onNodeWithText(context.getString(R.string.settings141_chat_simulate))
        approve.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText(context.getString(R.string.reading_preview_approval_done)).assertExists()
        // 长设备名完整出现，不做省略截断。
        compose.onNodeWithText(
            context.getString(R.string.reading_preview_device, android.os.Build.MODEL.orEmpty().ifBlank { "Android" }),
        ).assertExists()
    }
}
