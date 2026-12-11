package io.zer0.muse.data.assistant

/**
 * Defines which memory scopes a conversation may read.
 *
 * The built-in `default` assistant owns the global fact store. Other assistants keep
 * their own facts and recent chats even when global memories are not shared.
 */
internal object AssistantMemoryAccessPolicy {
    private const val DEFAULT_ASSISTANT_ID = "default"

    fun canReadGlobalMemory(assistantId: String?, useGlobalMemory: Boolean): Boolean = !assistantId.isNullOrBlank() && useGlobalMemory

    fun canReadAssistantFacts(assistantId: String?, useGlobalMemory: Boolean): Boolean {
        val id = assistantId?.takeIf { it.isNotBlank() } ?: return false
        return id != DEFAULT_ASSISTANT_ID || useGlobalMemory
    }

    fun canInjectAssistantFacts(
        assistantId: String?,
        useGlobalMemory: Boolean,
        memoryEnabled: Boolean,
        forSubagent: Boolean,
        ignoreMemory: Boolean,
    ): Boolean = memoryEnabled &&
        canReadAssistantFacts(assistantId, useGlobalMemory) &&
        !forSubagent &&
        !ignoreMemory

    fun canReadRecentChats(
        assistantId: String?,
        memoryEnabled: Boolean,
        recentChatsEnabled: Boolean,
        forSubagent: Boolean,
        ignoreMemory: Boolean,
    ): Boolean = !assistantId.isNullOrBlank() &&
        memoryEnabled &&
        recentChatsEnabled &&
        !forSubagent &&
        !ignoreMemory

    /**
     * 会话上下文检查点是否属于当前助手与空间。
     *
     * 旧检查点没有 assistantId（空串）——升级前的数据必须继续可用，所以空串按"未绑定"放行；
     * 一旦写了助手 id，跨助手读取就必须拒绝：A 角色的摘要不能进 B 角色的上下文。
     * 空间 id 的旧默认值就是 "default"，新写入必须精确匹配。
     */
    fun canUseContextCheckpoint(
        checkpointAssistantId: String?,
        currentAssistantId: String?,
        checkpointSpaceId: String?,
        currentSpaceId: String?,
    ): Boolean {
        val boundAssistant = checkpointAssistantId?.takeIf { it.isNotBlank() }
        if (boundAssistant != null && boundAssistant != currentAssistantId?.takeIf { it.isNotBlank() }) return false
        val boundSpace = checkpointSpaceId?.takeIf { it.isNotBlank() } ?: "default"
        val activeSpace = currentSpaceId?.takeIf { it.isNotBlank() } ?: "default"
        return boundSpace == activeSpace
    }
}
