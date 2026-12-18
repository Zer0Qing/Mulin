package io.zer0.muse.desktoppet

import android.content.ComponentName
import android.content.Context
import android.graphics.Point
import io.zer0.common.Logger
import io.zer0.muse.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

internal const val PET_MIN_DP = 48
internal const val PET_MAX_DP = 144
internal const val PET_DEFAULT_DP = 72
internal const val PET_MAX_SHORTCUTS = 4

internal enum class PetAction(val key: String, val titleRes: Int) {
    XIAOLING("xiaoling", R.string.desktop_pet_chat),
    NEW_CHAT("new_chat", R.string.shortcut_new_chat_short),
    QUICK_NOTES("quick_notes", R.string.quick_notes_title),
    INBOX("inbox", R.string.quick_task_inbox_title),
    SEARCH("search", R.string.ui107_pet_search),
    ASSISTANT_MANAGEMENT("assistant_management", R.string.ui107_pet_assistant_management),
    BRIEFING("briefing", R.string.daily_briefing_title),
    WORKSPACE("workspace", R.string.workspace_title),
    SCHEDULED_TASKS("scheduled_tasks", R.string.schedule_title),
    APP("app", R.string.desktop_pet_open_app),
    GREET("greet", R.string.desktop_pet_greet),
    ;

    companion object {
        val defaults = setOf(XIAOLING, NEW_CHAT, QUICK_NOTES)
    }
}

private fun normalizePetShortcuts(actions: Collection<PetAction>, target: ComponentName?): Set<PetAction> =
    PetAction.entries.filter { it in actions && (it != PetAction.APP || target != null) }
        .take(PET_MAX_SHORTCUTS).toSet().ifEmpty { PetAction.defaults }

internal data class PetPlacement(val right: Boolean = true, val heightFraction: Float = 0.65f) {
    fun position(horizontalTravel: Int, verticalTravel: Int): Point = Point(
        if (right) horizontalTravel else 0,
        (verticalTravel * heightFraction).roundToInt(),
    )

    companion object {
        fun fromPosition(x: Int, y: Int, horizontalTravel: Int, verticalTravel: Int, previous: PetPlacement): PetPlacement = PetPlacement(
            right = if (horizontalTravel > 0) x >= horizontalTravel / 2f else previous.right,
            heightFraction = if (verticalTravel > 0) (y.toFloat() / verticalTravel).coerceIn(0f, 1f) else previous.heightFraction,
        )
    }
}

internal data class DesktopPetState(
    val enabled: Boolean = false,
    val sizeDp: Int = PET_DEFAULT_DP,
    val placement: PetPlacement = PetPlacement(),
    val target: ComponentName? = null,
    val shortcuts: Set<PetAction> = PetAction.defaults,
    val motionOptions: PetMotionOptions = PetMotionOptions(),
    val appearance: PetAppearance = PetAppearance(),
)

internal class DesktopPetSettings private constructor(private val application: Context) {
    private val preferences = application.getSharedPreferences("desktop_pet", Context.MODE_PRIVATE)
    private val initialTarget = preferences.getString("launcher_component", null)?.let(ComponentName::unflattenFromString)
    private val mutableState = MutableStateFlow(
        DesktopPetState(
            enabled = preferences.getBoolean("enabled", false),
            sizeDp = preferences.getInt("size_dp", PET_DEFAULT_DP).coerceIn(PET_MIN_DP, PET_MAX_DP),
            placement = PetPlacement(
                right = preferences.getBoolean("right_edge", true),
                heightFraction = preferences.getFloat("height_fraction", 0.65f).let {
                    if (it.isFinite()) it.coerceIn(0f, 1f) else 0.65f
                },
            ),
            target = initialTarget,
            shortcuts = readShortcuts(initialTarget),
            motionOptions = PetMotionOptions(
                mode = PetIdleMode.entries.firstOrNull { it.key == preferences.getString("idle_mode", null) } ?: PetIdleMode.RANDOM,
                pool = preferences.getStringSet("idle_pool", null)?.let { keys ->
                    PetMotion.entries.filterTo(mutableSetOf()) { it.key in keys }
                } ?: PetMotionOptions().pool,
                fixed = PetMotion.entries.firstOrNull { it.key == preferences.getString("idle_fixed", null) } ?: PetMotion.BLINK,
                blink = preferences.getBoolean("idle_blink", true),
                clickWave = preferences.getBoolean("click_wave", true),
            ),
            appearance = readAppearance(),
        ),
    )
    val state = mutableState.asStateFlow()

    private fun readAppearance(): PetAppearance {
        val custom = preferences.getString("art_base", null)?.let { base ->
            PetCustomArt(
                base,
                buildMap {
                    PetMotion.entries.forEach { motion ->
                        preferences.getString("art_${motion.key}", null)?.let { put(motion, it) }
                    }
                },
            )
        }
        val key = preferences.getString("art_built_in", null)
        val builtIn = BuiltInPet.entries.firstOrNull { it.key == key } ?: BuiltInPet.XIAOMU
        return PetAppearance(
            builtIn = builtIn,
            custom = custom,
            useCustom = custom != null && preferences.getBoolean("art_use_custom", true),
        )
    }

    private fun readShortcuts(target: ComponentName?): Set<PetAction> {
        val current = preferences.getStringSet("quick_actions", null)
        if (current != null) {
            return normalizePetShortcuts(PetAction.entries.filter { it.key in current }, target)
        }

        val primaryKey = preferences.getString("action", null)
        val primary = PetAction.entries.firstOrNull { it.key == primaryKey }
        val saved = preferences.getStringSet("shortcuts", emptySet()).orEmpty()
        val enabled = if (preferences.getBoolean("shortcuts_enabled", false)) {
            PetAction.entries.filter { it.key in saved }
        } else {
            emptyList()
        }
        // Keep a previously chosen direct action available when opening the new menu.
        val chosen = listOfNotNull(primary?.takeUnless { it == PetAction.XIAOLING }) + enabled
        val valid = chosen.distinct().filter { it != PetAction.APP || target != null }
        return normalizePetShortcuts(valid.take(PET_MAX_SHORTCUTS), target)
    }

    fun setShortcut(action: PetAction, enabled: Boolean) = update { state ->
        when {
            enabled && state.shortcuts.size < PET_MAX_SHORTCUTS -> state.copy(shortcuts = state.shortcuts + action)
            !enabled && state.shortcuts.size > 1 -> state.copy(shortcuts = state.shortcuts - action)
            else -> state
        }
    }

    fun setLauncherTarget(target: ComponentName) = update { state ->
        if (PetAction.APP in state.shortcuts || state.shortcuts.size < PET_MAX_SHORTCUTS) {
            state.copy(shortcuts = state.shortcuts + PetAction.APP, target = target)
        } else {
            state
        }
    }

    fun selectBuiltIn(pet: BuiltInPet): Boolean = update {
        it.copy(appearance = it.appearance.copy(builtIn = pet, useCustom = false))
    }

    fun selectCustom(): Boolean = update {
        if (it.appearance.custom == null) it else it.copy(appearance = it.appearance.copy(useCustom = true))
    }

    @Synchronized
    fun update(change: (DesktopPetState) -> DesktopPetState): Boolean {
        val old = state.value
        val changed = change(old)
        val next = changed.copy(shortcuts = normalizePetShortcuts(changed.shortcuts, changed.target))
        if (old == next) return true
        val editor = preferences.edit()
            .putBoolean("enabled", next.enabled)
            .putInt("size_dp", next.sizeDp)
            .putBoolean("right_edge", next.placement.right)
            .putFloat("height_fraction", next.placement.heightFraction)
            .putString("launcher_component", next.target?.flattenToString())
            .putStringSet("quick_actions", next.shortcuts.mapTo(mutableSetOf()) { it.key })
            .putString("idle_mode", next.motionOptions.mode.key)
            .putStringSet("idle_pool", next.motionOptions.pool.mapTo(mutableSetOf()) { it.key })
            .putString("idle_fixed", next.motionOptions.fixed.key)
            .putBoolean("idle_blink", next.motionOptions.blink)
            .putBoolean("click_wave", next.motionOptions.clickWave)
            .putString("art_built_in", next.appearance.builtIn.key)
            .putBoolean("art_use_custom", next.appearance.useCustom)
            .putString("art_base", next.appearance.custom?.base)
        PetMotion.entries.forEach { motion -> editor.putString("art_${motion.key}", next.appearance.custom?.frames?.get(motion)) }
        if (old.appearance != next.appearance) {
            // A replacement must be durable before its previous private images can be removed.
            if (!editor.commit()) {
                Logger.w("DesktopPet", "Could not persist the pet image selection")
                return false
            }
        } else {
            editor.apply()
        }
        mutableState.value = next
        return true
    }

    companion object {
        private var instance: DesktopPetSettings? = null

        @Synchronized
        fun get(context: Context): DesktopPetSettings {
            val application = context.applicationContext
            return instance?.takeIf { it.application === application }
                ?: DesktopPetSettings(application).also { instance = it }
        }
    }
}
