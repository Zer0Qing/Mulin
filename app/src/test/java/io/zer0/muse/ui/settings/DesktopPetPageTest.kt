package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.desktoppet.DesktopPetSettings
import io.zer0.muse.desktoppet.DesktopPetState
import io.zer0.muse.desktoppet.PetAction
import io.zer0.muse.ui.navigation.SettingsDesktopPetRoute
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w400dp-h860dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DesktopPetPageTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun isolatePlainApplicationFromSharedServices() {
        stopKoin()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun sizeSupportsAccessibilityAndKeyboardAndShortcutPersists() {
        val settings = DesktopPetSettings.get(context)
        settings.update { DesktopPetState() }
        ShadowSettings.setCanDrawOverlays(true)
        compose.setContent { MaterialTheme { DesktopPetPage(section = null, onBack = {}) } }

        val xiaoling = context.getString(R.string.assistant_repo_default_name)
        compose.onNodeWithText(context.getString(R.string.desktop_pet_show, xiaoling)).assertIsOff()
        compose.onNodeWithContentDescription(context.getString(R.string.desktop_pet_character, xiaoling)).assertIsDisplayed()
        val size = compose.onNodeWithContentDescription(context.getString(R.string.desktop_pet_size))
        size.performSemanticsAction(SemanticsActions.SetProgress) { it(100f) }
        compose.runOnIdle { assertEquals(100, settings.state.value.sizeDp) }
        size.performSemanticsAction(SemanticsActions.RequestFocus)
        size.performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(101, settings.state.value.sizeDp) }

        compose.onNodeWithText(context.getString(R.string.desktop_pet_shortcuts)).performClick()
        compose.onNodeWithText(context.getString(R.string.quick_task_inbox_title)).performClick()
        compose.runOnIdle {
            assertEquals(PetAction.defaults + PetAction.INBOX, settings.state.value.shortcuts)
            val disk = context.getSharedPreferences("desktop_pet", Context.MODE_PRIVATE)
            assertEquals(settings.state.value.shortcuts.map { it.key }.toSet(), disk.getStringSet("quick_actions", null))
            assertEquals(101, disk.getInt("size_dp", 0))
        }
    }

    @Test
    fun searchTakesSizeAndActionToTheirSections() {
        val keywords = mapOf("pet size" to DesktopPetSection.SIZE, "pet tap action" to DesktopPetSection.SHORTCUTS)
        keywords.forEach { (query, section) ->
            val result = filterSettingsSearch(SettingsSearchCatalog.records, query, context::getString) { "" }.single()
            assertEquals(SettingsEntryAction.Navigate(SettingsDesktopPetRoute(section.ordinal)), result.action)
        }
    }
}
