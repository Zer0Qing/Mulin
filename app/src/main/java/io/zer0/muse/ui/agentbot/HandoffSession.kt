package io.zer0.muse.ui.agentbot

internal data class HandoffSession(
    val id: String?,
    val assistant: String?,
    val agent: Boolean,
    val generation: Long,
) {
    fun authorizes(bot: String, bound: String, enabled: Boolean): Boolean =
        agent && enabled && bot.isNotBlank() && bound.isNotBlank() && assistant == bot && id == bound

    // 同一专聊也要重新读取刚由专聊输入框写入的版本，普通源会话已经恢复时不重载。
    suspend fun restore(
        current: () -> HandoffSession?,
        reloadAgent: Boolean,
        switch: suspend (String) -> Boolean,
    ): Boolean {
        val displayed = current() ?: return false
        if (displayed.generation != generation) return false
        if (displayed == this && !(agent && reloadAgent)) return true
        return !id.isNullOrBlank() && switch(id) && current() == this
    }
}

// 专聊写入结束并重新加载成功前，共享编辑器只有读权限。
internal class HandoffDraftMirror(
    val owner: String,
    val session: HandoffSession,
    val awaitWriter: suspend () -> Boolean,
) {
    fun covers(id: String?, agent: Boolean): Boolean = agent && session.id == id
}

internal data class HandoffReturnSource(
    val session: HandoffSession,
    val createdAt: Long,
    val space: String,
)
