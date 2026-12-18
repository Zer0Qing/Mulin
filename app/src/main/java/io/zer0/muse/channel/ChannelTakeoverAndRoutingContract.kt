package io.zer0.muse.channel

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock as withReentrantLock

/**
 * Authentication mode for DingTalk channel configuration validation.
 */
enum class DingtalkAuthMode {
    STREAM_APP,
    WEBHOOK,
}

/**
 * Snapshot of channel credentials and toggle state validated locally before issuing
 * any network call.
 */
data class ChannelPreflightConfig(
    val channelId: String,
    val platform: ChannelPlatform,
    val enabled: Boolean = true,
    val appId: String = "",
    val appSecret: String = "",
    val botToken: String = "",
    val webhookUrl: String = "",
    val corpId: String = "",
    val tenantId: String = "",
    val dingtalkAuthMode: DingtalkAuthMode = DingtalkAuthMode.STREAM_APP,
    val qrSessionToken: String = "",
    val qrExpired: Boolean = false,
)

/**
 * Describes a single required configuration field missing before connection testing.
 */
data class MissingConfigField(
    val fieldKey: String,
    val displayLabel: String,
)

/**
 * Result of offline preflight validation for a channel configuration.
 */
sealed interface ChannelConfigPreflightResult {
    val channelId: String
    val platform: ChannelPlatform

    data class Ready(
        override val channelId: String,
        override val platform: ChannelPlatform,
    ) : ChannelConfigPreflightResult

    data class Incomplete(
        override val channelId: String,
        override val platform: ChannelPlatform,
        val missingFields: List<MissingConfigField>,
        val blockNetworkRequest: Boolean = true,
    ) : ChannelConfigPreflightResult

    data class Disabled(
        override val channelId: String,
        override val platform: ChannelPlatform,
    ) : ChannelConfigPreflightResult

    data class ExpiredCredential(
        override val channelId: String,
        override val platform: ChannelPlatform,
        val fieldKey: String,
        val hint: String,
    ) : ChannelConfigPreflightResult
}

/**
 * Validates required fields per platform strictly offline so incomplete credentials
 * never trigger outbound network requests.
 */
object ChannelConfigPreflightValidator {

    fun validate(config: ChannelPreflightConfig): ChannelConfigPreflightResult {
        val missing = mutableListOf<MissingConfigField>()
        when (config.platform) {
            ChannelPlatform.TELEGRAM -> {
                if (config.botToken.isBlank()) {
                    missing += MissingConfigField("botToken", "Bot Token")
                }
            }
            ChannelPlatform.FEISHU -> {
                if (config.appId.isBlank()) {
                    missing += MissingConfigField("appId", "App ID")
                }
                if (config.appSecret.isBlank()) {
                    missing += MissingConfigField("appSecret", "App Secret")
                }
            }
            ChannelPlatform.DINGTALK -> {
                when (config.dingtalkAuthMode) {
                    DingtalkAuthMode.STREAM_APP -> {
                        if (config.corpId.isBlank()) {
                            missing += MissingConfigField("corpId", "Corp ID")
                        }
                        if (config.appId.isBlank()) {
                            missing += MissingConfigField("appId", "App Key / Client ID")
                        }
                        if (config.appSecret.isBlank()) {
                            missing += MissingConfigField("appSecret", "App Secret")
                        }
                    }
                    DingtalkAuthMode.WEBHOOK -> {
                        if (config.webhookUrl.isBlank()) {
                            missing += MissingConfigField("webhookUrl", "Webhook URL")
                        }
                    }
                }
            }
            ChannelPlatform.QQ -> {
                if (config.appId.isBlank()) {
                    missing += MissingConfigField("appId", "Bot App ID")
                }
                if (config.appSecret.isBlank()) {
                    missing += MissingConfigField("appSecret", "Bot App Secret")
                }
            }
            ChannelPlatform.WECLAW -> {
                if (config.qrExpired) {
                    return ChannelConfigPreflightResult.ExpiredCredential(
                        channelId = config.channelId,
                        platform = config.platform,
                        fieldKey = "qrSessionToken",
                        hint = "QR login session expired; refresh QR code to re-authenticate",
                    )
                }
                if (config.qrSessionToken.isBlank()) {
                    missing += MissingConfigField("qrSessionToken", "QR Login Session")
                }
            }
        }

        if (missing.isNotEmpty()) {
            return ChannelConfigPreflightResult.Incomplete(
                channelId = config.channelId,
                platform = config.platform,
                missingFields = missing,
                blockNetworkRequest = true,
            )
        }
        if (!config.enabled) {
            return ChannelConfigPreflightResult.Disabled(
                channelId = config.channelId,
                platform = config.platform,
            )
        }
        return ChannelConfigPreflightResult.Ready(
            channelId = config.channelId,
            platform = config.platform,
        )
    }
}

/**
 * Distinct diagnostic failure causes surfaced in unified channel status views.
 */
enum class ChannelHealthIssue {
    NONE,
    NOT_CONFIGURED,
    CHANNEL_DISABLED,
    QR_EXPIRED,
    PLATFORM_OFFLINE,
    BOT_CREDENTIAL_INVALID,
    MESSAGE_PERMISSION_MISSING,
    CARD_PERMISSION_MISSING,
    THREAD_DISABLED,
}

/**
 * Unified diagnostic status separating platform connectivity, bot validity,
 * per-capability permissions, and single-thread disablement.
 */
data class ChannelUnifiedStatus(
    val channelId: String,
    val platform: ChannelPlatform,
    val issue: ChannelHealthIssue,
    val canReceiveInbound: Boolean,
    val canSendOutbound: Boolean,
    val missingFields: List<MissingConfigField> = emptyList(),
)

/**
 * Resolves a channel's effective operational health without conflating
 * platform outage, invalid bot credentials, missing platform scopes, and disabled threads.
 */
fun resolveChannelUnifiedStatus(
    config: ChannelPreflightConfig,
    platformOnline: Boolean,
    botCredentialValid: Boolean,
    threadDisabled: Boolean = false,
    hasMessagePermission: Boolean = true,
    hasCardPermission: Boolean = true,
): ChannelUnifiedStatus {
    return when (val preflight = ChannelConfigPreflightValidator.validate(config)) {
        is ChannelConfigPreflightResult.Incomplete -> ChannelUnifiedStatus(
            channelId = config.channelId,
            platform = config.platform,
            issue = ChannelHealthIssue.NOT_CONFIGURED,
            canReceiveInbound = false,
            canSendOutbound = false,
            missingFields = preflight.missingFields,
        )
        is ChannelConfigPreflightResult.Disabled -> ChannelUnifiedStatus(
            channelId = config.channelId,
            platform = config.platform,
            issue = ChannelHealthIssue.CHANNEL_DISABLED,
            canReceiveInbound = false,
            canSendOutbound = false,
        )
        is ChannelConfigPreflightResult.ExpiredCredential -> ChannelUnifiedStatus(
            channelId = config.channelId,
            platform = config.platform,
            issue = ChannelHealthIssue.QR_EXPIRED,
            canReceiveInbound = false,
            canSendOutbound = false,
        )
        is ChannelConfigPreflightResult.Ready -> when {
            !platformOnline -> ChannelUnifiedStatus(
                channelId = config.channelId,
                platform = config.platform,
                issue = ChannelHealthIssue.PLATFORM_OFFLINE,
                canReceiveInbound = false,
                canSendOutbound = false,
            )
            !botCredentialValid -> ChannelUnifiedStatus(
                channelId = config.channelId,
                platform = config.platform,
                issue = ChannelHealthIssue.BOT_CREDENTIAL_INVALID,
                canReceiveInbound = false,
                canSendOutbound = false,
            )
            threadDisabled -> ChannelUnifiedStatus(
                channelId = config.channelId,
                platform = config.platform,
                issue = ChannelHealthIssue.THREAD_DISABLED,
                canReceiveInbound = false,
                canSendOutbound = false,
            )
            !hasMessagePermission -> ChannelUnifiedStatus(
                channelId = config.channelId,
                platform = config.platform,
                issue = ChannelHealthIssue.MESSAGE_PERMISSION_MISSING,
                canReceiveInbound = true,
                canSendOutbound = false,
            )
            !hasCardPermission -> ChannelUnifiedStatus(
                channelId = config.channelId,
                platform = config.platform,
                issue = ChannelHealthIssue.CARD_PERMISSION_MISSING,
                canReceiveInbound = true,
                canSendOutbound = true,
            )
            else -> ChannelUnifiedStatus(
                channelId = config.channelId,
                platform = config.platform,
                issue = ChannelHealthIssue.NONE,
                canReceiveInbound = true,
                canSendOutbound = true,
            )
        }
    }
}

/**
 * Separates chat-channel authorizations from external connector authorizations
 * even when both target the same platform and account.
 */
enum class IntegrationGrantKind {
    CHAT_CHANNEL,
    EXTERNAL_CONNECTOR,
}

data class IntegrationGrantKey(
    val platform: ChannelPlatform,
    val accountId: String,
    val kind: IntegrationGrantKind,
)

enum class IntegrationGrantStatus {
    ACTIVE,
    REVOKED,
    NOT_GRANTED,
}

/**
 * Maintains independent authorization states for chat channels and external connectors.
 * Revoking one kind on a platform never revokes or mutates the other kind.
 */
class ChannelConnectorIsolationRegistry {
    private data class GrantRecord(
        val status: IntegrationGrantStatus,
        val scopes: Set<String>,
    )

    private val lock = ReentrantLock()
    private val grants = HashMap<IntegrationGrantKey, GrantRecord>()

    fun grant(
        platform: ChannelPlatform,
        accountId: String,
        kind: IntegrationGrantKind,
        scopes: Set<String>,
    ) {
        lock.withReentrantLock {
            val key = IntegrationGrantKey(platform = platform, accountId = accountId, kind = kind)
            grants[key] = GrantRecord(
                status = IntegrationGrantStatus.ACTIVE,
                scopes = scopes.toSet(),
            )
        }
    }

    fun revoke(
        platform: ChannelPlatform,
        accountId: String,
        kind: IntegrationGrantKind,
    ) {
        lock.withReentrantLock {
            val key = IntegrationGrantKey(platform = platform, accountId = accountId, kind = kind)
            grants[key] = GrantRecord(
                status = IntegrationGrantStatus.REVOKED,
                scopes = emptySet(),
            )
        }
    }

    fun status(
        platform: ChannelPlatform,
        accountId: String,
        kind: IntegrationGrantKind,
    ): IntegrationGrantStatus = lock.withReentrantLock {
        val key = IntegrationGrantKey(platform = platform, accountId = accountId, kind = kind)
        grants[key]?.status ?: IntegrationGrantStatus.NOT_GRANTED
    }

    fun scopes(
        platform: ChannelPlatform,
        accountId: String,
        kind: IntegrationGrantKind,
    ): Set<String> = lock.withReentrantLock {
        val key = IntegrationGrantKey(platform = platform, accountId = accountId, kind = kind)
        val record = grants[key]
        if (record?.status == IntegrationGrantStatus.ACTIVE) record.scopes else emptySet()
    }
}

/**
 * Composite key identifying one external conversation thread on a channel.
 */
data class ChannelThreadKey(
    val channelId: String,
    val externalThreadId: String,
)

enum class TakeoverOperationKind {
    BIND_ASSISTANT,
    HUMAN_TAKEOVER,
    RELEASE_TAKEOVER,
    OUTBOUND_SEND,
}

enum class TakeoverControlMode {
    ASSISTANT_AUTO,
    HUMAN_ACTIVE,
}

enum class OutboundSenderRole {
    ASSISTANT_AUTO,
    HUMAN_OPERATOR,
}

/**
 * Ordered audit record emitted for every serialized thread takeover or send operation.
 */
data class TakeoverOperationLog(
    val sequence: Long,
    val key: ChannelThreadKey,
    val kind: TakeoverOperationKind,
    val actorId: String,
    val accepted: Boolean,
    val detail: String,
)

/**
 * Immutable snapshot of one thread's binding and takeover state.
 */
data class ThreadTakeoverState(
    val key: ChannelThreadKey,
    val mode: TakeoverControlMode,
    val humanOperatorId: String?,
    val activeAssistantId: String,
    val activeSessionId: String,
    val sequence: Long,
)

/**
 * Outcome of executing a takeover or outbound-send transition on [ChannelTakeoverController].
 */
sealed interface TakeoverActionOutcome {
    data class Applied(
        val state: ThreadTakeoverState,
        val sequence: Long,
    ) : TakeoverActionOutcome

    data class BlockedByHumanTakeover(
        val state: ThreadTakeoverState,
        val humanOperatorId: String,
    ) : TakeoverActionOutcome

    data class BlockedByOwnershipMismatch(
        val state: ThreadTakeoverState,
        val expectedAssistantId: String,
        val actualAssistantId: String,
    ) : TakeoverActionOutcome

    data class ThreadNotBound(
        val key: ChannelThreadKey,
    ) : TakeoverActionOutcome
}

/**
 * Ordered session takeover state machine serialized per `(channelId, externalThreadId)`.
 *
 * Guarantees:
 * - Concurrent `HUMAN_TAKEOVER`, `RELEASE_TAKEOVER`, `OUTBOUND_SEND`, and assistant rebind
 *   operations on the same thread execute strictly one at a time via a per-thread [Mutex].
 * - Automated assistant replies are blocked while human takeover is active.
 * - Rebinding a thread to another assistant creates a clean, isolated session history so
 *   messages from the previous assistant never bleed into the newly bound assistant.
 */
class ChannelTakeoverController {
    private class ThreadSlot(
        val mutex: Mutex = Mutex(),
        @Volatile var state: ThreadTakeoverState? = null,
        val logs: MutableList<TakeoverOperationLog> = mutableListOf(),
    )

    private val mapLock = ReentrantLock()
    private val slots = HashMap<ChannelThreadKey, ThreadSlot>()
    private val sessionHistories = HashMap<String, MutableList<String>>()
    private val assistantChannelRules = HashMap<Pair<String, String>, String>()

    private fun slotFor(key: ChannelThreadKey): ThreadSlot = mapLock.withReentrantLock {
        slots.getOrPut(key) { ThreadSlot() }
    }

    /**
     * Binds or rebinds a channel thread to [assistantId] with a dedicated [sessionId].
     * Any previous session's history remains archived under its own session ID.
     */
    suspend fun bindAssistant(
        key: ChannelThreadKey,
        assistantId: String,
        sessionId: String,
    ): ThreadTakeoverState {
        require(assistantId.isNotBlank()) { "assistantId must not be blank" }
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val slot = slotFor(key)
        return slot.mutex.withLock {
            val previous = slot.state
            val nextSeq = (previous?.sequence ?: 0L) + 1L
            val updated = ThreadTakeoverState(
                key = key,
                mode = TakeoverControlMode.ASSISTANT_AUTO,
                humanOperatorId = null,
                activeAssistantId = assistantId,
                activeSessionId = sessionId,
                sequence = nextSeq,
            )
            slot.state = updated
            mapLock.withReentrantLock {
                sessionHistories.getOrPut(sessionId) { mutableListOf() }
                slot.logs += TakeoverOperationLog(
                    sequence = nextSeq,
                    key = key,
                    kind = TakeoverOperationKind.BIND_ASSISTANT,
                    actorId = assistantId,
                    accepted = true,
                    detail = "Bound thread to assistant $assistantId on isolated session $sessionId",
                )
            }
            updated
        }
    }

    suspend fun humanTakeover(
        key: ChannelThreadKey,
        operatorId: String,
    ): TakeoverActionOutcome {
        require(operatorId.isNotBlank()) { "operatorId must not be blank" }
        val slot = slotFor(key)
        return slot.mutex.withLock {
            val current = slot.state ?: return@withLock TakeoverActionOutcome.ThreadNotBound(key)
            val nextSeq = current.sequence + 1L
            val updated = current.copy(
                mode = TakeoverControlMode.HUMAN_ACTIVE,
                humanOperatorId = operatorId,
                sequence = nextSeq,
            )
            slot.state = updated
            mapLock.withReentrantLock {
                slot.logs += TakeoverOperationLog(
                    sequence = nextSeq,
                    key = key,
                    kind = TakeoverOperationKind.HUMAN_TAKEOVER,
                    actorId = operatorId,
                    accepted = true,
                    detail = "Human operator $operatorId took over thread",
                )
            }
            TakeoverActionOutcome.Applied(state = updated, sequence = nextSeq)
        }
    }

    suspend fun releaseTakeover(
        key: ChannelThreadKey,
        operatorId: String,
    ): TakeoverActionOutcome {
        require(operatorId.isNotBlank()) { "operatorId must not be blank" }
        val slot = slotFor(key)
        return slot.mutex.withLock {
            val current = slot.state ?: return@withLock TakeoverActionOutcome.ThreadNotBound(key)
            val nextSeq = current.sequence + 1L
            val updated = current.copy(
                mode = TakeoverControlMode.ASSISTANT_AUTO,
                humanOperatorId = null,
                sequence = nextSeq,
            )
            slot.state = updated
            mapLock.withReentrantLock {
                slot.logs += TakeoverOperationLog(
                    sequence = nextSeq,
                    key = key,
                    kind = TakeoverOperationKind.RELEASE_TAKEOVER,
                    actorId = operatorId,
                    accepted = true,
                    detail = "Human operator $operatorId released takeover",
                )
            }
            TakeoverActionOutcome.Applied(state = updated, sequence = nextSeq)
        }
    }

    suspend fun executeOutboundSend(
        key: ChannelThreadKey,
        role: OutboundSenderRole,
        actorId: String,
        message: String,
        dispatch: suspend () -> Unit = {},
    ): TakeoverActionOutcome {
        val slot = slotFor(key)
        return slot.mutex.withLock {
            val current = slot.state ?: return@withLock TakeoverActionOutcome.ThreadNotBound(key)
            val nextSeq = current.sequence + 1L
            when (role) {
                OutboundSenderRole.ASSISTANT_AUTO -> {
                    if (current.mode == TakeoverControlMode.HUMAN_ACTIVE) {
                        val operator = current.humanOperatorId.orEmpty()
                        val updated = current.copy(sequence = nextSeq)
                        slot.state = updated
                        mapLock.withReentrantLock {
                            slot.logs += TakeoverOperationLog(
                                sequence = nextSeq,
                                key = key,
                                kind = TakeoverOperationKind.OUTBOUND_SEND,
                                actorId = actorId,
                                accepted = false,
                                detail = "Blocked assistant auto-reply during active human takeover by $operator",
                            )
                        }
                        return@withLock TakeoverActionOutcome.BlockedByHumanTakeover(
                            state = updated,
                            humanOperatorId = operator,
                        )
                    }
                    if (actorId != current.activeAssistantId) {
                        val updated = current.copy(sequence = nextSeq)
                        slot.state = updated
                        mapLock.withReentrantLock {
                            slot.logs += TakeoverOperationLog(
                                sequence = nextSeq,
                                key = key,
                                kind = TakeoverOperationKind.OUTBOUND_SEND,
                                actorId = actorId,
                                accepted = false,
                                detail = "Blocked assistant $actorId; thread is bound to ${current.activeAssistantId}",
                            )
                        }
                        return@withLock TakeoverActionOutcome.BlockedByOwnershipMismatch(
                            state = updated,
                            expectedAssistantId = current.activeAssistantId,
                            actualAssistantId = actorId,
                        )
                    }
                }
                OutboundSenderRole.HUMAN_OPERATOR -> {
                    // Human operators are always allowed to send on the bound thread.
                }
            }

            dispatch()
            val updated = current.copy(sequence = nextSeq)
            slot.state = updated
            mapLock.withReentrantLock {
                sessionHistories.getOrPut(updated.activeSessionId) { mutableListOf() }.add(message)
                slot.logs += TakeoverOperationLog(
                    sequence = nextSeq,
                    key = key,
                    kind = TakeoverOperationKind.OUTBOUND_SEND,
                    actorId = actorId,
                    accepted = true,
                    detail = "Dispatched ${role.name} message on session ${updated.activeSessionId}",
                )
            }
            TakeoverActionOutcome.Applied(state = updated, sequence = nextSeq)
        }
    }

    /**
     * Scopes outbound prompt/body rules strictly by `(assistantId, channelId)` so one
     * assistant participating in multiple channels never leaks rules across channels.
     */
    fun setChannelPromptRule(assistantId: String, channelId: String, ruleText: String) {
        mapLock.withReentrantLock {
            assistantChannelRules[assistantId to channelId] = ruleText
        }
    }

    fun channelPromptRule(assistantId: String, channelId: String): String? = mapLock.withReentrantLock {
        assistantChannelRules[assistantId to channelId]
    }

    fun currentState(key: ChannelThreadKey): ThreadTakeoverState? {
        val slot = mapLock.withReentrantLock { slots[key] } ?: return null
        return slot.state
    }

    fun historyForSession(sessionId: String): List<String> = mapLock.withReentrantLock {
        sessionHistories[sessionId]?.toList().orEmpty()
    }

    fun activeHistory(key: ChannelThreadKey): List<String> {
        val activeSessionId = currentState(key)?.activeSessionId ?: return emptyList()
        return historyForSession(activeSessionId)
    }

    fun operationLog(key: ChannelThreadKey): List<TakeoverOperationLog> {
        val slot = mapLock.withReentrantLock { slots[key] } ?: return emptyList()
        return mapLock.withReentrantLock { slot.logs.toList() }
    }
}

/**
 * Outbound delivery request checked by [ChannelOutboundDeliveryGuard] prior to network send.
 */
data class OutboundDeliveryRequest(
    val deliveryId: String,
    val channelId: String,
    val externalThreadId: String,
    val senderAssistantId: String,
    val targetOwnerAssistantId: String,
    val payloadBytes: Int,
    val maxPayloadBytes: Int,
    val replyAnchorId: String? = null,
    val replySequence: Int? = null,
)

/**
 * Low-level transport outcome reported by the channel sender implementation.
 */
sealed interface OutboundTransportResult {
    data class Confirmed(
        val remoteMessageId: String,
    ) : OutboundTransportResult

    data class FailedBeforeDispatch(
        val reason: String,
    ) : OutboundTransportResult

    data class DisconnectedAfterDispatch(
        val reason: String,
    ) : OutboundTransportResult
}

/**
 * Persisted ledger state for one delivery ID.
 */
enum class DeliveryRecordStatus {
    DELIVERED,
    UNKNOWN_REMOTE_DELIVERY,
    FAILED_BEFORE_DISPATCH,
}

/**
 * Guarded delivery decision returned by [ChannelOutboundDeliveryGuard.send].
 */
sealed interface OutboundDeliveryDecision {
    val deliveryId: String

    data class Delivered(
        override val deliveryId: String,
        val remoteMessageId: String,
        val replyAnchorId: String?,
        val replySequence: Int?,
    ) : OutboundDeliveryDecision

    data class RejectedCrossAssistantTarget(
        override val deliveryId: String,
        val senderAssistantId: String,
        val targetOwnerAssistantId: String,
    ) : OutboundDeliveryDecision

    data class RejectedPayloadTooLarge(
        override val deliveryId: String,
        val payloadBytes: Int,
        val maxPayloadBytes: Int,
    ) : OutboundDeliveryDecision

    data class FailedRetryable(
        override val deliveryId: String,
        val reason: String,
    ) : OutboundDeliveryDecision

    data class UnknownRemoteDelivery(
        override val deliveryId: String,
        val reason: String,
        val requiresManualCheck: Boolean = true,
        val autoResendBlocked: Boolean = true,
    ) : OutboundDeliveryDecision

    data class BlockedDuplicateResend(
        override val deliveryId: String,
        val priorStatus: DeliveryRecordStatus,
        val requiresManualCheck: Boolean,
    ) : OutboundDeliveryDecision
}

/**
 * Enforces outbound target ownership, payload size limits, and safe post-dispatch
 * disconnect handling so uncertain deliveries require manual verification and are
 * never automatically duplicated.
 */
class ChannelOutboundDeliveryGuard {
    private val lock = ReentrantLock()
    private val ledger = HashMap<String, DeliveryRecordStatus>()

    fun statusOf(deliveryId: String): DeliveryRecordStatus? = lock.withReentrantLock {
        ledger[deliveryId]
    }

    suspend fun send(
        request: OutboundDeliveryRequest,
        transport: suspend (OutboundDeliveryRequest) -> OutboundTransportResult,
    ): OutboundDeliveryDecision {
        require(request.deliveryId.isNotBlank()) { "deliveryId must not be blank" }

        val priorStatus = lock.withReentrantLock { ledger[request.deliveryId] }
        when (priorStatus) {
            DeliveryRecordStatus.UNKNOWN_REMOTE_DELIVERY -> {
                return OutboundDeliveryDecision.BlockedDuplicateResend(
                    deliveryId = request.deliveryId,
                    priorStatus = DeliveryRecordStatus.UNKNOWN_REMOTE_DELIVERY,
                    requiresManualCheck = true,
                )
            }
            DeliveryRecordStatus.DELIVERED -> {
                return OutboundDeliveryDecision.BlockedDuplicateResend(
                    deliveryId = request.deliveryId,
                    priorStatus = DeliveryRecordStatus.DELIVERED,
                    requiresManualCheck = false,
                )
            }
            DeliveryRecordStatus.FAILED_BEFORE_DISPATCH,
            null -> {
                // Retryable failure or fresh delivery may proceed to preflight checks.
            }
        }

        if (request.senderAssistantId.isBlank() ||
            request.targetOwnerAssistantId.isBlank() ||
            request.senderAssistantId != request.targetOwnerAssistantId
        ) {
            return OutboundDeliveryDecision.RejectedCrossAssistantTarget(
                deliveryId = request.deliveryId,
                senderAssistantId = request.senderAssistantId,
                targetOwnerAssistantId = request.targetOwnerAssistantId,
            )
        }

        if (request.payloadBytes < 0 || request.maxPayloadBytes <= 0 || request.payloadBytes > request.maxPayloadBytes) {
            return OutboundDeliveryDecision.RejectedPayloadTooLarge(
                deliveryId = request.deliveryId,
                payloadBytes = request.payloadBytes,
                maxPayloadBytes = request.maxPayloadBytes,
            )
        }

        return when (val result = transport(request)) {
            is OutboundTransportResult.Confirmed -> {
                lock.withReentrantLock {
                    ledger[request.deliveryId] = DeliveryRecordStatus.DELIVERED
                }
                OutboundDeliveryDecision.Delivered(
                    deliveryId = request.deliveryId,
                    remoteMessageId = result.remoteMessageId,
                    replyAnchorId = request.replyAnchorId,
                    replySequence = request.replySequence,
                )
            }
            is OutboundTransportResult.FailedBeforeDispatch -> {
                lock.withReentrantLock {
                    ledger[request.deliveryId] = DeliveryRecordStatus.FAILED_BEFORE_DISPATCH
                }
                OutboundDeliveryDecision.FailedRetryable(
                    deliveryId = request.deliveryId,
                    reason = result.reason,
                )
            }
            is OutboundTransportResult.DisconnectedAfterDispatch -> {
                lock.withReentrantLock {
                    ledger[request.deliveryId] = DeliveryRecordStatus.UNKNOWN_REMOTE_DELIVERY
                }
                OutboundDeliveryDecision.UnknownRemoteDelivery(
                    deliveryId = request.deliveryId,
                    reason = result.reason,
                    requiresManualCheck = true,
                    autoResendBlocked = true,
                )
            }
        }
    }

    /**
     * Records an explicit operator decision after manually checking an uncertain delivery.
     */
    fun resolveManualCheck(deliveryId: String, confirmedDelivered: Boolean) {
        lock.withReentrantLock {
            if (ledger[deliveryId] != DeliveryRecordStatus.UNKNOWN_REMOTE_DELIVERY) return
            ledger[deliveryId] = if (confirmedDelivered) {
                DeliveryRecordStatus.DELIVERED
            } else {
                DeliveryRecordStatus.FAILED_BEFORE_DISPATCH
            }
        }
    }
}

/**
 * 渠道联系人候选：显示名可能重复，发送必须认稳定 ID。
 */
data class OutboundContactCandidate(
    val id: String,
    val displayName: String,
)

/** 上传/发送前给人看的附件清单项。 */
data class OutboundAttachmentPreview(
    val name: String,
    val sizeBytes: Long,
    val mimeType: String? = null,
)

/**
 * 对外发送前给人确认的内容单：平台、账号、收件人、附件与人工接管状态。
 * [confirmedKey] 是确认单上展示的那份收件身份；发送时必须与当前身份一致。
 */
data class OutboundSendConfirmation(
    val deliveryId: String,
    val platform: ChannelPlatform,
    val channelId: String,
    val accountId: String,
    val recipientId: String,
    val recipientDisplayName: String,
    val isGroup: Boolean,
    val attachments: List<OutboundAttachmentPreview> = emptyList(),
    val humanTakeoverActive: Boolean = false,
    val senderRole: OutboundSenderRole = OutboundSenderRole.ASSISTANT_AUTO,
    val confirmedKey: String? = null,
)

sealed interface OutboundConfirmationVerdict {
    data class Confirmed(val confirmationKey: String, val recipientId: String) : OutboundConfirmationVerdict

    /** 人工已接管或已手工回复：助手自动发送拦下。 */
    data object BlockedHumanTakeover : OutboundConfirmationVerdict

    /** 只给了显示名或同名联系人无法区分：必须按稳定 ID 确认。 */
    data class BlockedAmbiguousRecipient(val displayName: String, val candidateIds: List<String>) : OutboundConfirmationVerdict

    /** 确认时的对话身份（群/私聊、收件人）与发送时不一致：必须重新确认。 */
    data class BlockedConversationChanged(val confirmedKey: String, val currentKey: String) : OutboundConfirmationVerdict

    /** 窗口期内同收件人同内容已发送（平台重推或连点）。 */
    data class BlockedDuplicateDelivery(val deliveryId: String, val detail: String) : OutboundConfirmationVerdict
}

/**
 * 外发确认账本：收件身份 = 平台 + 账号 + 稳定收件人ID + 群/私聊标记，显示名不参与身份。
 *
 * 约束：
 * 1. 同名联系人各自一个身份，不因显示名相同合并；只给显示名时一律拦下。
 * 2. 群聊切私聊（或换收件人）会改变身份，旧确认单失效。
 * 3. 用户手工回复后（[markHumanReplied]），助手的自动发送一律拦下。
 * 4. 同身份同内容在窗口期内只放行一次，平台重推不会重复发出。
 */
class ChannelOutboundConfirmationGuard(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val redeliveryWindowMs: Long = 10 * 60 * 1000L,
) {
    private val humanRepliedKeys = HashSet<String>()
    private val sentDigests = HashMap<String, Long>()

    fun identityKey(
        platform: ChannelPlatform,
        channelId: String,
        accountId: String,
        recipientId: String,
        isGroup: Boolean,
    ): String = listOf(
        platform.name,
        channelId,
        accountId.trim(),
        recipientId.trim(),
        if (isGroup) "GROUP" else "PRIVATE",
    ).joinToString("|")

    fun identityKey(request: OutboundSendConfirmation): String =
        identityKey(request.platform, request.channelId, request.accountId, request.recipientId, request.isGroup)

    /** 记录该收件身份已由用户手工回复；交还助手前助手不得再自动发。 */
    fun markHumanReplied(
        platform: ChannelPlatform,
        channelId: String,
        accountId: String,
        recipientId: String,
        isGroup: Boolean,
    ): String {
        val key = identityKey(platform, channelId, accountId, recipientId, isGroup)
        humanRepliedKeys += key
        return key
    }

    fun releaseHumanReplied(key: String) {
        humanRepliedKeys.remove(key)
    }

    /** 只判定不记账：用于确认单展示前的预检。 */
    fun review(
        request: OutboundSendConfirmation,
        candidates: List<OutboundContactCandidate> = emptyList(),
    ): OutboundConfirmationVerdict {
        val recipientId = request.recipientId.trim()
        if (recipientId.isEmpty()) {
            val sameName = candidates.filter { it.displayName.trim() == request.recipientDisplayName.trim() }.map { it.id }
            return OutboundConfirmationVerdict.BlockedAmbiguousRecipient(request.recipientDisplayName, sameName)
        }
        val key = identityKey(request)
        if (request.senderRole == OutboundSenderRole.ASSISTANT_AUTO &&
            (request.humanTakeoverActive || key in humanRepliedKeys)
        ) {
            return OutboundConfirmationVerdict.BlockedHumanTakeover
        }
        val confirmed = request.confirmedKey?.takeIf { it.isNotBlank() }
        if (confirmed != null && confirmed != key) {
            return OutboundConfirmationVerdict.BlockedConversationChanged(confirmed, key)
        }
        return OutboundConfirmationVerdict.Confirmed(confirmationKey = key, recipientId = recipientId)
    }

    /** 发送前最终判定：先过 [review]，再查窗口期重复，通过后记下这次发送的内容摘要。 */
    fun authorize(
        request: OutboundSendConfirmation,
        contentDigest: String,
        candidates: List<OutboundContactCandidate> = emptyList(),
    ): OutboundConfirmationVerdict {
        val verdict = review(request, candidates)
        if (verdict !is OutboundConfirmationVerdict.Confirmed) return verdict
        val now = clock()
        val digestKey = "${verdict.confirmationKey}|${contentDigest.trim()}"
        val lastSent = sentDigests[digestKey]
        if (lastSent != null && now - lastSent < redeliveryWindowMs) {
            return OutboundConfirmationVerdict.BlockedDuplicateDelivery(
                deliveryId = request.deliveryId,
                detail = "同收件人同内容在 ${redeliveryWindowMs / 1000} 秒内已发送过",
            )
        }
        sentDigests.entries.removeAll { now - it.value >= redeliveryWindowMs }
        sentDigests[digestKey] = now
        return verdict
    }
}

