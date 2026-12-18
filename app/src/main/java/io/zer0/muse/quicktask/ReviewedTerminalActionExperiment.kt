package io.zer0.muse.quicktask

import java.security.MessageDigest

/**
 * H84 实验：把重复命令存成可审阅的动作。
 *
 * 目前仅在隔离本地测试中验证，不默认接入生产界面（[ENABLED] 保持 false）。
 * 规则：只推荐用户确认过的动作；换仓库、工作区、命令版本或启动脚本内容变化必须复核；
 * 个人动作不写进共享仓库。
 */
object ReviewedTerminalActionExperiment {
    /** 实验默认关闭，不随应用上线。 */
    const val ENABLED = false

    enum class ActionScope { PERSONAL, SHARED }

    data class ActionSource(val kind: String, val origin: String)

    data class ReviewedAction(
        val id: String,
        val command: String,
        val repositoryId: String,
        val workspaceId: String,
        val commandVersion: Int,
        val scriptPath: String,
        val scriptDigest: String,
        val source: ActionSource,
        val scope: ActionScope,
        val userConfirmed: Boolean = false,
    )

    data class ReviewRequest(
        val repositoryId: String,
        val workspaceId: String,
        val commandVersion: Int,
        val scriptPath: String,
        val scriptDigest: String,
    )

    sealed interface ReviewDecision {
        data object Current : ReviewDecision
        data class NeedsReview(val reasons: Set<String>) : ReviewDecision
    }

    data class PersonalActionStorage(val action: ReviewedAction)

    fun scriptDigest(content: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(content.toByteArray(Charsets.UTF_8))
            .take(16)
            .joinToString("") { "%02x".format(it) }

    /** 只推荐用户明确确认过的动作。 */
    fun recommend(actions: List<ReviewedAction>): List<ReviewedAction> = actions.filter { it.userConfirmed }

    /** 动作授权只在仓库、工作区、命令版本和启动脚本内容都未变时有效。 */
    fun review(action: ReviewedAction, request: ReviewRequest): ReviewDecision {
        val reasons = LinkedHashSet<String>()
        if (action.repositoryId != request.repositoryId) reasons += "REPOSITORY_CHANGED"
        if (action.workspaceId != request.workspaceId) reasons += "WORKSPACE_CHANGED"
        if (action.commandVersion != request.commandVersion) reasons += "COMMAND_VERSION_CHANGED"
        if (action.scriptPath != request.scriptPath || action.scriptDigest != request.scriptDigest) {
            reasons += "SCRIPT_CHANGED"
        }
        if (!action.userConfirmed) reasons += "NOT_CONFIRMED"
        return if (reasons.isEmpty()) ReviewDecision.Current else ReviewDecision.NeedsReview(reasons)
    }

    /** 个人动作只进本机存储，不进入共享仓库。 */
    fun storageFor(action: ReviewedAction): PersonalActionStorage? =
        if (action.scope == ActionScope.PERSONAL) PersonalActionStorage(action) else null
}
