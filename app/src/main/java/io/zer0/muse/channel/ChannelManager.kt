package io.zer0.muse.channel

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * v1.0.92: 渠道管理器 — 配置 CRUD + 发送分发。
 *
 * v1 范围(发送侧):把 Muse 的文本推送到飞书 / QQ 等平台;
 * 接收侧(事件长连接 / webhook)与配置 UI、LLM 工具分步推进。
 */
class ChannelManager internal constructor(
    context: Context,
    private val senders: Map<ChannelPlatform, ChannelSender>,
    private val bindingValidator: (suspend (ChannelConfig) -> ChannelValidationResult)? = null,
    private val inboxJournal: ChannelInboxJournal = ChannelInbox.journal,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val botAvailable: suspend (String) -> Boolean = { true },
    private val mediaTransport: suspend (
        ChannelConfig,
        OutboundMedia.LocalFile,
        ManualMediaDestination,
        suspend () -> Boolean,
    ) -> Result<Unit> =
        MediaSender::sendReply,
) {

    constructor(context: Context) : this(context.applicationContext, defaultChannelSenders())

    internal constructor(context: Context, botAvailable: suspend (String) -> Boolean) :
        this(context.applicationContext, defaultChannelSenders(), botAvailable = botAvailable)

    private val appContext = context.applicationContext
    private val store = ChannelStore(File(context.filesDir, "channel_configs.json"))
    private val mutex = Mutex()
    private val deliveryLocks = Array(32) { Mutex() }
    private val manualMedia = ManualMediaStore(context.filesDir)

    /** H78：发送前核对绑定与人工接管的确认账本（渠道/账号/稳定收件人身份）。 */
    private val outboundConfirmation = ChannelOutboundConfirmationGuard()

    /** H78：未知送达结果台账（仅哈希落盘）；同一键的自动重发与并发重发会被拦下。 */
    private val unknownDeliveries = ChannelUnknownDeliveryLedger(
        file = File(context.filesDir, "channel_unknown_deliveries.json"),
        now = nowMillis,
    )

    private val _channels = MutableStateFlow<List<ChannelConfig>>(emptyList())
    val channels: StateFlow<List<ChannelConfig>> = _channels.asStateFlow()

    init {
        // 启动自检：媒体能力声明缺字段在这里就炸，不留到用户发图时。
        validateChannelCapabilities()
    }

    /** 该平台的媒体能力表。 */
    fun mediaCapabilitiesOf(platform: ChannelPlatform): io.zer0.muse.channel.MediaCapabilities = platform.capabilities.mediaCapabilities

    /** 加载持久化配置(应用启动或页面进入时调用)。 */
    suspend fun refresh() {
        mutex.withLock {
            _channels.value = store.load()
        }
    }

    internal val configReadFailed: Boolean get() = store.readFailed

    /** 新增/更新配置并持久化。 */
    suspend fun upsert(config: ChannelConfig) {
        check(writeConfig(config, expectedRouteId = null)) { "Channel configuration could not be saved" }
    }

    internal suspend fun connectNew(draft: ChannelConfig): ChannelValidationResult {
        if (store.readFailed) return bindingError(R.string.channel_settings_read_failed)
        if (!canUseOwner(draft.assistantId)) return bindingError(R.string.channel_owner_unavailable)
        val result = checkBinding(draft)
        if (!result.ok) return result
        return mutex.withLock {
            if (!canUseOwner(draft.assistantId)) return@withLock bindingError(R.string.channel_owner_unavailable)
            val current = _channels.value
            if (current.any { it.id == draft.id || (it.enabled && !it.accountDisconnected && it.hasAccountOf(draft)) }) {
                return@withLock bindingError(R.string.channel_account_already_connected)
            }
            val connected = draft.copy(
                enabled = true,
                accountDisconnected = false,
                autoReply = true,
                proactiveEnabled = false,
                groupTriggerMode = ChannelConfig.GROUP_TRIGGER_MENTION,
                botDisplayName = result.botName,
            ).withReplyRouteFrom(null, nowMillis())
            storeBinding(current + connected, result)
        }
    }

    internal suspend fun saveEditedBinding(config: ChannelConfig): ChannelValidationResult {
        val previous = channels.value.firstOrNull {
            it.id == config.id && it.replyRouteId == config.replyRouteId && it.replyPolicyVersion == config.replyPolicyVersion
        }
            ?: return bindingError(R.string.channel_reply_route_changed)
        if (config.platform != previous.platform) return bindingError(R.string.channel_reply_route_changed)
        val changed = !config.hasCredentialsOf(previous)
        if (config.assistantId != previous.assistantId && !canUseOwner(config.assistantId)) {
            return bindingError(R.string.channel_owner_unavailable)
        }
        val result = if (changed && config.credentials.isComplete()) {
            checkBinding(config).also { if (!it.ok) return it }
        } else {
            ChannelValidationResult(ok = true, botName = previous.botDisplayName)
        }
        return mutex.withLock {
            val current = _channels.value
            if (current.none { it == previous }) return@withLock bindingError(R.string.channel_reply_route_changed)
            if (config.assistantId != previous.assistantId && !canUseOwner(config.assistantId)) {
                return@withLock bindingError(R.string.channel_owner_unavailable)
            }
            if (config.enabled && current.any { it.id != config.id && it.enabled && !it.accountDisconnected && it.hasAccountOf(config) }) {
                return@withLock bindingError(R.string.channel_account_already_connected)
            }
            val edited = config.copy(
                botDisplayName = if (config.credentials.isComplete()) result.botName else "",
                accountDisconnected = if (changed) !config.credentials.isComplete() else previous.accountDisconnected,
            ).withReplyRouteFrom(previous, nowMillis())
            if (!preserveManualTakeover(previous, edited)) return@withLock bindingError(R.string.channel_binding_save_failed)
            storeBinding(current.map { if (it.id == edited.id) edited else it }, result)
        }
    }

    internal suspend fun unlinkOwner(config: ChannelConfig): ChannelValidationResult = mutex.withLock {
        val current = _channels.value
        val active = current.firstOrNull { it.id == config.id && it.replyRouteId == config.replyRouteId && it.assistantId == config.assistantId }
            ?: return@withLock bindingError(R.string.channel_reply_route_changed)
        val detached = active.copy(assistantId = "").withReplyRouteFrom(active, nowMillis())
        if (!preserveManualTakeover(active, detached)) return@withLock bindingError(R.string.channel_binding_save_failed)
        storeBinding(current.map { if (it.id == active.id) detached else it }, ChannelValidationResult(ok = true))
    }

    internal suspend fun disconnectAccount(config: ChannelConfig): ChannelValidationResult = mutex.withLock {
        val current = _channels.value
        val active = current.firstOrNull { it.id == config.id && it.replyRouteId == config.replyRouteId && it.assistantId == config.assistantId }
            ?: return@withLock bindingError(R.string.channel_reply_route_changed)
        val disconnected = active.copy(
            accountDisconnected = true,
            appId = if (active.platform == ChannelPlatform.TELEGRAM) active.telegramAccountId() else active.appId,
            appSecret = "",
            webhookEnabled = false,
            webhookVerificationToken = "",
            feishuWebhookEncryptKey = "",
            botDisplayName = "",
        ).withReplyRouteFrom(active, nowMillis())
        if (!preserveManualTakeover(active, disconnected)) return@withLock bindingError(R.string.channel_binding_save_failed)
        val result = storeBinding(current.map { if (it.id == active.id) disconnected else it }, ChannelValidationResult(ok = true))
        if (result.ok && active.platform == ChannelPlatform.QQ) QqGatewayCheckpointStore(appContext.filesDir).clear(active.replyScope)
        result
    }

    internal suspend fun setEnabled(original: ChannelConfig, enabled: Boolean): ChannelValidationResult = mutex.withLock {
        val current = _channels.value
        val active = current.firstOrNull {
            it.id == original.id && it.replyRouteId == original.replyRouteId && it.assistantId == original.assistantId
        }
            ?: return@withLock bindingError(R.string.channel_reply_route_changed)
        if (enabled && !canUseOwner(active.assistantId)) return@withLock bindingError(R.string.channel_owner_unavailable)
        if (enabled && active.accountDisconnected) return@withLock bindingError(R.string.channel_binding_incomplete)
        if (enabled && current.any { it.id != active.id && it.enabled && !it.accountDisconnected && it.hasAccountOf(active) }) {
            return@withLock bindingError(R.string.channel_account_already_connected)
        }
        val updated = active.copy(enabled = enabled).withReplyRouteFrom(active)
        storeBinding(current.map { if (it.id == active.id) updated else it }, ChannelValidationResult(ok = true))
    }

    internal suspend fun canUseOwner(botId: String): Boolean = botId.isNotBlank() && botAvailable(botId)

    private fun preserveManualTakeover(previous: ChannelConfig, next: ChannelConfig): Boolean = try {
        if (previous.replyScope != next.replyScope && previous.hasAccountOf(next)) {
            ChannelContactMetaStore.attach(appContext)
            ChannelContactMetaStore.copyManualTakeover(previous.replyScope, next.replyScope, nowMillis())
        }
        true
    } catch (error: Exception) {
        Logger.w(TAG, "Could not preserve channel takeover state (${error.javaClass.simpleName})")
        false
    }

    private suspend fun checkBinding(config: ChannelConfig): ChannelValidationResult = try {
        if (!config.credentials.isComplete()) {
            bindingError(R.string.channel_binding_incomplete)
        } else {
            (bindingValidator?.invoke(config) ?: validateStructured(config)).let {
                if (it.ok) it else bindingError(R.string.channel_binding_rejected)
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Logger.w(TAG, "Connection check failed (${error.javaClass.simpleName})")
        bindingError(R.string.channel_binding_rejected)
    }

    private suspend fun storeBinding(updated: List<ChannelConfig>, result: ChannelValidationResult): ChannelValidationResult = try {
        currentCoroutineContext().ensureActive()
        // Once IO starts, publish the same table before releasing the writer mutex.
        withContext(NonCancellable) {
            store.save(updated)
            _channels.value = updated
            result
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Logger.w(TAG, "Channel binding save failed (${error.javaClass.simpleName})")
        bindingError(R.string.channel_binding_save_failed)
    }

    private fun bindingError(message: Int): ChannelValidationResult =
        ChannelValidationResult(ok = false, errorDetail = appContext.getString(message))

    internal suspend fun upsertIfRouteCurrent(config: ChannelConfig): Boolean = writeConfig(config, expectedRouteId = config.replyRouteId)

    private suspend fun writeConfig(config: ChannelConfig, expectedRouteId: String?): Boolean = mutex.withLock {
        val previous = _channels.value.firstOrNull { it.id == config.id }
        if (expectedRouteId != null &&
            (previous == null || previous.replyRouteId != expectedRouteId || previous.replyPolicyVersion != config.replyPolicyVersion)
        ) {
            return@withLock false
        }
        val recorded = config.withReplyRouteFrom(previous, nowMillis())
        val updated = _channels.value.filterNot { it.id == config.id } + recorded
        storeBinding(updated, ChannelValidationResult(ok = true)).ok
    }

    /** 删除配置并清理运行时状态与联系人元数据。 */
    suspend fun remove(id: String) {
        val removedScope = mutex.withLock {
            val scope = _channels.value.firstOrNull { it.id == id }?.replyScope
            val updated = _channels.value.filterNot { it.id == id }
            store.save(updated)
            _channels.value = updated
            scope
        }
        ChannelRuntimeRegistry.remove(id)
        ChannelContactMetaStore.removeForChannel(removedScope ?: id)
    }

    internal suspend fun acknowledgeConversation(
        channelId: String,
        replyRouteId: String,
        assistantId: String,
        from: String,
        position: ChannelReadPosition,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val config = _channels.value.firstOrNull { it.id == channelId }
            if (configReadFailed || config?.conversationRouteOwner(replyRouteId) != assistantId || !canUseOwner(assistantId)
            ) {
                return@withLock false
            }
            ChannelConversationStore.acknowledgeRead(channelReplyScope(channelId, replyRouteId), from, position)
        }
    }

    internal suspend fun setConversationTakeover(
        route: ManualMediaRoute,
        assistantId: String,
        paused: Boolean,
    ): ChannelValidationResult = withContext(Dispatchers.IO) {
        deliveryLock(route.channelId, route.target).withLock {
            mutex.withLock configLock@{
                val config = _channels.value.firstOrNull { it.id == route.channelId }
                if (configReadFailed || config == null || !config.acceptsReplyRoute(route.replyRouteId, automatic = true) ||
                    config.assistantId != assistantId || !canUseOwner(assistantId) || !ChannelPolicy.allows(config, route.target)
                ) {
                    return@configLock bindingError(R.string.channel_reply_route_changed)
                }
                if (!ChannelContactMetaStore.setAiPaused(config.replyScope, route.target, paused)) {
                    return@configLock bindingError(R.string.channel_binding_save_failed)
                }
                ChannelValidationResult(ok = true)
            }
        }
    }

    /**
     * 向指定渠道发送文本;所有失败都收敛为结果对象,不抛异常。
     *
     * [targetOverride] 供自动回复"回发到消息来源"使用(见 [ChannelSender.sendText])。
     */
    suspend fun sendText(channelId: String, text: String, targetOverride: String? = null): ChannelSendResult =
        sendTextWithOptions(channelId, text, ChannelSendOptions(targetOverride = targetOverride))

    /** v2.6.23(C1): 本层能确定的发送目标:显式 override 优先,否则渠道默认目标。 */
    private fun sendTarget(config: ChannelConfig, targetOverride: String?): String =
        targetOverride?.trim()?.takeIf { it.isNotEmpty() } ?: config.targetId.trim()

    /** 目标不可见(WeClaw 信用 reply token)时不在这里拦 — 入站闸已覆盖,空串误判成 allowlist 不命中是错的。 */
    private fun policyAllowsAtSend(config: ChannelConfig, targetOverride: String?): Boolean {
        val target = sendTarget(config, targetOverride)
        return target.isEmpty() || ChannelPolicy.allows(config, target)
    }

    internal suspend fun sendTextWithOptions(channelId: String, text: String, options: ChannelSendOptions): ChannelSendResult {
        val defaultTarget = channels.value.firstOrNull { it.id == channelId }?.targetId.orEmpty()
        val target = options.targetOverride?.takeIf(String::isNotBlank) ?: defaultTarget
        return deliveryLock(channelId, target).withLock { sendSerializedText(channelId, text, options) }
    }

    private fun deliveryLock(channelId: String, target: String): Mutex {
        val index = Math.floorMod(31 * channelId.hashCode() + target.trim().hashCode(), deliveryLocks.size)
        return deliveryLocks[index]
    }

    private suspend fun sendSerializedText(channelId: String, text: String, options: ChannelSendOptions): ChannelSendResult {
        val config = _channels.value.firstOrNull { it.id == channelId }
        val sender = config?.let { senders[it.platform] }
        val target = config?.let { sendTarget(it, options.targetOverride) }.orEmpty()
        val result = when {
            options.expectedReplyRouteId != null && !config.acceptsReplyRoute(options.expectedReplyRouteId, options.automaticReply) ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_route_changed), replyRouteChanged = true)
            options.expectedReplyPolicyVersion != null && options.expectedReplyPolicyVersion != config?.replyPolicyVersion ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_route_changed), replyRouteChanged = true)
            config == null -> ChannelSendResult(false, "渠道不存在: $channelId")
            config.accountDisconnected -> ChannelSendResult(
                false,
                appContext.getString(R.string.channel_account_disconnected),
                permanent = true,
            )
            !config.enabled -> ChannelSendResult(false, "渠道已停用: ${config.name.ifBlank { channelId }}")
            !canUseOwner(
                config.assistantId,
            ) -> ChannelSendResult(false, appContext.getString(R.string.channel_owner_unavailable), permanent = true)
            options.automaticReply && takeoverBlocksDelivery(config, options) ->
                ChannelSendResult(false, appContext.getString(R.string.channel_chat_takeover_paused), permanent = true)
            (options.automaticReply || options.manualReply) && config.platform == ChannelPlatform.QQ &&
                (options.sourceEventIdOverride.isNullOrBlank() || options.sourceEventSequenceOverride != 1) ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_source_unavailable))
            (options.automaticReply || options.manualReply) &&
                (config.platform == ChannelPlatform.DINGTALK || config.platform == ChannelPlatform.WECLAW) &&
                options.contextTokenOverride.isNullOrBlank() ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_source_unavailable))
            !options.automaticReply && !options.manualReply &&
                (!config.proactiveEnabled || !config.platform.capabilities.proactive) ->
                ChannelSendResult(false, appContext.getString(R.string.channel_proactive_disabled))
            !options.automaticReply && !options.manualReply &&
                (config.targetId.isBlank() || sendTarget(config, options.targetOverride) != config.targetId.trim()) ->
                ChannelSendResult(false, appContext.getString(R.string.channel_proactive_target_required))
            options.replyDeadlineMillis != null && nowMillis() >= options.replyDeadlineMillis ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_source_unavailable), permanent = true)
            text.isBlank() -> ChannelSendResult(false, "发送内容为空")
            sender == null -> ChannelSendResult(false, "平台未支持: ${config.platform}")
            // v2.6.23(C1): 出站策略。只对「这里能确定的目标」判定:
            //  - 工具/手动发送一定有 targetOverride 或 config.targetId → 判;
            //  - WeClaw 回信用的是入站 context token,目标在本层不可见 → 交给入站那道闸
            //    (ChannelAutoReply),不在这里误拦成"目标是空串"。
            !policyAllowsAtSend(config, options.targetOverride) ->
                ChannelSendResult(false, ChannelPolicy.blockReason(config, sendTarget(config, options.targetOverride)))
            _channels.value.none { it == config } ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_route_changed), replyRouteChanged = true)
            options.requireTakeover && needsTakeover(config, sendTarget(config, options.targetOverride)) ->
                mediaError(R.string.ui107_channels_takeover_required)
            options.pauseBeforeSend && !ChannelContactMetaStore.setAiPaused(config.replyScope, sendTarget(config, options.targetOverride), true) ->
                mediaError(R.string.channel_binding_save_failed)
            else -> {
                val digest = ChannelUnknownDeliveryLedger.deliveryDigest(
                    platform = config.platform,
                    channelId = config.id,
                    accountId = config.assistantId,
                    target = target,
                    text = text,
                )
                // H78：自动回复先原子占位；之前结果未知或已有同内容在途都拒绝，防重发。
                val claim = if (options.automaticReply) unknownDeliveries.tryBeginAutomatic(digest) else UnknownDeliveryClaim.Accepted
                if (claim != UnknownDeliveryClaim.Accepted) {
                    ChannelSendResult(
                        false,
                        appContext.getString(R.string.channel_reply_delivery_unknown),
                        deliveryUncertain = true,
                        permanent = true,
                    )
                } else {
                    val blocked = outboundBindingBlock(config, options, target)
                    if (blocked != null) {
                        unknownDeliveries.releaseInFlight(digest)
                        blocked
                    } else {
                        val delivered = try {
                            sender.sendText(
                                config,
                                text,
                                options.targetOverride,
                                options.contextTokenOverride,
                                options.sourceEventIdOverride,
                                options.sourceEventSequenceOverride,
                            ).fold(
                                onSuccess = { ChannelSendResult(true, "已发送到 ${config.name.ifBlank { config.platform.name }}") },
                                onFailure = { error ->
                                    if (error is kotlinx.coroutines.CancellationException) throw error
                                    val cause = generateSequence(error) { it.cause }.take(8).filterIsInstance<ChannelHttpFailure>().firstOrNull()
                                    Logger.w(TAG, "Channel delivery failed (${config.platform}, status=${cause?.status}, ${error.javaClass.simpleName})")
                                    val rejected = cause?.status in setOf(400, 401, 403, 404, 410, 422) || error is WeClawSessionExpired
                                    ChannelSendResult(
                                        false,
                                        error.message ?: "发送失败",
                                        deliveryUncertain = error.isUncertainChannelDelivery(),
                                        permanent = rejected,
                                        retryAfterMillis = cause?.takeIf { it.status == 429 }?.let { it.retryAfterMillis ?: 5_000L },
                                    )
                                },
                            )
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            unknownDeliveries.releaseInFlight(digest)
                            throw cancelled
                        }
                        unknownDeliveries.settle(digest, resultUnknown = delivered.deliveryUncertain, resultOk = delivered.ok)
                        delivered
                    }
                }
            }
        }
        return result
    }

    /** H78：发送前核对绑定与人工接管（只验证，不改用户已有自动回复设置）。 */
    private fun outboundBindingBlock(config: ChannelConfig, options: ChannelSendOptions, target: String): ChannelSendResult? {
        if (target.isBlank()) return null
        val isGroup = ChannelContactMetaStore.get(config.replyScope, target)?.isGroup == true || target.startsWith("group:")
        val request = OutboundSendConfirmation(
            deliveryId = UUID.randomUUID().toString(),
            platform = config.platform,
            channelId = config.id,
            accountId = config.assistantId,
            recipientId = target,
            recipientDisplayName = "",
            isGroup = isGroup,
            humanTakeoverActive = options.automaticReply && takeoverBlocksDelivery(config, options),
            senderRole = if (options.automaticReply) OutboundSenderRole.ASSISTANT_AUTO else OutboundSenderRole.HUMAN_OPERATOR,
        )
        return when (outboundConfirmation.review(request)) {
            is OutboundConfirmationVerdict.Confirmed -> null
            OutboundConfirmationVerdict.BlockedHumanTakeover ->
                ChannelSendResult(false, appContext.getString(R.string.channel_chat_takeover_paused), permanent = true)
            is OutboundConfirmationVerdict.BlockedAmbiguousRecipient ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_source_unavailable), permanent = true)
            is OutboundConfirmationVerdict.BlockedConversationChanged ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_route_changed), replyRouteChanged = true)
            is OutboundConfirmationVerdict.BlockedDuplicateDelivery ->
                ChannelSendResult(false, appContext.getString(R.string.channel_reply_delivery_unknown), deliveryUncertain = true, permanent = true)
        }
    }

    private fun needsTakeover(config: ChannelConfig, target: String): Boolean =
        config.autoReply && ChannelContactMetaStore.get(config.replyScope, target)?.aiPaused != true

    private fun takeoverBlocksDelivery(config: ChannelConfig, options: ChannelSendOptions): Boolean {
        val target = sendTarget(config, options.targetOverride)
        if (ChannelContactMetaStore.allowsPauseReceipt(config.replyScope, target, options.pauseReceiptId)) return false
        val receivedAt = options.automaticInboundReceivedAt
        return if (receivedAt == null) {
            ChannelContactMetaStore.isAiPaused(config.replyScope, target)
        } else {
            ChannelContactMetaStore.blocksAutomaticReply(config.replyScope, target, receivedAt)
        }
    }

    internal suspend fun sendWorkflowFile(
        channelId: String,
        routeId: String,
        file: ChannelOutgoingFile,
        canSend: suspend () -> Boolean,
    ): ChannelSendResult {
        val config = _channels.value.firstOrNull { it.id == channelId }
        suspend fun current(): Boolean {
            val live = _channels.value.firstOrNull { it.id == channelId }
            return live != null && live.platform == config?.platform && live.acceptsReplyRoute(routeId, automatic = true) &&
                canUseOwner(live.assistantId) &&
                ChannelPolicy.allows(live, file.target) && canSend()
        }
        val routeError = appContext.getString(R.string.channel_reply_route_changed)
        if (config == null || !current()) return ChannelSendResult(false, routeError, replyRouteChanged = true)
        val sender = senders[config.platform]
        val result = when (sender) {
            is FeishuChannelSender -> if (isFeishuWorkflowOpenId(file.target)) {
                sender.sendWorkflowFile(config, file, ::current)
            } else {
                Result.failure(IllegalArgumentException("Feishu workflow files require a personal Open ID"))
            }
            is WeClawChannelSender -> WeClawClient.sendWorkflowFile(config, file, ::current)
            else -> Result.failure(IllegalArgumentException("Channel does not support workflow files"))
        }
        return result.fold(
            onSuccess = { ChannelSendResult(true, "") },
            onFailure = { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                Logger.w(TAG, "Workflow file send failed: ${error.javaClass.simpleName}")
                val routeChanged = error is ChannelWorkflowFileRouteChanged
                ChannelSendResult(
                    false,
                    if (routeChanged) routeError else appContext.getString(R.string.channel_workflow_file_send_failed),
                    replyRouteChanged = routeChanged,
                    deliveryUncertain = error.isUncertainChannelDelivery(),
                )
            },
        )
    }

    /**
     * 人工接管回发（文本或本地图片）：走同一出站策略与发送管线，成功后同步记入会话台账与防回声账本。
     */
    suspend fun sendManualReply(
        channelId: String,
        targetId: String,
        text: String,
        localImagePath: String = "",
        expectedReplyRouteId: String? = null,
        /**
         * 人工回复成功后是否把该会话切到 AI 暂停。
         *
         * 接管聊天页必须为 true：用户刚亲自说过话，自动回复再抢一句就是事故。
         * 配置向导的欢迎语不是接管，显式传 false，避免新渠道刚建好就被暂停。
         */
        pauseAutoReply: Boolean = true,
        requireTakeover: Boolean = false,
    ): ChannelSendResult {
        if (localImagePath.isNotBlank()) {
            val route = expectedReplyRouteId ?: _channels.value.firstOrNull { it.id == channelId }?.replyRouteId
                ?: return ChannelSendResult(false, appContext.getString(R.string.channel_reply_route_changed))
            return sendManualMedia(
                ManualMediaRoute(channelId, route, targetId.trim()),
                UUID.randomUUID().toString(),
                text,
                OutboundMedia.LocalFile(MediaKind.IMAGE, localImagePath, File(localImagePath).name, "image/jpeg"),
                requireTakeover = requireTakeover,
            )
        }
        val cleanedText = text.trim()
        if (cleanedText.isBlank()) {
            return ChannelSendResult(false, "发送内容为空")
        }
        val config = _channels.value.firstOrNull { it.id == channelId }
            ?: return ChannelSendResult(false, "渠道不存在: $channelId")
        if (!config.hasActiveBinding) return ChannelSendResult(false, appContext.getString(R.string.channel_owner_unavailable))
        if (!canUseOwner(config.assistantId)) return ChannelSendResult(false, appContext.getString(R.string.channel_owner_unavailable))
        if (expectedReplyRouteId != null && !config.acceptsReplyRoute(expectedReplyRouteId, automatic = false)) {
            return ChannelSendResult(false, appContext.getString(R.string.channel_reply_route_changed), replyRouteChanged = true)
        }
        val target = targetId.trim().ifBlank { config.targetId.trim() }
        if (target.isBlank() && !config.platform.capabilities.requiresRecentInbound) {
            return ChannelSendResult(false, "未指定发送目标")
        }
        if (target.isNotEmpty() && !ChannelPolicy.allows(config, target)) {
            return ChannelSendResult(false, ChannelPolicy.blockReason(config, target))
        }
        val qqSource = if (config.platform == ChannelPlatform.QQ) {
            inboxJournal.reserveQqManualReply(config, target)
                ?: return ChannelSendResult(false, appContext.getString(R.string.channel_reply_source_unavailable))
        } else {
            null
        }

        val replyToken = when (config.platform) {
            ChannelPlatform.DINGTALK -> DingtalkSessionCache.get(config.replyScope, target)
            ChannelPlatform.WECLAW -> WeClawContextCache.get(config.replyScope, target)
            ChannelPlatform.FEISHU, ChannelPlatform.QQ, ChannelPlatform.TELEGRAM -> null
        }
        val textResult = sendTextWithOptions(
            channelId,
            cleanedText,
            ChannelSendOptions(
                targetOverride = target.ifBlank { null },
                contextTokenOverride = replyToken,
                expectedReplyRouteId = config.replyRouteId,
                manualReply = true,
                pauseBeforeSend = pauseAutoReply && target.isNotBlank(),
                requireTakeover = requireTakeover,
                sourceEventIdOverride = (qqSource ?: inboxJournal.latestAnchoredMessage(config, target))?.anchor?.messageId,
                sourceEventSequenceOverride = qqSource?.let { 1 },
                replyDeadlineMillis = qqSource?.let(ChannelReplyWindow::deadline),
            ),
        )
        if (qqSource != null && !textResult.deliveryUncertain) {
            inboxJournal.settleQqManualReply(qqSource.dispatchId, confirmed = textResult.ok)
        }
        if (!textResult.ok) return textResult
        ChannelRelayLedger.recordSent(config.replyScope, cleanedText, System.currentTimeMillis())

        if (target.isNotBlank()) {
            ChannelConversationStore.appendTurn(
                channelId = config.replyScope,
                from = target,
                turn = ChannelConversationStore.Turn(
                    role = "assistant",
                    text = cleanedText,
                    source = "manual",
                ),
            )
        }
        return ChannelSendResult(true, "已发送")
    }

    internal suspend fun manualMediaStatus(route: ManualMediaRoute): ManualMediaAction? =
        deliveryLock(route.channelId, route.target).withLock {
            val action = manualMedia.load(route) ?: return@withLock null
            recordManualAcceptances(route, action).takeUnless { it.stage == ManualMediaStage.DONE }
        }

    internal suspend fun dismissManualMedia(route: ManualMediaRoute, id: String): Boolean =
        deliveryLock(route.channelId, route.target).withLock {
            val current = manualMedia.load(route)?.takeIf { it.id == id } ?: return@withLock false
            recordManualAcceptances(route, current)
            manualMedia.discard(route)
            true
        }

    internal suspend fun sendManualMedia(
        route: ManualMediaRoute,
        id: String,
        text: String = "",
        attachment: OutboundMedia.LocalFile? = null,
        requireTakeover: Boolean = false,
    ): ChannelSendResult = deliveryLock(route.channelId, route.target).withLock {
        try {
            sendManualMediaLocked(route, id, text, attachment, requireTakeover)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "Manual media state update failed (${error.javaClass.simpleName})")
            mediaError(R.string.channel_manual_media_storage)
        }
    }

    private fun mediaError(resource: Int, unknown: Boolean = false): ChannelSendResult =
        ChannelSendResult(false, appContext.getString(resource), deliveryUncertain = unknown)

    private suspend fun sendManualMediaLocked(
        route: ManualMediaRoute,
        id: String,
        text: String,
        attachment: OutboundMedia.LocalFile?,
        requireTakeover: Boolean,
    ): ChannelSendResult {
        val generation = io.zer0.common.ProcessWriteGate.generation
        val config = _channels.value.firstOrNull { it.id == route.channelId }
            ?: return mediaError(R.string.channel_reply_route_changed)
        suspend fun current(): Boolean {
            val live = _channels.value.firstOrNull { it.id == route.channelId }
            return !io.zer0.common.ProcessWriteGate.restoring && io.zer0.common.ProcessWriteGate.generation == generation &&
                live != null && live.acceptsReplyRoute(route.replyRouteId, automatic = false) &&
                live.replyPolicyVersion == config.replyPolicyVersion && live.assistantId == config.assistantId &&
                canUseOwner(live.assistantId) && route.target.isNotBlank() && ChannelPolicy.allows(live, route.target)
        }
        if (!current()) return mediaError(R.string.channel_reply_route_changed)
        if (requireTakeover && needsTakeover(config, route.target)) return mediaError(R.string.ui107_channels_takeover_required)
        val previous = manualMedia.load(route)
        var action = if (previous?.id == id) {
            previous
        } else {
            if (previous != null && previous.stage != ManualMediaStage.DONE) {
                return mediaError(R.string.channel_manual_media_previous)
            }
            if (attachment == null) return mediaError(R.string.channel_manual_media_previous)
            if (!config.platform.acceptsManualMedia(attachment.kind, attachment.mimeType)) {
                return mediaError(R.string.channel_manual_media_unsupported)
            }
            val source = inboxJournal.latestAnchoredMessage(config, route.target)
                ?.takeUnless { ChannelReplyWindow.expired(it, nowMillis()) }
                ?: return mediaError(R.string.channel_reply_source_unavailable)
            val messageId = source.anchor?.messageId?.takeIf(String::isNotBlank)
                ?: return mediaError(R.string.channel_reply_source_unavailable)
            val encryptedContext = if (config.platform == ChannelPlatform.WECLAW) {
                if (source.isGroup) return mediaError(R.string.channel_manual_media_unsupported)
                val token = restoreWeClawReplyContextToken(source.encryptedReplyContextToken)
                    ?: WeClawContextCache.get(config.replyScope, route.target, messageId)
                    ?: return mediaError(R.string.channel_reply_source_unavailable)
                protectWeClawReplyContextToken(token)
            } else {
                ""
            }
            val copied = manualMedia.copyAttachment(attachment, id, config.platform.manualMediaLimit(attachment.kind))
                ?: return mediaError(R.string.channel_manual_media_pick_failed)
            ManualMediaAction(
                id, config.assistantId, config.replyPolicyVersion, messageId, ChannelReplyWindow.deadline(source),
                safeChannelFileName(
                    attachment.fileName,
                ).ifBlank { "attachment" },
                attachment.mimeType, attachment.kind.name, copied.name, text.trim(),
                encryptedContext = encryptedContext,
            ).also { manualMedia.save(route, it) }
        }
        if (action.stage == ManualMediaStage.DONE) {
            recordManualAcceptances(route, action)
            return ChannelSendResult(true, "")
        }
        if (action.awaitingReceipt) return mediaError(R.string.channel_manual_media_unknown, unknown = true)
        if (action.stage == ManualMediaStage.BLOCKED || action.owner != config.assistantId ||
            action.policyVersion != config.replyPolicyVersion || nowMillis() >= action.deadline
        ) {
            manualMedia.save(route, action.copy(stage = ManualMediaStage.BLOCKED, encryptedContext = ""))
            return mediaError(R.string.channel_reply_source_unavailable)
        }
        if (nowMillis() < action.retryAfter) return mediaError(R.string.channel_manual_media_wait)
        val replyContext = if (config.platform == ChannelPlatform.WECLAW) {
            restoreWeClawReplyContextToken(action.encryptedContext)
                ?: return mediaError(R.string.channel_reply_source_unavailable)
        } else {
            null
        }
        if (action.stage == ManualMediaStage.ATTACHMENT_READY) {
            val file = manualMedia.attachment(action)
            if (file == null) {
                manualMedia.save(route, action.copy(stage = ManualMediaStage.BLOCKED, encryptedContext = ""))
                return mediaError(R.string.channel_attachment_missing)
            }
            val local = OutboundMedia.LocalFile(MediaKind.valueOf(action.kind), file.path, action.name, action.mime)
            if (!config.platform.acceptsManualMedia(local.kind, local.mimeType) || file.length() !in 1..config.platform.manualMediaLimit(local.kind)) {
                return mediaError(R.string.channel_manual_media_pick_failed)
            }
            if (!ChannelContactMetaStore.setAiPaused(config.replyScope, route.target, true)) {
                return mediaError(R.string.channel_binding_save_failed)
            }
            val ready = action
            manualMedia.save(route, ready.copy(stage = ManualMediaStage.ATTACHMENT_SENDING))
            val result = mediaTransport(
                config,
                local,
                ManualMediaDestination(route.target, ready.sourceMessageId, ready.id, replyContext),
            ) { current() && nowMillis() < ready.deadline }
            result.exceptionOrNull()?.let { error ->
                if (error is CancellationException) throw error
                val http = generateSequence(error) { it.cause }.take(8).filterIsInstance<ChannelHttpFailure>().firstOrNull()
                if (error.isUncertainChannelDelivery()) return mediaError(R.string.channel_manual_media_unknown, unknown = true)
                val blocked = http?.status in setOf(400, 401, 403, 404, 410, 422) || error is ChannelWorkflowFileRouteChanged || error is WeClawSessionExpired
                val retry = http?.takeIf { it.status == 429 }?.let { nowMillis() + (it.retryAfterMillis ?: 5_000) } ?: 0L
                manualMedia.save(
                    route,
                    ready.copy(
                        stage = if (blocked) ManualMediaStage.BLOCKED else ManualMediaStage.ATTACHMENT_READY,
                        retryAfter = retry,
                        encryptedContext = ready.encryptedContext.takeUnless { blocked }.orEmpty(),
                    ),
                )
                return mediaError(R.string.channel_manual_media_attachment_failed)
            }
            action = ready.copy(
                stage = if (ready.text.isBlank()) ManualMediaStage.DONE else ManualMediaStage.TEXT_READY,
                attachmentAccepted = true,
                retryAfter = 0,
                encryptedContext = ready.encryptedContext.takeIf { ready.text.isNotBlank() }.orEmpty(),
            )
            manualMedia.save(route, action)
        }

        action = recordManualAcceptances(route, action)
        if (action.stage == ManualMediaStage.DONE) return ChannelSendResult(true, "")
        if (!current() || nowMillis() >= action.deadline) {
            manualMedia.save(route, action.copy(stage = ManualMediaStage.BLOCKED, encryptedContext = ""))
            return mediaError(R.string.channel_reply_route_changed)
        }
        manualMedia.save(route, action.copy(stage = ManualMediaStage.TEXT_SENDING))
        val sent = sendSerializedText(
            config.id,
            action.text,
            ChannelSendOptions(
                targetOverride = route.target,
                sourceEventIdOverride = action.sourceMessageId,
                contextTokenOverride = replyContext,
                expectedReplyRouteId = route.replyRouteId,
                expectedReplyPolicyVersion = action.policyVersion,
                manualReply = true,
                pauseBeforeSend = true,
                replyDeadlineMillis = action.deadline,
            ),
        )
        if (sent.deliveryUncertain) return mediaError(R.string.channel_manual_media_unknown, unknown = true)
        if (!sent.ok) {
            manualMedia.save(
                route,
                action.copy(
                    stage = if (sent.permanent || sent.replyRouteChanged) ManualMediaStage.BLOCKED else ManualMediaStage.TEXT_READY,
                    retryAfter = sent.retryAfterMillis?.let { nowMillis() + it } ?: 0,
                    encryptedContext = action.encryptedContext.takeUnless { sent.permanent || sent.replyRouteChanged }.orEmpty(),
                ),
            )
            return mediaError(R.string.channel_manual_media_partial)
        }
        val completed = action.copy(stage = ManualMediaStage.DONE, encryptedContext = "")
        manualMedia.save(route, completed)
        ChannelRelayLedger.recordSent(config.replyScope, action.text, nowMillis())
        recordManualAcceptances(route, completed)
        return ChannelSendResult(true, "")
    }

    private suspend fun recordManualAcceptances(route: ManualMediaRoute, action: ManualMediaAction): ManualMediaAction {
        var updated = action
        if (action.attachmentAccepted && !action.attachmentHistorySaved) {
            recordManualAttachment(route, action)
            updated = updated.copy(attachmentHistorySaved = true)
            manualMedia.save(route, updated)
        }
        if (action.stage == ManualMediaStage.DONE && action.text.isNotBlank() && !action.textHistorySaved) {
            ChannelConversationStore.appendTurn(
                channelReplyScope(route.channelId, route.replyRouteId),
                route.target,
                ChannelConversationStore.Turn(role = "assistant", text = action.text, source = "manual", dispatchId = "${action.id}-text"),
            )
            updated = updated.copy(textHistorySaved = true, text = "")
            manualMedia.save(route, updated)
        }
        return updated
    }

    private fun recordManualAttachment(route: ManualMediaRoute, action: ManualMediaAction) {
        val file = manualMedia.attachment(action)
        ChannelConversationStore.appendTurn(
            channelReplyScope(route.channelId, route.replyRouteId),
            route.target,
            ChannelConversationStore.Turn(
                role = "assistant",
                text = if (file == null) action.name else "",
                mediaKind = when (MediaKind.valueOf(action.kind)) {
                    MediaKind.IMAGE -> "image"
                    MediaKind.DOCUMENT -> "file"
                    MediaKind.AUDIO -> "audio"
                    MediaKind.VIDEO -> "video"
                },
                mediaPath = file?.path.orEmpty(),
                source = "manual",
                dispatchId = "${action.id}-attachment",
            ),
        )
    }

    /**
     * 结构化凭证校验：返回识别到的机器人展示名与可读摘要，不再泄露开发术语。
     */
    suspend fun validateStructured(config: ChannelConfig): ChannelValidationResult = withContext(Dispatchers.IO) {
        when (config.platform) {
            ChannelPlatform.FEISHU -> runCatching { FeishuChannelSender().fetchToken(config) }.fold(
                onSuccess = {
                    ChannelValidationResult(ok = true, botName = config.name, summary = "凭证有效，可建立飞书连接")
                },
                onFailure = { e ->
                    ChannelValidationResult(ok = false, errorDetail = e.message ?: "飞书凭据校验失败")
                },
            )
            ChannelPlatform.QQ -> QqClient.fetchAccessToken(config.appId.trim(), config.appSecret.trim()).fold(
                onSuccess = {
                    ChannelValidationResult(ok = true, botName = config.name, summary = "凭证有效，可连接 QQ 机器人")
                },
                onFailure = { e ->
                    ChannelValidationResult(ok = false, errorDetail = e.message ?: "QQ 凭据校验失败")
                },
            )
            ChannelPlatform.DINGTALK ->
                DingtalkClient
                    .fetchAccessToken(config.appId.trim(), config.appSecret.trim(), config.dingtalkApiBase)
                    .fold(
                        onSuccess = {
                            ChannelValidationResult(ok = true, botName = config.name, summary = "凭证有效，可接入钉钉应用")
                        },
                        onFailure = { e ->
                            ChannelValidationResult(ok = false, errorDetail = e.message ?: "钉钉凭据校验失败")
                        },
                    )
            ChannelPlatform.TELEGRAM -> TelegramClient.getMe(config.appSecret.trim()).fold(
                onSuccess = { botHandle ->
                    ChannelValidationResult(ok = true, botName = botHandle, summary = "已识别机器人 $botHandle")
                },
                onFailure = { e ->
                    ChannelValidationResult(ok = false, errorDetail = e.message ?: "Bot Token 校验失败")
                },
            )
            ChannelPlatform.WECLAW -> ChannelValidationResult(
                ok = config.appSecret.isNotBlank(),
                botName = config.name,
                summary = if (config.appSecret.isNotBlank()) "微信扫码凭据就绪" else "请先扫码绑定微信",
                errorDetail = if (config.appSecret.isBlank()) "尚未完成微信扫码绑定" else "",
            )
        }
    }

    /** 兼容旧调用方：委托给 [validateStructured]。 */
    suspend fun validate(config: ChannelConfig): Result<String> {
        val structured = validateStructured(config)
        return if (structured.ok) {
            Result.success(structured.summary.ifBlank { structured.botName })
        } else {
            Result.failure(IllegalStateException(structured.errorDetail.ifBlank { "校验失败" }))
        }
    }

    companion object {
        private const val TAG = "ChannelManager"
    }
}

private fun defaultChannelSenders(): Map<ChannelPlatform, ChannelSender> = mapOf(
    ChannelPlatform.FEISHU to FeishuChannelSender(),
    ChannelPlatform.QQ to QqChannelSender(),
    ChannelPlatform.WECLAW to WeClawChannelSender(),
    ChannelPlatform.TELEGRAM to TelegramChannelSender(),
    ChannelPlatform.DINGTALK to DingtalkChannelSender(),
)

internal data class ChannelSendOptions(
    val targetOverride: String? = null,
    val contextTokenOverride: String? = null,
    val sourceEventIdOverride: String? = null,
    val sourceEventSequenceOverride: Int? = null,
    val expectedReplyRouteId: String? = null,
    val expectedReplyPolicyVersion: String? = null,
    val automaticReply: Boolean = false,
    val manualReply: Boolean = false,
    val pauseBeforeSend: Boolean = false,
    val pauseReceiptId: String = "",
    val replyDeadlineMillis: Long? = null,
    val automaticInboundReceivedAt: Long? = null,
    val requireTakeover: Boolean = false,
)

private fun ChannelConfig.hasCredentialsOf(previous: ChannelConfig): Boolean =
    platform == previous.platform && credentials == previous.credentials &&
        (platform != ChannelPlatform.QQ || qqEnvironment == previous.qqEnvironment) &&
        (platform != ChannelPlatform.WECLAW || (appId == previous.appId && apiBaseUrl == previous.apiBaseUrl))

private fun ChannelConfig.hasAccountOf(other: ChannelConfig): Boolean {
    if (platform != other.platform) return false
    return when (platform) {
        ChannelPlatform.TELEGRAM -> telegramAccountId().let {
            it.isNotBlank() && it == other.telegramAccountId()
        }
        ChannelPlatform.FEISHU -> region == other.region && appId.isNotBlank() && appId == other.appId
        ChannelPlatform.QQ -> qqEnvironment == other.qqEnvironment && appId.isNotBlank() && appId == other.appId
        ChannelPlatform.DINGTALK, ChannelPlatform.WECLAW -> appId.isNotBlank() && appId == other.appId
    }
}

private fun ChannelConfig.telegramAccountId(): String = appSecret.substringBefore(':').ifBlank { appId }

internal fun ChannelConfig.withReplyRouteFrom(previous: ChannelConfig?, nowMillis: Long = System.currentTimeMillis()): ChannelConfig {
    val unchanged = previous != null && hasCredentialsOf(previous) &&
        assistantId == previous.assistantId && accountDisconnected == previous.accountDisconnected
    val routeId = if (previous != null && unchanged) {
        previous.replyRouteId
    } else {
        UUID.randomUUID().toString()
    }
    val version = if (previous != null && previous.replyPolicy() == replyPolicy()) {
        previous.replyPolicyVersion
    } else {
        UUID.randomUUID().toString()
    }
    val archives = if (previous != null && !unchanged) {
        (previous.historicalReplyRoutes + ChannelRouteArchive(previous.replyRouteId, previous.assistantId)).distinctBy { it.routeId }
    } else {
        previous?.historicalReplyRoutes.orEmpty()
    }
    val cutover = when {
        previous == null -> 0L
        unchanged -> previous.replyRouteActivatedAt
        else -> nowMillis
    }
    val created = if (previous == null && createdAt == 0L) nowMillis else createdAt
    return copy(
        createdAt = created,
        replyRouteId = routeId,
        replyPolicyVersion = version,
        historicalReplyRoutes = archives,
        replyRouteActivatedAt = cutover,
    )
}

private fun ChannelConfig.replyPolicy(): ChannelConfig = copy(
    name = "",
    botDisplayName = "",
    webhookVerificationToken = "",
    feishuWebhookEncryptKey = "",
    webhookEnabled = false,
    targetId = "",
    targetType = "",
    proactiveEnabled = false,
    replyRouteId = "",
    replyPolicyVersion = "",
    historicalReplyRoutes = emptyList(),
    replyRouteActivatedAt = 0L,
    createdAt = 0L,
)

internal fun ChannelConfig.conversationRouteOwner(routeId: String): String? =
    if (replyRouteId == routeId) assistantId else historicalReplyRoutes.firstOrNull { it.routeId == routeId }?.botId

internal fun ChannelConfig.canViewConversationRoute(routeId: String): Boolean =
    conversationRouteOwner(routeId) == assistantId && (replyRouteId == routeId || assistantId.isNotBlank())

internal fun ChannelConfig?.acceptsReplyRoute(routeId: String, automatic: Boolean): Boolean =
    this != null && hasActiveBinding && (!automatic || autoReply) && replyRouteId == routeId

internal class ChannelTokenRequestFailed(cause: Throwable) : IllegalStateException(cause.message, cause)

internal data class ChannelOutgoingFile(
    val target: String,
    val name: String,
    val bytes: ByteArray,
    val dispatchId: String,
    val replyContextToken: String?,
)

internal class ChannelWorkflowFileRouteChanged : IllegalStateException("Workflow file route no longer authorized")

internal class ChannelWorkflowFilePreparationFailed(cause: Throwable) : IllegalStateException("Workflow file upload failed", cause)

internal inline fun <T> workflowFilePreparation(action: () -> T): T = try {
    action()
} catch (error: Exception) {
    if (error is kotlinx.coroutines.CancellationException || error is ChannelWorkflowFileRouteChanged) throw error
    throw ChannelWorkflowFilePreparationFailed(error)
}

internal class ChannelDeliveryUnconfirmed(cause: Throwable? = null) :
    IllegalStateException("Channel did not return a readable delivery receipt", cause)

internal fun channelDeliveryObject(body: String): kotlinx.serialization.json.JsonObject =
    runCatching { io.zer0.common.AppJson.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject }
        .getOrElse { throw ChannelDeliveryUnconfirmed(it) } ?: throw ChannelDeliveryUnconfirmed()

internal fun Throwable.isUncertainChannelDelivery(): Boolean {
    val chain = generateSequence(this) { it.cause }.take(8).toList()
    if (chain.any { it is ChannelTokenRequestFailed || it is ChannelWorkflowFilePreparationFailed }) return false
    if (chain.any {
            it is java.net.ConnectException || it is java.net.UnknownHostException ||
                it is javax.net.ssl.SSLHandshakeException
        }
    ) {
        return false
    }
    return chain.any {
        val status = (it as? ChannelHttpFailure)?.status
            ?: it.message?.takeIf { message -> message.startsWith("HTTP ") }?.drop(5)?.take(3)?.toIntOrNull()
        it is java.io.IOException || it is ChannelDeliveryUnconfirmed || status == 408 || (status != null && status in 500..599)
    }
}
