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
    /** 已下线的旧版首页布局枚举值，仅保留以兼容旧配置反序列化并安全回退到 [CLASSIC]。 */
    MUSE_CLASSIC("muse_classic"),
    ;

    val usesHomeTabs: Boolean get() = this != DRAWER

    fun normalized(): HomeLayoutMode = if (this == MUSE_CLASSIC) CLASSIC else this

    companion object {
        val selectableEntries: List<HomeLayoutMode> = listOf(CLASSIC, DRAWER)

        fun fromWire(raw: String?): HomeLayoutMode = when (raw) {
            DRAWER.wireValue -> DRAWER
            CLASSIC.wireValue, MUSE_CLASSIC.wireValue -> CLASSIC
            else -> CLASSIC
        }
    }
}

internal data class HomeLaunchPreferences(
    val layout: HomeLayoutMode = HomeLayoutMode.CLASSIC,
    val defaultPage: Int = 0,
    val spaceId: String = "default",
    val drawerHistory: DrawerHistory? = null,
)

/** A null room means the last canvas was an ordinary chat. Keep the assistant for its shortcut. */
@kotlinx.serialization.Serializable
internal data class DrawerHistory(
    val spaceId: String,
    val assistantId: String? = null,
    val assistantCreatedAt: Long? = null,
    val agentSessionId: String? = null,
)
