package io.zer0.muse.ui.chat

/**
 * 后台子 Agent 活动。
 *
 * 打包成一个对象是因为它有两个来源（活跃线程 + 待处理任务），
 * 而扁条不该为了它们各自多开一个参数。
 */
internal data class SubagentActivity(
    val threads: List<io.zer0.muse.data.subagent.SubagentThreadStore.ThreadEntry> = emptyList(),
    val pending: List<io.zer0.muse.tools.DeferredResultStore.DeferredTask> = emptyList(),
) {
    val unpairedThreads get() = threads.filterNot { thread -> pending.any { it.threadId == thread.threadId } }
    val orphanThreads get() = unpairedThreads
    val count: Int get() = pending.size + unpairedThreads.size

    companion object {
        fun scoped(
            session: String?,
            threads: List<io.zer0.muse.data.subagent.SubagentThreadStore.ThreadEntry>,
            tasks: Collection<io.zer0.muse.tools.DeferredResultStore.DeferredTask>,
            anchors: Set<String>? = null,
        ): SubagentActivity {
            if (session.isNullOrBlank()) return SubagentActivity()
            val (visible, hidden) = tasks.filter {
                it.parentSessionId == session && it.status == io.zer0.muse.tools.DeferredResultStore.TaskStatus.PENDING
            }.partition { task -> anchors == null || task.origin?.anchorMessageId?.let(anchors::contains) != false }
            val hiddenIds = hidden.mapNotNullTo(hashSetOf()) { it.threadId }
            return SubagentActivity(threads.filter { it.parentSessionId == session && it.threadId !in hiddenIds }, visible)
        }
    }

    val isEmpty: Boolean get() = threads.isEmpty() && pending.isEmpty()
}
