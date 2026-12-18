package io.zer0.muse.data.agentbot

import io.zer0.common.Logger
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.terminal.TerminalJobOutcome
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * 面向用户的统一任务回执口径，仅保留四种可核验终态。
 */
enum class BotTaskReceiptOutcome(val userLabel: String) {
    DONE("办好了"),
    FAILED("没办成"),
    STOPPED("已停止"),
    NEEDS_VERIFICATION("结果待核实");

    val requiresUserVerification: Boolean
        get() = this == NEEDS_VERIFICATION
}

/**
 * 回执交付目标：默认回到原对话，显式选择外部渠道时独立标识渠道与收件人。
 */
sealed interface BotReceiptDeliveryTarget {
    val stableKey: String

    data object OriginConversation : BotReceiptDeliveryTarget {
        override val stableKey: String = "origin_conversation"
    }

    data class ExternalChannel(
        val channelId: String,
        val recipientLabel: String,
    ) : BotReceiptDeliveryTarget {
        init {
            require(channelId.isNotBlank()) { "channelId is required" }
            require(recipientLabel.isNotBlank()) { "recipientLabel is required" }
        }

        override val stableKey: String
            get() = "channel:$channelId:$recipientLabel"
    }
}

/**
 * 外部渠道交付确认状态：区分已确认、用户拒绝、渠道离线与外部结果未知。
 */
enum class ExternalDeliveryStatus {
    NOT_APPLICABLE,
    CONFIRMED,
    REJECTED_BY_USER,
    CHANNEL_OFFLINE,
    OUTCOME_UNKNOWN,
}

/**
 * 唯一任务回执来源身份：按 (assistantId, originSessionId, taskId, runId, deliveryTarget) 去重。
 */
data class BotTaskReceiptIdentity(
    val assistantId: String,
    val originSessionId: String,
    val taskId: String,
    val runId: String,
    val deliveryTarget: BotReceiptDeliveryTarget = BotReceiptDeliveryTarget.OriginConversation,
) {
    init {
        require(assistantId.isNotBlank()) { "assistantId is required" }
        require(originSessionId.isNotBlank()) { "originSessionId is required" }
        require(taskId.isNotBlank()) { "taskId is required" }
        require(runId.isNotBlank()) { "runId is required" }
    }

    val dedupKey: String
        get() = "$assistantId|$originSessionId|$taskId|$runId|${deliveryTarget.stableKey}"
}

/**
 * 指向原助手原会话原任务的深链坐标，用于通知点击与卡片回跳。
 */
data class BotTaskDeepLink(
    val assistantId: String,
    val originSessionId: String,
    val taskId: String,
    val runId: String,
) {
    val routeUri: String
        get() = "muse://agentbot/$assistantId/session/$originSessionId/task/$taskId?runId=$runId"
}

/**
 * 统一任务终态回执记录。
 */
data class BotTaskReceipt(
    val identity: BotTaskReceiptIdentity,
    val outcome: BotTaskReceiptOutcome,
    val summary: String,
    val executionPlace: ExecutionPlace? = null,
    val artifactRefs: List<String> = emptyList(),
    val externalDeliveryStatus: ExternalDeliveryStatus = ExternalDeliveryStatus.NOT_APPLICABLE,
    val createdAtMs: Long = 0L,
) {
    val userLabel: String
        get() = outcome.userLabel

    val deepLink: BotTaskDeepLink
        get() = BotTaskDeepLink(
            assistantId = identity.assistantId,
            originSessionId = identity.originSessionId,
            taskId = identity.taskId,
            runId = identity.runId,
        )
}

/**
 * 幂等回执登记结果：重复事件与重启恢复后一律禁止二次写入和外部重复投递。
 */
sealed interface ReceiptRecordResult {
    data class Accepted(
        val receipt: BotTaskReceipt,
        val allowSideEffectDelivery: Boolean,
    ) : ReceiptRecordResult

    data class DuplicateSuppressed(
        val existing: BotTaskReceipt,
        val allowSideEffectDelivery: Boolean = false,
    ) : ReceiptRecordResult
}

/**
 * 按唯一来源身份去重的回执账本：支持导出与恢复，保证重复终态事件和重启后只留一条可见记录。
 */
class BotTaskReceiptDeduplicator(
    initialReceipts: Collection<BotTaskReceipt> = emptyList(),
) {
    private val records = LinkedHashMap<BotTaskReceiptIdentity, BotTaskReceipt>()

    init {
        for (receipt in initialReceipts) {
            records.putIfAbsent(receipt.identity, receipt)
        }
    }

    @Synchronized
    fun record(receipt: BotTaskReceipt): ReceiptRecordResult {
        val key = receipt.identity
        val existing = records[key]
        if (existing != null) {
            return ReceiptRecordResult.DuplicateSuppressed(
                existing = existing,
                allowSideEffectDelivery = false,
            )
        }
        records[key] = receipt
        val allowSideEffect = receipt.outcome != BotTaskReceiptOutcome.NEEDS_VERIFICATION &&
            receipt.externalDeliveryStatus != ExternalDeliveryStatus.OUTCOME_UNKNOWN
        return ReceiptRecordResult.Accepted(
            receipt = receipt,
            allowSideEffectDelivery = allowSideEffect,
        )
    }

    @Synchronized
    fun hasRecorded(identity: BotTaskReceiptIdentity): Boolean = identity in records

    @Synchronized
    fun receiptFor(identity: BotTaskReceiptIdentity): BotTaskReceipt? = records[identity]

    @Synchronized
    fun visibleReceiptsForSession(originSessionId: String): List<BotTaskReceipt> =
        records.values.filter { it.identity.originSessionId == originSessionId }

    @Synchronized
    fun exportReceipts(): List<BotTaskReceipt> = records.values.toList()
}

/**
 * 一条回信的四条去向：交付事实、语音播报、通知、气泡分开记账。
 */
enum class BotReceiptChannel {
    DELIVERY_FACT,
    VOICE,
    NOTIFICATION,
    BUBBLE,
}

/**
 * 回信去向账本：同一身份的同一条去向只允许触发一次，重投与重开聊天都不会再响。
 *
 * 导出与恢复用于进程重启；恢复后已触发过的去向仍保持已记账。
 * [persist] 在每次记账变化后回写持久化副本（上限内），进程重开时由 [initialClaims] / [initialKeys] 恢复。
 */
class BotReceiptChannelLedger(
    initialClaims: Collection<Pair<BotTaskReceiptIdentity, BotReceiptChannel>> = emptyList(),
    initialKeys: Set<String> = emptySet(),
    private val persist: ((Set<String>) -> Unit)? = null,
) {
    private val claims = LinkedHashSet<String>()

    init {
        claims += initialKeys.toList().takeLast(MAX_CLAIMS)
        for ((identity, channel) in initialClaims) claims += key(identity, channel)
        while (claims.size > MAX_CLAIMS) claims.remove(claims.first())
    }

    /** @return true 表示这是该去向的首次触发，调用方才可以产生副作用。 */
    @Synchronized
    fun claim(identity: BotTaskReceiptIdentity, channel: BotReceiptChannel): Boolean {
        val key = key(identity, channel)
        if (!claims.add(key)) return false
        while (claims.size > MAX_CLAIMS) claims.remove(claims.first())
        persist?.invoke(claims.toSet())
        return true
    }

    /** 未能真正产生副作用时退回记账，让下一次授权后的投递仍可响一次。 */
    @Synchronized
    fun release(identity: BotTaskReceiptIdentity, channel: BotReceiptChannel) {
        if (claims.remove(key(identity, channel))) persist?.invoke(claims.toSet())
    }

    @Synchronized
    fun hasClaimed(identity: BotTaskReceiptIdentity, channel: BotReceiptChannel): Boolean = key(identity, channel) in claims

    @Synchronized
    fun exportClaims(): Set<String> = claims.toSet()

    private fun key(identity: BotTaskReceiptIdentity, channel: BotReceiptChannel): String =
        identity.noticeKey() + ":" + channel.name

    private companion object {
        const val MAX_CLAIMS = 256
    }
}

/**
 * 前台可见态，用于任务完成通知降噪。
 */
enum class AppForegroundState {
    WATCHING_SAME_SESSION,
    WATCHING_OTHER_SESSION,
    BACKGROUND,
}

/**
 * 通知降噪后的呈现渠道。
 */
enum class NotificationDeliveryChannel {
    SUPPRESSED_IN_ACTIVE_SESSION,
    IN_APP_BANNER,
    SYSTEM_NOTIFICATION,
}

/**
 * 通知策略决策结果：任何降噪或权限受限场景都必须保留原任务深链。
 */
data class ReceiptNotificationDecision(
    val channel: NotificationDeliveryChannel,
    val shouldPostSystemNotification: Boolean,
    val shouldPlaySoundOrAlert: Boolean,
    val title: String,
    val body: String,
    val deepLink: BotTaskDeepLink,
    val fallbackOriginHint: String? = null,
)

/**
 * 结构化结果字段类型定义。
 */
enum class StructuredFieldType {
    STRING,
    NUMBER,
    BOOLEAN,
    OBJECT,
    ARRAY,
}

/**
 * 结构化输出单个字段约束。
 */
data class StructuredFieldRule(
    val name: String,
    val type: StructuredFieldType,
    val required: Boolean = true,
    val allowBlankString: Boolean = false,
    val allowedStringValues: Set<String> = emptySet(),
) {
    init {
        require(name.isNotBlank()) { "field name is required" }
    }
}

/**
 * 结构化输出校验模式。
 */
data class StructuredOutputSchema(
    val schemaId: String,
    val fields: List<StructuredFieldRule>,
    val allowAdditionalProperties: Boolean = true,
) {
    init {
        require(schemaId.isNotBlank()) { "schemaId is required" }
    }
}

/**
 * 结构化输出校验门禁结果：无效输出必须保留可读失败说明并阻止下游写操作。
 */
sealed interface StructuredOutputValidationResult {
    data class Valid(
        val schemaId: String,
        val parsedObject: JsonObject,
        val allowDownstreamWrites: Boolean = true,
    ) : StructuredOutputValidationResult

    data class Invalid(
        val schemaId: String,
        val violations: List<String>,
        val failureExplanation: String,
        val allowDownstreamWrites: Boolean = false,
    ) : StructuredOutputValidationResult
}

object BotTaskReceiptContract {
    private const val TAG = "BotTaskReceiptContract"
    private val parser = Json {
        ignoreUnknownKeys = false
        isLenient = false
    }

    /**
     * 将终端进程终态映射为用户可见回执口径；退出码为 0 且业务结果未核验时归入「结果待核实」。
     */
    fun outcomeFromTerminal(
        terminalOutcome: TerminalJobOutcome,
        outputVerified: Boolean,
    ): BotTaskReceiptOutcome = when (terminalOutcome) {
        TerminalJobOutcome.EXITED_OK ->
            if (outputVerified) BotTaskReceiptOutcome.DONE else BotTaskReceiptOutcome.NEEDS_VERIFICATION
        TerminalJobOutcome.EXITED_NONZERO -> BotTaskReceiptOutcome.FAILED
        TerminalJobOutcome.STOPPED_BY_USER -> BotTaskReceiptOutcome.STOPPED
        TerminalJobOutcome.RESULT_UNKNOWN_LOST -> BotTaskReceiptOutcome.NEEDS_VERIFICATION
    }

    /**
     * 根据应用前台与当前会话状态执行通知降噪，并始终保留原任务回跳深链。
     */
    fun evaluateNotification(
        receipt: BotTaskReceipt,
        foregroundState: AppForegroundState,
        systemNotificationsEnabled: Boolean = true,
        taskNotificationsEnabled: Boolean = true,
    ): ReceiptNotificationDecision {
        val title = receipt.userLabel
        val body = receipt.summary.ifBlank { receipt.userLabel }
        if (!taskNotificationsEnabled) {
            return ReceiptNotificationDecision(
                channel = NotificationDeliveryChannel.SUPPRESSED_IN_ACTIVE_SESSION,
                shouldPostSystemNotification = false,
                shouldPlaySoundOrAlert = false,
                title = title,
                body = body,
                deepLink = receipt.deepLink,
                fallbackOriginHint = "任务通知已关闭，可在原对话查看结果",
            )
        }
        return when (foregroundState) {
            AppForegroundState.WATCHING_SAME_SESSION -> ReceiptNotificationDecision(
                channel = NotificationDeliveryChannel.SUPPRESSED_IN_ACTIVE_SESSION,
                shouldPostSystemNotification = false,
                shouldPlaySoundOrAlert = false,
                title = title,
                body = body,
                deepLink = receipt.deepLink,
            )
            AppForegroundState.WATCHING_OTHER_SESSION -> ReceiptNotificationDecision(
                channel = NotificationDeliveryChannel.IN_APP_BANNER,
                shouldPostSystemNotification = false,
                shouldPlaySoundOrAlert = false,
                title = title,
                body = body,
                deepLink = receipt.deepLink,
            )
            AppForegroundState.BACKGROUND -> if (systemNotificationsEnabled) {
                ReceiptNotificationDecision(
                    channel = NotificationDeliveryChannel.SYSTEM_NOTIFICATION,
                    shouldPostSystemNotification = true,
                    shouldPlaySoundOrAlert = receipt.outcome != BotTaskReceiptOutcome.STOPPED,
                    title = title,
                    body = body,
                    deepLink = receipt.deepLink,
                )
            } else {
                ReceiptNotificationDecision(
                    channel = NotificationDeliveryChannel.SUPPRESSED_IN_ACTIVE_SESSION,
                    shouldPostSystemNotification = false,
                    shouldPlaySoundOrAlert = false,
                    title = title,
                    body = body,
                    deepLink = receipt.deepLink,
                    fallbackOriginHint = "系统通知未开启，请返回原对话查看结果",
                )
            }
        }
    }

    /**
     * 按给定模式校验结构化 JSON 输出；不通过时返回明确失败说明并阻断后续写操作。
     */
    fun validateStructuredOutput(
        rawOutput: String,
        schema: StructuredOutputSchema,
    ): StructuredOutputValidationResult {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) {
            val violations = listOf("输出内容为空")
            return StructuredOutputValidationResult.Invalid(
                schemaId = schema.schemaId,
                violations = violations,
                failureExplanation = buildFailureExplanation(schema.schemaId, violations),
                allowDownstreamWrites = false,
            )
        }
        val parsed: JsonElement = try {
            parser.parseToJsonElement(trimmed)
        } catch (error: SerializationException) {
            Logger.w(TAG, "结构化输出 JSON 解析失败，阻断下游写入", error)
            val violations = listOf("输出不是合法的 JSON 格式")
            return StructuredOutputValidationResult.Invalid(
                schemaId = schema.schemaId,
                violations = violations,
                failureExplanation = buildFailureExplanation(schema.schemaId, violations),
                allowDownstreamWrites = false,
            )
        } catch (error: IllegalArgumentException) {
            Logger.w(TAG, "结构化输出参数非法，阻断下游写入", error)
            val violations = listOf("输出无法解析为结构化 JSON")
            return StructuredOutputValidationResult.Invalid(
                schemaId = schema.schemaId,
                violations = violations,
                failureExplanation = buildFailureExplanation(schema.schemaId, violations),
                allowDownstreamWrites = false,
            )
        }
        if (parsed !is JsonObject) {
            val violations = listOf("根节点必须是 JSON 对象")
            return StructuredOutputValidationResult.Invalid(
                schemaId = schema.schemaId,
                violations = violations,
                failureExplanation = buildFailureExplanation(schema.schemaId, violations),
                allowDownstreamWrites = false,
            )
        }

        val violations = mutableListOf<String>()
        val declaredFieldNames = schema.fields.mapTo(linkedSetOf()) { it.name }
        for (rule in schema.fields) {
            val element = parsed[rule.name]
            if (element == null || element is JsonNull) {
                if (rule.required) {
                    violations += "缺少必填字段 ${rule.name}"
                }
                continue
            }
            validateFieldElement(rule, element)?.let { violations += it }
        }
        if (!schema.allowAdditionalProperties) {
            for (key in parsed.keys) {
                if (key !in declaredFieldNames) {
                    violations += "包含未声明字段 $key"
                }
            }
        }
        if (violations.isNotEmpty()) {
            return StructuredOutputValidationResult.Invalid(
                schemaId = schema.schemaId,
                violations = violations,
                failureExplanation = buildFailureExplanation(schema.schemaId, violations),
                allowDownstreamWrites = false,
            )
        }
        return StructuredOutputValidationResult.Valid(
            schemaId = schema.schemaId,
            parsedObject = parsed,
            allowDownstreamWrites = true,
        )
    }

    /**
     * 门禁判断：仅结构化校验通过时允许继续执行下游写操作。
     */
    fun canProceedToDownstreamWrite(result: StructuredOutputValidationResult): Boolean = when (result) {
        is StructuredOutputValidationResult.Valid -> result.allowDownstreamWrites
        is StructuredOutputValidationResult.Invalid -> false
    }

    private fun validateFieldElement(rule: StructuredFieldRule, element: JsonElement): String? = when (rule.type) {
        StructuredFieldType.STRING -> {
            if (element !is JsonPrimitive || !element.isString) {
                "字段 ${rule.name} 必须是字符串"
            } else if (!rule.allowBlankString && element.content.isBlank()) {
                "字段 ${rule.name} 不能为空白字符串"
            } else if (rule.allowedStringValues.isNotEmpty() && element.content !in rule.allowedStringValues) {
                "字段 ${rule.name} 取值不在允许范围内"
            } else {
                null
            }
        }
        StructuredFieldType.NUMBER -> {
            if (element !is JsonPrimitive || element.isString || element.doubleOrNull == null) {
                "字段 ${rule.name} 必须是数字"
            } else {
                null
            }
        }
        StructuredFieldType.BOOLEAN -> {
            if (element !is JsonPrimitive || element.isString || element.booleanOrNull == null) {
                "字段 ${rule.name} 必须是布尔值"
            } else {
                null
            }
        }
        StructuredFieldType.OBJECT -> {
            if (element !is JsonObject) "字段 ${rule.name} 必须是对象" else null
        }
        StructuredFieldType.ARRAY -> {
            if (element !is JsonArray) "字段 ${rule.name} 必须是数组" else null
        }
    }

    private fun buildFailureExplanation(schemaId: String, violations: List<String>): String =
        "结构化输出未通过校验（$schemaId）：${violations.joinToString("；")}。已阻止后续写入操作。"
}
