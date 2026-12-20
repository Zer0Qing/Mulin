package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.edit
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.PageDisplaySettings.Option
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w320dp-h680dp-mdpi")
class DrawerTitleSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(settings: PageDisplaySettings) {
        compose.setContent {
            MuseTheme(fontSizeScale = "large") {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PageDisplaySection(settings)
                }
            }
        }
    }

    @Test
    fun switchDefaultsOffAndSavesBothValuesAcrossReopen() {
        val context = compose.activity.applicationContext
        val key = Option.DRAWER_TITLE_MODEL_NAME.key
        val store = context.museSettingsDataStore
        val previous = runBlocking { store.data.first()[key] }
        val settings = PageDisplaySettings(context)
        try {
            runBlocking { store.edit { it.remove(key) } }
            assertFalse(runBlocking { settings.drawerTitleModelName.first() })
            val originalMarkers = runBlocking { settings.briefingUnreadMarkers.first() }
            show(settings)
            val row = compose.onNodeWithText(compose.activity.getString(R.string.drawer_title_model_name))
            val scope = compose.onNodeWithText(compose.activity.getString(R.string.drawer_title_model_name_scope))
            scope.performScrollTo().assertIsDisplayed()
            compose.waitUntil(5_000) { !row.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled) }
            row.performScrollTo().assertIsOff().performClick()
            compose.waitUntil(5_000) { runBlocking { store.data.first()[key] == true } }
            row.assertIsOn()
            assertTrue(runBlocking { PageDisplaySettings(context).drawerTitleModelName.first() })
            row.performClick()
            compose.waitUntil(5_000) { runBlocking { store.data.first()[key] == false } }
            row.assertIsOff()
            assertFalse(runBlocking { PageDisplaySettings(context).drawerTitleModelName.first() })
            assertEquals(originalMarkers, runBlocking { settings.briefingUnreadMarkers.first() })
        } finally {
            runBlocking {
                store.edit { prefs ->
                    if (previous == null) prefs.remove(key) else prefs[key] = previous
                }
            }
        }
    }

    @Test
    fun failedSaveKeepsTheStoredStateAndShowsTheAppearanceError() {
        val settings = mockk<PageDisplaySettings> {
            every { briefingUnreadMarkers } returns flowOf(true)
            every { workspaceFileTypeIcons } returns flowOf(true)
            every { settingsAppearanceSummaries } returns flowOf(true)
            every { drawerTitleModelName } returns flowOf(false)
            coEvery { save(Option.DRAWER_TITLE_MODEL_NAME, true) } throws IOException("fixture")
        }
        try {
            show(settings)
            val row = compose.onNodeWithText(compose.activity.getString(R.string.drawer_title_model_name))
            row.performScrollTo().assertIsOff().performClick().assertIsOff()
            coVerify(exactly = 1) { settings.save(Option.DRAWER_TITLE_MODEL_NAME, true) }
            assertEquals(compose.activity.getString(R.string.settings_appearance_save_failed), MuseToast.message.value?.text)
        } finally {
            MuseToast.clear()
        }
    }
}
