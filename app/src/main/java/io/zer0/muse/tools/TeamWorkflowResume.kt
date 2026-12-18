package io.zer0.muse.tools

/** 团队节点恢复时对日志条目的裁决。 */
internal sealed interface TeamCheckpointDecision {
    /** 复用已完成的委派结果，不重新调用成员。 */
    data class Reuse(val entry: WorkflowJournal.Entry) : TeamCheckpointDecision

    /** 执行节点；[checkpoint] 仅作为条件节点跳过记录的候选检查点。 */
    data class Execute(val checkpoint: WorkflowJournal.Entry?) : TeamCheckpointDecision

    /** 上次执行失败、已开始但未结束或结果未确认，拒绝自动重放。 */
    data class RefuseReplay(val entry: WorkflowJournal.Entry) : TeamCheckpointDecision
}

/**
 * 团队工作流按节点（依赖顺序）恢复的策略。
 *
 * 与自动化设备工作流的连续前缀策略不同，团队节点各自绑定完整输入摘要，
 * 单个节点可以独立复用，不会因为一个节点失效而连带丢弃后续命中。
 *
 * 安全边界：
 * - 已开始/结束未写入、结果未知、旧格式且无法证明安全的记录一律拒绝重放；
 * - 键变化不能绕过“已开始未结束/未知结果”的拒绝；
 * - 只有“完成”且键匹配（或旧记录可证明安全）才复用；
 * - 只有明确 `REQUEST_REJECTED`（未执行）的失败记录可以重试。
 */
internal object TeamWorkflowResume {
    fun decide(
        node: DelegationContract.TeamWorkflowNode,
        entry: WorkflowJournal.Entry?,
        expectedKey: String,
        legacyKey: String?,
        legacySafe: Boolean = false,
    ): TeamCheckpointDecision {
        if (entry == null) return TeamCheckpointDecision.Execute(null)
        if (entry.nodeKind == WorkflowJournal.NODE_KIND_DELEGATION) {
            when (entry.status) {
                "done" -> {
                    val legacyMatches = legacySafe && legacyKey != null && entry.key == legacyKey
                    if (entry.key == expectedKey || legacyMatches) {
                        return TeamCheckpointDecision.Reuse(entry)
                    }
                    return TeamCheckpointDecision.Execute(null)
                }
                "failed" -> {
                    // 明确因请求被拒绝而未执行的节点可以重试；键变化也不能绕过未知/失败记录。
                    return if (entry.evidence == TeamReplayEvidence.REQUEST_REJECTED.name) {
                        TeamCheckpointDecision.Execute(entry)
                    } else {
                        TeamCheckpointDecision.RefuseReplay(entry)
                    }
                }
                // started / running / DEVICE_RESULT_UNAVAILABLE 等：结果未知，禁止重放。
                else -> return TeamCheckpointDecision.RefuseReplay(entry)
            }
        }
        if (entry.nodeKind == WorkflowJournal.NODE_KIND_LLM_DETERMINISTIC) {
            val legacyMatches = legacySafe && legacyKey != null && entry.key == legacyKey
            val keyMatches = entry.key == expectedKey || legacyMatches
            if (node.mode == DelegationContract.TeamWorkflowNode.Mode.CONDITIONAL &&
                keyMatches && entry.status == "done" && entry.result == JOURNAL_SKIPPED_RESULT
            ) {
                return TeamCheckpointDecision.Execute(entry)
            }
            return TeamCheckpointDecision.Execute(null)
        }
        if (node.mode == DelegationContract.TeamWorkflowNode.Mode.CONDITIONAL) {
            return TeamCheckpointDecision.Execute(null)
        }
        // 非条件节点遇到陌生记录类型：无法确认是否已执行，拒绝重放且不受键变化影响。
        return TeamCheckpointDecision.RefuseReplay(entry)
    }
}
