package io.zer0.muse.ui.settings

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.AppLocales
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class LanguageSettingsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun changingInterfaceLanguageKeepsTheScreenAndTracksTheCurrentConfiguration() {
        val previous = runBlocking { settings.languageFlow.first() }
        try {
            runBlocking { settings.saveLanguage("en") }
            val initial = Configuration(compose.activity.resources.configuration).apply {
                screenWidthDp = 360
                fontScale = 1f
            }
            var deviceConfiguration by mutableStateOf(initial)
            compose.setContent {
                val selected by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
                CompositionLocalProvider(LocalConfiguration provides deviceConfiguration) {
                    RuntimeLocaleProvider(lang = selected) {
                        MuseTheme(darkTheme = false) {
                            Column {
                                val config = LocalConfiguration.current
                                Text("${config.screenWidthDp}/${config.fontScale} ${stringResource(R.string.common_cancel)}")
                                LanguageSection(settings)
                            }
                        }
                    }
                }
            }
            val english = context.withAppLanguage("en")
            val portuguese = context.withAppLanguage("pt-rBR")
            val portugueseLabel = context.getString(R.string.app_language_pt_br)
            await("360/1.0 ${english.getString(R.string.common_cancel)}")
            compose.onNodeWithText(english.getString(R.string.settings_theme_language)).performClick()
            val englishOption = hasText(context.getString(R.string.app_language_en)) and isSelected() and hasAnyAncestor(isDialog())
            compose.onNode(englishOption).assertExists()
            choose(portugueseLabel)
            await("360/1.0 ${portuguese.getString(R.string.common_cancel)}")
            assertEquals("pt-rBR", settings.getLanguageSync())

            compose.runOnIdle {
                deviceConfiguration = Configuration(deviceConfiguration).apply {
                    screenWidthDp = 710
                    fontScale = 1.5f
                }
            }
            await("710/1.5 ${portuguese.getString(R.string.common_cancel)}")
            compose.onNodeWithText(portuguese.getString(R.string.settings_theme_language)).performClick()
            choose(portuguese.getString(R.string.settings_theme_follow_system))
            await("710/1.5 ${context.getString(R.string.common_cancel)}")
            assertEquals(AppLocales.SYSTEM, settings.getLanguageSync())
        } finally {
            runBlocking { settings.saveLanguage(previous) }
        }
    }

    private fun choose(label: String) {
        compose.onNode(hasText(label) and hasAnyAncestor(isDialog())).performScrollTo().performClick()
    }

    private fun await(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }
}
