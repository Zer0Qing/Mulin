package io.zer0.muse.ui.theme.presets

import io.zer0.muse.R
import io.zer0.muse.ui.theme.*

/**
 * 纯墨单色主题（默认）。
 *
 * 全站 95% 以上保持精密黑白灰明度层级，点睛色同样保持纯墨/暖白单色克制。
 */
val MonoTheme = PresetTheme(
    id = "mono",
    nameResId = R.string.theme_v4_mono,
    lightScheme = monochromeLightColorScheme(),
    darkScheme = monochromeDarkColorScheme(),
    lightAccent = LightMonoAccentColors,
    darkAccent = DarkMonoAccentColors,
)
