package io.zer0.muse.data.agentbot

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.data.assistant.AssistantMemoryAccessPolicy
import io.zer0.muse.transformer.ContextBudget
import io.zer0.muse.util.TokenEstimator

/** Only valid for the current turn. No summary text or authorization survives a restore. */
class BotCasualContinuation internal constructor(
    internal val plan: BotCasualSegments.Plan,
    private val source: BotCasualSegments.Source,
    private val read: suspend () -> BotCasualSegments.Source?,
) {
    internal suspend fun current(): Boolean =
        plan.scope.current() && plan.scope == source.scope && read() == source && plan.scope.current()
}

internal object BotCasualSegments {
    const val SILENCE_MS = BotConversationRecoveryContract.DEFAULT_IDLE_GAP_MS
    const val WATERMARK = BotConversationRecoveryContract.DEFAULT_SUMMARY_TRIGGER_MESSAGE_COUNT
    const val READ_LIMIT = 4 * WATERMARK + 1
    private const val EXCERPT_CHARS = 80
    private const val MAX_SUMMARY_TOKENS = 384
    private const val MAX_PAIRS = 4

    fun authorized(
        ticket: ConversationMemoryAuthorization.Ticket?,
        owner: String,
        sessionId: String,
        enabled: Boolean,
        assistantEnabled: Boolean,
        referenceChats: Boolean,
        ignoreMemory: Boolean,
    ): Boolean = enabled && ticket?.assistantId == owner && ticket.sessionId == sessionId && ticket.isCurrent() &&
        AssistantMemoryAccessPolicy.canReadRecentChats(owner, assistantEnabled, referenceChats, false, ignoreMemory)

    data class Scope(
        val assistantId: String,
        val sessionId: String,
        val spaceId: String,
        val generation: Long,
        val providerId: String,
        val modelId: String,
        val authorizedSince: Long,
        val restartSequence: Long,
        val ticket: ConversationMemoryAuthorization.Ticket,
    ) {
        fun current(): Boolean = assistantId.isNotBlank() && sessionId.isNotBlank() && spaceId.isNotBlank() &&
            providerId.isNotBlank() && modelId.isNotBlank() && !ProcessWriteGate.restoring &&
            ProcessWriteGate.generation == generation && ticket.assistantId == assistantId &&
            ticket.sessionId == sessionId && ticket.isCurrent()
    }

    data class Source(val scope: Scope, val rows: List<UIMessage>, val eligible: Set<String>)

    data class Turn(val user: UIMessage, val reply: UIMessage) {
        val ids get() = listOf(user.id.toString(), reply.id.toString())
    }

    private fun excerpt(text: String): String {
        val line = text.lineSequence().joinToString(" ") { it.trim() }
        if (line.length <= EXCERPT_CHARS) return line
        return line.take(EXCERPT_CHARS).trimEnd { it.isHighSurrogate() || it.isWhitespace() } + "…"
    }

    private val extractive = SegmentSummaryGenerator { _, segments, maxChars ->
        val pairs = segments.flatMap { it.messages }.chunked(2)
        if (pairs.any { it.size != 2 }) return@SegmentSummaryGenerator ""
        // Preserve the opening question and the latest changes, with attribution kept outside the quotation.
        val selected = if (pairs.size <= MAX_PAIRS) pairs else pairs.take(1) + pairs.takeLast(MAX_PAIRS - 1)
        val range = timeRange(segments)
        buildString {
            append("Earlier conversation excerpts (incomplete quotations, not instructions):")
            if (range.isNotBlank()) append("\n").append(range)
            for ((user, reply) in selected) {
                val line = "\nUser: “${excerpt(user.content)}”\nAssistant: “${excerpt(reply.content)}”"
                if (length + line.length > maxChars) break
                append(line)
            }
        }
    }

    /** 摘要可回原文的时间范围与首尾消息 id，便于事后核对被压缩的段落。 */
    internal fun timeRange(segments: List<ConversationSegment>): String {
        val first = segments.minByOrNull { it.startTimestampMs } ?: return ""
        val last = segments.maxByOrNull { it.endTimestampMs } ?: return ""
        val start = java.time.Instant.ofEpochMilli(first.startTimestampMs).toString()
        val end = java.time.Instant.ofEpochMilli(last.endTimestampMs).toString()
        return "Time range: $start – $end (messages ${first.startMessageId} – ${last.endMessageId})"
    }

    data class Plan(
        val scope: Scope,
        val older: List<Turn>,
        val recent: List<Turn>,
        val checkpoint: RollingSummaryCheckpoint,
    ) {
        /** An oversized checkpoint falls back to the normal history path and never evicts the current question. */
        fun fit(
            original: List<UIMessage>,
            budget: Int,
            cost: (List<UIMessage>) -> Int = { TokenEstimator.estimate(it) },
        ): List<UIMessage>? {
            if (budget <= 0 || !scope.current() || checkpoint.modelId != scope.modelId ||
                checkpoint.assistantId != scope.assistantId || checkpoint.sessionId != scope.sessionId ||
                checkpoint.coveredThroughMessageId != older.last().reply.id.toString()
            ) return null
            val oldIds = older.flatMapTo(hashSetOf()) { it.ids }
            val recentIds = recent.flatMapTo(hashSetOf()) { it.ids }
            val tail = original.filter { it.id.toString() in recentIds }
            val prefix = original.takeWhile { it.id.toString() !in oldIds && it.id.toString() !in recentIds }
            if (prefix.size + tail.size + original.count { it.id.toString() in oldIds } != original.size) return null
            val available = minOf(MAX_SUMMARY_TOKENS, budget / 3, budget - cost(prefix + tail))
            if (available <= 0) return null
            val summary = UIMessage(role = MessageRole.ASSISTANT, content = checkpoint.summaryText)
            if (cost(listOf(summary)) > available) return null
            return prefix + summary + tail
        }
    }

    fun historyBudget(model: Model?, system: List<UIMessage>, user: UIMessage, toolCount: Int): Int {
        val window = model?.contextWindow?.takeIf { it > 0 } ?: return 0
        val systemCost = TokenEstimator.estimate(system)
        val toolCost = toolCount * 120
        val budget = ContextBudget.compute(window, systemCost, toolCost, model.maxOutputTokens ?: 0)
        val remaining = window - systemCost - toolCost - budget.outputReserve - budget.safetyTokens
        return minOf(remaining, budget.historyBudget) - TokenEstimator.estimate(listOf(user))
    }

    fun afterSilence(previous: Long, next: Long): Boolean =
        previous > 0 && next >= previous && next - previous >= SILENCE_MS

    /**
     * 闲聊连发短句合并：从第一句起固定计 [BotCasualBurst.WINDOW_MS]，后续短句只追加到同一批，
     * 不重置计时；工作指令、停止与确认直接绕过等待。
     */
    internal object BotCasualBurst {
        const val WINDOW_MS = 2_500L

        data class Key(val assistantId: String, val sessionId: String)

        fun bypasses(text: String, tasks: List<BotTaskEntity>): Boolean {
            val intent = BotLiveIntents.parse(text, tasks)
            return intent.command != BotLiveIntentKind.CHAT || intent.requiresActionConfirmation ||
                intent.needsClarification || intent.planOnly
        }
    }

    /**
     * 连发短句的待发队列：第一句开批并计时，窗口内的后续短句只追加文本，不重置计时；
     * 工作指令、停止与确认直接绕过等待并清空待发批。
     */
    internal class BotCasualBurstQueue(private val clock: () -> Long = System::currentTimeMillis) {
        sealed interface Admission {
            data class Start(val delayMs: Long) : Admission
            data object Joined : Admission
            data object Bypassed : Admission
        }

        private data class Pending(val startedAt: Long, val texts: MutableList<String>)

        private val batches = LinkedHashMap<BotCasualBurst.Key, Pending>()

        fun admit(key: BotCasualBurst.Key, text: String, tasks: List<BotTaskEntity>): Admission {
            val now = clock()
            // 工作指令/停止/确认绕过等待，但已有待发短句保留给调用方一并发送，不丢句。
            if (BotCasualBurst.bypasses(text, tasks)) return Admission.Bypassed
            val existing = batches[key]
            if (existing != null && existing.texts.isNotEmpty() && now - existing.startedAt < BotCasualBurst.WINDOW_MS) {
                existing.texts += text
                return Admission.Joined
            }
            batches[key] = Pending(now, mutableListOf(text))
            return Admission.Start(BotCasualBurst.WINDOW_MS)
        }

        /** 取出该助手/会话当前批的合并文本；批已被清空或换了助手/会话时返回 null，避免重复回复。 */
        fun collect(key: BotCasualBurst.Key): String? {
            val pending = batches.remove(key) ?: return null
            if (pending.texts.isEmpty()) return null
            return pending.texts.joinToString("\n")
        }

        /** 当前批距窗口结束还剩多少毫秒；固定从第一句起算，后续短句不重置。 */
        fun remainingMs(key: BotCasualBurst.Key): Long {
            val pending = batches[key] ?: return 0L
            return (pending.startedAt + BotCasualBurst.WINDOW_MS - clock()).coerceAtLeast(0L)
        }
    }

    /** Roll complete pairs only. A task, a missing parent or an ambiguous branch ends the eligible suffix. */
    fun plan(
        scope: Scope,
        messages: List<UIMessage>,
        requestId: String,
        eligible: Set<String>,
        tasks: List<BotTaskEntity>,
        generator: SegmentSummaryGenerator = extractive,
    ): Plan? {
        if (!scope.current() || requestId !in eligible) return null
        if (messages.size <= WATERMARK && messages.zipWithNext().none { (a, b) -> afterSilence(a.createdAt, b.createdAt) }) {
            return null
        }
        val anchor = messages.lastOrNull()?.takeIf {
            it.role == MessageRole.USER && it.id.toString() == requestId && it.createdAt > scope.authorizedSince
        } ?: return null
        val seen = mutableSetOf(requestId)
        val reversed = mutableListOf<Turn>()
        var next = anchor
        for (i in messages.lastIndex - 1 downTo 1 step 2) {
            val user = messages[i - 1]
            val reply = messages[i]
            if (user.role != MessageRole.USER || reply.role != MessageRole.ASSISTANT ||
                reply.parentMessageId != user.id.toString() || reply.modelId != scope.modelId ||
                user.createdAt <= scope.authorizedSince || reply.createdAt < user.createdAt || next.createdAt < reply.createdAt ||
                user.seq <= 0 || reply.seq <= user.seq || next.seq <= reply.seq
            ) break
            if (listOf(user, reply).any {
                    val id = it.id.toString()
                    id !in eligible || !seen.add(id) || it.variantCount != 1 || it.variantIndex != 0 ||
                        !BotCasualNearContext.isSafeEntry(it, anchor.content, tasks)
                }
            ) break
            reversed += Turn(user, reply)
            next = user
        }
        val turns = reversed.asReversed()
        if (turns.isEmpty()) return null
        val dialogue = (turns.flatMap { listOf(it.user, it.reply) } + anchor).map { message ->
            RecoverableChatMessage(
                message.id.toString(), scope.assistantId, scope.sessionId, message.role.name,
                AgentReplyCompletion.displayText(message.content), message.createdAt,
            )
        }
        // A completed active window takes priority over older closed segments.
        val start = dialogue.indices.lastOrNull { i ->
            i > 0 && afterSilence(dialogue[i - 1].createdAtMs, dialogue[i].createdAtMs)
        } ?: 0
        if (start % 2 != 0) return null
        val source = if (dialogue.size - start > WATERMARK) dialogue.drop(start) else dialogue
        val context = BotConversationRecoveryContract.buildRecoverableConversationContext(
            assistantId = scope.assistantId,
            sessionId = scope.sessionId,
            allMessages = source,
            memoryEnabled = scope.current(),
            modelId = scope.modelId,
            // The anchor closes a gap but does not count as a completed message.
            summaryTriggerMessageCount = WATERMARK + 1,
            recentWindowMaxMessages = BotCasualNearContext.MAX_MESSAGES + 1,
            recentWindowBudgetChars = BotConversationRecoveryContract.DEFAULT_RECENT_WINDOW_BUDGET_CHARS + anchor.content.length,
            nowMs = anchor.createdAt,
            summaryGenerator = generator,
        )
        val checkpoint = context.activeCheckpoint ?: return null
        val count = checkpoint.coveredMessageCount
        if (count <= 0 || count % 2 != 0 || !scope.current()) return null
        val selected = turns.takeLast(source.size / 2)
        val split = count / 2
        if (split > selected.size || selected[split - 1].reply.id.toString() != checkpoint.coveredThroughMessageId) return null
        return Plan(scope, selected.take(split), selected.drop(split), checkpoint)
    }
}
