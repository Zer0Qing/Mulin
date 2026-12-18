package io.zer0.muse.tools.reminder

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.quicknote.QuickNoteDao
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.ReminderNotificationAccess
import io.zer0.muse.notification.reminderNotificationAccess
import io.zer0.muse.proactive.ReminderDeliveryStatus
import io.zer0.muse.proactive.agreedReminderDelivery
import io.zer0.muse.notification.MuseNotificationTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * v1.136: 本地定时提醒存储。
 *
 * 使用 JSON 文件持久化提醒列表,配合 [ReminderAlarmReceiver] + AlarmManager 在指定时间触发通知。
 * 普通提醒在投递成功后移除，任务提醒保留投递结果供回执读取。
 *
 * v2.6.x: 除了「用户设的提醒」本身，条目还记录了闹钟是否真的排上了、用的是不是精确闹钟、
 * 上次排期失败的原始原因。这样 [io.zer0.muse.tools.ReminderToolsRegistrar] 的 `list_reminders`
 * 才能如实告诉用户「这条闹钟没排上，可能不会响」，而不是不管闹钟在不在都当成「未触发」列出。
 */
class ReminderStore(
    private val context: Context,
    private val noteDao: QuickNoteDao? = null,
    private val scheduleNote: ((ReminderEntry) -> ReminderAlarmScheduler.ScheduleResult)? = null,
    private val notifyNote: ((String, ReminderEntry) -> Boolean)? = null,
    private val originResolver: ReminderOriginResolver = ReminderOriginResolver.from(context),
    private val scheduleAgreementAlarm: ((ReminderEntry) -> ReminderAlarmScheduler.ScheduleResult)? = null,
    private val notifyAgreement: ((ReminderEntry, MuseNotificationTarget) -> Boolean)? = null,
) {
    private val notes get() = noteDao ?: MuseDb.get(context).quickNoteDao()

    private val file by lazy { java.io.File(context.filesDir, "reminders/reminders.json") }

    /** 读改写共享锁：开机重排与前台重排可能并发，避免把文件写坏。 */
    private val ioLock get() = sharedIoLock

    private val lastError = java.util.concurrent.atomic.AtomicReference<String?>(null)

    /** 消费最近一次损坏提示(UI 展示后调用)。 */
    fun consumeError(): String? = lastError.getAndSet(null)

    /** 读取全部提醒。 */
    fun list(): List<ReminderEntry> {
        return readAll(strict = false).filterNot { it.retainedDelivery || it.cancelled }
    }

    /** 根据 id 获取单个提醒。 */
    fun get(id: String): ReminderEntry? {
        return readAll(strict = false).find { it.id == id }
    }

    internal fun observe(id: String): Flow<ReminderEntry?> = changes.map { withContext(Dispatchers.IO) { get(id) } }.distinctUntilChanged()

    internal fun observeAgreementHistory(): Flow<Result<List<ReminderEntry>>> = changes.map {
        withContext(Dispatchers.IO) {
            runCatching {
                readAll().filter { !it.cancelled && !it.isNote && it.quickTaskId == null }
                    .sortedByDescending { it.triggerAtMillis }
            }
        }
    }.distinctUntilChanged()

    internal suspend fun captureOrigin(sessionId: String?, assistantId: String?): ReminderOrigin? =
        originResolver.capture(sessionId, assistantId)

    /** 点击参数只给账本 id，助手和会话身份始终从已落盘记录重查。 */
    internal suspend fun resolveNotificationOrigin(id: String): ReminderOrigin? {
        val entry = withContext(Dispatchers.IO) { get(id) } ?: return null
        val origin = entry.origin?.takeIf { entry.agreement && !entry.cancelled } ?: return null
        return origin.takeIf { originResolver.verify(it) == ReminderOriginAccess.CHAT }
    }

    internal sealed interface AgreementSchedule {
        data object PastTime : AgreementSchedule
        data class Recorded(
            val entry: ReminderEntry,
            val reused: Boolean,
            val needsExactPermission: Boolean = false,
        ) : AgreementSchedule
    }

    internal fun armAgreement(
        title: String, message: String, at: Long, origin: ReminderOrigin?, replayKey: String?,
        now: Long = System.currentTimeMillis(),
    ): AgreementSchedule = synchronized(ioLock) {
        val all = readAll().toMutableList()
        val sameRequest = all.firstOrNull { row ->
            row.agreement && row.matchesOrigin(origin) && (
                replayKey != null && row.replayKey == replayKey ||
                    (!row.cancelled || replayKey == null) && row.triggerAtMillis == at &&
                    row.title == title && row.message == message
                )
        }
        if (sameRequest != null && (sameRequest.alarmLive || sameRequest.agreementTerminal || sameRequest.triggerAtMillis <= now)) {
            val existing = revalidateOrigin(sameRequest)
            if (existing != sameRequest) {
                all[all.indexOf(sameRequest)] = existing
                writeAll(all)
            }
            return@synchronized AgreementSchedule.Recorded(existing, reused = true)
        }
        if (at <= now) return@synchronized AgreementSchedule.PastTime
        val occurrence = sameRequest ?: ReminderEntry(
            id = java.util.UUID.randomUUID().toString(), title = title, message = message,
            triggerAtMillis = at, createdAtMillis = now,
            targetType = if (origin == null) ReminderAlarmReceiver.TARGET_HOME else ReminderAlarmReceiver.TARGET_CHAT_AGREEMENT,
            origin = origin, replayKey = replayKey, agreement = true,
        ).also {
            all.add(it)
            writeAll(all)
        }
        val current = revalidateOrigin(occurrence)
        val result = scheduleAgreementAlarm?.invoke(current) ?: ReminderAlarmScheduler.schedule(
            context, current.id, current.title, current.message, current.triggerAtMillis, current.targetType, current.targetId,
        )
        val updated = current.copy(
            alarmScheduledAt = if (result.scheduled) now else 0L,
            scheduledExact = result.exact,
            scheduleError = if (result.scheduled) null else result.error ?: "alarm_schedule_failed",
        )
        all[all.indexOf(occurrence)] = updated
        writeAll(all)
        AgreementSchedule.Recorded(updated, reused = false, needsExactPermission = result.needsExactPermission)
    }

    internal fun cancelAgreement(id: String, originatingChat: ReminderOrigin?): Boolean = synchronized(ioLock) {
        val all = readAll().toMutableList()
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized false
        val entry = all[index]
        if (!entry.agreement || entry.cancelled || !entry.matchesOrigin(originatingChat) ||
            entry.origin != null && (originatingChat?.canOpenChat != true || revalidateOrigin(entry).origin?.canOpenChat != true)
        ) return@synchronized false
        all[index] = entry.copy(cancelled = true, alarmScheduledAt = 0L)
        writeAll(all)
        ReminderAlarmScheduler.cancel(context, id, scoped = entry.origin != null)
        true
    }

    /** 用户主动撤销一条约定提醒：不改动其他提醒、不删历史，只取消闹钟并标记已撤销。 */
    internal fun revokeAgreement(id: String): Boolean = synchronized(ioLock) {
        val all = readAll().toMutableList()
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized false
        val entry = all[index]
        if (!entry.agreement || entry.cancelled) return@synchronized false
        all[index] = entry.copy(cancelled = true, alarmScheduledAt = 0L)
        writeAll(all)
        ReminderAlarmScheduler.cancel(context, id, scoped = entry.origin != null)
        true
    }

    internal fun failedNoteReminders(): Flow<Map<String, Long>> = changes.map {
        withContext(Dispatchers.IO) {
            list().filter { it.isNote && it.deliveryFailed }.associate { it.targetId to it.triggerAtMillis }
        }
    }.distinctUntilChanged()

    /** 仅存定位信息。旧闹钟重排后也不再携带笔记正文。 */
    private fun noteEntry(id: String, at: Long) = ReminderEntry(
        id,
        context.getString(R.string.quick_notes_title),
        "",
        at,
        System.currentTimeMillis(),
        targetType = ReminderAlarmReceiver.TARGET_QUICK_NOTE,
        targetId = id,
    )

    private fun schedule(entry: ReminderEntry) = scheduleNote?.invoke(entry) ?: ReminderAlarmScheduler.schedule(
        context, entry.id, entry.title, entry.message, entry.triggerAtMillis, entry.targetType, entry.targetId,
    )

    internal fun armNote(id: String, at: Long): ReminderAlarmScheduler.ScheduleResult = synchronized(ioLock) {
        require(at > System.currentTimeMillis())
        val note = checkNotNull(notes.activeReminderNote(id))
        val all = readAll()
        val previous = all.find { it.id == id }
        check(previous == null || previous.isNote && previous.targetId == id)
        val pending = noteEntry(id, at)
        val remaining = all.filterNot { it.isNote && it.targetId == id }
        val result = schedule(pending)
        try {
            if (result.scheduled) {
                writeAll(remaining + pending.copy(alarmScheduledAt = System.currentTimeMillis(), scheduledExact = result.exact))
                check(notes.replaceReminder(id, note.reminderAt, at) == 1)
                return@synchronized result
            }
        } catch (error: Exception) {
            runCatching { restorePreviousAlarm(id, previous, remaining) }.onFailure { error.addSuppressed(it) }
            throw error
        }
        restorePreviousAlarm(id, previous, remaining)
        result
    }

    private fun restorePreviousAlarm(id: String, previous: ReminderEntry?, remaining: List<ReminderEntry>) {
        ReminderAlarmScheduler.cancel(context, id)
        if (previous != null && notes.activeReminderNote(id)?.reminderAt == previous.triggerAtMillis) {
            if (previous.deliveryFailed || schedule(previous).scheduled) {
                writeAll(remaining + previous)
                return
            }
            notes.replaceReminder(id, previous.triggerAtMillis, 0)
        }
        writeAll(remaining)
    }

    internal fun cancelNote(id: String, expected: Long? = null): Boolean = synchronized(ioLock) {
        val note = notes.activeReminderNote(id)
        if (expected != null && note != null && note.reminderAt != expected) return@synchronized false
        if (note != null && note.reminderAt > 0) {
            if (notes.replaceReminder(id, note.reminderAt, 0) != 1) return@synchronized false
        }
        discardNoteAlarms(setOf(id))
        true
    }

    internal fun discardNoteAlarms(ids: Set<String>) = synchronized(ioLock) {
        if (ids.isEmpty()) return@synchronized
        val inactive = ids.filterTo(mutableSetOf()) { (notes.activeReminderNote(it)?.reminderAt ?: 0L) == 0L }
        val all = readAll()
        val discarded = all.filter { it.isNote && it.targetId in inactive }
        discarded.forEach { ReminderAlarmScheduler.cancel(context, it.id) }
        inactive.forEach { cancelPostedNote(it) }
        if (discarded.isNotEmpty()) writeAll(all - discarded.toSet())
    }

    private fun cancelPostedNote(id: String) {
        runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.cancel(id.hashCode()) }
            .onFailure { Logger.w(TAG, "撤下记录通知失败", it) }
    }

    /** 加密提交与通知投递互斥，撤下已展示的旧内容。 */
    internal fun commitEncryption(original: QuickNoteEntity, encrypt: Boolean, result: String) = synchronized(ioLock) {
        if (encrypt) {
            readAll().filter { it.isNote && it.targetId == original.id }.forEach { entry ->
                if (entry.alarmLive && entry.triggerAtMillis > System.currentTimeMillis()) {
                    check(schedule(entry).scheduled)
                }
            }
            cancelPostedNote(original.id)
        }
        check(
            notes.changeEncryption(
                original.id, encrypt, original.content, original.encryptedContent, result, System.currentTimeMillis(),
            ) == 1,
        )
    }

    internal fun armQuickTask(receiptId: String, title: String, message: String, at: Long): Boolean = synchronized(ioLock) {
        val now = System.currentTimeMillis()
        if (at <= now) return@synchronized false
        val id = ReminderAlarmReceiver.QUICK_TASK_PREFIX + receiptId
        val all = readAll().toMutableList()
        val index = all.indexOfFirst { it.id == id }
        val previous = all.getOrNull(index)
        if (previous?.isNote == true) return@synchronized false
        if (previous?.alarmLive == true && !previous.retainedDelivery && !previous.deliveryFailed && previous.triggerAtMillis == at) {
            return@synchronized true
        }
        val pending = ReminderEntry(
            id,
            title,
            message,
            at,
            now,
            targetType = ReminderAlarmReceiver.TARGET_QUICK_TASK,
            targetId = receiptId,
        )
        val position = if (index >= 0) index else all.size
        if (previous == null) all.add(pending) else all[position] = pending
        writeAll(all)
        if (previous != null) ReminderAlarmScheduler.cancel(context, id)
        // A due broadcast uses the same lock and sees the outcome of arming this entry.
        val result = ReminderAlarmScheduler.schedule(context, id, title, message, at, pending.targetType, receiptId)
        all[position] = if (result.scheduled) {
            pending.copy(alarmScheduledAt = System.currentTimeMillis(), scheduledExact = result.exact)
        } else {
            pending.copy(scheduleError = result.error ?: "alarm_schedule_failed")
        }
        try {
            writeAll(all)
        } catch (failure: Exception) {
            if (result.scheduled) ReminderAlarmScheduler.cancel(context, id)
            throw failure
        }
        result.scheduled
    }

    internal fun deliverScheduled(
        id: String,
        expectedAt: Long,
        now: Long = System.currentTimeMillis(),
        retryFailedOnly: Boolean = false,
    ): Boolean = synchronized(ioLock) {
        val all = readAll().toMutableList()
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized false
        val entry = all[index]
        if (entry.retainedDelivery || entry.agreementTerminal || entry.missedWindow || entry.triggerAtMillis > now ||
            (expectedAt > 0 && entry.triggerAtMillis != expectedAt)
        ) return@synchronized false
        if (retryFailedOnly && !entry.deliveryFailed) return@synchronized false
        if (entry.isNote && (entry.triggerAtMillis > now || !entry.alarmLive && !entry.deliveryFailed)) {
            return@synchronized false
        }
        if (entry.quickTaskId != null && (entry.triggerAtMillis > now || (!entry.alarmLive && !entry.deliveryFailed))) {
            return@synchronized false
        }
        deliverLocked(all, index, entry.title, now)
    }

    internal fun removeOrphanedQuickTasks(keep: Set<String>) = synchronized(ioLock) {
        val current = readAll()
        val orphaned = current.filter { it.quickTaskId?.let { id -> id !in keep } == true }
        if (orphaned.isNotEmpty()) {
            writeAll(current - orphaned.toSet())
            orphaned.forEach { ReminderAlarmScheduler.cancel(context, it.id) }
        }
    }

    /**
     * 添加一条提醒并持久化（此时尚未排期，`alarmScheduledAt == 0`）。
     *
     * @return 提醒 id
     */
    fun add(
        title: String,
        message: String,
        triggerAtMillis: Long,
        id: String? = null,
        targetType: String = ReminderAlarmReceiver.TARGET_HOME,
        targetId: String = "",
    ): String {
        val entry = ReminderEntry(
            id = id?.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString(),
            title = title,
            message = message,
            triggerAtMillis = triggerAtMillis,
            createdAtMillis = System.currentTimeMillis(),
            targetType = targetType,
            targetId = targetId,
        )
        synchronized(ioLock) {
            val all = readAll().toMutableList()
            if (id == null && targetType == ReminderAlarmReceiver.TARGET_HOME) {
                all.firstOrNull {
                    it.targetType == targetType && it.targetId == targetId && it.quickTaskId == null && !it.agreement &&
                        it.triggerAtMillis == triggerAtMillis && it.title == title && it.message == message
                }?.let { return it.id }
            }
            check(all.none { it.id == entry.id })
            all.add(entry)
            writeAll(all)
        }
        return entry.id
    }

    /**
     * 记录一次投递结果。成功时由调用方决定是否移除；
     * 失败时保留条目，让用户在 `list_reminders` 中能看到并手动补发或标记处理。
     */
    fun markDelivery(id: String, delivered: Boolean, atMillis: Long = System.currentTimeMillis()): Boolean = synchronized(ioLock) {
        val all = readAll().toMutableList()
        val idx = all.indexOfFirst { it.id == id }
        if (idx >= 0) {
            all[idx] = all[idx].copy(
                lastTriggerAtMillis = atMillis,
                deliveryFailed = !delivered,
            )
            writeAll(all)
        }
        idx >= 0
    }

    /** 删除指定 id 的提醒。 */
    fun remove(id: String): Boolean = synchronized(ioLock) {
        val all = readAll().toMutableList()
        val removed = all.removeIf { it.id == id }
        if (removed) writeAll(all)
        removed
    }

    /** 记录一次成功排期（供 `list_reminders` 判定「已排期」）。 */
    fun markScheduled(id: String, exact: Boolean, atMillis: Long) = synchronized(ioLock) {
        val all = readAll().toMutableList()
        val idx = all.indexOfFirst { it.id == id }
        if (idx >= 0) {
            all[idx] = all[idx].copy(
                alarmScheduledAt = atMillis,
                scheduledExact = exact,
                scheduleError = null,
            )
            writeAll(all)
        }
    }

    /** 记录一次排期失败（供 `list_reminders` 判定「可能不会响」）。 */
    fun markScheduleFailed(id: String, error: String) = synchronized(ioLock) {
        val all = readAll().toMutableList()
        val idx = all.indexOfFirst { it.id == id }
        if (idx >= 0) {
            all[idx] = all[idx].copy(alarmScheduledAt = 0L, scheduleError = error)
            writeAll(all)
        }
    }

    /**
     * 重启后重新排期，并按原 ID 补发过期提醒。
     *
     * 每次投递仅更新当前文件里的对应条目，避免覆盖其他失败记录或并发新增内容。
     * 系统确认成功才移除该条；失败或确认前中断时保留原 ID，供后续继续核对。
     */
    fun rescheduleAll(now: Long = System.currentTimeMillis()): RescheduleSummary {
        // 开机广播与冷启动可能同时触发重排；用进程内互斥避免对同一批过期提醒重复补发。
        if (!rescheduleGuard.compareAndSet(false, true)) {
            Logger.i(TAG, "已有重排在执行，跳过本次")
            return RescheduleSummary(
                rescheduled = 0,
                catchUpNotified = 0,
                failed = 0,
                exact = ReminderAlarmScheduler.canScheduleExact(context),
            )
        }
        try {
            return rescheduleAllLocked(now)
        } finally {
            rescheduleGuard.set(false)
        }
    }

    private fun rescheduleAllLocked(now: Long): RescheduleSummary {
        var rescheduled = 0
        var failed = 0
        val overdue = mutableListOf<ReminderEntry>()
        synchronized(ioLock) {
            val all = readAll()
            val pending = if (noteDao != null || all.any { it.isNote }) {
                runCatching { notes.pendingNoteReminders().associate { it.id to it.at } }.onFailure {
                    Logger.w(TAG, "无法核对笔记，暂缓笔记提醒重排", it)
                }.getOrNull()
            } else {
                emptyMap()
            }
            val valid = all.filter { entry ->
                val keep = !entry.isNote || pending == null ||
                    (entry.targetId == entry.id && pending[entry.id] == entry.triggerAtMillis)
                if (!keep) ReminderAlarmScheduler.cancel(context, entry.id)
                keep
            }
            val known = valid.mapTo(mutableSetOf()) { it.id }
            val missed = pending.orEmpty().mapNotNull { (id, at) ->
                if (id in known) return@mapNotNull null
                // 旧版本成功投递后可能只剩 Room 时间，不能重发无账本的过期项。
                if (at <= now) {
                    notes.replaceReminder(id, at, 0)
                    return@mapNotNull null
                }
                noteEntry(id, at)
            }
            val updated = (valid + missed).mapNotNull { original ->
                if (original.retainedDelivery || original.agreementTerminal || original.missedWindow ||
                    original.isNote && pending == null
                ) return@mapNotNull original
                val entry = revalidateOrigin(original)
                if (entry.triggerAtMillis <= now) {
                    if (entry.isNote && !entry.alarmLive && !entry.deliveryFailed) {
                        notes.replaceReminder(entry.targetId, entry.triggerAtMillis, 0)
                        return@mapNotNull null
                    }
                    if (!entry.isNote && entry.quickTaskId == null &&
                        agreedReminderDelivery(entry.id, entry.triggerAtMillis, now, true).status == ReminderDeliveryStatus.MISSED_PAST_WINDOW
                    ) {
                        return@mapNotNull entry.copy(lastTriggerAtMillis = now, missedWindow = true, deliveryFailed = false)
                    }
                    if (entry.quickTaskId == null || entry.alarmLive || entry.deliveryFailed) overdue.add(entry)
                    entry
                } else {
                    // 排期与条目更新同锁，旧排期不能覆盖并发调整后的条目。
                    val res = if (entry.isNote) {
                        schedule(entry)
                    } else {
                        ReminderAlarmScheduler.schedule(
                            context = context,
                            id = entry.id,
                            title = entry.title,
                            message = entry.message,
                            triggerAtMillis = entry.triggerAtMillis,
                            targetType = entry.targetType,
                            targetId = entry.targetId,
                        )
                    }
                    if (res.scheduled) {
                        rescheduled++
                        entry.copy(alarmScheduledAt = now, scheduledExact = res.exact, scheduleError = null)
                    } else {
                        failed++
                        if (entry.isNote) {
                            notes.replaceReminder(entry.targetId, entry.triggerAtMillis, 0)
                            ReminderAlarmScheduler.cancel(context, entry.id)
                            return@mapNotNull null
                        }
                        entry.copy(alarmScheduledAt = 0L, scheduleError = res.error ?: "alarm_schedule_failed")
                    }
                }
            }
            if (updated != all) writeAll(updated)
        }
        var deliveredCount = 0
        overdue.forEach { entry ->
            val delivered = synchronized(ioLock) {
                val all = readAll().toMutableList()
                val index = all.indexOf(entry)
                if (index < 0) return@synchronized false
                val title = context.getString(R.string.tool_reminder_catchup_title, entry.title)
                deliverLocked(all, index, title, now)
            }
            if (delivered) deliveredCount++
            Logger.i(TAG, "补发错过的提醒: id=${entry.id}, delivered=$delivered")
        }
        Logger.i(
            TAG,
            "提醒重排完成: 成功=$rescheduled, 补发=${overdue.size}, 失败=$failed",
        )
        return RescheduleSummary(
            rescheduled = rescheduled,
            catchUpNotified = overdue.size,
            failed = failed,
            exact = ReminderAlarmScheduler.canScheduleExact(context),
            delivered = deliveredCount,
        )
    }

    private fun deliverLocked(all: MutableList<ReminderEntry>, index: Int, title: String, now: Long): Boolean {
        val entry = revalidateOrigin(all[index])
        val notifier = if (!entry.isNote && entry.quickTaskId == null) MuseNotificationManager(context) else null
        if (notifier != null) {
            val policy = agreedReminderDelivery(
                entry.id, entry.triggerAtMillis, now, reminderNotificationAccess(context) == ReminderNotificationAccess.AVAILABLE,
            )
            if (!policy.shouldPostSystemNotification) {
                val missed = policy.status == ReminderDeliveryStatus.MISSED_PAST_WINDOW
                all[index] = entry.copy(lastTriggerAtMillis = now, deliveryFailed = !missed, missedWindow = missed)
                writeAll(all)
                return false
            }
        }
        val pendingRecord = ReminderDeliveryLedger.beginDelivery(
            ReminderDeliveryLedger.Record(
                id = entry.id,
                notificationId = entry.id.hashCode(),
                plannedAtMs = entry.triggerAtMillis,
                triggeredAtMs = entry.lastTriggerAtMillis,
                phase = ledgerPhase(entry),
                attempts = entry.deliveryAttempts,
                lastEventAtMs = entry.lastTriggerAtMillis,
            ),
            nowMs = now,
        )
        val occurrence = "reminder:${entry.id}:${entry.createdAtMillis}:${entry.triggerAtMillis}"
        fun postOnce(send: () -> Boolean): Boolean = io.zer0.muse.notification.NotificationPostReceipts.post(context, occurrence, send)
        val delivered = if (entry.isNote) {
            val note = notes.activeReminderNote(entry.targetId)
            if (note == null || note.id != entry.id || note.reminderAt != entry.triggerAtMillis) {
                all.removeAt(index)
                writeAll(all)
                return false
            }
            val current = if (note.encrypted) {
                noteEntry(note.id, entry.triggerAtMillis)
            } else {
                entry.copy(title = note.title, message = note.content)
            }
            val heading = if (title == entry.title) {
                current.title
            } else {
                context.getString(R.string.tool_reminder_catchup_title, current.title)
            }
            val alreadyPosted = runCatching {
                context.getSystemService(android.app.NotificationManager::class.java)?.activeNotifications?.any {
                    it.id == entry.id.hashCode() && it.postTime >= entry.triggerAtMillis
                } == true
            }.onFailure { Logger.w(TAG, "无法检查已显示的提醒，继续投递", it) }.getOrDefault(false)
            postOnce {
                alreadyPosted || (notifyNote?.invoke(heading, current) ?: postReminderNotification(heading, current))
            }.also { posted ->
                if (posted) notes.replaceReminder(note.id, entry.triggerAtMillis, 0)
            }
        } else {
            postOnce { postReminderNotification(title, entry, notifier ?: MuseNotificationManager(context)) }
        }
        val confirmed = ReminderDeliveryLedger.confirm(pendingRecord, delivered, nowMs = now)
        if (delivered && entry.quickTaskId == null && !entry.agreement) {
            all.removeAt(index)
        } else {
            all[index] = entry.copy(
                lastTriggerAtMillis = now,
                deliveryFailed = !delivered,
                notified = delivered && entry.agreement,
                deliveryAttempts = confirmed.attempts,
                deliveryPhase = confirmed.phase.name,
            )
        }
        writeAll(all)
        return delivered
    }

    private fun ledgerPhase(entry: ReminderEntry): ReminderDeliveryLedger.Phase =
        ReminderDeliveryLedger.Phase.entries.firstOrNull { it.name == entry.deliveryPhase }
            ?: ReminderDeliveryLedger.Phase.UNCONFIRMED

    private fun revalidateOrigin(entry: ReminderEntry): ReminderEntry {
        val origin = entry.origin?.takeIf { it.canOpenChat } ?: return entry
        val access = runBlocking { originResolver.verify(origin) }
        return if (access == ReminderOriginAccess.RECORD) entry.copy(origin = origin.copy(canOpenChat = false)) else entry
    }

    /** 投递一条提醒，返回系统是否确认通知已发出。 */
    private fun postReminderNotification(
        title: String, entry: ReminderEntry, notifier: MuseNotificationManager = MuseNotificationManager(context),
    ): Boolean {
        val quickTaskId = entry.quickTaskId
        val target = when {
            entry.agreement -> MuseNotificationTarget.ReminderOccurrence(entry.id)
            quickTaskId != null -> MuseNotificationTarget.QuickTask(quickTaskId)
            entry.targetType == ReminderAlarmReceiver.TARGET_QUICK_NOTE && entry.targetId.isNotBlank() ->
                MuseNotificationTarget.QuickNote(entry.targetId)
            else -> MuseNotificationTarget.Home
        }
        if (entry.agreement) notifyAgreement?.let { return it(entry, target) }
        return notifier.notifyReminder(
            title = title,
            message = entry.message,
            notificationId = entry.id.hashCode(),
            target = target,
        )
    }

    /** 内部读取全部提醒(文件不存在时返回空列表)。 */
    private fun readAll(strict: Boolean = true): List<ReminderEntry> = synchronized(ioLock) {
        if (!file.exists()) return@synchronized emptyList()
        val entries = try {
            AppJson.decodeFromString(ListSerializer(ReminderEntry.serializer()), file.readText())
        } catch (e: Exception) {
            if (lastError.get() == null) backupCorruptFile()
            val diagnostic = "提醒账本损坏或无法读取，保留原文件"
            lastError.set(diagnostic)
            Logger.e(TAG, diagnostic)
            if (strict) throw e
            return@synchronized emptyList()
        }
        val safe = entries.map { it.withoutNoteBody() }
        if (safe != entries) writeAll(safe)
        safe
    }

    private fun ReminderEntry.withoutNoteBody(): ReminderEntry =
        if (isNote) copy(title = context.getString(R.string.quick_notes_title), message = "") else this

    private fun backupCorruptFile() {
        runCatching {
            if (file.exists()) {
                val backup = java.io.File(file.parentFile, "${file.name}.bak-${file.lastModified()}-${file.length()}")
                if (!backup.exists()) file.copyTo(backup)
                Logger.w(TAG, "损坏的提醒文件已保留副本")
            }
        }.onFailure { Logger.w(TAG, "备份损坏文件失败: ${it.message}") }
    }

    /** 内部写入全部提醒(先写临时文件再改名，避免写到一半崩溃留下损坏文件)。 */
    private fun writeAll(list: List<ReminderEntry>) {
        try {
            file.parentFile?.mkdirs()
            val payload = AppJson.encodeToString(ListSerializer(ReminderEntry.serializer()), list.map { it.withoutNoteBody() })
            AtomicFileStore.writeText(file, payload)
            changes.update { it + 1 }
        } catch (e: Exception) {
            Logger.w(TAG, "写入提醒列表失败: ${e.message}")
            throw e
        }
    }

    /** 重排结果统计。 */
    data class RescheduleSummary(
        val rescheduled: Int,
        val catchUpNotified: Int,
        val failed: Int,
        val exact: Boolean,
        val delivered: Int = 0,
    )

    companion object {
        private val sharedIoLock = Any()
        private val changes = MutableStateFlow(0L)
        private const val TAG = "ReminderStore"

        /** 跨实例的重排互斥（Receiver 与 MuseApp 各自 new 一个 Store，需共享此标记）。 */
        private val rescheduleGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    }
}

@Serializable
data class ReminderEntry(
    @SerialName("id") val id: String,
    @SerialName("title") val title: String,
    @SerialName("message") val message: String,
    @SerialName("trigger_at") val triggerAtMillis: Long,
    @SerialName("created_at") val createdAtMillis: Long,
    /** 通知点击后要跳转的目标类型（home / quick_note）。 */
    @SerialName("target_type") val targetType: String = ReminderAlarmReceiver.TARGET_HOME,
    /** 目标 id（快速记录时为笔记 id）。 */
    @SerialName("target_id") val targetId: String = "",
    /** 上次成功排期的时间戳；0 表示尚未排上（或排期失败）。 */
    @SerialName("alarm_scheduled_at") val alarmScheduledAt: Long = 0L,
    /** 上次排期用的是否为精确闹钟；false 表示已降级为非精确，可能延迟。 */
    @SerialName("scheduled_exact") val scheduledExact: Boolean = true,
    /** 上次排期失败的原始原因；null 表示没有失败记录。 */
    @SerialName("schedule_error") val scheduleError: String? = null,
    /** 最后一次到点触发的时间；0 表示尚未触发。 */
    @SerialName("last_trigger_at") val lastTriggerAtMillis: Long = 0L,
    /** 最后一次投递是否失败。失败时条目保留在列表中，供用户在应用内处理。 */
    @SerialName("delivery_failed") val deliveryFailed: Boolean = false,
    @SerialName("missed_window") val missedWindow: Boolean = false,
    @SerialName("agreement") val agreement: Boolean = false,
    @SerialName("origin") val origin: ReminderOrigin? = null,
    @SerialName("replay_key") val replayKey: String? = null,
    @SerialName("notified") val notified: Boolean = false,
    @SerialName("cancelled") val cancelled: Boolean = false,
    /** 提醒投递对账次数；未确认时条目保留，重启后仍可继续核对。 */
    @SerialName("delivery_attempts") val deliveryAttempts: Int = 0,
    /** [ReminderDeliveryLedger.Phase] 名称，与 deliveryAttempts 一同落盘。 */
    @SerialName("delivery_phase") val deliveryPhase: String = "",
) {
    /** 闹钟是否当前有效：已排期且未记录失败。 */
    val alarmLive: Boolean get() = alarmScheduledAt > 0L && scheduleError == null

    internal val agreementTerminal: Boolean get() = agreement && (cancelled || notified || missedWindow)

    internal fun matchesOrigin(other: ReminderOrigin?): Boolean = origin?.sameSource(other) ?: (other == null)

    internal val isNote: Boolean get() = targetType == ReminderAlarmReceiver.TARGET_QUICK_NOTE

    internal val quickTaskId: String?
        get() = when {
            targetType == ReminderAlarmReceiver.TARGET_QUICK_TASK -> targetId.takeIf(String::isNotBlank)
            !isNote && id.startsWith(ReminderAlarmReceiver.QUICK_TASK_PREFIX) ->
                id.removePrefix(ReminderAlarmReceiver.QUICK_TASK_PREFIX).takeIf(String::isNotBlank)
            else -> null // Only task reminders reserve a receipt after delivery.
        }

    internal val retainedDelivery: Boolean get() = quickTaskId != null && lastTriggerAtMillis > 0 && !deliveryFailed
}
