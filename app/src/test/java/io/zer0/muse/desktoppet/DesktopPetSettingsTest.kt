package io.zer0.muse.desktoppet

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class DesktopPetSettingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences = context.getSharedPreferences("desktop_pet", Context.MODE_PRIVATE)

    @Test
    fun freshInstallStartsWithShortcutsAndAllRandomIdleMotions() {
        val state = DesktopPetSettings.get(context).state.value
        assertEquals(BuiltInPet.XIAOMU, state.appearance.builtIn)
        assertFalse(state.enabled)
        assertEquals(PetAction.defaults, state.shortcuts)
        assertEquals(PetIdleMode.RANDOM, state.motionOptions.mode)
        assertEquals(PetMotion.entries.toSet(), state.motionOptions.pool)
    }

    @Test
    fun oldDirectChatAndDisabledShortcutsGetAnUsableMenu() {
        preferences.edit().putString("action", PetAction.XIAOLING.key)
            .putBoolean("shortcuts_enabled", false)
            .putStringSet("shortcuts", setOf(PetAction.NEW_CHAT.key)).commit()
        assertEquals(PetAction.defaults, DesktopPetSettings.get(context).state.value.shortcuts)
    }

    @Test
    fun oldExternalActionAndIdleSelectionsSurviveMigration() {
        val target = ComponentName("test.launcher", "test.launcher.Home")
        preferences.edit().putString("action", PetAction.APP.key)
            .putString("launcher_component", target.flattenToString())
            .putBoolean("shortcuts_enabled", true)
            .putStringSet("shortcuts", setOf("obsolete", "xiaoling", "new_chat", "quick_notes", "inbox", "briefing"))
            .putString("idle_mode", PetIdleMode.QUIET.key)
            .putStringSet("idle_pool", emptySet())
            .putString("idle_fixed", PetMotion.STRETCH.key)
            .putBoolean("idle_blink", false).commit()
        val state = DesktopPetSettings.get(context).state.value
        assertEquals(BuiltInPet.XIAOMU, state.appearance.builtIn)
        assertEquals(PetAction.defaults + PetAction.APP, state.shortcuts)
        assertEquals(target, state.target)
        assertEquals(PetMotionOptions(PetIdleMode.QUIET, emptySet(), PetMotion.STRETCH, blink = false), state.motionOptions)
    }

    @Test
    fun aPreviouslyUsedDisabledPetWithoutAnAppearanceUsesXiaomuAndCanSaveXiaoling() {
        preferences.edit().putBoolean("enabled", false).putInt("size_dp", 107)
            .putBoolean("right_edge", false).putFloat("height_fraction", 0.25f)
            .putBoolean("click_wave", false).commit()
        val settings = DesktopPetSettings.get(context)
        val previous = settings.state.value
        assertEquals(BuiltInPet.XIAOMU, previous.appearance.builtIn)
        assertEquals(PetPlacement(false, 0.25f), previous.placement)
        assertEquals(107, previous.sizeDp)

        assertTrue(settings.selectBuiltIn(BuiltInPet.XIAOLING))
        val reopened = reopen().state.value
        assertEquals(previous.copy(appearance = PetAppearance(BuiltInPet.XIAOLING)), reopened)
        assertEquals("xiaoling", preferences.getString("art_built_in", null))
    }

    @Test
    fun migratedCustomImageAndMotionsSurviveSelectingBothBuiltInsAndReopening() {
        preferences.edit().putString("art_base", "saved-base").putString("art_wave", "saved-wave")
            .putString("idle_mode", PetIdleMode.FIXED.key).putString("idle_fixed", PetMotion.WAVE.key).commit()
        val settings = DesktopPetSettings.get(context)
        val previous = settings.state.value
        val custom = PetCustomArt("saved-base", mapOf(PetMotion.WAVE to "saved-wave"))
        assertEquals(custom, previous.appearance.activeCustom)
        assertEquals(setOf(PetMotion.WAVE), previous.appearance.selectableMotions)
        assertEquals(PetMotionOptions(mode = PetIdleMode.FIXED, fixed = PetMotion.WAVE), previous.motionOptions)

        assertTrue(settings.selectBuiltIn(BuiltInPet.XIAOMU))
        val withXiaomu = reopen()
        assertEquals(previous.copy(appearance = PetAppearance(BuiltInPet.XIAOMU, custom)), withXiaomu.state.value)
        assertTrue(withXiaomu.selectBuiltIn(BuiltInPet.XIAOLING))
        val withXiaoling = reopen()
        assertEquals(previous.copy(appearance = PetAppearance(BuiltInPet.XIAOLING, custom)), withXiaoling.state.value)
        assertEquals(PetMotion.entries.toSet(), withXiaoling.state.value.appearance.selectableMotions)

        assertTrue(withXiaoling.selectCustom())
        val restored = reopen().state.value
        assertEquals(previous.copy(appearance = PetAppearance(BuiltInPet.XIAOLING, custom, useCustom = true)), restored)
        assertEquals(setOf(PetMotion.WAVE), restored.appearance.selectableMotions)
    }

    @Test
    fun shortcutLimitAppliesToSavedAndChangedPreferences() {
        preferences.edit().putStringSet("quick_actions", PetAction.entries.map { it.key }.toSet()).commit()
        val settings = DesktopPetSettings.get(context)
        assertEquals(PetAction.defaults + PetAction.INBOX, settings.state.value.shortcuts)

        settings.update { it.copy(shortcuts = PetAction.entries.toSet(), sizeDp = 95) }
        assertEquals(PET_MAX_SHORTCUTS, settings.state.value.shortcuts.size)
        assertEquals(settings.state.value.shortcuts.map { it.key }.toSet(), preferences.getStringSet("quick_actions", null))

        settings.update { it.copy(shortcuts = emptySet()) }
        assertEquals(PetAction.defaults, settings.state.value.shortcuts)
    }

    @Test
    fun savingAndRemovingNewShortcutsKeepsLegacyChoicesAndLauncherTarget() {
        val target = ComponentName("test.launcher", "test.launcher.Home")
        check(preferences.edit()
            .putString("action", PetAction.APP.key)
            .putString("launcher_component", target.flattenToString())
            .putBoolean("shortcuts_enabled", true)
            .putStringSet("shortcuts", setOf(PetAction.QUICK_NOTES.key))
            .commit())
        val settings = DesktopPetSettings.get(context)
        val previous = settings.state.value
        assertEquals(setOf(PetAction.APP, PetAction.QUICK_NOTES), previous.shortcuts)

        val shortcuts = previous.shortcuts + setOf(PetAction.SEARCH, PetAction.ASSISTANT_MANAGEMENT)
        assertTrue(settings.update { it.copy(shortcuts = shortcuts) })
        assertEquals(setOf("app", "quick_notes", "search", "assistant_management"), preferences.getStringSet("quick_actions", null))
        val reopened = reopen()
        assertEquals(previous.copy(shortcuts = shortcuts), reopened.state.value)
        assertTrue(reopened.setShortcut(PetAction.NEW_CHAT, true))
        assertEquals(shortcuts, reopened.state.value.shortcuts)

        assertTrue(reopened.update { it.copy(shortcuts = previous.shortcuts) })
        assertEquals(previous, reopen().state.value)

        val single = reopen()
        assertTrue(single.update { it.copy(shortcuts = setOf(PetAction.SEARCH)) })
        assertTrue(single.setShortcut(PetAction.SEARCH, false))
        assertEquals(setOf(PetAction.SEARCH), reopen().state.value.shortcuts)
    }

    private fun reopen(): DesktopPetSettings = DesktopPetSettings.get(object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
    })
}
