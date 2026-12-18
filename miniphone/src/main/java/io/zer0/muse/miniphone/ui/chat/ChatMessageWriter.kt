package io.zer0.muse.miniphone.ui.chat

import androidx.compose.runtime.Immutable
import androidx.room.withTransaction
import io.zer0.muse.miniphone.data.chat.MpOfflineQueueStore
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import io.zer0.muse.miniphone.data.db.MpActorType
import io.zer0.muse.miniphone.data.db.MpMessageStatus
import io.zer0.muse.miniphone.data.db.MpMessageType
import io.zer0.muse.miniphone.data.db.dao.MpMessageDao
import io.zer0.muse.miniphone.data.db.dao.MpThreadDao
import io.zer0.muse.miniphone.data.db.entity.MpMessageEntity
import io.zer0.muse.miniphone.data.db.entity.MpOfflineMessageEntity
import kotlinx.coroutines.CancellationException
import io.zer0.muse.miniphone.ui.launchGuarded
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 消息落库的唯一入口:写库、刷新会话预览、把新消息交回界面。
 * 用户文本、图片、角色回复三处写入都走这条路,先后由 [writeMutex] 兜住。
 * 翻页读游标也借用这把闸:倒序窗口的游标是「已加载条数」,
 * 读游标与查询之间插进一条新消息,那一页就会和前页重一条、再漏一条更早的。
 *
 * @param now 时间源,默认取系统时钟;测试用它钉死 `createdAt`
 * @param newId 主键生成器,默认 UUID;测试用它让消息 id 可预期
 * @param onStored 属于本会话的消息落地后回调,参数是界面要追加的那一行
 * @param onStatusChanged 发送状态改写后回调:库里与界面上那一行必须同时变
 * @param onDeleted 本机删掉一条后回调
 * @param offlineQueue 待应答队列;null 表示这条写入路径不参与(例如后台主动消息)。
 *   入队与清行都在 [writeMutex] 内做,和消息落库同一把闸,不会出现「先清后入」的悬挂行。
 */
internal class ChatMessageWriter(
    private val threadId: String,
    private val db: MiniPhoneDb,
    private val messageDao: MpMessageDao,
    private val threadDao: MpThreadDao,
    private val now: () -> Long,
    private val newId: () -> String,
    private val onStored: (ChatMessageUi) -> Unit,
    private val onFreshReply: (ChatMessageUi) -> Unit = {},
    private val onStatusChanged: (messageId: String, status: MpMessageStatus) -> Unit = { _, _ -> },
    private val onDeleted: (messageId: String) -> Unit = {},
    private val offlineQueue: MpOfflineQueueStore? = null,
) {

    /** 落库与翻页共用的闸。 */
    private val writeMutex = Mutex()

    // 每个控制器独占一个写入器。页面重建时，旧控制器仍可能正在收取上一轮回复。
    private val rounds = ConcurrentHashMap<String, ChatRound>()
    private var owner: Job? = null

    fun attach(job: Job) {
        owner = job
        job.invokeOnCompletion { rounds.values.forEach(::release) }
    }

    fun round(id: String): ChatRound = checkNotNull(rounds[id])

    /** 仅本地留存的重复气泡没有待答轮次。 */
    fun submittedRound(id: String): ChatRound? = rounds[id]

    fun release(round: ChatRound) {
        rounds.remove(round.user.id, round)
        if (active.remove(round.user.id, round)) round.released.complete(Unit)
    }

    private suspend fun reserve(user: MpMessageEntity, group: Boolean, previous: MpMessageStatus): ChatRound {
        // 待答表的时间表示本轮入队时间，不能重复沿用原文时间，否则旧恢复快照能命中新轮。
        val stamp = clock.updateAndGet { old -> maxOf(old + 1, System.currentTimeMillis()) }
        // 旧待答行直接保存原文。已发送行的重问只存带原行校验的标记，重开后仍能还原先前状态。
        val payload = if (previous == MpMessageStatus.SENT) user.reaskMarker() else user.content
        val pending = MpOfflineMessageEntity(user.id, threadId, user.characterId, payload, stamp)
        val round = ChatRound(user, pending, group, previous)
        check(active.putIfAbsent(user.id, round) == null)
        rounds[user.id] = round
        db.offlineMessageDao().insert(pending)
        return round
    }

    private fun MpMessageEntity.reaskMarker(): String = "mp-reask-v1." + identity()

    private companion object {
        val active = ConcurrentHashMap<String, ChatRound>()
        val clock = AtomicLong()
    }

    /**
     * 落一条消息:库里、会话预览、界面列表三处一起更新。
     *
     * 只有属于本会话的才交回界面 —— 图片种子方法允许写别的会话,那边由别的 ViewModel 列。
     *
     * @param message 待落的整条消息;用户发出的话先以「发送中」落库,拿到结果后再改
     * @return 新消息的 id,调用方用它跟踪状态
     */
    suspend fun append(message: ChatOutgoingMessage, retry: Boolean = false): String {
        val candidate = message.toEntity(id = newId(), createdAt = now())
        writeMutex.withLock {
            val entity = try {
                db.withTransaction {
                    val thread = checkNotNull(threadDao.getThread(message.threadId))
                    if (owner != null) check(messageDao.getMessage(candidate.id) == null)
                    // 原行可能还在排队，尚无模型绑定。重复行第一次写入就必须与普通正文区分。
                    val stored = if (isDuplicate(candidate)) {
                        candidate.copy(type = MpMessageType.LOCAL_TEXT, status = MpMessageStatus.SENT)
                    } else {
                        candidate
                    }
                    messageDao.insert(stored)
                    threadDao.updateLastMessage(stored.threadId, stored.content, stored.createdAt)
                    if (stored.sender == MpActorType.USER && stored.status == MpMessageStatus.SENDING) {
                        if (owner != null) {
                            check(stored.threadId == threadId && stored.characterId == storedCharacterIdOf(thread))
                            reserve(stored, thread.isGroup, MpMessageStatus.FAILED)
                        } else {
                            offlineQueue?.enqueue(stored.id, stored.threadId, stored.characterId, stored.content, stored.createdAt)
                        }
                    }
                    stored
                }
            } catch (failure: Exception) {
                rounds[candidate.id]?.let(::release)
                throw failure
            }
            if (message.threadId == this@ChatMessageWriter.threadId) {
                val ui = entity.toChatMessageUi()
                onStored(ui)
                if (!retry && message.sender == MpActorType.CHARACTER) onFreshReply(ui)
            }
        }
        return candidate.id
    }

    private suspend fun isDuplicate(row: MpMessageEntity): Boolean {
        if (owner == null || row.sender != MpActorType.USER || row.type != MpMessageType.TEXT ||
            row.status != MpMessageStatus.SENDING
        ) return false
        return active.values.any { round ->
            val original = round.user
            if (original.threadId != row.threadId || original.characterId != row.characterId ||
                original.content != row.content
            ) return@any false
            val stored = messageDao.getMessage(original.id)
            stored == original || stored == original.copy(status = MpMessageStatus.SENT)
        }
    }

    /** 只有菜单显式调用能认领已结清的原文，正在发送或仍在收后续气泡时都拒绝。 */
    suspend fun claimRetry(messageId: String): Boolean = writeMutex.withLock {
        if (active.containsKey(messageId)) return@withLock false
        val claimed = try {
            db.withTransaction {
                val row = messageDao.getMessage(messageId) ?: return@withTransaction false
                val thread = threadDao.getThread(threadId) ?: return@withTransaction false
                if (row.threadId != threadId || row.characterId != storedCharacterIdOf(thread) ||
                    !row.toChatMessageUi().canResend || active.containsKey(messageId) || pending(messageId) != null
                ) return@withTransaction false
                messageDao.updateStatus(messageId, MpMessageStatus.SENDING)
                reserve(row.copy(status = MpMessageStatus.SENDING), thread.isGroup, row.status)
                true
            }
        } catch (failure: Exception) {
            rounds[messageId]?.let(::release)
            throw failure
        }
        if (claimed) onStatusChanged(messageId, MpMessageStatus.SENDING)
        claimed
    }

    private suspend fun pending(id: String) =
        db.offlineMessageDao().listByThread(threadId).firstOrNull { it.id == id }

    private suspend fun matches(round: ChatRound, first: Boolean): Boolean {
        val row = round.user
        val thread = threadDao.getThread(threadId) ?: return false
        if (active[row.id] !== round || thread.isGroup != round.group || storedCharacterIdOf(thread) != row.characterId) return false
        val expected = if (first) row else row.copy(status = MpMessageStatus.SENT)
        return messageDao.getMessage(row.id) == expected && pending(row.id) == (if (first) round.pending else null)
    }

    suspend fun requireCurrent(round: ChatRound) = db.withTransaction { check(matches(round, true)) }

    suspend fun recoverySnapshots(): List<RecoverySnapshot> = db.withTransaction {
        db.offlineMessageDao().listByThread(threadId).mapNotNull { queued ->
            messageDao.getMessage(queued.id)?.let { RecoverySnapshot(queued, it) }
        }
    }

    suspend fun recover(expected: RecoverySnapshot): Boolean {
        val round = active[expected.pending.id]
        if (round != null && round.pending == expected.pending && round.user == expected.user) {
            // 不阻塞新页面首屏。即便旧页恰在注册之前退出，已完成的信号也不会丢失。
            owner?.let { job ->
                CoroutineScope(job).launchGuarded("MiniPhoneChat", "复核已退出页面的应答") {
                    round.released.await()
                    reconcile(expected)
                }
            }
            return false
        }
        return reconcile(expected)
    }

    /** 只有当前原行和这轮待答仍匹配才回写。若别的页面已经结清，只同步已提交的状态。 */
    private suspend fun reconcile(expected: RecoverySnapshot): Boolean = writeMutex.withLock {
        val snapshot = expected.pending
        val restored = when (snapshot.content) {
            expected.user.content -> MpMessageStatus.FAILED
            expected.user.reaskMarker() -> MpMessageStatus.SENT
            else -> return@withLock false
        }
        var settled: MpMessageStatus? = null
        val changed = db.withTransaction {
            if (snapshot.threadId != threadId || active.containsKey(snapshot.id)) return@withTransaction false
            val user = messageDao.getMessage(snapshot.id) ?: return@withTransaction false
            val thread = threadDao.getThread(threadId) ?: return@withTransaction false
            if (user.characterId != storedCharacterIdOf(thread) || user.threadId != threadId ||
                user.sender != MpActorType.USER || user.type != MpMessageType.TEXT ||
                user.characterId != snapshot.characterId || expected.user.status != MpMessageStatus.SENDING ||
                user != expected.user.copy(status = user.status)
            ) return@withTransaction false
            val current = pending(snapshot.id)
            if (current == null && user.status != MpMessageStatus.SENDING) {
                settled = user.status
                return@withTransaction false
            }
            if (current != snapshot || user.status != MpMessageStatus.SENDING) return@withTransaction false
            messageDao.updateStatus(user.id, restored)
            db.offlineMessageDao().delete(user.id)
            true
        }
        if (changed) onStatusChanged(snapshot.id, restored) else settled?.let { onStatusChanged(snapshot.id, it) }
        changed
    }

    /** 只重试同一份本地事务。即使结清中途失败，也不能重发生成请求。 */
    suspend fun finish(
        round: ChatRound,
        status: MpMessageStatus,
        message: ChatOutgoingMessage? = null,
        first: Boolean = true,
        retry: Boolean = false,
    ): Boolean = writeMutex.withLock {
        val entity = message?.toEntity(id = newId(), createdAt = now())
        val user = round.user
        suspend fun commit(): Boolean = db.withTransaction {
            if (!matches(round, first)) return@withTransaction false
            if (entity != null) {
                check(entity.threadId == threadId && messageDao.getMessage(entity.id) == null)
                messageDao.insert(entity)
                threadDao.updateLastMessage(threadId, entity.content, entity.createdAt)
            }
            if (first) {
                messageDao.updateStatus(user.id, status)
                db.offlineMessageDao().delete(user.id)
            }
            true
        }
        val committed = try {
            commit()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            io.zer0.common.Logger.w("MiniPhoneChat", "应答写入中断，重新核对本轮后再保存一次")
            commit()
        }
        if (committed) {
            if (first) onStatusChanged(user.id, status)
            if (entity != null) {
                val ui = entity.toChatMessageUi()
                onStored(ui)
                if (!retry && entity.sender == MpActorType.CHARACTER) onFreshReply(ui)
            }
        }
        committed
    }

    /** 改一条消息的发送状态:库里与界面上那一行一起改,不存在一边新一边旧。 */
    suspend fun updateStatus(messageId: String, status: MpMessageStatus) {
        check(owner == null && status != MpMessageStatus.SENDING)
        writeMutex.withLock {
            val changed = db.withTransaction {
                if (active.containsKey(messageId)) return@withTransaction false
                val row = messageDao.getMessage(messageId) ?: return@withTransaction true
                if (row.threadId != threadId || row.status != MpMessageStatus.SENDING) return@withTransaction false
                messageDao.updateStatus(messageId, status)
                offlineQueue?.settle(messageId)
                true
            }
            if (changed) onStatusChanged(messageId, status)
        }
    }

    /** 本机删一条:会话预览和待答正文也必须同时更新。 */
    suspend fun delete(messageId: String) {
        writeMutex.withLock {
            db.withTransaction {
                if (messageDao.getMessage(messageId)?.threadId != threadId) return@withTransaction
                db.offlineMessageDao().delete(messageId)
                messageDao.deleteMessage(messageId)
                val newest = messageDao.pageMessages(threadId, 1, 0).firstOrNull()
                threadDao.updateLastMessage(threadId, newest?.content, newest?.createdAt ?: 0L)
            }
            onDeleted(messageId)
        }
    }

    /** 在同一把闸里读一段消息:游标、查询、写回界面必须是连续的一步。 */
    suspend fun <R> withWriteLock(block: suspend () -> R): R = writeMutex.withLock { block() }
}

internal data class RecoverySnapshot(val pending: MpOfflineMessageEntity, val user: MpMessageEntity)

internal class ChatRound(
    val user: MpMessageEntity,
    val pending: MpOfflineMessageEntity,
    val group: Boolean,
    val previous: MpMessageStatus,
) {
    val released = CompletableDeferred<Unit>()
}

/**
 * 一条待落库的消息。
 *
 * 把「写一条消息需要知道的全部字段」合成一个值:字段与表一一对应,
 * 各个调用方只管把手里那份填满,不用记住八参数调用的顺序。
 */
@Immutable
internal data class ChatOutgoingMessage(
    val threadId: String,
    val characterId: String,
    val sender: MpActorType,
    val type: MpMessageType,
    val content: String,
    val mediaUri: String? = null,
    val voiceDurationMs: Long? = null,
    val status: MpMessageStatus = MpMessageStatus.SENT,
) {
    /** 添上主键与时间,变成要写进表的整行。 */
    fun toEntity(id: String, createdAt: Long): MpMessageEntity = MpMessageEntity(
        id = id,
        threadId = threadId,
        characterId = characterId,
        sender = sender,
        type = type,
        content = content,
        mediaUri = mediaUri,
        voiceDurationMs = voiceDurationMs,
        createdAt = createdAt,
        status = status,
    )
}
