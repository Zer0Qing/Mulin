package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.HomeLaunchPreferences
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsRepositoryTestApplication
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SettingsRepositoryTestApplication::class, qualifiers = "zh-rCN-w320dp-h680dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeLayoutRoundTripTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun legacyWireShowsTwoLargeTextCardsAndBothSelectionsSurviveReopening() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AppearanceSettingsStore(context)
        val layoutKey = AppearanceSettingsStore.KEY_HOME_LAYOUT_MODE
        val settings = mockk<SettingsRepository>()
        every { settings.appearance } returns store
        every { settings.defaultHomePageFlow } returns store.defaultHomePageFlow
        coEvery { settings.saveHomeLayoutMode(any()) } coAnswers { store.saveHomeLayoutMode(firstArg()) }
        val services = koinApplication { modules(module { single { settings } }) }
        val classic = context.getString(R.string.settings_home_layout_classic)
        val drawer = context.getString(R.string.settings_home_layout_drawer)
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val group = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and
            hasAnyDescendant(hasText(classic) and radio)
        val cards = radio and hasAnyAncestor(group)
        var mounted by mutableStateOf(true)
        fun expect(label: String, other: String, wire: String, layout: HomeLayoutMode) {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(label) and isSelected()).fetchSemanticsNodes().size == 1 }
            compose.onAllNodes(cards).assertCountEquals(2)
            compose.onAllNodes(cards and isSelected()).assertCountEquals(1)
            compose.onNodeWithText(context.getString(R.string.settings_home_layout_muse_classic)).assertDoesNotExist()
            compose.onNode(cards and hasText(label)).assertHasClickAction().assertIsSelected()
            compose.onNode(cards and hasText(other)).assertHasClickAction().assertIsNotSelected()
            runBlocking {
                assertEquals(wire, context.museSettingsDataStore.data.first()[layoutKey])
                assertEquals(HomeLaunchPreferences(layout, 2), AppearanceSettingsStore(context).homeLaunchPreferencesFlow.first())
            }
        }
        fun reopen() {
            compose.runOnIdle { mounted = false }
            compose.runOnIdle { mounted = true }
        }
        try {
            runBlocking {
                store.saveDefaultHomePage(2)
                context.museSettingsDataStore.edit { it[layoutKey] = "muse_classic" }
            }
            compose.setContent {
                KoinIsolatedContext(services) {
                    MuseTheme {
                        if (mounted) {
                            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                                SettingsAppearanceSectionPage(AppearanceSection.STARTUP, onBack = {}, onOpenMaterials = {})
                            }
                        }
                    }
                }
            }
            expect(classic, drawer, "muse_classic", HomeLayoutMode.CLASSIC)
            coVerify(exactly = 0) { settings.saveHomeLayoutMode(any()) }
            val top = compose.onNodeWithText(classic).performScrollTo().assertIsDisplayed().fetchSemanticsNode().positionInRoot
            val bottom = compose.onNodeWithText(drawer).fetchSemanticsNode().positionInRoot
            assertTrue(bottom.y > top.y)
            assertEquals(top.x, bottom.x, 1f)
            compose.onNodeWithText(drawer).performScrollTo().assertIsDisplayed().performClick()
            expect(drawer, classic, "drawer", HomeLayoutMode.DRAWER)
            reopen()
            expect(drawer, classic, "drawer", HomeLayoutMode.DRAWER)
            compose.onNodeWithText(classic).performScrollTo().assertIsDisplayed().performClick()
            expect(classic, drawer, "classic", HomeLayoutMode.CLASSIC)
            reopen()
            expect(classic, drawer, "classic", HomeLayoutMode.CLASSIC)
            coVerify(exactly = 1) { settings.saveHomeLayoutMode(HomeLayoutMode.CLASSIC) }
            coVerify(exactly = 1) { settings.saveHomeLayoutMode(HomeLayoutMode.DRAWER) }
        } finally {
            services.close()
        }
    }
}
