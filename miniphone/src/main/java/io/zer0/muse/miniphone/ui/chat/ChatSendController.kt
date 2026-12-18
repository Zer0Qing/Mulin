package io.zer0.muse.miniphone.ui.chat

import android.net.Uri
import io.zer0.common.Logger
import io.zer0.muse.miniphone.api.MiniPhoneHost
import io.zer0.muse.miniphone.api.MpReplyEvent
import io.zer0.muse.miniphone.data.db.MpActorType
import io.zer0.muse.miniphone.data.db.MpMessageStatus
import io.zer0.muse.miniphone.data.db.MpMessageType
import io.zer0.muse.miniphone.data.db.dao.MpThreadDao
import io.zer0.muse.miniphone.data.db.entity.MpThreadEntity
import io.zer0.muse.miniphone.ui.launchGuarded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlin.random.Random

/**
 * 发消息与收回复。
 *
 * 用户的话先落库再问角色:请求失败也不会从列表里消失;空白输入不产生任何动作。
 * 落库时先标「发送中」,拿到回复改成「已发出」,一轮下来一句都没落就改成「发送失败」——
 * 界面上可以指着那条重发一次,不用重新敲字。
 *
 * 角色回复走 [replyQueue] 的单消费者 —— 生成期间可以继续发消息,但一轮应答
 * 永远只有一条 `respond` 在跑。
 *
 * 一条用户消息由几个角色接话由 [respondersFor] 定:私信恒为会话那个角色;
 * 群聊按点名、最近说过话、稳定随机三层挑最多 [MAX_GROUP_RESPONDERS] 个人(见
 * [selectGroupResponders])。两个人**串行**说:后一个开口时前一个的话已经落库,
 * 也就在他收到的历史里(见 [chatHistoryOf])。中间留一段停顿,[pauseBetweenResponders]
 * 可注入,测试用它把节奏钉成确定的。
 *
 * 同一条消息只认领一轮:[claimedRounds] 挡住重试与多处调用;上一轮还在跑时又提交了
 * 一模一样的一句话,当作重复提交,不再另起一轮。
 *
 * @param writer 落库的唯一入口
 * @param media 图片的存盘与落库:发图只负责「选中了哪几张」
 * @param state 界面状态;本类只往里写「生成中」「谁在打字」「角色在做什么」,标题与头像由 ViewModel 管
 * @param pauseBetweenResponders 两个角色之间的停顿;默认 600–1200ms,注入成空实现可以让测试不等待
 */
// 日志里认出「小手机发消息这条路」的失败。
private const val TAG = "MiniPhoneChatSend"

internal class ChatSendController(
    private val threadId: String,
    private val writer: ChatMessageWriter,
    private val threadDao: MpThreadDao,
    private val host: MiniPhoneHost,
    private val media: ChatMediaWriter,
    private val state: MutableStateFlow<ChatUiState>,
    private val scope: CoroutineScope,
    private val pauseBetweenResponders: suspend () -> Unit = { delay(responderGapMillis()) },
    /**
     * 群里选人的一份上下文：成员名单 + 最近发言的人。
     *
     * 合成一个参数而不是拆两个：它们是同一件事的两半（"这个群里现在谁在、谁刚说过话"），
     * 拆两个入口就会各兜各的库、也各漏各的时序（顺带也不会把构造推到 11 个参数）。
     *
     * "最近发言"为什么以库为准：原先只看 `state.messages` —— 那是**界面已经画出来的那段**。
     * 刚进会话就发第一句时首屏可能还没落地，这一层直接空掉，补位变成随机，
     * 用户看到的是「刚在说话的人反而不接话」。规则不该取决于渲染快慢。
     */
    private val segment: ChatSegment? = null,
    private val groupContext: suspend () -> GroupResponderContext = { GroupResponderContext() },
) {

    /** 待生成的应答:单消费者顺序消费,[Channel.UNLIMITED] 让发送不必等上一条回复。 */
    private val replyQueue = Channel<PendingReply>(Channel.UNLIMITED)

    /** 排队中的应答轮数,决定「对方正在输入…」何时收起。 */
    private var pendingReplies: Int = 0

    /** 已经认领过应答的用户消息 id:同一条消息不会因为重发或多处调用跑出两轮。 */
    private val claimedRounds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    init {
        writer.attach(checkNotNull(scope.coroutineContext[kotlinx.coroutines.Job]))
    }

    /** 开始消费应答队列;ViewModel 接好状态之后调一次。 */
    fun start() {
        scope.launchGuarded(TAG, "接住角色回复队列") { consumeReplies() }
    }

    /** ViewModel 销毁时收尾:关掉队列,消费循环随之结束。 */
    fun close() {
        replyQueue.close()
    }

    /**
     * 发送一条文本。
     *
     * 先落库再问角色:用户消息不依赖网络结果。空白输入不产生任何动作,
     * 界面上的置灰只是视觉提示。
     */
    fun send(text: String, onStored: (Boolean) -> Unit = {}) {
        val content = text.trim()
        if (content.isEmpty()) return
        var stored = false
        scope.launchGuarded(TAG, "发一条消息", onError = { if (!stored) onStored(false) }) {
            val thread = currentThread()
            val messageId = writer.append(
                ChatOutgoingMessage(
                    threadId = threadId,
                    characterId = storedCharacterIdOf(thread),
                    sender = MpActorType.USER,
                    type = MpMessageType.TEXT,
                    content = content,
                    status = MpMessageStatus.SENDING,
                ),
            )
            val round = writer.submittedRound(messageId)
            var queued = false
            try {
                stored = true
                onStored(true)
                if (round == null) return@launchGuarded
                val result = startRound(messageId, respondersFor(content, messageId))
                queued = result == RoundStart.STARTED
                if (queued || result == RoundStart.QUEUE_CLOSED) return@launchGuarded
                writer.finish(round, MpMessageStatus.SENT)
            } finally {
                if (!queued && round != null) writer.release(round)
            }
        }
    }

    /**
     * 重发一条自己发出的文本。
     *
     * 同一行原处回到「发送中」再走一遍应答,成功后改回「已发出」—— 列表里不会多出
     * 一条一模一样的气泡。只接受自己发的文本,其余消息(角色的、图片、语音)直接忽略。
     * 仍在应答的轮次不能再次认领；已结清的原文可以由用户明确再问一次。
     */
    fun resend(messageId: String) {
        val message = state.value.messages.firstOrNull { it.id == messageId } ?: return
        if (!message.canResend) return
        scope.launchGuarded(TAG, "重发一条消息") {
            startRound(messageId, respondersFor(message.content, messageId), retry = true)
        }
    }

    /**
     * 发送若干张图,按选择顺序各落一条。
     *
     * 发图**不**请求角色回复:当前链路里模型还看不见图,硬答一句只会是无关的话,
     * 等接上多模态再打开这一步。存不下的那张由 [ChatMediaWriter] 跳过,不影响其余几张。
     */
    fun sendImages(uris: List<Uri>, allowLookup: Boolean = false) {
        if (uris.isEmpty()) return
        scope.launchGuarded(TAG, "发若干张图") {
            try {
                val thread = currentThread() ?: return@launchGuarded
                val owner = storedCharacterIdOf(thread)
                val direct = !thread.isGroup && owner.isNotBlank() && state.value.characterId == owner
                val marker = io.zer0.muse.miniphone.data.chat.imageMarker(allowLookup, direct, MpSentinel.IMAGE)
                media.storePickedImages(uris, owner, marker)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "图片未能保存，保留已存图片")
            }
        }
    }

    /** 库里的会话行:发言人与群标记都以它为准,状态还没填上也拿得到。 */
    private suspend fun currentThread(): MpThreadEntity? = threadDao.getThread(threadId)

    /** 角色 id 从当前状态取;状态还没填上时问一次库,避免消息挂在空角色上。 */
    private suspend fun resolveCharacterId(): String =
        state.value.characterId.ifEmpty { threadDao.getThread(threadId)?.characterId.orEmpty() }

    /**
     * 这条用户消息该由谁接话。
     *
     * 私信只有会话那个角色一个人 —— 一对一不会被这次改动变成多人应答。
     * 群里交给 [selectGroupResponders]:点名、最近说过话、稳定随机,最多两个。
     */
    private suspend fun respondersFor(content: String, messageId: String): List<String> {
        val current = state.value
        if (!current.isGroup) return listOfNotNull(resolveCharacterId().takeIf(String::isNotEmpty))
        val context = groupContext()
        return selectGroupResponders(
            // 刚进群、成员还没到界面上时按库里那份补，不能因此让这条消息没人接
            members = current.members
                .map { GroupResponderCandidate(characterId = it.characterId, name = it.name) }
                .ifEmpty { context.members },
            text = content,
            // 先取界面上已经画出来的那段；还没落地时用库里那份（同一规则，两种来源）
            recentSenderIds = recentSpeakerIdsOf(current.messages).ifEmpty { context.recentSpeakers },
            seed = responderSeedOf(threadId, messageId),
        )
    }

    /**
     * 认领一条消息的应答并排进队列。
     *
     * @return 认领成功并已入队;[RoundStart.ALREADY_STARTED] 表示这条消息已经有一轮;
     *   [RoundStart.QUEUE_CLOSED] 表示页面正在销毁,那一条已经标成「发送失败」
     */
    private suspend fun startRound(messageId: String, responders: List<String>, retry: Boolean = false): RoundStart {
        if (!claimedRounds.add(messageId)) return RoundStart.ALREADY_STARTED
        if (responders.isEmpty()) {
            claimedRounds.remove(messageId)
            return RoundStart.NO_RESPONDER
        }
        if (retry) {
            try {
                if (!writer.claimRetry(messageId)) {
                    claimedRounds.remove(messageId)
                    return RoundStart.ALREADY_STARTED
                }
            } catch (error: Exception) {
                claimedRounds.remove(messageId)
                throw error
            }
        }
        pendingReplies += 1
        state.update { it.copy(isGenerating = true) }
        val round = writer.round(messageId)
        if (replyQueue.trySend(PendingReply(round, responders, retry)).isSuccess) {
            return RoundStart.STARTED
        }
        // 队列已关(页面在销毁):这一条既拿不到回复也等不到下一轮,直接标失败
        claimedRounds.remove(messageId)
        try {
            writer.finish(round, round.previous)
        } finally {
            writer.release(round)
            settleReply()
        }
        return RoundStart.QUEUE_CLOSED
    }

    private suspend fun consumeReplies() {
        for (reply in replyQueue) {
            try {
                deliverRound(reply)
                settleRound(reply, showNoReply = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "本轮应答处理失败，继续处理待答队列")
                try {
                    settleRound(reply, showNoReply = false)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (settlementError: Exception) {
                    Logger.w(TAG, "本轮应答状态暂未落库，交由会话恢复处理")
                }
            } finally {
                writer.release(reply.round)
                claimedRounds.remove(reply.messageId)
                settleReply()
            }
        }
    }

    /** 一轮应答结束(成功、失败、取消都算):退掉排队数,没人排队就收起输入提示。 */
    private fun settleReply() {
        pendingReplies -= 1
        state.update { it.copy(isGenerating = pendingReplies > 0, typingName = null, typingAvatarUri = null) }
    }

    /**
     * 一轮应答:让认领到的角色依次开口。
     *
     * 顺序很重要 —— 上一段落库之后才轮到下一个人,「两人同时说话」的撞车从这里就断掉了;
     * 中间那段停顿让两个气泡之间有打字的节奏,不是两条消息同时弹出来。
     * 谁在打字由 [showTyping] 写进状态,界面据此换掉「正在输入」那一行的名字与头像。
     */
    private suspend fun deliverRound(reply: PendingReply) {
        reply.responders.forEachIndexed { index, characterId ->
            currentCoroutineContext().ensureActive()
            if (index > 0) pauseBetweenResponders()
            currentCoroutineContext().ensureActive()
            showTyping(characterId)
            collectReply(reply, characterId)
        }
    }

    private suspend fun settleRound(reply: PendingReply, showNoReply: Boolean) {
        currentCoroutineContext().ensureActive()
        if (reply.settled) return
        val notice = if (showNoReply) {
            ChatOutgoingMessage(
                threadId = threadId,
                characterId = reply.responders.first(),
                sender = MpActorType.SYSTEM,
                type = MpMessageType.SYSTEM,
                content = MpSentinel.NO_REPLY,
            )
        } else {
            null
        }
        writer.finish(reply.round, reply.round.previous, notice)
        reply.settled = true
    }

    private fun showTyping(characterId: String) {
        val member = state.value.members.firstOrNull { it.characterId == characterId }
        state.update { current ->
            current.copy(
                typingName = member?.name ?: current.peerName.takeIf(String::isNotEmpty),
                typingAvatarUri = if (member != null) member.avatarUri else current.peerAvatarUri,
            )
        }
    }

    private suspend fun collectReply(reply: PendingReply, characterId: String) {
        try {
            val responses = try {
                if (!reply.settled) writer.requireCurrent(reply.round)
                if (segment == null || reply.round.group) {
                    host.respond(characterId, chatHistoryOf(state.value))
                } else {
                    segment.reply(host, threadId, characterId, reply.messageId, reply.retry) {
                        writer.requireCurrent(reply.round)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "角色未能启动本次应答")
                return
            }
            responses.catch { error ->
                if (error is CancellationException || error !is Exception) throw error
                Logger.w(TAG, "角色应答流中断，保留已存回复")
            }.collect { event ->
                currentCoroutineContext().ensureActive()
                when (event) {
                    is MpReplyEvent.Activity -> state.update { it.copy(activity = event.kind) }
                    is MpReplyEvent.Text -> {
                        val text = event.content.trim()
                        if (text.isNotEmpty()) appendReply(reply, characterId, MpMessageType.TEXT, text)
                    }
                    is MpReplyEvent.Voice -> appendReply(
                        reply,
                        characterId,
                        MpMessageType.VOICE,
                        MpSentinel.VOICE,
                        event,
                    )
                    MpReplyEvent.Failed -> Unit
                }
            }
        } finally {
            state.update { it.copy(activity = null) }
        }
    }

    private suspend fun appendReply(
        reply: PendingReply,
        characterId: String,
        type: MpMessageType,
        content: String,
        voice: MpReplyEvent.Voice? = null,
    ) {
        val stored = writer.finish(
            round = reply.round,
            status = MpMessageStatus.SENT,
            message = ChatOutgoingMessage(
                threadId = threadId,
                characterId = characterId,
                sender = MpActorType.CHARACTER,
                type = type,
                content = content,
                mediaUri = voice?.uri,
                voiceDurationMs = voice?.durationMs,
            ),
            first = !reply.settled,
            retry = reply.retry,
        )
        check(stored)
        reply.settled = true
    }

    /** 一条消息的应答认领结果。 */
    private enum class RoundStart {
        /** 已认领并排进队列。 */
        STARTED,

        /** 这条消息此前已经认领过:不再跑第二轮。 */
        ALREADY_STARTED,

        /** 没有可接话的人。 */
        NO_RESPONDER,

        /** 队列已关,页面正在销毁。 */
        QUEUE_CLOSED,
    }

    /** 排队里的一条待生成应答;[messageId] 跟着它走,回复回来时靠它写回发送状态。 */
    private class PendingReply(
        val round: ChatRound,
        val responders: List<String>,
        val retry: Boolean,
    ) {
        val messageId: String get() = round.user.id
        var settled = false
    }
}

/** 两个角色之间的停顿下限与上限(毫秒)。 */
internal const val RESPONDER_GAP_MIN_MS: Long = 600L
internal const val RESPONDER_GAP_MAX_MS: Long = 1_200L

/** 掷一段停顿:上一个人说完到下一个人开口之间等多久。 */
internal fun responderGapMillis(): Long = Random.nextLong(RESPONDER_GAP_MIN_MS, RESPONDER_GAP_MAX_MS + 1)

/**
 * 用户消息落库时的 characterId。
 *
 * 私信里记会话那个角色 —— 会话里只有一个对方,这一列就当「这条属于哪个人」用。
 * 群里记空串:说话的是自己,不对应任何角色;记成第一个成员的话,历史消息里
 * 「我说的」会被读成「他说的」。谁接话由 [selectGroupResponders] 另行挑。
 */
internal fun storedCharacterIdOf(thread: MpThreadEntity?): String = if (thread?.isGroup == true) "" else thread?.characterId.orEmpty()

/**
 * 群里选人的一份上下文（见 [ChatSendController.groupContext]）。
 *
 * 两个字段都允许为空：界面成员与库兜底都可能暂时啥也没有，
 * 那种情况下 [selectGroupResponders] 会给出更少的人或空，由上层把消息定稿。
 */
internal data class GroupResponderContext(
    val members: List<GroupResponderCandidate> = emptyList(),
    val recentSpeakers: List<String> = emptyList(),
)
