package io.zer0.muse.schedule

import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UtilityPurpose
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.R
import io.zer0.muse.data.BriefingArticle
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingKind
import io.zer0.muse.data.BriefingPlacement
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.briefingEditorialSourceAllowed
import io.zer0.muse.data.briefingFingerprint
import io.zer0.muse.data.completedTopicKey
import io.zer0.muse.data.fingerprintKey
import io.zer0.muse.data.topicDayKey
import io.zer0.muse.data.ui107DailyActionId
import io.zer0.muse.data.versionKey
import io.zer0.muse.notification.MuseNotificationManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal fun dailySummaryNotificationsEnabledOrFalse(value: Boolean?): Boolean = scheduleWorkEnabledOrFalse(value)

/** Returns the latest configured summary hour that has already passed today. */
internal fun latestDueDailySummaryHour(currentMinutes: Int, configuredSlots: Collection<Int>): Int? = configuredSlots
    .asSequence()
    .filter { it in 0..23 }
    .filter { it * 60 <= currentMinutes }
    .maxOrNull()

/**
 * 每日总结的唯一生成入口。
 *
 * Worker 和首页前台补偿都通过这里执行，避免“只投递了 WorkManager 但首页一直没有内容”
 * 以及同一个时点写入两条记录。时点抢占仍由 SettingsRepository 的 DataStore
 * 事务保证，Mutex 负责同一进程内的快速串行化。
 */
class DailySummaryService internal constructor(
    private val settings: SettingsRepository,
    private val conversations: BriefingConversations,
    private val followUps: io.zer0.muse.proactive.ConversationFollowUpRecorder,
    private val chatService: ChatService?,
    private val notificationManager: MuseNotificationManager?,
    private val appContext: android.content.Context,
) {

    private val mutex = Mutex()
    private val activeSlots = mutableSetOf<String>()

    /**
     * 前台打开首页时，为当前已经到点的时段立即生成一次总结。
     * 已经成功抢占过的时点不会重复生成；失败会释放抢占标记，允许下一次前台进入重试。
     */
    suspend fun generateCurrentSlotIfDue(nowMillis: Long = System.currentTimeMillis()): Boolean = mutex.withLock {
        val now = java.util.Calendar.getInstance().apply { timeInMillis = nowMillis }
        val currentMinutes = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
            now.get(java.util.Calendar.MINUTE)
        val configuredSlots = try {
            settings.dailySummarySlotsFlow.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "读取每日总结时段失败,跳过前台补偿: ${e.message}", e)
            return@withLock false
        }
        if (!settings.scheduleWorkEnabledFlow.first()) return@withLock false
        val dueHour = latestDueDailySummaryHour(currentMinutes, configuredSlots)
            ?: return@withLock false
        val zone = ZoneId.systemDefault()
        val targetDate = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val targetDateText = targetDate.toString()
        val slotKey = DailySummaryWorker.slotKey(targetDateText, dueHour, 0)
        val summaryDate = DailySummaryWorker.summaryDateForTarget(targetDateText, dueHour)
        val notificationsEnabled = try {
            settings.dailySummaryEnabledFlow.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "读取每日总结通知开关失败,按关闭通知处理: ${e.message}", e)
            dailySummaryNotificationsEnabledOrFalse(null)
        }
        generateForSlotLocked(slotKey, summaryDate, notificationsEnabled)
    }

    /** Worker 和前台补偿共享的时点生成入口。 */
    suspend fun generateForSlot(slotKey: String, summaryDate: LocalDate, notificationsEnabled: Boolean): Boolean = mutex.withLock {
        generateForSlotLocked(slotKey, summaryDate, notificationsEnabled)
    }

    private suspend fun generateForSlotLocked(slotKey: String, summaryDate: LocalDate, notificationsEnabled: Boolean): Boolean {
        if (!settings.scheduleWorkEnabledFlow.first()) return false
        if (settings.isDailySummarySlotCompleted(slotKey)) {
            Logger.d(TAG, "每日总结时点已完成,跳过: $slotKey")
            return true
        }
        var claimed = resultOf { settings.claimDailySummarySlot(slotKey) }
            .onError { message, throwable ->
                Logger.w(TAG, "每日总结时点抢占失败($slotKey): ${throwable?.message ?: message}")
            }
            .getOrNull() ?: false
        if (!claimed && slotKey !in activeSlots && !settings.isDailySummarySlotCompleted(slotKey)) {
            // claimed 只代表“曾经开始过”；若进程在保存前退出，当前进程没有活跃任务，
            // 释放旧占位并重新抢占，避免一次崩溃永久吞掉该时段。
            settings.releaseDailySummarySlot(slotKey)
            claimed = resultOf { settings.claimDailySummarySlot(slotKey) }.getOrNull() ?: false
        }
        if (!claimed) {
            Logger.d(TAG, "每日总结时点正在执行或已抢占,跳过: $slotKey")
            return false
        }
        activeSlots += slotKey
        return try {
            val generated = resultOf {
                generateAndDeliver(slotKey, summaryDate, notificationsEnabled)
            }.onError { message, throwable ->
                Logger.w(TAG, "每日总结生成失败($slotKey): ${throwable?.message ?: message}")
            }.getOrNull() == true
            if (!generated) {
                // 只有未保存成功时才释放占位，避免一次瞬时错误永久吞掉该时点。
                resultOf { settings.releaseDailySummarySlot(slotKey) }
                    .onError { message, throwable ->
                        Logger.w(TAG, "释放每日总结时点失败($slotKey): ${throwable?.message ?: message}")
                    }
            }
            generated
        } catch (error: CancellationException) {
            withContext(NonCancellable) {
                resultOf { settings.releaseDailySummarySlot(slotKey) }
                    .onError { _, failure -> Logger.w(TAG, "Could not release the cancelled briefing slot", failure) }
            }
            throw error
        } finally {
            activeSlots -= slotKey
        }
    }

    internal suspend fun refreshLocalFeed(now: Long = System.currentTimeMillis()) = mutex.withLock {
        if (!settings.scheduleWorkEnabledFlow.first() || !settings.memoryEnabledFlow.first()) return@withLock
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val space = settings.currentSpaceIdFlow.first()
        val history = settings.dailyBriefingsFlow.first().filter { it.isInSpace(space) }
        val followed = history.mapNotNullTo(mutableSetOf()) { it.followUpId }
        val today = date.toString()
        val covered = history.coveredContent(date) + settings.dailyBriefingEditorialSkips(date)
        val openTodos = (FEED_LIMIT - history.count { it.date == today && it.isFollowUp }).coerceAtLeast(0)
        val due = followUps.dueItems(now, now, followed, openTodos) { assistantId, spaceId ->
            spaceId == space && !settings.dailyBriefingIsReduced(spaceId, assistantId, followUp = true, now = now)
        }
        val remaining = FEED_LIMIT - history.count { it.date == today && !it.isFollowUp && it.source != null }
        val items = mutableListOf<DailyBriefingRecord>()
        if (remaining > 0 && !hasScheduledEditorialModel()) {
            val since = date.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
            val alreadyConsidered = covered + due.map { it.material.source.messageId }
            val candidates = conversations.editorialCandidates(since, now, alreadyConsidered, now)
            items += localStories(candidates, date, slotKey = null, space = space, limit = remaining)
        }
        for (followUp in due) {
            if (followUp.material.source.spaceId != space) continue
            val material = conversations.currentMaterial(followUp.material) ?: continue
            items += material.toRecord(date, slotKey = null, due = followUp)
        }
        settings.appendDailyBriefingFeed(items.filter { conversations.canOpenSource(it) }, space)
    }

    private suspend fun generateAndDeliver(slotKey: String, summaryDate: LocalDate, notificationsEnabled: Boolean): Boolean {
        val zone = ZoneId.systemDefault()
        val since = summaryDate.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = summaryDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val slot = slotKey.substringAfter('#')
        val targetDate = LocalDate.parse(slotKey.substringBefore('#'))
        val slotTime = java.time.LocalTime.of(slot.take(2).toInt(), slot.takeLast(2).toInt())
        val slotEnd = targetDate.atTime(slotTime).atZone(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val space = settings.currentSpaceIdFlow.first()
        val history = settings.dailyBriefingsFlow.first().filter { it.isInSpace(space) }
        val slotted = history.filter { it.slotKey != null }
        val completed = slotted.mapNotNullTo(mutableSetOf()) { it.followUpId }
        val today = summaryDate.toString()
        val inFeed = history.filter {
            it.date == today && it.slotKey == null && !it.isFollowUp && it.source != null
        }
        val mentioned = history.filterNot { it in inFeed }.coveredContent(summaryDate) +
            settings.dailyBriefingEditorialSkips(targetDate)
        val due = followUps.due(slotEnd, now, completed) { assistantId, spaceId ->
            spaceId == space && !settings.dailyBriefingIsReduced(spaceId, assistantId, followUp = true, now = now)
        }
        val contentAtLimit = history.count { it.date == today && !it.isFollowUp && it.source != null } >= FEED_LIMIT
        val reused = if (due == null && contentAtLimit) {
            inFeed.firstOrNull {
                it.placement == BriefingPlacement.FEED && it.article != null && conversations.canOpenSource(it)
            }
        } else null
        val candidates = if (due == null && !contentAtLimit) {
            conversations.editorialCandidates(since, minOf(dayEnd, slotEnd), mentioned, now)
                .filter { it.source.spaceId == space }
        } else emptyList()
        val editorial = if (candidates.isEmpty()) {
            BriefingEditorialDecision.Unavailable
        } else {
            selectEditorial(slotKey, candidates, now)
        }
        val decision = if (editorial is BriefingEditorialDecision.Publish && editorial.isDuplicate(history, summaryDate)) {
            BriefingEditorialDecision.Skip(setOf(editorial.material.source))
        } else editorial
        val entry = when {
            due != null -> {
                if (due.material.source.spaceId != space) return false
                val material = conversations.currentMaterial(due.material) ?: return false
                material.toRecord(summaryDate, slotKey, due)
            }
            reused != null -> reused.copy(slotKey = slotKey)
            else -> when (decision) {
                is BriefingEditorialDecision.Publish -> {
                    val material = conversations.currentMaterial(decision.material) ?: return false
                    material.toRecord(summaryDate, slotKey, due = null, article = decision.article)
                }
                is BriefingEditorialDecision.Skip -> null
                BriefingEditorialDecision.Unavailable ->
                    localStories(candidates, summaryDate, slotKey, space, limit = 1).firstOrNull()
            }
        }
        if (settings.currentSpaceIdFlow.first() != space || !settings.scheduleWorkEnabledFlow.first()) return false
        if (entry != null && !conversations.canOpenSource(entry)) return false
        val skipped = (decision as? BriefingEditorialDecision.Skip)?.sources.orEmpty()
        if (!settings.finishDailyBriefing(slotKey, entry, skipped)) return settings.isDailySummarySlotCompleted(slotKey)
        if (entry == null) return true
        if (notificationsEnabled && settings.dailySummaryEnabledFlow.first() && notificationManager?.isAppForeground() == false) {
            notificationManager.notifyReminder(
                title = appContext.getString(R.string.daily_briefing_title),
                message = appContext.getString(R.string.daily_briefing_notification),
                notificationId = DailySummaryWorker.NOTIF_ID_DAILY_SUMMARY,
                target = io.zer0.muse.notification.MuseNotificationTarget.DailyBriefing,
            )
        }
        return true
    }

    private suspend fun hasScheduledEditorialModel(): Boolean =
        chatService != null && settings.dailySummarySlotsFlow.first().any { it in 0..23 } && selectedSummaryModel() != null

    private suspend fun localStories(
        candidates: List<BriefingConversations.Material>,
        date: LocalDate,
        slotKey: String?,
        space: String,
        limit: Int,
    ): List<DailyBriefingRecord> {
        val stories = mutableListOf<DailyBriefingRecord>()
        for (candidate in candidates) {
            if (candidate.source.spaceId != space || !briefingEditorialSourceAllowed(candidate.text)) continue
            val material = conversations.currentMaterial(candidate) ?: continue
            if (briefingObservationPairs(material.text).size < 2 &&
                (material.local == null || !material.text.containsQuestion())
            ) continue
            val article = material.localArticle(appContext) ?: continue
            val entry = material.toRecord(date, slotKey, due = null, article = article)
            if (!conversations.canOpenSource(entry)) continue
            stories += entry
            if (stories.size == limit) break
        }
        return stories
    }

    private fun String.containsQuestion(): Boolean = '?' in this || '？' in this

    private fun BriefingEditorialDecision.Publish.isDuplicate(history: List<DailyBriefingRecord>, date: LocalDate): Boolean {
        val earliest = date.minusDays(6).toString()
        val fingerprint = article.editorial?.fingerprint ?: return false
        val lead = article.lead.briefingFingerprint()
        return history.any { entry ->
            val previous = entry.article ?: return@any false
            entry.date >= earliest && entry.assistantId == material.assistantId && entry.source != material.source &&
                (previous.editorial?.fingerprint == fingerprint || previous.lead.briefingFingerprint() == lead)
        }
    }

    private suspend fun List<DailyBriefingRecord>.coveredContent(date: LocalDate): MutableSet<String> {
        val today = date.toString()
        val since = date.minusDays(6).toString()
        val covered = mutableSetOf<String>()
        for (entry in this) {
            if (entry.isFollowUp) continue
            entry.source?.versionKey()?.let(covered::add)
            entry.article?.supportingSources.orEmpty().mapTo(covered) { it.versionKey() }
            val assistant = entry.assistantId ?: continue
            if (entry.date >= since) {
                entry.contentFingerprint?.let { covered += fingerprintKey(assistant, it) }
                entry.article?.localEvidence?.digest?.let { covered += fingerprintKey(assistant, it) }
            }
            entry.topicId?.takeIf { entry.date == today && conversations.canOpenSource(entry) }
                ?.let { covered += topicDayKey(assistant, it) }
        }
        val tasks = GlobalContext.getOrNull()?.getOrNull<AgentBotRepository>() ?: return covered
        val generation = ProcessWriteGate.generation
        val recent = filter { it.date >= since && it.topicId != null }.take(8)
        for (entry in recent) {
            val topic = entry.topicId ?: continue
            val assistant = entry.assistantId ?: continue
            val taskId = entry.ui107DailyActionId() ?: continue
            val resolved = resultOf {
                val task = tasks.getTask(taskId)?.takeIf { it.status == BotTaskStatus.SUCCEEDED }
                    ?: return@resultOf false
                !tasks.ui107DailyActionResult(task, generation).isNullOrBlank()
            }.onError { _, failure ->
                Logger.w(TAG, "Could not read the optional task receipt (${failure?.javaClass?.simpleName})")
            }.getOrNull() == true
            if (resolved) {
                covered += completedTopicKey(assistant, topic)
            }
        }
        return covered
    }

    private fun BriefingConversations.Material.toRecord(
        date: LocalDate,
        slotKey: String?,
        due: io.zer0.muse.proactive.ConversationFollowUpRecorder.Due?,
        article: BriefingArticle? = null,
    ): DailyBriefingRecord {
        val kind = when {
            due?.afterEvent == true -> BriefingKind.AFTER_EVENT
            due != null -> BriefingKind.BEFORE_EVENT
            else -> BriefingKind.CONTENT
        }
        val origin = if (due == null) source.versionKey() else "todo:${due.id}"
        return DailyBriefingRecord(
            date = date.toString(),
            text = "",
            slotKey = slotKey,
            assistantId = assistantId,
            assistantName = assistantName,
            source = source,
            followUpId = due?.id,
            kind = kind,
            image = image,
            feedKey = if (slotKey == null) DailyBriefingRecord.stableUuid("feed:${source.spaceId}:$origin") else null,
            observedAt = observedAt,
            article = article,
            topicId = topicId.takeIf { due == null },
            contentFingerprint = contentFingerprint.takeIf { due == null },
        )
    }

    private suspend fun selectedSummaryModel(): Model? {
        val model = settings.getPreferredModel() ?: return null
        val provider = (if (model.providerId.isBlank()) settings.get() else settings.getProviderById(model.providerId))
            ?: return null
        return model.takeIf { provider.hasProviderCredentials(it.id) && !it.catalogUnavailable && it.id !in provider.hiddenModelIds }
    }

    private suspend fun modelSlotIsEnabled(slotKey: String): Boolean {
        val hour = slotKey.substringAfter('#', "").take(2).toIntOrNull() ?: return false
        return settings.scheduleWorkEnabledFlow.first() && hour in settings.dailySummarySlotsFlow.first()
    }

    private suspend fun selectEditorial(
        slotKey: String,
        candidates: List<BriefingConversations.Material>,
        now: Long,
    ): BriefingEditorialDecision {
        val service = chatService ?: return BriefingEditorialDecision.Unavailable
        return try {
            withTimeoutOrNull(GEN_TIMEOUT_MS) {
                GenerationGate.withPermit {
                    if (settings.dailyBriefingModelAttempted(slotKey) || !modelSlotIsEnabled(slotKey)) {
                        return@withPermit BriefingEditorialDecision.Unavailable
                    }
                    val selected = selectedSummaryModel() ?: return@withPermit BriefingEditorialDecision.Unavailable
                    val shortlist = conversations.editorialShortlist(candidates)
                    val anchor = shortlist.firstOrNull()?.material ?: return@withPermit BriefingEditorialDecision.Unavailable
                    val source = anchor.source
                    val ticket = ConversationMemoryAuthorization.capture(anchor.assistantId, source.sessionId)
                        ?: return@withPermit BriefingEditorialDecision.Unavailable
                    suspend fun selectionIsCurrent(): Boolean =
                        ticket.isCurrent() && modelSlotIsEnabled(slotKey) && selectedSummaryModel() == selected &&
                            conversations.editorialShortlist(candidates) == shortlist

                    val result = service.completeText(
                        messages = listOf(
                            UIMessage(role = MessageRole.SYSTEM, content = briefingEditorialPrompt),
                            UIMessage(role = MessageRole.USER, content = shortlist.editorialInput(now)),
                        ),
                        model = selected,
                        temperature = 0.3f,
                        maxTokens = 512,
                        reasoningLevel = ReasoningLevel.OFF,
                        mode = ChatRequestMode.UTILITY,
                        beforeDispatch = {
                            check(
                                selectionIsCurrent() && settings.reserveDailyBriefingModelAttempt(slotKey, source.spaceId) &&
                                    selectionIsCurrent(),
                            ) { "The briefing source or slot is no longer eligible." }
                        },
                        utilityPurpose = UtilityPurpose.DAILY_SUMMARY,
                        singleAttempt = true,
                    ).text
                    if (selectionIsCurrent()) {
                        parseBriefingEditorialDecision(result, shortlist, appContext)
                    } else {
                        BriefingEditorialDecision.Unavailable
                    }
                }
            } ?: BriefingEditorialDecision.Unavailable
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "The optional daily briefing text was unavailable (${error.javaClass.name})")
            BriefingEditorialDecision.Unavailable
        }
    }

    companion object {
        private const val TAG = "DailySummaryService"
        private const val FEED_LIMIT = 3
        private const val GEN_TIMEOUT_MS = 60_000L
    }
}
