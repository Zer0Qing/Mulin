package io.zer0.muse.tools.reminder

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.MuseNotificationTarget
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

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
class ReminderStore(private val context: Context) {

    private val file by lazy { java.io.File(context.filesDir, "reminders/reminders.json") }

    /** 读改写共享锁：开机重排与前台重排可能并发，避免把文件写坏。 */
    private val ioLock get() = sharedIoLock

    @Volatile
    private var lastError: String? = null

    /** 消费最近一次损坏提示(UI 展示后调用)。 */
    fun consumeError(): String? {
        val e = lastError
        lastError = null
        return e
    }

    /** 读取全部提醒。 */
    fun list(): List<ReminderEntry> {
        return readAll().filterNot(ReminderEntry::retainedDelivery)
    }

    /** 根据 id 获取单个提醒。 */
    fun get(id: String): ReminderEntry? {
        return readAll().find { it.id == id }
    }

    internal fun observe(id: String): Flow<ReminderEntry?> =
        changes.map { withContext(Dispatchers.IO) { get(id) } }.distinctUntilChanged()

    internal fun armQuickTask(receiptId: String, title: String, message: String, at: Long): Boolean = synchronized(ioLock) {
        val now = System.currentTimeMillis()
        if (at <= now) return@synchronized false
        val id = ReminderAlarmReceiver.QUICK_TASK_PREFIX + receiptId
        val all = readAll().toMutableList()
        val index = all.indexOfFirst { it.id == id }
        val previous = all.getOrNull(index)
        if (previous?.alarmLive == true && !previous.retainedDelivery && !previous.deliveryFailed && previous.triggerAtMillis == at) {
            return@synchronized true
        }
        val pending = ReminderEntry(
            id, title, message, at, now, targetType = ReminderAlarmReceiver.TARGET_QUICK_TASK, targetId = receiptId,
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
    ): Boolean =
        synchronized(ioLock) {
            val all = readAll().toMutableList()
            val index = all.indexOfFirst { it.id == id }
            if (index < 0) return@synchronized false
            val entry = all[index]
            if (entry.retainedDelivery || (expectedAt > 0 && entry.triggerAtMillis != expectedAt)) return@synchronized false
            if (retryFailedOnly && !entry.deliveryFailed) return@synchronized false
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
            val all = readAll().toMutableList().apply { add(entry) }
            writeAll(all)
        }
        return entry.id
    }

    /**
     * 记录一次投递结果。成功时由调用方决定是否移除；
     * 失败时保留条目，让用户在 `list_reminders` 中能看到并手动补发或标记处理。
     */
    fun markDelivery(id: String, delivered: Boolean, atMillis: Long = System.currentTimeMillis()): Boolean =
        synchronized(ioLock) {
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
            val updated = all.map { entry ->
                if (entry.retainedDelivery) return@map entry
                if (entry.triggerAtMillis <= now) {
                    if (entry.quickTaskId == null || entry.alarmLive || entry.deliveryFailed) overdue.add(entry)
                    entry
                } else {
                    // 排期与条目更新同锁，旧排期不能覆盖并发调整后的条目。
                    val res = ReminderAlarmScheduler.schedule(
                        context = context,
                        id = entry.id,
                        title = entry.title,
                        message = entry.message,
                        triggerAtMillis = entry.triggerAtMillis,
                        targetType = entry.targetType,
                        targetId = entry.targetId,
                    )
                    if (res.scheduled) {
                        rescheduled++
                        entry.copy(alarmScheduledAt = now, scheduledExact = res.exact, scheduleError = null)
                    } else {
                        failed++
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
        val entry = all[index]
        val delivered = postReminderNotification(title, entry)
        if (delivered && entry.quickTaskId == null) {
            all.removeAt(index)
        } else {
            all[index] = entry.copy(lastTriggerAtMillis = now, deliveryFailed = !delivered)
        }
        writeAll(all)
        return delivered
    }

    /** 投递一条提醒，返回系统是否确认通知已发出。 */
    private fun postReminderNotification(title: String, entry: ReminderEntry): Boolean {
        val quickTaskId = entry.quickTaskId
        val target = when {
            quickTaskId != null -> MuseNotificationTarget.QuickTask(quickTaskId)
            entry.targetType == ReminderAlarmReceiver.TARGET_QUICK_NOTE && entry.targetId.isNotBlank() ->
                MuseNotificationTarget.QuickNote(entry.targetId)
            else -> MuseNotificationTarget.Home
        }
        return MuseNotificationManager(context).notifyReminder(
            title = title,
            message = entry.message,
            notificationId = entry.id.hashCode(),
            target = target,
        )
    }

    /** 内部读取全部提醒(文件不存在时返回空列表)。 */
    private fun readAll(): List<ReminderEntry> {
        return try {
            if (!file.exists()) return emptyList()
            AppJson.decodeFromString(ListSerializer(ReminderEntry.serializer()), file.readText())
        } catch (e: Exception) {
            backupCorruptFile()
            lastError = "提醒列表文件损坏，已备份原文件并重建"
            Logger.e(TAG, "读取提醒列表失败，已备份坏文件: ${e.message}", e)
            emptyList()
        }
    }

    private fun backupCorruptFile() {
        runCatching {
            if (file.exists()) {
                val backup = java.io.File(file.parentFile, "${file.name}.bak-${System.currentTimeMillis()}")
                file.copyTo(backup, overwrite = true)
                Logger.w(TAG, "损坏文件已备份到 ${backup.absolutePath}")
            }
        }.onFailure { Logger.w(TAG, "备份损坏文件失败: ${it.message}") }
    }

    /** 内部写入全部提醒(先写临时文件再改名，避免写到一半崩溃留下损坏文件)。 */
    private fun writeAll(list: List<ReminderEntry>) {
        try {
            file.parentFile?.mkdirs()
            val payload = AppJson.encodeToString(ListSerializer(ReminderEntry.serializer()), list)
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
) {
    /** 闹钟是否当前有效：已排期且未记录失败。 */
    val alarmLive: Boolean get() = alarmScheduledAt > 0L && scheduleError == null

    internal val quickTaskId: String?
        get() = when {
            targetType == ReminderAlarmReceiver.TARGET_QUICK_TASK -> targetId.takeIf(String::isNotBlank)
            id.startsWith(ReminderAlarmReceiver.QUICK_TASK_PREFIX) ->
                id.removePrefix(ReminderAlarmReceiver.QUICK_TASK_PREFIX).takeIf(String::isNotBlank)
            else -> null // Only task reminders reserve a receipt after delivery.
        }

    internal val retainedDelivery: Boolean get() = quickTaskId != null && lastTriggerAtMillis > 0 && !deliveryFailed
}
