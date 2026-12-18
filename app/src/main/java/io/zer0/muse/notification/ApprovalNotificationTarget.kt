package io.zer0.muse.notification

import android.net.Uri
import io.zer0.muse.data.agentbot.ApprovalRequestEntity
import java.security.MessageDigest

/**
 * 一次审批通知的完整身份。
 *
 * 只带会话和审批 id 无法区分共享会话中的不同任务，也会在切换助手后把旧审批打开到新作用域。
 * 所有字段一起生成稳定标签和受控深链，展示层仍需按权威记录复核状态。
 */
data class ApprovalNotificationIdentity(
    val assistantId: String,
    val sessionId: String,
    val approvalId: String,
    val taskId: String = "",
    val actionId: String = "",
) {
    init {
        require(isValidAssistantId(assistantId)) { "Invalid approval assistant id" }
        require(isValidSessionId(sessionId)) { "Invalid approval session id" }
        require(isValidRequiredId(approvalId, MAX_APPROVAL_ID_LENGTH)) { "Invalid approval id" }
        require(taskId.isEmpty() || isValidRequiredId(taskId, MAX_TASK_ID_LENGTH)) { "Invalid approval task id" }
        require(actionId.isEmpty() || isValidRequiredId(actionId, MAX_ACTION_ID_LENGTH)) { "Invalid approval action id" }
    }

    val requestKey: String = "tool-approval:${stableDigest()}"

    val legacyRequestKey: String get() = "tool-approval:$sessionId:$approvalId"

    fun toDeepLink(): Uri {
        val builder = Uri.parse("muse://session/${Uri.encode(sessionId)}").buildUpon()
            .appendQueryParameter(PARAM_APPROVAL_ID, approvalId)
            .appendQueryParameter(PARAM_ASSISTANT_ID, assistantId)
        if (taskId.isNotEmpty()) builder.appendQueryParameter(PARAM_TASK_ID, taskId)
        if (actionId.isNotEmpty()) builder.appendQueryParameter(PARAM_ACTION_ID, actionId)
        return builder.build()
    }

    private fun stableDigest(): String {
        val encoded = buildString {
            appendField("assistant", assistantId)
            appendField("session", sessionId)
            appendField("task", taskId)
            appendField("approval", approvalId)
            appendField("action", actionId)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            digest.forEach { byte ->
                val value = byte.toInt() and 0xff
                append(HEX[value ushr 4])
                append(HEX[value and 0x0f])
            }
        }
    }

    companion object {
        const val PARAM_APPROVAL_ID: String = "approvalCallId"
        const val PARAM_ASSISTANT_ID: String = "approvalAssistantId"
        const val PARAM_TASK_ID: String = "approvalTaskId"
        const val PARAM_ACTION_ID: String = "approvalActionId"

        private const val SCHEME = "muse"
        private const val SESSION_HOST = "session"
        private const val MAX_ASSISTANT_ID_LENGTH = 128
        private const val MAX_TASK_ID_LENGTH = 128
        private const val MAX_APPROVAL_ID_LENGTH = 512
        private const val MAX_ACTION_ID_LENGTH = 512
        private const val MAX_SESSION_ID_LENGTH = 64
        private val SESSION_ID = Regex("^[a-zA-Z0-9_-]{1,$MAX_SESSION_ID_LENGTH}$")
        private val QUERY_PARAMETERS = setOf(PARAM_APPROVAL_ID, PARAM_ASSISTANT_ID, PARAM_TASK_ID, PARAM_ACTION_ID)
        private const val HEX = "0123456789abcdef"

        fun fromApproval(approval: ApprovalRequestEntity): ApprovalNotificationIdentity? {
            if (!isValidAssistantId(approval.botId) ||
                !isValidSessionId(approval.originSessionId) ||
                !isValidRequiredId(approval.approvalId, MAX_APPROVAL_ID_LENGTH) ||
                (approval.taskId.isNotEmpty() && !isValidRequiredId(approval.taskId, MAX_TASK_ID_LENGTH)) ||
                (approval.toolCallId.isNotEmpty() && !isValidRequiredId(approval.toolCallId, MAX_ACTION_ID_LENGTH))
            ) {
                return null
            }
            return ApprovalNotificationIdentity(
                assistantId = approval.botId,
                sessionId = approval.originSessionId,
                approvalId = approval.approvalId,
                taskId = approval.taskId,
                actionId = approval.toolCallId,
            )
        }

        /**
         * 只接受当前版本生成的完整目标；旧通知继续由现有解析链路处理。
         */
        fun parse(uri: Uri): ApprovalNotificationIdentity? {
            if (uri.scheme != SCHEME || uri.host != SESSION_HOST || uri.port != -1 ||
                !uri.userInfo.isNullOrEmpty() || uri.fragment != null
            ) {
                return null
            }
            val sessionId = uri.pathSegments.singleOrNull() ?: return null
            if (!isValidSessionId(sessionId)) return null
            if (uri.queryParameterNames.any { it !in QUERY_PARAMETERS }) return null
            if (QUERY_PARAMETERS.any { uri.getQueryParameters(it).size > 1 }) return null
            if (uri.queryParameterNames.contains(PARAM_TASK_ID) &&
                uri.getQueryParameter(PARAM_TASK_ID).isNullOrEmpty()
            ) {
                return null
            }
            if (uri.queryParameterNames.contains(PARAM_ACTION_ID) &&
                uri.getQueryParameter(PARAM_ACTION_ID).isNullOrEmpty()
            ) {
                return null
            }
            val assistantId = uri.getQueryParameter(PARAM_ASSISTANT_ID) ?: return null
            val approvalId = uri.getQueryParameter(PARAM_APPROVAL_ID) ?: return null
            val taskId = uri.getQueryParameter(PARAM_TASK_ID).orEmpty()
            val actionId = uri.getQueryParameter(PARAM_ACTION_ID).orEmpty()
            if (!isValidAssistantId(assistantId) ||
                !isValidRequiredId(approvalId, MAX_APPROVAL_ID_LENGTH) ||
                (taskId.isNotEmpty() && !isValidRequiredId(taskId, MAX_TASK_ID_LENGTH)) ||
                (actionId.isNotEmpty() && !isValidRequiredId(actionId, MAX_ACTION_ID_LENGTH))
            ) {
                return null
            }
            return ApprovalNotificationIdentity(
                assistantId = assistantId,
                sessionId = sessionId,
                approvalId = approvalId,
                taskId = taskId,
                actionId = actionId,
            )
        }

        fun isExtendedApprovalLink(uri: Uri): Boolean =
            uri.scheme == SCHEME && uri.host == SESSION_HOST &&
                (uri.queryParameterNames.contains(PARAM_ASSISTANT_ID) ||
                    uri.queryParameterNames.contains(PARAM_TASK_ID) ||
                    uri.queryParameterNames.contains(PARAM_ACTION_ID))

        private fun isValidAssistantId(value: String): Boolean =
            isValidRequiredId(value, MAX_ASSISTANT_ID_LENGTH)

        private fun isValidSessionId(value: String): Boolean = SESSION_ID.matches(value)

        private fun isValidRequiredId(value: String, maxLength: Int): Boolean =
            value.isNotEmpty() && value.length <= maxLength && value.none(Char::isISOControl)
    }
}

data class ApprovalNotificationTarget(
    val identity: ApprovalNotificationIdentity,
) : MuseNotificationTarget {
    override val deepLink: Uri get() = identity.toDeepLink()
    override val requestKey: String get() = identity.requestKey
}

private fun StringBuilder.appendField(label: String, value: String) {
    append(label)
    append(':')
    append(value.length)
    append(':')
    append(value)
    append('|')
}
