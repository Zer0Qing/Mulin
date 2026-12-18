package io.zer0.muse.channel

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * v2.0: Telegram 接收器 — 长轮询循环（支持同平台多渠道并行在线）。
 */
class TelegramReceiver internal constructor(
    private val channelManager: ChannelManager,
    private val context: Context,
    private val appScope: CoroutineScope,
    private val getIdentity: suspend (String) -> Result<String>,
    private val getUpdates: suspend (String, Long?, String) -> Result<TelegramClient.Updates>,
) : ChannelReceiver {
    constructor(channelManager: ChannelManager, context: Context, appScope: CoroutineScope) :
        this(channelManager, context, appScope, TelegramClient::getMe, { token, offset, handle ->
            TelegramClient.getUpdates(token, offset, botHandle = handle)
        })

    override val platform: ChannelPlatform = ChannelPlatform.TELEGRAM

    private val lock = Any()
    private var watcherJob: Job? = null
    private val channelJobs = ConcurrentHashMap<String, Job>()
    private val channelSecrets = ConcurrentHashMap<String, String>()
    private val rejectedIdentities = mutableMapOf<String, RejectedIdentity>()

    internal fun ensureStarted() {
        synchronized(lock) {
            if (watcherJob?.isActive != true) restart()
        }
    }

    internal fun retry(config: ChannelConfig) {
        synchronized(lock) {
            val current = currentBinding(config) ?: return
            ensureStarted()
            rejectedIdentities.remove(current.id)
            channelJobs.remove(current.id)?.cancel()
            startChannelLocked(current, verifyIdentity = true)
        }
    }

    /** 启动轮询(幂等;已有循环先停再起)。 */
    override fun restart() {
        synchronized(lock) {
            stopAllLocked()
            watcherJob = appScope.launch {
                ChannelInbox.attach(context)
                channelManager.refresh()
                reconcile(channelManager.channels.value)
                channelManager.channels.collect { channels ->
                    reconcile(channels)
                }
            }
        }
    }

    /** 停止轮询。 */
    override fun stop() {
        synchronized(lock) {
            stopAllLocked()
        }
    }

    private fun stopAllLocked() {
        watcherJob?.cancel()
        watcherJob = null
        channelJobs.keys.toList().forEach { id ->
            channelJobs.remove(id)?.cancel()
            channelSecrets.remove(id)
            ChannelRuntimeRegistry.markStopped(id, platform)
        }
    }

    private fun reconcile(channels: List<ChannelConfig>) {
        synchronized(lock) {
            val active = channels.filter {
                it.hasActiveBinding && it.platform == platform && it.appSecret.isNotBlank()
            }
            val activeMap = active.associateBy { it.id }
            val configured = channels.filter { it.platform == platform }.associateBy { it.id }
            rejectedIdentities.entries.removeAll { (id, rejection) -> configured[id]?.replyScope != rejection.scope }

            channelJobs.keys.toList().forEach { id ->
                val nextCfg = activeMap[id]
                val routeChanged = nextCfg != null && channelSecrets[id] != nextCfg.replyScope
                if (nextCfg == null || routeChanged) {
                    channelJobs.remove(id)?.cancel()
                    channelSecrets.remove(id)
                    if (id !in configured) {
                        ChannelRuntimeRegistry.remove(id)
                    } else if (nextCfg == null) {
                        ChannelRuntimeRegistry.markStopped(id, platform)
                    }
                }
            }

            channels.filter { it.platform == platform && !it.enabled }.forEach { disabled ->
                ChannelRuntimeRegistry.markStopped(disabled.id, platform)
            }

            active.forEach { cfg ->
                val rejection = rejectedIdentities[cfg.id]
                if (rejection == null) {
                    if (channelJobs[cfg.id]?.isActive != true) startChannelLocked(cfg)
                } else if (ChannelRuntimeRegistry.statuses.value[cfg.id]?.state != ChannelConnectionState.AUTH_ERROR) {
                    markIdentityRejected(cfg, rejection.status)
                }
            }
        }
    }

    private fun startChannelLocked(config: ChannelConfig, verifyIdentity: Boolean = false) {
        channelSecrets[config.id] = config.replyScope
        channelJobs[config.id] = appScope.launch { pollLoopForChannel(config, verifyIdentity) }
    }

    @Suppress("TooGenericExceptionCaught") // Preserve the current getUpdates offset for any local persistence failure.
    private suspend fun pollLoopForChannel(config: ChannelConfig, verifyIdentity: Boolean) {
        var cursor = TelegramCursor()
        if (!whileCurrent(config) { ChannelRuntimeRegistry.markConnecting(config.id, platform) }) return
        val botHandle = resolveHandle(config, verifyIdentity) ?: return
        while (currentCoroutineContext().isActive && currentBinding(config) != null) {
            val result = pollOnce(config, cursor, botHandle) ?: return
            cursor = result
            delay(maxOf(RETRY_DELAY_MS, result.retryAfterMillis))
        }
    }

    private suspend fun resolveHandle(config: ChannelConfig, verifyIdentity: Boolean): String? {
        if (!verifyIdentity) config.botDisplayName.takeIf(TELEGRAM_HANDLE::matches)?.let { return it }
        var backoffMillis = RETRY_DELAY_MS
        while (currentBinding(config) != null) {
            currentCoroutineContext().ensureActive()
            val identity = getIdentity(config.appSecret)
            currentCoroutineContext().ensureActive()
            if (currentBinding(config) == null) return null
            identity.getOrNull()?.takeIf(TELEGRAM_HANDLE::matches)?.let { return it }
            val error = identity.exceptionOrNull()
            if (error is CancellationException) throw error
            val rejected = error.telegramRejectedStatus()
            if (rejected != null) {
                rejectIdentity(config, rejected)
                return null
            }
            if (!whileCurrent(config) {
                    ChannelRuntimeRegistry.markReconnecting(config.id, platform, "Telegram bot identity is unavailable")
                }
            ) {
                return null
            }
            if (error != null) Logger.w(TAG, "Telegram identity unavailable (${error.javaClass.simpleName})")
            // 身份未知时，轮询会把还不能正确分类的群消息确认给服务端。
            val retryAfter = (error as? ChannelHttpFailure)?.retryAfterMillis ?: 0L
            delay(maxOf(backoffMillis, retryAfter))
            backoffMillis = (2 * backoffMillis).coerceAtMost(MAX_IDENTITY_BACKOFF_MS)
        }
        return null
    }

    private fun markIdentityRejected(config: ChannelConfig, status: Int) {
        ChannelRuntimeRegistry.markAuthError(config.id, platform, "HTTP $status")
    }

    private suspend fun rejectIdentity(config: ChannelConfig, status: Int) {
        whileCurrent(config) {
            rejectedIdentities[config.id] = RejectedIdentity(config.replyScope, status)
            markIdentityRejected(config, status)
        }
    }

    private fun currentBinding(config: ChannelConfig): ChannelConfig? = channelManager.channels.value.firstOrNull {
        it.id == config.id && it.platform == platform && it.hasActiveBinding && it.appSecret == config.appSecret &&
            it.acceptsReplyRoute(config.replyRouteId, automatic = false)
    }

    private suspend fun requireCurrentBinding(config: ChannelConfig): ChannelConfig {
        currentCoroutineContext().ensureActive()
        return checkNotNull(currentBinding(config)) { "Telegram binding changed" }
    }

    private suspend inline fun whileCurrent(config: ChannelConfig, action: () -> Unit): Boolean {
        val job = currentCoroutineContext().job
        return synchronized(lock) {
            job.ensureActive()
            if (currentBinding(config) == null) return@synchronized false
            action()
            true
        }
    }

    /** 落库一条入站消息；图片走两步下载。 */
    private suspend fun recordInbound(config: ChannelConfig, msg: TelegramClient.InboundMsg) {
        val isGroup = msg.chatType == "group" || msg.chatType == "supergroup"
        val live = requireCurrentBinding(config)
        val source = ChannelInbox.Source(
            platform = "TELEGRAM",
            from = telegramDestination(msg.chatId, msg.threadId),
            channelId = config.id,
            eventId = msg.messageId?.let { "${msg.chatId}:$it" } ?: msg.updateId?.toString().orEmpty(),
            anchor = msg.messageId?.let {
                ChannelMessageAnchor(
                    messageId = it.toString(),
                    deliveryEventId = msg.updateId?.toString().orEmpty(),
                    senderId = msg.senderId,
                    platformTimeMillis = msg.platformTimeMillis,
                    topicId = msg.threadId?.toString().orEmpty(),
                    replyToId = msg.replyToId,
                )
            },
            replyPolicyVersion = live.replyPolicyVersion,
            replyRouteId = config.replyRouteId,
            isGroup = isGroup,
            isMentioned = msg.isMentioned,
            senderDisplayName = msg.senderDisplayName,
        )
        if (!whileCurrent(config) { ChannelRuntimeRegistry.markInbound(config.id, platform) }) return

        val fileId = msg.photoFileId

        if (fileId.isNullOrBlank()) {
            val attachment = msg.attachment
            if (attachment == null) {
                whileCurrent(config) { ChannelInbox.record(source, msg.text, "") }
            } else {
                recordAttachment(config, msg, source, attachment)
            }
            return
        }

        // 图片两步下载 —— getFile 换 file_path，再按路径取字节。

        val base64 = TelegramClient.getFile(config.appSecret, fileId)
            .getOrNull()

            ?.let { path -> TelegramClient.downloadFile(config.appSecret, path).getOrNull() }

            ?.let { ChannelMediaUtils.toCompactImageBase64(it) }

        whileCurrent(config) {
            if (base64 != null) {
                ChannelInbox.record(
                    source = source,
                    text = msg.text.ifBlank { "[图片]" },
                    rawPayload = "",
                    media = ChannelInbox.Media(kind = "image", base64 = base64),
                )
            } else {
                Logger.w(TAG, "Telegram 图片获取失败(chat=${msg.chatId})")
                ChannelInbox.record(source, msg.text.ifBlank { "[图片(未能获取)]" }, "")
            }
        }
    }

    private suspend fun recordAttachment(
        config: ChannelConfig,
        msg: TelegramClient.InboundMsg,
        source: ChannelInbox.Source,
        attachment: TelegramInboundAttachment,
    ) {
        val text = msg.text.ifBlank { attachment.placeholder }
        val filePath = TelegramClient.getFile(config.appSecret, attachment.fileId).getOrNull()
        val bytes = filePath?.let { TelegramClient.downloadFile(config.appSecret, it).getOrNull() }
        if (bytes == null) {
            whileCurrent(config) { ChannelInbox.record(source, text, "", ChannelInbox.Media(kind = attachment.kind)) }
            return
        }
        val folder = File(context.filesDir, "channel_media")
        val name = safeChannelFileName(attachment.name).ifBlank { "attachment" }
        val file = File(folder, "${java.util.UUID.randomUUID()}_$name")
        folder.mkdirs()
        var retained = false
        try {
            file.writeBytes(bytes)
            whileCurrent(config) {
                retained = ChannelInbox.record(source, text, "", ChannelInbox.Media(kind = attachment.kind, path = file.absolutePath))
            }
        } finally {
            if (!retained && ChannelInbox.messages.value.none { it.mediaPath == file.absolutePath } && file.exists() && !file.delete()) {
                Logger.w(TAG, "Unable to remove an unreferenced Telegram attachment")
            }
        }
    }

    private fun reportPollFailure(channelId: String, error: Throwable) {
        val status = (error as? ChannelHttpFailure)?.status
        val message = if (status != null) "HTTP $status" else error.javaClass.simpleName
        if (status == 401 || status == 403 || ChannelRuntimeRegistry.looksLikeAuthError(error.message)) {
            ChannelRuntimeRegistry.markAuthError(channelId, platform, message)
        } else {
            ChannelRuntimeRegistry.markReconnecting(channelId, platform, message)
        }
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private suspend fun pollOnce(config: ChannelConfig, cursor: TelegramCursor, botHandle: String): TelegramCursor? {
        val next = nextCursorFor(config, cursor) ?: return cursor
        // 以前是 `.getOrNull() ?: return next`：拉取失败被当成"这轮没有新消息"，
        // 一句日志都不留。同函数里图片失败、写库失败都有日志，只有这条最要命的没有 ——
        // 它坏了的表现是"用户从 Telegram 发消息永远没反应"，而日志查不到任何线索。
        val polled = getUpdates(config.appSecret, next.offset, botHandle)
        val updates = polled.getOrElse { error ->
            if (error is CancellationException) throw error
            val rejected = error.telegramRejectedStatus()
            if (rejected != null) {
                rejectIdentity(config, rejected)
                return null
            }
            Logger.w(TAG, "Telegram poll failed (${error.javaClass.simpleName})")
            whileCurrent(config) { reportPollFailure(config.id, error) }
            return next.copy(retryAfterMillis = (error as? ChannelHttpFailure)?.retryAfterMillis ?: 0L)
        }
        if (!whileCurrent(config) { ChannelRuntimeRegistry.markConnected(config.id, platform, botHandle) }) return next
        return try {
            updates.messages.forEach { msg -> recordInbound(config, msg) }
            val nextOffset = updates.nextOffset
            if (nextOffset != next.offset) {
                if (!whileCurrent(config) { saveOffset(config.replyScope, nextOffset) }) return next
            }
            TelegramCursor(config.replyScope, nextOffset)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "Telegram 更新未能写入本地收件箱,保留轮询游标: ${error.message}")
            next
        }
    }

    /**
     * v2.6.0 (AUD-CHANNEL-F2): offset 文件损坏时不再抛错。
     *
     * 原实现 error(...) 在循环外抛出，会让整个接收 job 终结且无人重启 ——
     * 用户只能杀进程或进设置页手动触发，表现为「Telegram 再也收不到消息」。
     * 损坏时视为“无游标”返回 null（从最新一条开始拉），最多重复消费几条，
     * 好过永久失联。
     */
    /**
     * v2.6.0 (AUD-CHANNEL-F2): 解析下一次轮询游标。
     *
     * 返回 null 表示本地游标读取失败(已记日志),由调用方退避重试 ——
     * 原实现在循环内直接读取并抛错,会让接收 job 永久退出。
     */
    private fun nextCursorFor(config: ChannelConfig, cursor: TelegramCursor): TelegramCursor? {
        if (cursor.channelId == config.replyScope) return cursor
        return runCatching { TelegramCursor(config.replyScope, loadOffset(config.replyScope)) }
            .onFailure { error ->
                Logger.w(TAG, "Telegram 游标初始化失败: ${error.message}")
            }
            .getOrNull()
    }

    /**
     * v2.6.0 (AUD-CHANNEL-F2): offset 文件损坏时不再抛错。
     *
     * 损坏时视为“无游标”返回 null（从最新一条开始拉），最多重复消费几条，
     * 好过永久失联。
     */
    private fun loadOffset(channelId: String): Long? {
        val target = telegramOffsetFile(context, channelId)
        if (!target.exists()) return null
        val parsed = target.readText().trim().toLongOrNull()
        if (parsed == null) {
            Logger.w(TAG, "Telegram offset 文件损坏(内容非数字),丢弃游标重新拉取")
            // 清掉坏文件,避免每次启动都重复告警
            runCatching { target.delete() }
        }
        return parsed
    }

    private fun saveOffset(channelId: String, offset: Long?) {
        if (offset == null) return
        AtomicFileStore.writeText(telegramOffsetFile(context, channelId), offset.toString())
    }

    private data class RejectedIdentity(val scope: String, val status: Int)

    companion object {
        private const val TAG = "TelegramReceiver"

        /** 出错重试退避(毫秒)。 */
        private const val RETRY_DELAY_MS = 5_000L
        private const val MAX_IDENTITY_BACKOFF_MS = 60_000L
        private val TELEGRAM_HANDLE = Regex("@[A-Za-z0-9_]{1,32}")
    }
}

private data class TelegramCursor(val channelId: String = "", val offset: Long? = null, val retryAfterMillis: Long = 0L)

private fun Throwable?.telegramRejectedStatus(): Int? = (this as? ChannelHttpFailure)?.status?.takeIf { it == 401 || it == 403 }

internal fun telegramOffsetFile(context: Context, channelId: String): File =
    File(context.filesDir, "channel_telegram_offset_${telegramCursorDigest(channelId)}.txt")

private fun telegramCursorDigest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8))
    .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
