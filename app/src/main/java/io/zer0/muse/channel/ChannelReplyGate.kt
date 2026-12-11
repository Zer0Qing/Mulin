package io.zer0.muse.channel

import io.zer0.muse.data.proactive.QuietHoursPolicy
import java.util.Calendar

/**
 * 一条入站消息是否值得让自动回复继续的判定结果。
 *
 * 取值顺序就是判定优先级：策略 → 路由 → 命令 → 人工接管 → 静默 → 群聊触发 → 自动回复。
 * 调用方只负责按结果执行，不要把顺序拆回散落的 if。
 */
internal enum class ChannelReplyDecision {
    /** 可以进入模型生成与自动回复。 */
    REPLY,

    /** 对话目标策略不让这个来源说话。 */
    POLICY_BLOCKED,

    /** 事件来自旧的渠道路由（凭据已更换或配置重建）。 */
    ROUTE_CHANGED,

    /** 远程斜杠指令。命令必须绕过人工接管与静默时段，否则 /resume 永远解不开暂停。 */
    COMMAND,

    /** 渠道工作流指令（/workflow、/task、/cancel-task、/task-file）。 */
    WORKFLOW_COMMAND,

    /** 会话处于人工接管暂停态。 */
    MANUAL_TAKEOVER,

    /** 静默时段内，且本条不是可穿透的直接点名。 */
    QUIET_HOURS,

    /** 群聊触发条件不满足（仅 @ / 关键词）。 */
    GROUP_TRIGGER_MISSED,
}

/**
 * 渠道自动回复的统一闸门（纯函数，零 IO）。
 *
 * 群聊、私聊、工作流指令与完成通知都走同一套优先级，避免出现
 * 「私聊静默了、群聊还在抢答」「/resume 被静默拦住」这类各处判一遍的漂移。
 */
internal object ChannelReplyGate {

    /**
     * 判定一条入站消息的处理方式。
     *
     * @param text 本次实际要处理的文本（合批时是整批拼接后的文本）。
     * @param aiPaused 该会话是否处于人工接管暂停态。
     * @param currentHour 当前本地小时（0-23）。
     */
    // 这是一条优先级阶梯：每条规则命中就立刻返回，顺序本身就是需求。
    // 改写成单一出口的 when 会把"谁先判"埋进嵌套里，而顺序恰恰是这里最容易被改错的地方。
    @Suppress("ReturnCount")
    fun decide(
        config: ChannelConfig,
        inbound: ChannelInbox.Inbound,
        text: String,
        aiPaused: Boolean,
        currentHour: Int,
    ): ChannelReplyDecision {
        if (!ChannelPolicy.allows(config, inbound.from)) return ChannelReplyDecision.POLICY_BLOCKED
        if (!config.matchesInboundRoute(inbound)) return ChannelReplyDecision.ROUTE_CHANGED
        if (config.replyRouteActivatedAt > 0L && (inbound.anchor?.platformTimeMillis ?: 0L) < config.replyRouteActivatedAt) {
            return ChannelReplyDecision.MANUAL_TAKEOVER
        }
        if (inbound.replyPolicyVersion != null && inbound.replyPolicyVersion != config.replyPolicyVersion) {
            return ChannelReplyDecision.MANUAL_TAKEOVER
        }
        if (aiPaused) return ChannelReplyDecision.MANUAL_TAKEOVER
        if (quietHoursBlocked(config, inbound, currentHour)) return ChannelReplyDecision.QUIET_HOURS
        if (!groupTriggerAllows(config, inbound, text)) return ChannelReplyDecision.GROUP_TRIGGER_MISSED
        val workflowCommand = workflowCommandFor(config, inbound)
        if (workflowCommand != null) return ChannelReplyDecision.WORKFLOW_COMMAND
        val command = ChannelSlashCommandParser.parse(text)
        if (command != null && !inbound.isGroup) return ChannelReplyDecision.COMMAND
        return ChannelReplyDecision.REPLY
    }

    /** 后台完成通知的自动投递闸门：只关心人工接管与静默，策略与路由由调用方的 origin.allows 负责。 */
    fun allowsAutomaticDelivery(config: ChannelConfig, aiPaused: Boolean, currentHour: Int): Boolean =
        !aiPaused && !isQuietHours(config, currentHour)

    /** 静默时段是否应拦住这条自动回复（可穿透的直接点名除外）。 */
    fun quietHoursBlocked(
        config: ChannelConfig,
        inbound: ChannelInbox.Inbound,
        currentHour: Int,
    ): Boolean = isQuietHours(config, currentHour) && !(config.quietHoursAllowMention && isBotMentioned(config, inbound))

    /**
     * 当前小时是否处于渠道静默时段。
     *
     * 复用主动消息的窗口语义：静默 [quietHoursStart, quietHoursEnd) 等价于允许
     * [quietHoursEnd, quietHoursStart)。起止相同表示全天静默，与空允许窗口同义。
     */
    fun isQuietHours(config: ChannelConfig, currentHour: Int): Boolean {
        if (!config.quietHoursEnabled) return false
        val start = config.quietHoursStart.coerceIn(0, 23)
        val end = config.quietHoursEnd.coerceIn(0, 23)
        if (start == end) return true
        return !QuietHoursPolicy.isWithinAllowedWindow(
            currentHour = currentHour,
            allowedHourStart = end,
            allowedHourEnd = start,
            allDayAllowed = false,
        )
    }

    /** 本地小时，供调用方把同一个时刻同时用于日志与判定。 */
    fun hourOf(nowMillis: Long): Int {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = nowMillis
        return calendar.get(Calendar.HOUR_OF_DAY)
    }

    /** 与自动回复解析工作流指令的条件保持一致，避免闸门与执行分支认的不是同一条命令。 */
    fun workflowCommandFor(config: ChannelConfig, inbound: ChannelInbox.Inbound): ChannelWorkflowCommand? {
        if (!config.platform.supportsWorkflowCommands() || inbound.mediaKind.isNotBlank() ||
            inbound.mediaPath.isNotBlank() || inbound.batchMemberIds.isNotEmpty()
        ) {
            return null
        }
        return if (inbound.workflowInputTruncated) {
            ChannelWorkflowCommand.InputTooLong
        } else {
            parseChannelWorkflowCommand(inbound.summary)
        }
    }

    private fun groupTriggerAllows(config: ChannelConfig, inbound: ChannelInbox.Inbound, text: String): Boolean =
        ChannelGroupTriggerPolicy.shouldRespond(config, inbound.isGroup, isBotMentioned(config, inbound), text)

    private fun isBotMentioned(config: ChannelConfig, inbound: ChannelInbox.Inbound): Boolean =
        if (config.platform == ChannelPlatform.FEISHU) {
            FeishuBotIdentity.wasMentioned(config, inbound.feishuMentionedOpenIds)
        } else {
            inbound.isMentioned
        }

}
