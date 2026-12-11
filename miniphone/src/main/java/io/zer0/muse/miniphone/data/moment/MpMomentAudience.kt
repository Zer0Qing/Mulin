package io.zer0.muse.miniphone.data.moment

/**
 * 一条动态的可见范围。
 *
 * 存储格式沿用 [io.zer0.muse.miniphone.data.db.entity.MpMomentEntity.visibleToJson]:
 * 空串 = 所有人可见;本机用户 id = 仅自己可见;其余为逗号分隔的角色 id。
 * 读取时按读者裁剪,写入时由发布页把用户选择转换成本类型。
 */
sealed interface MpMomentAudience {
    /** 所有人可见(包括角色)。 */
    data object Public : MpMomentAudience

    /** 仅本机用户自己可见;任何角色都读不到。 */
    data object Private : MpMomentAudience

    /** 只对选中的角色可见;本机用户作为作者始终能在自己的完整时间线里看到。 */
    data class Selected(val characterIds: Set<String>) : MpMomentAudience

    /** 落库用的逗号分隔文本。 */
    fun encode(): String = when (this) {
        Public -> ""
        Private -> MP_LOCAL_ACTOR_ID
        is Selected -> {
            val ids = characterIds.map(String::trim).filter(String::isNotEmpty).sorted()
            // 选中集合为空时按「仅自己」处理,避免一个空选择被编码成公开
            if (ids.isEmpty()) MP_LOCAL_ACTOR_ID else ids.joinToString(",")
        }
    }

    /** 这个读者能不能看到按本范围发布的动态。 */
    fun visibleTo(viewerId: String): Boolean = when (this) {
        Public -> true
        Private -> viewerId == MP_LOCAL_ACTOR_ID
        is Selected -> viewerId in characterIds
    }

    companion object {
        /** 解析库里的逗号分隔文本;空串和无法识别的旧值按公开处理。 */
        fun decode(raw: String): MpMomentAudience {
            val tokens = raw.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
            if (tokens.isEmpty()) return Public
            if (tokens == setOf(MP_LOCAL_ACTOR_ID)) return Private
            return Selected(tokens)
        }
    }
}
