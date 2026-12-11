package io.zer0.muse.desktoppet

import android.app.Application
import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
        assertEquals(PetAction.defaults + PetAction.APP, state.shortcuts)
        assertEquals(target, state.target)
        assertEquals(PetMotionOptions(PetIdleMode.QUIET, emptySet(), PetMotion.STRETCH, blink = false), state.motionOptions)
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
}
