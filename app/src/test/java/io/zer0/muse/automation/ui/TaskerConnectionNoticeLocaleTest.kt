package io.zer0.muse.automation.ui

import android.app.Application
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.CurrentActivityTracker
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.surface.CardGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TaskerConnectionNoticeLocaleTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun unavailableNoticeUsesTheCurrentUiLanguage() {
        val activity = compose.activity
        val english = activity.createConfigurationContext(
            Configuration(activity.resources.configuration).apply { setLocale(Locale.US) },
        ).resources
        val japanese = activity.createConfigurationContext(
            Configuration(activity.resources.configuration).apply { setLocale(Locale.JAPAN) },
        ).resources
        var uiResources by mutableStateOf(english)
        val settings = mockk<SettingsRepository>()
        val unavailable = R.string.toolpkg_tasker_unavailable
        assertNotEquals(activity.getString(unavailable), english.getString(unavailable))
        assertNotEquals(english.getString(unavailable), japanese.getString(unavailable))
        assertNull(CurrentActivityTracker.current())

        try {
            MuseToast.clear()
            compose.setContent {
                CompositionLocalProvider(LocalResources provides uiResources) {
                    MaterialTheme {
                        CardGroup { TaskerTestItem(settings) }
                    }
                }
            }

            for (resources in listOf(english, japanese)) {
                compose.runOnIdle {
                    uiResources = resources
                    MuseToast.clear()
                }
                compose.onNodeWithText(resources.getString(R.string.toolpkg_tasker_test)).performClick()
                compose.runOnIdle {
                    assertEquals(resources.getString(unavailable), MuseToast.message.value?.text)
                }
                compose.onNodeWithText(resources.getString(R.string.toolpkg_tasker_test)).assertExists()
            }
        } finally {
            MuseToast.clear()
        }
    }
}
