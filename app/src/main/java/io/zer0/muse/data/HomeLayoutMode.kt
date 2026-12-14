package io.zer0.muse.data

/**
 * 首页主布局形态。
 *
 * - [CLASSIC]: 底部切换的三页首页。
 * - [DRAWER]: 极简抽屉（打开即进入主对话画布，左侧抽屉聚合会话搜索、模式切换与资源工具入口）。
 * - [MUSE_CLASSIC]: 顶部切换的三页首页，三个对话界面使用实色标题栏。
 */
enum class HomeLayoutMode(val wireValue: String) {
    CLASSIC("classic"),
    DRAWER("drawer"),
    MUSE_CLASSIC("muse_classic"),
    ;

    val usesHomeTabs: Boolean get() = this != DRAWER

    companion object {
        fun fromWire(raw: String?): HomeLayoutMode = entries.firstOrNull { it.wireValue == raw } ?: CLASSIC
    }
}

internal data class HomeLaunchPreferences(
    val layout: HomeLayoutMode = HomeLayoutMode.CLASSIC,
    val defaultPage: Int = 0,
)
