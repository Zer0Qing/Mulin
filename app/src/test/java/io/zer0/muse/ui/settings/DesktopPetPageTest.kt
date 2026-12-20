package io.zer0.muse.ui.settings

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.desktoppet.BuiltInPet
import io.zer0.muse.desktoppet.DesktopPetService
import io.zer0.muse.desktoppet.DesktopPetSettings
import io.zer0.muse.desktoppet.DesktopPetState
import io.zer0.muse.desktoppet.PetAction
import io.zer0.muse.desktoppet.PetAppearance
import io.zer0.muse.desktoppet.PetCustomArt
import io.zer0.muse.desktoppet.PetIdleMode
import io.zer0.muse.desktoppet.PetMotion
import io.zer0.muse.desktoppet.PetMotionOptions
import io.zer0.muse.desktoppet.PetPlacement
import io.zer0.muse.ui.navigation.SettingsDesktopPetRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun deferredRestoreShowsSavedChoiceAndCanBeTurnedOff() {
        val settings = DesktopPetSettings.get(context)
        settings.update { it.copy(enabled = true) }
        ShadowSettings.setCanDrawOverlays(true)
        val denied = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName? {
                throw ForegroundServiceStartNotAllowedException("synthetic restriction")
            }
        }
        DesktopPetService.restoreIfEnabled(denied)
        try {
            compose.setContent { MaterialTheme { DesktopPetPage(section = null, onBack = {}) } }
            val toggle = compose.onNodeWithText(context.getString(R.string.desktop_pet_show))
            toggle.assertIsOn()
            compose.onNodeWithText(context.getString(R.string.desktop_pet_try_motion)).assertIsDisplayed().performClick()
            compose.onNodeWithText(context.getString(R.string.desktop_pet_start_failed)).assertIsDisplayed()
            toggle.performClick()
            toggle.assertIsOff()
            compose.onNodeWithText(context.getString(R.string.desktop_pet_start_failed)).assertDoesNotExist()
        } finally {
            DesktopPetService.disable(context)
        }
    }

    @Test
    fun previewWorksWithoutOverlayPermissionAndPlacementHelpOpensOnDemand() {
        ShadowSettings.setCanDrawOverlays(false)
        compose.setContent { MaterialTheme { DesktopPetPage(section = null, onBack = {}) } }

        compose.onNodeWithText(context.getString(R.string.desktop_pet_show)).assertIsOff()
        val motion = compose.onNodeWithText(context.getString(R.string.desktop_pet_try_motion))
        motion.assertIsDisplayed().assertHasClickAction().performClick()
        val instruction = compose.onNodeWithText(context.getString(R.string.desktop_pet_placement_drag))
        instruction.assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.desktop_pet_placement_help)).performClick()
        instruction.assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.desktop_pet_placement_hide_help)).performClick()
        instruction.assertDoesNotExist()
        motion.assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun sizeSupportsAccessibilityAndKeyboardAndShortcutPersists() {
        val settings = DesktopPetSettings.get(context)
        settings.update { DesktopPetState() }
        ShadowSettings.setCanDrawOverlays(true)
        compose.setContent { MaterialTheme { DesktopPetPage(section = null, onBack = {}) } }

        compose.onNodeWithText(context.getString(R.string.desktop_pet_show)).assertIsOff()
        compose.onNodeWithContentDescription(PetAppearance().description(context.resources)).assertIsDisplayed()
        val size = compose.onNodeWithContentDescription(context.getString(R.string.desktop_pet_size))
        size.performSemanticsAction(SemanticsActions.SetProgress) { it(100f) }
        compose.runOnIdle { assertEquals(100, settings.state.value.sizeDp) }
        size.performSemanticsAction(SemanticsActions.RequestFocus)
        size.performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(101, settings.state.value.sizeDp) }

        val shortcuts = context.getString(R.string.desktop_pet_shortcuts)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(shortcuts))
        compose.onNodeWithText(shortcuts).performClick()
        compose.onNodeWithText(context.getString(R.string.quick_task_inbox_title)).performClick()
        compose.runOnIdle { assertEquals(PetAction.defaults, settings.state.value.shortcuts) }
        compose.onNodeWithText(context.getString(R.string.ui106_looks_pet_save_shortcuts)).performClick()
        compose.runOnIdle {
            assertEquals(PetAction.defaults + PetAction.INBOX, settings.state.value.shortcuts)
            val disk = context.getSharedPreferences("desktop_pet", Context.MODE_PRIVATE)
            assertEquals(settings.state.value.shortcuts.map { it.key }.toSet(), disk.getStringSet("quick_actions", null))
            assertEquals(101, disk.getInt("size_dp", 0))
        }
    }

    @Test
    fun newShortcutsStayInTheDraftUntilSavedAndReopenChecked() {
        val settings = DesktopPetSettings.get(context)
        val existing = setOf(PetAction.XIAOLING, PetAction.NEW_CHAT)
        settings.update { DesktopPetState(shortcuts = existing) }
        compose.setContent { MaterialTheme { DesktopPetPage(section = DesktopPetSection.SHORTCUTS, onBack = {}) } }

        val shortcuts = context.getString(R.string.desktop_pet_shortcuts)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(shortcuts))
        val openShortcuts = compose.onNode(hasText(shortcuts) and !hasAnyAncestor(isDialog()))
        val list = compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
        fun row(label: Int) = context.getString(label).let { text ->
            list.performScrollToNode(hasText(text))
            compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))
        }

        openShortcuts.performClick()
        row(R.string.ui107_pet_search).performClick()
        compose.onNodeWithTag("muse-sheet-scrim").performTouchInput { click(Offset(5f, 5f)) }
        compose.runOnIdle { assertEquals(existing, settings.state.value.shortcuts) }

        openShortcuts.performClick()
        row(R.string.ui107_pet_search).assertIsOff().performClick()
        row(R.string.ui107_pet_assistant_management).performClick()
        row(R.string.quick_task_inbox_title).assertIsOff().assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.ui106_looks_pet_save_shortcuts)).performClick()
        compose.runOnIdle {
            assertEquals(existing + setOf(PetAction.SEARCH, PetAction.ASSISTANT_MANAGEMENT), settings.state.value.shortcuts)
        }

        openShortcuts.performClick()
        row(R.string.ui107_pet_search).assertIsOn()
        row(R.string.ui107_pet_assistant_management).assertIsOn()
    }

    @Test
    fun switchingCharactersUpdatesPreviewAndKeepsSavedCustomChoiceAndMotion() {
        val settings = DesktopPetSettings.get(context)
        val custom = PetCustomArt("saved-base", mapOf(PetMotion.WAVE to "saved-wave"))
        val initial = DesktopPetState(
            appearance = PetAppearance(BuiltInPet.XIAOLING, custom, useCustom = true),
            motionOptions = PetMotionOptions(mode = PetIdleMode.FIXED, fixed = PetMotion.STRETCH),
        )
        settings.update { initial }
        compose.setContent { MaterialTheme { DesktopPetPage(section = DesktopPetSection.APPEARANCE, onBack = {}) } }
        val appearance = context.getString(R.string.desktop_pet_appearance)
        val customOption = hasText(context.getString(R.string.desktop_pet_custom_art)) and hasAnyAncestor(isDialog())
        val xiaomuOption = hasText(context.getString(R.string.desktop_pet_xiaomu_name)) and hasAnyAncestor(isDialog())

        compose.onNodeWithText(appearance).performClick()
        compose.onNode(customOption).assertIsSelected()
        compose.onNode(xiaomuOption).performClick()
        val xiaomu = PetAppearance(BuiltInPet.XIAOMU, custom)
        compose.waitUntil(timeoutMillis = 5_000) { settings.state.value.appearance == xiaomu }
        compose.onNodeWithContentDescription(xiaomu.description(context.resources)).assertIsDisplayed()
        assertEquals(initial.copy(appearance = xiaomu), settings.state.value)

        compose.onNodeWithText(appearance).performClick()
        compose.onNode(xiaomuOption).assertIsSelected()
        compose.onNode(customOption).performClick()
        val backToCustom = xiaomu.copy(useCustom = true)
        compose.waitUntil(timeoutMillis = 5_000) { settings.state.value.appearance == backToCustom }
        compose.onNodeWithContentDescription(backToCustom.description(context.resources)).assertIsDisplayed()
        assertEquals(initial.copy(appearance = backToCustom), settings.state.value)
    }

    @Test
    @Config(qualifiers = "en-w760dp-h400dp-land-mdpi")
    fun landscapeXiaomuPreviewCanMoveToEitherEdgeWithAccessibilityActions() {
        val settings = DesktopPetSettings.get(context)
        settings.update { DesktopPetState(placement = PetPlacement(right = true, heightFraction = 0.25f)) }
        compose.setContent { MaterialTheme { DesktopPetPage(section = DesktopPetSection.SIZE, onBack = {}) } }

        val preview = compose.onNodeWithContentDescription(PetAppearance().description(context.resources))
        preview.assertIsDisplayed()
        for ((label, right) in listOf(R.string.desktop_pet_move_left to false, R.string.desktop_pet_move_right to true)) {
            val actions = preview.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            compose.runOnIdle {
                check(actions.single { it.label == context.getString(label) }.action())
                assertEquals(PetPlacement(right, 0.25f), settings.state.value.placement)
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-mdpi")
    fun narrowSearchFocusDoesNotRequestAnOverlayOrChangeThePet() {
        exercisePetTargets(false)
    }

    @Test
    @Config(qualifiers = "en-w680dp-h320dp-land-mdpi")
    fun wideSearchFocusWithStartFailureDoesNotRetryOrChangeThePet() {
        exercisePetTargets(true)
    }

    private fun exercisePetTargets(startFailure: Boolean) {
        val settings = DesktopPetSettings.get(context)
        settings.update { DesktopPetState(enabled = startFailure, sizeDp = 91) }
        ShadowSettings.setCanDrawOverlays(startFailure)
        if (startFailure) {
            DesktopPetService.restoreIfEnabled(object : ContextWrapper(context) {
                override fun startForegroundService(service: Intent): ComponentName? {
                    throw ForegroundServiceStartNotAllowedException("fixture")
                }
            })
        }
        val before = settings.state.value
        val next = mutableStateOf(DesktopPetSection.SIZE)
        try {
            compose.setContent {
                val section = next.value
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalSettingsSearchFocus provides section.searchTarget,
                    LocalDensity provides Density(density.density, fontScale = 1.6f),
                ) {
                    MaterialTheme { key(section) { DesktopPetPage(section = section, onBack = {}) } }
                }
            }
            for (section in listOf(DesktopPetSection.SIZE, DesktopPetSection.APPEARANCE, DesktopPetSection.SHORTCUTS)) {
                compose.runOnIdle { next.value = section }
                val target = requireNotNull(section.searchTarget)
                val node = compose.onNodeWithTag("settings-search-target-${target.name}").assertIsDisplayed().fetchSemanticsNode()
                val viewport = compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).fetchSemanticsNode().boundsInRoot
                val y = node.positionInRoot.y
                assertTrue(section.name, y >= viewport.top - 1 && y + node.size.height <= viewport.bottom + 1)
                val title = context.getString(target.title)
                if (section == DesktopPetSection.SIZE) {
                    compose.onNodeWithContentDescription(title).assertIsDisplayed()
                } else {
                    compose.onNodeWithText(title).assertIsDisplayed().assertHasClickAction()
                }
                compose.onNode(isDialog()).assertDoesNotExist()
                assertEquals(before, settings.state.value)
                assertEquals(startFailure, android.provider.Settings.canDrawOverlays(context))
            }
        } finally {
            settings.update { DesktopPetState() }
            ShadowSettings.setCanDrawOverlays(false)
        }
    }

    @Test
    fun searchTakesSizeActionAndAppearanceToTheirSections() {
        val keywords = mapOf(
            "pet size" to DesktopPetSection.SIZE,
            "pet tap action" to DesktopPetSection.SHORTCUTS,
            "pet appearance" to DesktopPetSection.APPEARANCE,
            "xiaomu" to DesktopPetSection.APPEARANCE,
        )
        keywords.forEach { (query, section) ->
            val result = filterSettingsSearch(SettingsSearchCatalog.records, query, context::getString) { "" }.single()
            assertEquals(SettingsEntryAction.Navigate(SettingsDesktopPetRoute(section.ordinal)), result.action)
        }
    }
}
