package io.zer0.muse.miniphone.data.moment

/**
 * 角色动态的触发来源。
 *
 * 手动刷新与后台定时是两类不同的事件:它们各自生成事件身份,写入触发记录表。
 * 把来源分开是为了让「同一事件重放」可以去重,同时不会把两类不同事件误判成同一次。
 */
enum class MpMomentTrigger(val wire: String) {
    /** 用户下拉刷新触发的一次生成。 */
    MANUAL("manual"),

    /** 后台周期任务触发的一次生成。 */
    SCHEDULED("scheduled"),
    ;

    companion object {
        fun fromWire(value: String): MpMomentTrigger = entries.firstOrNull { it.wire == value } ?: MANUAL
    }
}
