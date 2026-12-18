package io.zer0.muse.proactive

import io.zer0.muse.data.proactive.ProactivePace
import io.zer0.muse.data.proactive.QuietHoursPolicy
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 助手消息与提醒的四类独立投递通道。
 *
 * 将普通回复、主动闲聊、用户约定提醒与任务完成通知严格拆开，
 * 保证关闭主动闲聊不会连带阻断普通回复、约定提醒或任务完成回执。
 */
enum class DeliveryMessageCategory {
    NORMAL_REPLY,
    PROACTIVE_CHAT,
    SCHEDULED_REMINDER,
    TASK_COMPLETION_NOTICE,
}

/** 聊天入口显隐的生效来源。 */
enum class ChatEntryVisibilitySource {
    ASSISTANT_DISABLED,
    EXPLICIT_ASSISTANT_OVERRIDE,
    DEFAULT_PRIMARY_RULE,
}

/**
 * 聊天入口显隐结论。
 *
 * 入口显隐仅影响展示层，绝不删除既有对话历史，也绝不取消正在运行的后台任务。
 */
data class ChatEntryVisibilityDecision(
    val assistantId: String,
    val chatEntryVisible: Boolean,
    val source: ChatEntryVisibilitySource,
    val preservesHistory: Boolean = true,
    val cancelsRunningTasks: Boolean = false,
    /** 隐藏入口前告知：主动闲聊是否仍会发。 */
    val proactiveChatContinues: Boolean = true,
    /** 隐藏入口前告知：用户约定提醒是否仍会响。 */
    val scheduledRemindersContinue: Boolean = true,
    /** 隐藏入口前告知：任务完成回执是否仍会发。 */
    val taskNoticesContinue: Boolean = true,
)

/**
 * 安静时段配置（分钟精度，左闭右开 `[startMinuteOfDay, endMinuteOfDay)`）。
 *
 * 当 `startMinuteOfDay > endMinuteOfDay` 时表示跨午夜时段（如 22:00-07:00）。
 * 当启用且 `startMinuteOfDay == endMinuteOfDay` 时无有效时段，必须被校验拒绝。
 */
data class QuietHoursSpec(
    val startMinuteOfDay: Int,
    val endMinuteOfDay: Int,
    val enabled: Boolean = true,
) {
    val crossesMidnight: Boolean get() = startMinuteOfDay > endMinuteOfDay

    fun label(): String = "%02d:%02d-%02d:%02d".format(
        startMinuteOfDay / 60,
        startMinuteOfDay % 60,
        endMinuteOfDay / 60,
        endMinuteOfDay % 60,
    )

    companion object {
        const val MINUTES_PER_DAY: Int = 24 * 60

        fun ofHours(startHour: Int, endHour: Int, enabled: Boolean = true): QuietHoursSpec = QuietHoursSpec(
            startMinuteOfDay = startHour * 60,
            endMinuteOfDay = endHour * 60,
            enabled = enabled,
        )

        fun ofTime(
            startHour: Int,
            startMinute: Int,
            endHour: Int,
            endMinute: Int,
            enabled: Boolean = true,
        ): QuietHoursSpec = QuietHoursSpec(
            startMinuteOfDay = startHour * 60 + startMinute,
            endMinuteOfDay = endHour * 60 + endMinute,
            enabled = enabled,
        )
    }
}

/** 安静时段合法性校验结果。 */
sealed interface QuietHoursValidation {
    data class Valid(val spec: QuietHoursSpec) : QuietHoursValidation
    data class EqualStartAndEndRejected(val minuteOfDay: Int, val reason: String) : QuietHoursValidation
    data class OutOfRangeBounds(val startMinuteOfDay: Int, val endMinuteOfDay: Int, val reason: String) : QuietHoursValidation
}

/** 当前生效安静时段的来源。 */
enum class QuietHoursSource(val displayLabel: String) {
    ASSISTANT_OVERRIDE("助手专属"),
    GLOBAL_FALLBACK("全局"),
    NONE("未启用"),
}

/** 安静时段单次求值结果。 */
data class QuietHoursEvaluation(
    val inQuietHours: Boolean,
    val source: QuietHoursSource,
    val effectiveSpec: QuietHoursSpec?,
    val zoneId: ZoneId,
    val localMinuteOfDay: Int,
    val nextAllowedEpochMs: Long,
    val rejectedValidation: QuietHoursValidation? = null,
)

/** 参与本次投递判定的配置作用域。 */
enum class PolicyScope {
    GLOBAL,
    ASSISTANT,
    CONVERSATION,
    QUIET_HOURS,
    SYSTEM_PERMISSION,
    REMINDER_WINDOW,
}

/** 单条解释因子，指明本次放行或抑制具体受哪一项设置影响。 */
data class DeliveryFactor(
    val scope: PolicyScope,
    val code: DeliveryReasonCode,
    val detail: String,
)

/** 结构化的投递或抑制原因码。 */
enum class DeliveryReasonCode {
    ALLOWED_NORMAL_REPLY,
    ALLOWED_PROACTIVE_CHAT,
    ALLOWED_SCHEDULED_REMINDER,
    ALLOWED_TASK_COMPLETION_NOTICE,
    ALLOWED_QUIET_HOURS_URGENT_BYPASS,
    SUPPRESSED_GLOBAL_PROACTIVE_OFF,
    SUPPRESSED_ASSISTANT_PROACTIVE_OFF,
    SUPPRESSED_CONVERSATION_MUTED,
    SUPPRESSED_SCHEDULED_REMINDER_OFF,
    SUPPRESSED_TASK_COMPLETION_NOTICE_OFF,
    SUPPRESSED_QUIET_HOURS,
    SUPPRESSED_INVALID_QUIET_HOURS,
    SUPPRESSED_SYSTEM_NOTIFICATION_PERMISSION,
    SUPPRESSED_ASSISTANT_NOTIFICATION_OFF,
    MISSED_PAST_ALLOWED_WINDOW,
}

/**
 * 面向界面与诊断日志的结构化解释：同时回答「为什么收到」与「为什么被抑制或延后」。
 */
data class DeliveryExplanation(
    val primaryReason: DeliveryReasonCode,
    val summary: String,
    val factors: List<DeliveryFactor>,
    val nextAllowedEpochMs: Long? = null,
    val openSystemSettingsRecommended: Boolean = false,
)

/**
 * 单助手的投递频率、静音、安静时段覆盖与通知通道偏好。
 */
data class AssistantDeliveryPreferences(
    val proactiveFrequency: ProactivePace = ProactivePace.STANDARD,
    val sessionMuted: Boolean = false,
    val quietHoursOverride: QuietHoursSpec? = null,
    val proactiveSystemNotificationEnabled: Boolean = true,
    val reminderSystemNotificationEnabled: Boolean = true,
    val taskNoticeSystemNotificationEnabled: Boolean = true,
)

/**
 * 单助手的投递与入口策略，显式分离四组独立开关：
 * 1. [chatEntryVisibleOverride]：聊天入口显隐（缺省按 [isPrimaryAssistant] 规则决定）；
 * 2. [proactiveChatEnabled] / [proactiveFrequency]：主动闲聊开关与频率；
 * 3. [scheduledReminderEnabled]：用户明确约定的定时提醒开关；
 * 4. [taskCompletionNoticeEnabled]：任务完成通知开关。
 */
data class AssistantProactivePolicy(
    val assistantId: String,
    val isPrimaryAssistant: Boolean = false,
    val isAssistantDisabled: Boolean = false,
    val chatEntryVisibleOverride: Boolean? = null,
    val proactiveChatEnabled: Boolean = true,
    val scheduledReminderEnabled: Boolean = true,
    val taskCompletionNoticeEnabled: Boolean = true,
    val deliveryPreferences: AssistantDeliveryPreferences = AssistantDeliveryPreferences(),
) {
    val proactiveFrequency: ProactivePace get() = deliveryPreferences.proactiveFrequency
    val sessionMuted: Boolean get() = deliveryPreferences.sessionMuted
    val quietHoursOverride: QuietHoursSpec? get() = deliveryPreferences.quietHoursOverride
    val proactiveSystemNotificationEnabled: Boolean get() = deliveryPreferences.proactiveSystemNotificationEnabled
    val reminderSystemNotificationEnabled: Boolean get() = deliveryPreferences.reminderSystemNotificationEnabled
    val taskNoticeSystemNotificationEnabled: Boolean get() = deliveryPreferences.taskNoticeSystemNotificationEnabled
}

/** 全局投递策略与设备级状态。 */
data class GlobalProactivePolicy(
    val proactiveChatEnabled: Boolean = true,
    val globalQuietHours: QuietHoursSpec? = null,
    val systemNotificationsPermitted: Boolean = true,
)

/** 通用投递判定结果，分离「应用内是否可读」与「是否发送系统通知」。 */
data class ProactiveDeliveryDecision(
    val assistantId: String,
    val category: DeliveryMessageCategory,
    val shouldDeliverInApp: Boolean,
    val shouldPostSystemNotification: Boolean,
    val chatEntryVisibility: ChatEntryVisibilityDecision,
    val quietHours: QuietHoursEvaluation,
    val explanation: DeliveryExplanation,
) {
    /** 关闭系统通知权限或单助手通知时，应用内仍可查看已送达内容。 */
    val inAppFallbackReadable: Boolean get() = shouldDeliverInApp
}

/** 定时提醒的投递与错过分类。 */
enum class ReminderDeliveryStatus {
    ON_TIME,
    MISSED_PAST_WINDOW,
    DEFERRED_QUIET_HOURS,
    SUPPRESSED_SYSTEM_PERMISSION,
    DISABLED_BY_POLICY,
}

/** 单条用户约定提醒的求值输入。 */
data class ScheduledReminderRequest(
    val reminderId: String,
    val assistantId: String,
    val scheduledAtEpochMs: Long,
    val allowedLatenessMs: Long = DEFAULT_ALLOWED_LATENESS_MS,
    val bypassQuietHours: Boolean = false,
    val missedCauseHint: String = "设备在预定时间窗口内处于关机、休眠或离线状态",
) {
    companion object {
        const val DEFAULT_ALLOWED_LATENESS_MS: Long = 15L * 60L * 1000L
    }
}

/** 约定提醒的明确判定结论，杜绝将已错过窗口的提醒误标为准时送达。 */
data class ReminderEvaluationResult(
    val reminderId: String,
    val assistantId: String,
    val status: ReminderDeliveryStatus,
    val isOnTime: Boolean,
    val inAppFallbackReadable: Boolean,
    val shouldPostSystemNotification: Boolean,
    val delayMs: Long,
    val nextAllowedEpochMs: Long?,
    val explanation: DeliveryExplanation,
)

/**
 * 安静时段校验与求值器。
 *
 * 与 [QuietHoursPolicy] 保持同一左闭右开边界语义，补齐分钟级精度、等值边界拒绝、
 * 跨午夜换算、时区切换以及单助手覆盖 / 全局回退解析。
 */
object QuietHoursEvaluator {
    fun validate(spec: QuietHoursSpec): QuietHoursValidation {
        if (spec.startMinuteOfDay !in 0 until QuietHoursSpec.MINUTES_PER_DAY ||
            spec.endMinuteOfDay !in 0 until QuietHoursSpec.MINUTES_PER_DAY
        ) {
            return QuietHoursValidation.OutOfRangeBounds(
                startMinuteOfDay = spec.startMinuteOfDay,
                endMinuteOfDay = spec.endMinuteOfDay,
                reason = "安静时段起止分钟必须在 00:00 到 23:59 之间",
            )
        }
        if (spec.enabled && spec.startMinuteOfDay == spec.endMinuteOfDay) {
            return QuietHoursValidation.EqualStartAndEndRejected(
                minuteOfDay = spec.startMinuteOfDay,
                reason = "安静时段开始与结束时间不能相同（${spec.label()}）",
            )
        }
        return QuietHoursValidation.Valid(spec)
    }

    fun evaluate(
        nowEpochMs: Long,
        zoneId: ZoneId,
        assistantOverride: QuietHoursSpec?,
        globalQuietHours: QuietHoursSpec?,
    ): QuietHoursEvaluation {
        val zonedNow = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
        val localMinute = zonedNow.hour * 60 + zonedNow.minute
        val (spec, source) = when {
            assistantOverride != null -> assistantOverride to QuietHoursSource.ASSISTANT_OVERRIDE
            globalQuietHours != null -> globalQuietHours to QuietHoursSource.GLOBAL_FALLBACK
            else -> null to QuietHoursSource.NONE
        }
        if (spec == null || !spec.enabled) {
            return QuietHoursEvaluation(
                inQuietHours = false,
                source = if (spec == null) QuietHoursSource.NONE else source,
                effectiveSpec = spec,
                zoneId = zoneId,
                localMinuteOfDay = localMinute,
                nextAllowedEpochMs = nowEpochMs,
            )
        }

        val validation = validate(spec)
        if (validation !is QuietHoursValidation.Valid) {
            return QuietHoursEvaluation(
                inQuietHours = false,
                source = source,
                effectiveSpec = spec,
                zoneId = zoneId,
                localMinuteOfDay = localMinute,
                nextAllowedEpochMs = nowEpochMs,
                rejectedValidation = validation,
            )
        }

        val inQuiet = isMinuteInQuietSpan(localMinute, spec)
        val nextAllowed = if (!inQuiet) {
            nowEpochMs
        } else {
            computeNextAllowedEpochMs(zonedNow, localMinute, spec, nowEpochMs)
        }

        return QuietHoursEvaluation(
            inQuietHours = inQuiet,
            source = source,
            effectiveSpec = spec,
            zoneId = zoneId,
            localMinuteOfDay = localMinute,
            nextAllowedEpochMs = nextAllowed,
        )
    }

    /** 整点粒度下与 [QuietHoursPolicy] 语义严格一致，同时支持非整点分钟边界。 */
    internal fun isMinuteInQuietSpan(minuteOfDay: Int, spec: QuietHoursSpec): Boolean {
        if (spec.startMinuteOfDay % 60 == 0 && spec.endMinuteOfDay % 60 == 0) {
            val hour = minuteOfDay / 60
            val allowedStartHour = spec.endMinuteOfDay / 60
            val allowedEndHour = spec.startMinuteOfDay / 60
            return !QuietHoursPolicy.isWithinAllowedWindow(
                currentHour = hour,
                allowedHourStart = allowedStartHour,
                allowedHourEnd = allowedEndHour,
                allDayAllowed = false,
            )
        }
        return if (spec.startMinuteOfDay < spec.endMinuteOfDay) {
            minuteOfDay in spec.startMinuteOfDay until spec.endMinuteOfDay
        } else {
            minuteOfDay >= spec.startMinuteOfDay || minuteOfDay < spec.endMinuteOfDay
        }
    }

    private fun computeNextAllowedEpochMs(
        zonedNow: ZonedDateTime,
        localMinute: Int,
        spec: QuietHoursSpec,
        nowEpochMs: Long,
    ): Long {
        val targetDate = if (spec.crossesMidnight && localMinute >= spec.startMinuteOfDay) {
            zonedNow.toLocalDate().plusDays(1)
        } else {
            zonedNow.toLocalDate()
        }
        val targetTime = LocalTime.of(spec.endMinuteOfDay / 60, spec.endMinuteOfDay % 60)
        val candidate = targetDate.atTime(targetTime).atZone(zonedNow.zone).toInstant().toEpochMilli()
        return if (candidate > nowEpochMs) {
            candidate
        } else {
            targetDate.plusDays(1).atTime(targetTime).atZone(zonedNow.zone).toInstant().toEpochMilli()
        }
    }
}

/**
 * 主动聊天、约定提醒与任务通知的单一事实源策略评估器。
 *
 * 纯函数实现，不直接读取数据库或系统时钟，便于设置页摘要展示、调度层决策与单元测试共用同一口径。
 */
object ProactiveDeliveryPolicyEvaluator {
    /** 解析单助手聊天入口显隐状态，与后台任务许可和历史保留彻底解耦。 */
    fun evaluateChatEntryVisibility(policy: AssistantProactivePolicy): ChatEntryVisibilityDecision {
        val continues = !policy.isAssistantDisabled
        val proactiveChatContinues = continues && policy.proactiveChatEnabled
        // 约定提醒与任务回执由各自开关控制，不随入口隐藏/助手停用而断。
        val scheduledRemindersContinue = policy.scheduledReminderEnabled
        val taskNoticesContinue = policy.taskCompletionNoticeEnabled
        return when {
            policy.isAssistantDisabled -> ChatEntryVisibilityDecision(
                assistantId = policy.assistantId,
                chatEntryVisible = false,
                source = ChatEntryVisibilitySource.ASSISTANT_DISABLED,
                preservesHistory = true,
                cancelsRunningTasks = false,
                proactiveChatContinues = proactiveChatContinues,
                scheduledRemindersContinue = scheduledRemindersContinue,
                taskNoticesContinue = taskNoticesContinue,
            )

            policy.chatEntryVisibleOverride != null -> ChatEntryVisibilityDecision(
                assistantId = policy.assistantId,
                chatEntryVisible = policy.chatEntryVisibleOverride,
                source = ChatEntryVisibilitySource.EXPLICIT_ASSISTANT_OVERRIDE,
                preservesHistory = true,
                cancelsRunningTasks = false,
                proactiveChatContinues = proactiveChatContinues,
                scheduledRemindersContinue = scheduledRemindersContinue,
                taskNoticesContinue = taskNoticesContinue,
            )

            else -> ChatEntryVisibilityDecision(
                assistantId = policy.assistantId,
                chatEntryVisible = policy.isPrimaryAssistant,
                source = ChatEntryVisibilitySource.DEFAULT_PRIMARY_RULE,
                preservesHistory = true,
                cancelsRunningTasks = false,
                proactiveChatContinues = proactiveChatContinues,
                scheduledRemindersContinue = scheduledRemindersContinue,
                taskNoticesContinue = taskNoticesContinue,
            )
        }
    }

    /** 评估普通回复、主动聊天、约定提醒或任务完成通知的投递决策与完整解释。 */
    fun evaluateDelivery(
        category: DeliveryMessageCategory,
        assistantPolicy: AssistantProactivePolicy,
        globalPolicy: GlobalProactivePolicy,
        nowEpochMs: Long,
        zoneId: ZoneId,
        bypassQuietHours: Boolean = false,
    ): ProactiveDeliveryDecision {
        val visibility = evaluateChatEntryVisibility(assistantPolicy)
        val quietEval = QuietHoursEvaluator.evaluate(
            nowEpochMs = nowEpochMs,
            zoneId = zoneId,
            assistantOverride = assistantPolicy.quietHoursOverride,
            globalQuietHours = globalPolicy.globalQuietHours,
        )

        return when (category) {
            DeliveryMessageCategory.NORMAL_REPLY -> {
                val factor = DeliveryFactor(
                    scope = PolicyScope.CONVERSATION,
                    code = DeliveryReasonCode.ALLOWED_NORMAL_REPLY,
                    detail = "用户主动对话的正常回复不受主动聊天开关或安静时段限制",
                )
                ProactiveDeliveryDecision(
                    assistantId = assistantPolicy.assistantId,
                    category = DeliveryMessageCategory.NORMAL_REPLY,
                    shouldDeliverInApp = true,
                    shouldPostSystemNotification = false,
                    chatEntryVisibility = visibility,
                    quietHours = quietEval,
                    explanation = DeliveryExplanation(
                        primaryReason = DeliveryReasonCode.ALLOWED_NORMAL_REPLY,
                        summary = factor.detail,
                        factors = listOf(factor),
                    ),
                )
            }

            DeliveryMessageCategory.PROACTIVE_CHAT -> evaluateProactiveChat(
                assistantPolicy = assistantPolicy,
                globalPolicy = globalPolicy,
                visibility = visibility,
                quietEval = quietEval,
            )

            DeliveryMessageCategory.SCHEDULED_REMINDER -> evaluateScheduledReminderCategory(
                assistantPolicy = assistantPolicy,
                globalPolicy = globalPolicy,
                visibility = visibility,
                quietEval = quietEval,
                bypassQuietHours = bypassQuietHours,
            )

            DeliveryMessageCategory.TASK_COMPLETION_NOTICE -> evaluateTaskCompletionNotice(
                assistantPolicy = assistantPolicy,
                globalPolicy = globalPolicy,
                visibility = visibility,
                quietEval = quietEval,
            )
        }
    }

    /**
     * 评估单条用户约定提醒的触发状态。
     *
     * 判定顺序：
     * 1. 若助手级约定提醒已关闭 -> [ReminderDeliveryStatus.DISABLED_BY_POLICY]；
     * 2. 若当前时间已超过 `scheduledAtEpochMs + allowedLatenessMs` -> [ReminderDeliveryStatus.MISSED_PAST_WINDOW]
     *    （绝不误标为准时送达，应用内保留错过回执）；
     * 3. 若处于安静时段且未开启急事放行 -> [ReminderDeliveryStatus.DEFERRED_QUIET_HOURS]；
     * 4. 若系统通知权限关闭或该助手提醒通知关闭 -> [ReminderDeliveryStatus.SUPPRESSED_SYSTEM_PERMISSION]
     *    （应用内回执依然可读）；
     * 5. 其余情况 -> [ReminderDeliveryStatus.ON_TIME]。
     */
    fun evaluateScheduledReminder(
        request: ScheduledReminderRequest,
        assistantPolicy: AssistantProactivePolicy,
        globalPolicy: GlobalProactivePolicy,
        nowEpochMs: Long,
        zoneId: ZoneId,
    ): ReminderEvaluationResult {
        val delayMs = (nowEpochMs - request.scheduledAtEpochMs).coerceAtLeast(0L)
        val deadlineEpochMs = request.scheduledAtEpochMs + request.allowedLatenessMs.coerceAtLeast(0L)
        val quietEval = QuietHoursEvaluator.evaluate(
            nowEpochMs = nowEpochMs,
            zoneId = zoneId,
            assistantOverride = assistantPolicy.quietHoursOverride,
            globalQuietHours = globalPolicy.globalQuietHours,
        )

        return when {
            !assistantPolicy.scheduledReminderEnabled -> reminderResult(
                request, ReminderDeliveryStatus.DISABLED_BY_POLICY, isOnTime = false, inAppReadable = false,
                postOs = false, delayMs = delayMs, nextAllowedEpochMs = null,
                explanation = singleFactorExplanation(
                    PolicyScope.ASSISTANT,
                    DeliveryReasonCode.SUPPRESSED_SCHEDULED_REMINDER_OFF,
                    "该助手的约定提醒开关已关闭（助手 ${assistantPolicy.assistantId}）",
                ),
            )

            nowEpochMs > deadlineEpochMs -> {
                val missedMinutes = (delayMs / 60_000L).coerceAtLeast(1L)
                val detail = "已错过约定时间约 $missedMinutes 分钟（${request.missedCauseHint}），在应用内标为错过而非准时提醒"
                reminderResult(
                    request, ReminderDeliveryStatus.MISSED_PAST_WINDOW, isOnTime = false, inAppReadable = true,
                    postOs = false, delayMs = delayMs, nextAllowedEpochMs = null,
                    explanation = singleFactorExplanation(
                        PolicyScope.REMINDER_WINDOW, DeliveryReasonCode.MISSED_PAST_ALLOWED_WINDOW, detail,
                    ),
                )
            }

            quietEval.inQuietHours && !request.bypassQuietHours -> {
                val detail = "处于${quietEval.source.displayLabel}安静时段" +
                    "（${quietEval.effectiveSpec?.label() ?: ""}，时区 ${zoneId.id}），已延后至允许时段起点"
                reminderResult(
                    request, ReminderDeliveryStatus.DEFERRED_QUIET_HOURS, isOnTime = false, inAppReadable = false,
                    postOs = false, delayMs = delayMs, nextAllowedEpochMs = quietEval.nextAllowedEpochMs,
                    explanation = singleFactorExplanation(
                        PolicyScope.QUIET_HOURS, DeliveryReasonCode.SUPPRESSED_QUIET_HOURS, detail,
                        nextAllowedEpochMs = quietEval.nextAllowedEpochMs,
                    ),
                )
            }

            !globalPolicy.systemNotificationsPermitted || !assistantPolicy.reminderSystemNotificationEnabled -> {
                val isOsDenied = !globalPolicy.systemNotificationsPermitted
                val code = if (isOsDenied) {
                    DeliveryReasonCode.SUPPRESSED_SYSTEM_NOTIFICATION_PERMISSION
                } else {
                    DeliveryReasonCode.SUPPRESSED_ASSISTANT_NOTIFICATION_OFF
                }
                val scope = if (isOsDenied) PolicyScope.SYSTEM_PERMISSION else PolicyScope.ASSISTANT
                val detail = if (isOsDenied) {
                    "系统通知权限已关闭，提醒已送达应用内对话并可直接查看"
                } else {
                    "该助手的提醒系统通知已关闭，提醒已送达应用内对话并可直接查看"
                }
                reminderResult(
                    request, ReminderDeliveryStatus.SUPPRESSED_SYSTEM_PERMISSION, isOnTime = true, inAppReadable = true,
                    postOs = false, delayMs = delayMs, nextAllowedEpochMs = null,
                    explanation = singleFactorExplanation(scope, code, detail, openSystemSettings = isOsDenied),
                )
            }

            else -> {
                val urgent = quietEval.inQuietHours && request.bypassQuietHours
                val code = if (urgent) {
                    DeliveryReasonCode.ALLOWED_QUIET_HOURS_URGENT_BYPASS
                } else {
                    DeliveryReasonCode.ALLOWED_SCHEDULED_REMINDER
                }
                val detail = if (urgent) {
                    "用户约定急事提醒在安静时段按约定准时送达"
                } else {
                    "用户约定提醒在允许时间窗口内准时送达"
                }
                reminderResult(
                    request, ReminderDeliveryStatus.ON_TIME, isOnTime = true, inAppReadable = true,
                    postOs = true, delayMs = delayMs, nextAllowedEpochMs = null,
                    explanation = singleFactorExplanation(PolicyScope.ASSISTANT, code, detail),
                )
            }
        }
    }

    private fun reminderResult(
        request: ScheduledReminderRequest,
        status: ReminderDeliveryStatus,
        isOnTime: Boolean,
        inAppReadable: Boolean,
        postOs: Boolean,
        delayMs: Long,
        nextAllowedEpochMs: Long?,
        explanation: DeliveryExplanation,
    ): ReminderEvaluationResult = ReminderEvaluationResult(
        reminderId = request.reminderId,
        assistantId = request.assistantId,
        status = status,
        isOnTime = isOnTime,
        inAppFallbackReadable = inAppReadable,
        shouldPostSystemNotification = postOs,
        delayMs = delayMs,
        nextAllowedEpochMs = nextAllowedEpochMs,
        explanation = explanation,
    )

    private fun singleFactorExplanation(
        scope: PolicyScope,
        code: DeliveryReasonCode,
        detail: String,
        nextAllowedEpochMs: Long? = null,
        openSystemSettings: Boolean = false,
    ): DeliveryExplanation = DeliveryExplanation(
        primaryReason = code,
        summary = detail,
        factors = listOf(DeliveryFactor(scope = scope, code = code, detail = detail)),
        nextAllowedEpochMs = nextAllowedEpochMs,
        openSystemSettingsRecommended = openSystemSettings,
    )

    private fun evaluateProactiveChat(
        assistantPolicy: AssistantProactivePolicy,
        globalPolicy: GlobalProactivePolicy,
        visibility: ChatEntryVisibilityDecision,
        quietEval: QuietHoursEvaluation,
    ): ProactiveDeliveryDecision {
        val blockingFactors = mutableListOf<DeliveryFactor>()
        if (!globalPolicy.proactiveChatEnabled) {
            blockingFactors.add(DeliveryFactor(PolicyScope.GLOBAL, DeliveryReasonCode.SUPPRESSED_GLOBAL_PROACTIVE_OFF, "全局主动聊天总开关已关闭"))
        }
        if (!assistantPolicy.proactiveChatEnabled) {
            blockingFactors.add(
                DeliveryFactor(
                    PolicyScope.ASSISTANT,
                    DeliveryReasonCode.SUPPRESSED_ASSISTANT_PROACTIVE_OFF,
                    "助手 ${assistantPolicy.assistantId} 已暂停主动闲聊（普通回复、约定提醒与任务通知不受影响）",
                ),
            )
        }
        if (assistantPolicy.sessionMuted) {
            blockingFactors.add(DeliveryFactor(PolicyScope.CONVERSATION, DeliveryReasonCode.SUPPRESSED_CONVERSATION_MUTED, "当前会话已静音主动消息"))
        }
        if (quietEval.rejectedValidation != null) {
            blockingFactors.add(
                DeliveryFactor(
                    PolicyScope.QUIET_HOURS,
                    DeliveryReasonCode.SUPPRESSED_INVALID_QUIET_HOURS,
                    "安静时段配置无效，需修正后再触发主动消息",
                ),
            )
        } else if (quietEval.inQuietHours) {
            val detail = "处于${quietEval.source.displayLabel}安静时段" +
                "（${quietEval.effectiveSpec?.label() ?: ""}，时区 ${quietEval.zoneId.id}）"
            blockingFactors.add(DeliveryFactor(PolicyScope.QUIET_HOURS, DeliveryReasonCode.SUPPRESSED_QUIET_HOURS, detail))
        }

        if (blockingFactors.isNotEmpty()) {
            val primary = blockingFactors.first()
            val nextAt = if (primary.code == DeliveryReasonCode.SUPPRESSED_QUIET_HOURS) quietEval.nextAllowedEpochMs else null
            return ProactiveDeliveryDecision(
                assistantId = assistantPolicy.assistantId,
                category = DeliveryMessageCategory.PROACTIVE_CHAT,
                shouldDeliverInApp = false,
                shouldPostSystemNotification = false,
                chatEntryVisibility = visibility,
                quietHours = quietEval,
                explanation = DeliveryExplanation(
                    primaryReason = primary.code,
                    summary = blockingFactors.joinToString("；") { it.detail },
                    factors = blockingFactors,
                    nextAllowedEpochMs = nextAt,
                ),
            )
        }

        val notificationFactors = mutableListOf<DeliveryFactor>()
        val allowOsNotification = globalPolicy.systemNotificationsPermitted && assistantPolicy.proactiveSystemNotificationEnabled
        if (!globalPolicy.systemNotificationsPermitted) {
            notificationFactors.add(
                DeliveryFactor(
                    PolicyScope.SYSTEM_PERMISSION,
                    DeliveryReasonCode.SUPPRESSED_SYSTEM_NOTIFICATION_PERMISSION,
                    "系统通知权限已关闭，主动消息仅在应用内可见",
                ),
            )
        } else if (!assistantPolicy.proactiveSystemNotificationEnabled) {
            notificationFactors.add(
                DeliveryFactor(
                    PolicyScope.ASSISTANT,
                    DeliveryReasonCode.SUPPRESSED_ASSISTANT_NOTIFICATION_OFF,
                    "该助手的主动系统通知已关闭，消息仅在应用内可见",
                ),
            )
        }

        val allowFactor = DeliveryFactor(
            PolicyScope.ASSISTANT,
            DeliveryReasonCode.ALLOWED_PROACTIVE_CHAT,
            "按助手频率（${assistantPolicy.proactiveFrequency.name}，" +
                "间隔 ${assistantPolicy.proactiveFrequency.intervalMinutes} 分钟）允许主动联系",
        )
        val allFactors = listOf(allowFactor) + notificationFactors
        val primaryReason = if (allowOsNotification) DeliveryReasonCode.ALLOWED_PROACTIVE_CHAT else notificationFactors.first().code
        val summary = if (allowOsNotification) {
            allowFactor.detail
        } else {
            "${allowFactor.detail}；${notificationFactors.joinToString("；") { it.detail }}"
        }
        return ProactiveDeliveryDecision(
            assistantId = assistantPolicy.assistantId,
            category = DeliveryMessageCategory.PROACTIVE_CHAT,
            shouldDeliverInApp = true,
            shouldPostSystemNotification = allowOsNotification,
            chatEntryVisibility = visibility,
            quietHours = quietEval,
            explanation = DeliveryExplanation(
                primaryReason = primaryReason,
                summary = summary,
                factors = allFactors,
                openSystemSettingsRecommended = !globalPolicy.systemNotificationsPermitted,
            ),
        )
    }

    private fun evaluateScheduledReminderCategory(
        assistantPolicy: AssistantProactivePolicy,
        globalPolicy: GlobalProactivePolicy,
        visibility: ChatEntryVisibilityDecision,
        quietEval: QuietHoursEvaluation,
        bypassQuietHours: Boolean,
    ): ProactiveDeliveryDecision {
        if (!assistantPolicy.scheduledReminderEnabled) {
            val factor = DeliveryFactor(
                scope = PolicyScope.ASSISTANT,
                code = DeliveryReasonCode.SUPPRESSED_SCHEDULED_REMINDER_OFF,
                detail = "助手 ${assistantPolicy.assistantId} 已关闭约定提醒",
            )
            return ProactiveDeliveryDecision(
                assistantId = assistantPolicy.assistantId,
                category = DeliveryMessageCategory.SCHEDULED_REMINDER,
                shouldDeliverInApp = false,
                shouldPostSystemNotification = false,
                chatEntryVisibility = visibility,
                quietHours = quietEval,
                explanation = DeliveryExplanation(
                    primaryReason = factor.code,
                    summary = factor.detail,
                    factors = listOf(factor),
                ),
            )
        }

        if (quietEval.inQuietHours && !bypassQuietHours) {
            val sourceLabel = quietEval.source.displayLabel
            val windowLabel = quietEval.effectiveSpec?.label() ?: ""
            val factor = DeliveryFactor(
                scope = PolicyScope.QUIET_HOURS,
                code = DeliveryReasonCode.SUPPRESSED_QUIET_HOURS,
                detail = "约定提醒落入${sourceLabel}安静时段（$windowLabel），已延后到允许时段",
            )
            return ProactiveDeliveryDecision(
                assistantId = assistantPolicy.assistantId,
                category = DeliveryMessageCategory.SCHEDULED_REMINDER,
                shouldDeliverInApp = false,
                shouldPostSystemNotification = false,
                chatEntryVisibility = visibility,
                quietHours = quietEval,
                explanation = DeliveryExplanation(
                    primaryReason = factor.code,
                    summary = factor.detail,
                    factors = listOf(factor),
                    nextAllowedEpochMs = quietEval.nextAllowedEpochMs,
                ),
            )
        }

        val allowOsNotification = globalPolicy.systemNotificationsPermitted &&
            assistantPolicy.reminderSystemNotificationEnabled
        val factors = mutableListOf(
            DeliveryFactor(
                scope = PolicyScope.ASSISTANT,
                code = if (quietEval.inQuietHours && bypassQuietHours) {
                    DeliveryReasonCode.ALLOWED_QUIET_HOURS_URGENT_BYPASS
                } else {
                    DeliveryReasonCode.ALLOWED_SCHEDULED_REMINDER
                },
                detail = "用户明确约定的提醒独立于主动闲聊开关生效",
            ),
        )
        if (!globalPolicy.systemNotificationsPermitted) {
            factors.add(
                DeliveryFactor(
                    scope = PolicyScope.SYSTEM_PERMISSION,
                    code = DeliveryReasonCode.SUPPRESSED_SYSTEM_NOTIFICATION_PERMISSION,
                    detail = "系统通知权限已关闭，提醒保留在应用内可读",
                ),
            )
        } else if (!assistantPolicy.reminderSystemNotificationEnabled) {
            factors.add(
                DeliveryFactor(
                    scope = PolicyScope.ASSISTANT,
                    code = DeliveryReasonCode.SUPPRESSED_ASSISTANT_NOTIFICATION_OFF,
                    detail = "该助手的提醒系统通知已关闭，提醒保留在应用内可读",
                ),
            )
        }

        val primary = if (allowOsNotification) factors.first().code else factors.last().code
        return ProactiveDeliveryDecision(
            assistantId = assistantPolicy.assistantId,
            category = DeliveryMessageCategory.SCHEDULED_REMINDER,
            shouldDeliverInApp = true,
            shouldPostSystemNotification = allowOsNotification,
            chatEntryVisibility = visibility,
            quietHours = quietEval,
            explanation = DeliveryExplanation(
                primaryReason = primary,
                summary = factors.joinToString("；") { it.detail },
                factors = factors,
                openSystemSettingsRecommended = !globalPolicy.systemNotificationsPermitted,
            ),
        )
    }

    private fun evaluateTaskCompletionNotice(
        assistantPolicy: AssistantProactivePolicy,
        globalPolicy: GlobalProactivePolicy,
        visibility: ChatEntryVisibilityDecision,
        quietEval: QuietHoursEvaluation,
    ): ProactiveDeliveryDecision {
        // 任务结果在应用内原对话始终可见；taskCompletionNoticeEnabled 仅控制是否弹出完成通知。
        if (!assistantPolicy.taskCompletionNoticeEnabled) {
            val factor = DeliveryFactor(
                scope = PolicyScope.ASSISTANT,
                code = DeliveryReasonCode.SUPPRESSED_TASK_COMPLETION_NOTICE_OFF,
                detail = "该助手已关闭任务完成通知，结果仍保留在原对话中可直接打开",
            )
            return ProactiveDeliveryDecision(
                assistantId = assistantPolicy.assistantId,
                category = DeliveryMessageCategory.TASK_COMPLETION_NOTICE,
                shouldDeliverInApp = true,
                shouldPostSystemNotification = false,
                chatEntryVisibility = visibility,
                quietHours = quietEval,
                explanation = DeliveryExplanation(
                    primaryReason = factor.code,
                    summary = factor.detail,
                    factors = listOf(factor),
                ),
            )
        }

        val allowOsNotification = globalPolicy.systemNotificationsPermitted &&
            assistantPolicy.taskNoticeSystemNotificationEnabled
        val factors = mutableListOf(
            DeliveryFactor(
                scope = PolicyScope.ASSISTANT,
                code = DeliveryReasonCode.ALLOWED_TASK_COMPLETION_NOTICE,
                detail = "任务完成通知独立于主动闲聊与入口显隐设置",
            ),
        )
        if (quietEval.inQuietHours) {
            factors.add(
                DeliveryFactor(
                    scope = PolicyScope.QUIET_HOURS,
                    code = DeliveryReasonCode.SUPPRESSED_QUIET_HOURS,
                    detail = "处于${quietEval.source.displayLabel}安静时段，非紧急工作回执夜间只留记录",
                ),
            )
        }
        if (!globalPolicy.systemNotificationsPermitted) {
            factors.add(
                DeliveryFactor(
                    scope = PolicyScope.SYSTEM_PERMISSION,
                    code = DeliveryReasonCode.SUPPRESSED_SYSTEM_NOTIFICATION_PERMISSION,
                    detail = "系统通知权限已关闭，请回原对话查看任务结果",
                ),
            )
        } else if (!assistantPolicy.taskNoticeSystemNotificationEnabled) {
            factors.add(
                DeliveryFactor(
                    scope = PolicyScope.ASSISTANT,
                    code = DeliveryReasonCode.SUPPRESSED_ASSISTANT_NOTIFICATION_OFF,
                    detail = "该助手的任务系统通知已关闭，结果已保留在原对话中",
                ),
            )
        }

        val postOs = allowOsNotification && !quietEval.inQuietHours
        val primary = when {
            quietEval.inQuietHours -> DeliveryReasonCode.SUPPRESSED_QUIET_HOURS
            allowOsNotification -> DeliveryReasonCode.ALLOWED_TASK_COMPLETION_NOTICE
            else -> factors.last().code
        }
        return ProactiveDeliveryDecision(
            assistantId = assistantPolicy.assistantId,
            category = DeliveryMessageCategory.TASK_COMPLETION_NOTICE,
            shouldDeliverInApp = true,
            shouldPostSystemNotification = postOs,
            chatEntryVisibility = visibility,
            quietHours = quietEval,
            explanation = DeliveryExplanation(
                primaryReason = primary,
                summary = factors.joinToString("；") { it.detail },
                factors = factors,
                openSystemSettingsRecommended = !globalPolicy.systemNotificationsPermitted,
            ),
        )
    }
}

/** 逐助手设置隔离存储与过期写入守卫，避免慢响应切换助手时旧响应污染新助手配置。 */
class AssistantPolicyIsolationStore(
    initialPolicies: List<AssistantProactivePolicy> = emptyList(),
) {
    private val lock = Any()
    private val policiesByAssistant = LinkedHashMap<String, AssistantProactivePolicy>()
    private val writeEpochByAssistant = LinkedHashMap<String, Long>()

    init {
        for (policy in initialPolicies) {
            policiesByAssistant[policy.assistantId] = policy
            writeEpochByAssistant[policy.assistantId] = 1L
        }
    }

    fun get(assistantId: String): AssistantProactivePolicy? = synchronized(lock) {
        policiesByAssistant[assistantId]
    }

    fun currentEpoch(assistantId: String): Long = synchronized(lock) {
        writeEpochByAssistant[assistantId] ?: 0L
    }

    /**
     * 写入指定助手的策略；若携带的 [expectedEpoch] 落后于当前版本，拒绝写入以防旧响应覆盖新值。
     */
    fun save(
        policy: AssistantProactivePolicy,
        expectedEpoch: Long? = null,
    ): Boolean = synchronized(lock) {
        val current = writeEpochByAssistant[policy.assistantId] ?: 0L
        if (expectedEpoch != null && expectedEpoch < current) {
            return@synchronized false
        }
        policiesByAssistant[policy.assistantId] = policy
        writeEpochByAssistant[policy.assistantId] = current + 1L
        true
    }

    /** 一键将单助手安静时段恢复为沿用全局配置，不影响其他助手。 */
    fun followGlobalQuietHours(assistantId: String): AssistantProactivePolicy? = synchronized(lock) {
        val existing = policiesByAssistant[assistantId] ?: return@synchronized null
        val updated = existing.copy(
            deliveryPreferences = existing.deliveryPreferences.copy(quietHoursOverride = null),
        )
        policiesByAssistant[assistantId] = updated
        writeEpochByAssistant[assistantId] = (writeEpochByAssistant[assistantId] ?: 0L) + 1L
        updated
    }

    fun snapshot(): Map<String, AssistantProactivePolicy> = synchronized(lock) {
        LinkedHashMap(policiesByAssistant)
    }
}

/** 单条未读项记录，按 `(assistantId, sessionId, itemId)` 去重并隔离。 */
data class AssistantUnreadEntry(
    val assistantId: String,
    val sessionId: String,
    val itemId: String,
    val category: DeliveryMessageCategory,
)

/**
 * 逐助手未读计数隔离器。
 *
 * 将助手 A 标为已读只清理助手 A（或指定会话）的未读集，绝不清空助手 B；
 * 支持快照导出与恢复，确保进程重启与页面回退后各助手未读数保持一致。
 */
class AssistantUnreadCounterStore {
    private val lock = Any()
    private val unreadByAssistant = LinkedHashMap<String, LinkedHashSet<AssistantUnreadEntry>>()

    /** 登记一条未读消息；同一 `(assistantId, sessionId, itemId)` 重复到达返回 false 且不重复累加。 */
    fun recordUnread(
        assistantId: String,
        sessionId: String,
        itemId: String,
        category: DeliveryMessageCategory,
    ): Boolean = synchronized(lock) {
        val bucket = unreadByAssistant.getOrPut(assistantId) { LinkedHashSet() }
        bucket.add(
            AssistantUnreadEntry(
                assistantId = assistantId,
                sessionId = sessionId,
                itemId = itemId,
                category = category,
            ),
        )
    }

    fun unreadCount(assistantId: String): Int = synchronized(lock) {
        unreadByAssistant[assistantId]?.size ?: 0
    }

    fun unreadCountForSession(assistantId: String, sessionId: String): Int = synchronized(lock) {
        unreadByAssistant[assistantId]?.count { it.sessionId == sessionId } ?: 0
    }

    fun totalUnreadCount(): Int = synchronized(lock) {
        unreadByAssistant.values.sumOf { it.size }
    }

    /** 仅将指定助手标为已读，返回清除条数；其他助手未读数保持不变。 */
    fun markAssistantRead(assistantId: String): Int = synchronized(lock) {
        val removed = unreadByAssistant.remove(assistantId)
        removed?.size ?: 0
    }

    /** 仅将指定助手下的指定会话标为已读，不影响该助手的其他会话或其他助手。 */
    fun markSessionRead(assistantId: String, sessionId: String): Int = synchronized(lock) {
        val bucket = unreadByAssistant[assistantId] ?: return@synchronized 0
        val before = bucket.size
        bucket.removeAll { it.sessionId == sessionId }
        if (bucket.isEmpty()) {
            unreadByAssistant.remove(assistantId)
        }
        before - bucket.size
    }

    fun exportSnapshot(): Map<String, Set<AssistantUnreadEntry>> = synchronized(lock) {
        unreadByAssistant.mapValues { (_, entries) -> entries.toSet() }
    }

    fun restoreSnapshot(snapshot: Map<String, Set<AssistantUnreadEntry>>) {
        synchronized(lock) {
            unreadByAssistant.clear()
            for ((assistantId, entries) in snapshot) {
                val filtered = entries.filter { it.assistantId == assistantId }
                if (filtered.isNotEmpty()) {
                    unreadByAssistant[assistantId] = LinkedHashSet(filtered)
                }
            }
        }
    }
}
