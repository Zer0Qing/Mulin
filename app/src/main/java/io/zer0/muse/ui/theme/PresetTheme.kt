package io.zer0.muse.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import io.zer0.muse.ui.theme.presets.AmberTheme
import io.zer0.muse.ui.theme.presets.ForestTheme
import io.zer0.muse.ui.theme.presets.MonoTheme
import io.zer0.muse.ui.theme.presets.PlumTheme
import io.zer0.muse.ui.theme.presets.SlateTheme
import io.zer0.muse.ui.theme.presets.TerracottaTheme

/**
 * 预设主题注册入口。
 *
 * 各预设共用黑白灰骨架，点睛色独立配置。
 * 历史预设 ID 通过 [findPresetTheme] 平滑映射，避免旧配置用户升级出现色板回退异常。
 */
@Immutable
data class PresetTheme(
    val id: String,
    val nameResId: Int,
    val lightScheme: ColorScheme,
    val darkScheme: ColorScheme,
    val lightAccent: MuseAccentColors = LightMonoAccentColors,
    val darkAccent: MuseAccentColors = DarkMonoAccentColors,
)

/** 历史保留 ID 集合：自定义主题导入时避免与旧官方预设 ID 冲突。 */
internal val LegacyPresetThemeIds: Set<String> = setOf(
    "warm_paper",
    "sakura",
    "ocean",
    "spring",
    "autumn",
    "sumi",
    "washi",
    "aizome",
    "twilight_purple",
    "amber_gold",
    "dusk_rose",
)

/**
 * 按 id 查找预设主题；兼容旧版 12 套预设 ID，未知 ID 统一回退到默认 [MonoTheme]。
 */
fun findPresetTheme(id: String): PresetTheme = when (id) {
    MonoTheme.id, "sumi", "sakura", "twilight_purple", "dusk_rose" -> MonoTheme
    ForestTheme.id, "warm_paper", "spring" -> ForestTheme
    SlateTheme.id, "ocean", "aizome" -> SlateTheme
    AmberTheme.id, "amber_gold", "autumn", "washi" -> AmberTheme
    PlumTheme.id -> PlumTheme
    TerracottaTheme.id -> TerracottaTheme
    else -> MonoTheme
}

val PresetThemes: List<PresetTheme> = listOf(
    MonoTheme,
    ForestTheme,
    SlateTheme,
    AmberTheme,
    PlumTheme,
    TerracottaTheme,
)
