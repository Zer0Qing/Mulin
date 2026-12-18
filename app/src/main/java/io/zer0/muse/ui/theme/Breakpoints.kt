package io.zer0.muse.ui.theme

/**
 * 统一窗口宽度分级阈值，供不同布局共享。
 *
 * 由 [io.zer0.muse.ui.common.media.rememberWindowWidthClass] 与后续折叠屏/平板适配引用,
 * 消除散落的 600 / 840 魔法数。
 */
object MuseBreakpoints {
    /** Medium 起始:平板竖屏 / 手机横屏(≥600dp)。 */
    const val MEDIUM_DP = 600

    /** Expanded 起始:平板横屏 / 桌面(≥840dp)。 */
    const val EXPANDED_DP = 840
}
