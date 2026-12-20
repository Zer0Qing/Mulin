package io.zer0.muse.tools

import io.zer0.common.VerificationPrivacy
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.ToolAlertPriority

/**
 * notify 工具。
 *
 * Lets the AI proactively send notifications to the user.
 * Only used when the user explicitly asks for reminders/notifications,
 * or when a scheduled task discovers something requiring attention.
 */
object NotifyTool {

    internal const val UNAVAILABLE = "[失败] [notify_unavailable] 不能发布系统通知，请在原任务查看待处理事项。"

    fun needsTaskFollowUp(result: String): Boolean = result == UNAVAILABLE

    internal fun protectedContent(title: String, body: String): Boolean =
        VerificationPrivacy.refuseTool(title) || VerificationPrivacy.refuseTool(body) ||
            VerificationPrivacy.sensitive("$title: $body") || VerificationPrivacy.sensitive("$body: $title")

    internal fun preflight(priority: String?, check: ((ToolAlertPriority) -> Boolean)?): ToolChannelPreflight.Result.Blocked? {
        val level = ToolAlertPriority.entries.firstOrNull { it.name.equals(priority?.trim() ?: "normal", ignoreCase = true) }
            ?: return ToolChannelPreflight.Result.Blocked(emptySet(), "Error: priority must be urgent, normal or low.")
        if (check == null) return null
        if (available(level, check) == true) return null
        return ToolChannelPreflight.Result.Blocked(setOf(ToolRequirements.Channel.NOTIFICATION_POST), UNAVAILABLE)
    }

    internal fun available(level: ToolAlertPriority, check: ((ToolAlertPriority) -> Boolean)?): Boolean? =
        io.zer0.common.resultOf { check?.invoke(level) }
            .onError { _, _ -> io.zer0.common.Logger.w("NotifyTool", "无法确认通知发布渠道") }
            .getOrNull()

    fun toolDef() = ToolRegistry.ToolDef(
        name = "notify",
        description = "立即向用户发送一条系统通知（由系统决定展示方式；定时/延后提醒请用 schedule_reminder）。" +
            "适用场景：用户要求立刻发一条通知，或后台巡检/异步任务发现需要用户立即注意的问题。" +
            "一切正常、没有异常时不要调用。",
        parameters = mapOf(
            "title" to "Required. Notification title (brief).",
            "body" to "Required. Notification content.",
            "priority" to "Optional. Priority: urgent/normal/low. Default: normal.",
        ),
        required = setOf("title", "body"),
        category = "built-in",
        riskLevel = ToolRiskLevel.NORMAL,
    )

    fun execute(args: Map<String, String>, notificationManager: MuseNotificationManager): String {
        val title = args["title"]?.trim()
            ?: return "Error: title parameter is required."
        val body = args["body"]?.trim()
            ?: return "Error: body parameter is required."
        if (title.isEmpty() || body.isEmpty()) {
            return "Error: title and body cannot be empty."
        }
        if (protectedContent(title, body)) return "Error: ${VerificationPrivacy.USER_ONLY}"
        val priority = args["priority"]?.trim()?.lowercase() ?: "normal"
        val level = ToolAlertPriority.entries.firstOrNull { it.name.equals(priority, ignoreCase = true) }
            ?: return "Error: priority must be urgent, normal or low."
        return io.zer0.common.resultOf {
            if (notificationManager.postToolAlert(title, body, level)) {
                "Notification submitted to the system (priority: $priority). Delivery and read status unknown."
            } else {
                UNAVAILABLE
            }
        }.onError { _, _ -> io.zer0.common.Logger.w("NotifyTool", "系统通知提交失败") }.getOrNull() ?: UNAVAILABLE
    }
}
