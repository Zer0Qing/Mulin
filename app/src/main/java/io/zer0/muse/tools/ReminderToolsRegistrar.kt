package io.zer0.muse.tools

import android.content.Context
import io.zer0.muse.R
import io.zer0.muse.tools.reminder.ReminderAlarmScheduler
import io.zer0.muse.tools.reminder.ReminderEntry
import io.zer0.muse.tools.reminder.reminderStatusLabel
import io.zer0.muse.tools.reminder.ReminderStore
import io.zer0.muse.tools.reminder.reminderReplayKey
import io.zer0.muse.ui.theme.MuseDateFormats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P1-3b 拆域：定时提醒工具注册器。
 *
 * 从 ToolRegistry.kt 抽出的 schedule_reminder / cancel_reminder / list_reminders，
 * 持有 ReminderStore 与 AlarmManager 调度逻辑。
 */
class ReminderToolsRegistrar(
    private val context: Context,
    private val toolRegistry: ToolRegistry,
    private val reminderStore: ReminderStore = ReminderStore(context),
) {
    init {
        registerAll()
    }

    fun registerAll() {
        toolRegistry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = "schedule_reminder",
                // v1.0.75 fix (工具审查 02): 与 set_alarm/scheduled_task_create 区分 + 返回说明
                description = "创建本地定时提醒,到点弹出通知。用户说'提醒我 X 时间做 Y'时调用。" +
                    "区别于: set_alarm=系统闹钟(响铃), scheduled_task_create=周期 AI 任务(自动执行 prompt)。" +
                    "time 支持 '2026-08-16 15:30' 或 ISO 8601,必须是未来时间。返回提醒 id,后续可用 cancel_reminder 取消。",
                parameters = mapOf(
                    "title" to "提醒标题",
                    "message" to "提醒正文",
                    "time" to "触发时间,如 2026-07-21 15:30 或 2026-07-21T15:30:00Z,必须是未来时间",
                ),
                required = setOf("title", "message", "time"),
                category = "built-in",
                riskLevel = ToolRiskLevel.NORMAL,
            ),
        ) { args, execution ->
            val title = args["title"]?.takeIf { it.isNotBlank() }
                ?: return@registerOutcomeWithContext ToolOutcome.ok(context.getString(R.string.tool_reminder_missing_title))
            val message = args["message"]?.takeIf { it.isNotBlank() }
                ?: return@registerOutcomeWithContext ToolOutcome.ok(context.getString(R.string.tool_reminder_missing_message))
            val timeStr = args["time"]?.takeIf { it.isNotBlank() }
                ?: return@registerOutcomeWithContext ToolOutcome.ok(context.getString(R.string.tool_reminder_missing_time))
            val triggerAt = parseReminderTime(timeStr)
                ?: return@registerOutcomeWithContext ToolOutcome.ok(context.getString(R.string.tool_reminder_invalid_time, timeStr))
            val replayKey = reminderReplayKey(execution, title, message, timeStr)
            val outcome = withContext(Dispatchers.IO) {
                val origin = reminderStore.captureOrigin(execution?.sessionId, execution?.assistantId)
                if (execution?.mayExecute?.invoke() == false) return@withContext null
                reminderStore.armAgreement(title, message, triggerAt, origin, replayKey)
            } ?: return@registerOutcomeWithContext ToolOutcome.ok(context.getString(R.string.tools_retry_context_changed))
            val result = when (outcome) {
                ReminderStore.AgreementSchedule.PastTime -> return@registerOutcomeWithContext ToolOutcome.ok(
                    context.getString(R.string.tool_reminder_past_time),
                )
                is ReminderStore.AgreementSchedule.Recorded -> outcome
            }
            val entry = result.entry
            val whenText = MuseDateFormats.format(MuseDateFormats.DATE_TIME_FULL_SEC, entry.triggerAtMillis)
            val response = when {
                result.reused && (entry.agreementTerminal || entry.triggerAtMillis <= System.currentTimeMillis()) ->
                    context.getString(R.string.reminder_already_recorded, entry.id, whenText)
                !entry.alarmLive -> context.getString(R.string.tool_reminder_schedule_failed)
                !entry.scheduledExact -> {
                    if (result.needsExactPermission) ReminderAlarmScheduler.requestExactAlarmPermission(context)
                    context.getString(R.string.tool_reminder_scheduled_inexact, entry.id, whenText)
                }
                else -> context.getString(R.string.tool_reminder_scheduled, entry.id, whenText)
            }
            ToolOutcome.ok(response)
        }

        toolRegistry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = "cancel_reminder",
                description = "取消一个已创建的定时提醒。",
                parameters = mapOf("id" to "提醒 id(由 schedule_reminder 返回)"),
                required = setOf("id"),
                category = "built-in",
                riskLevel = ToolRiskLevel.NORMAL,
            ),
        ) { args, execution ->
            val id = args["id"]?.takeIf { it.isNotBlank() }
                ?: return@registerOutcomeWithContext ToolOutcome.ok(context.getString(R.string.tool_reminder_missing_id))
            val cancelled = withContext(Dispatchers.IO) {
                val entry = reminderStore.get(id) ?: return@withContext false
                val origin = reminderStore.captureOrigin(execution?.sessionId, execution?.assistantId)
                if (execution?.mayExecute?.invoke() == false) return@withContext false
                if (entry.agreement) {
                    reminderStore.cancelAgreement(id, origin)
                } else if (entry.isNote) {
                    reminderStore.cancelNote(entry.targetId, entry.triggerAtMillis)
                } else {
                    ReminderAlarmScheduler.cancel(context, id)
                    reminderStore.remove(id)
                }
            }
            ToolOutcome.ok(context.getString(if (cancelled) R.string.tool_reminder_cancelled else R.string.tool_reminder_not_found, id))
        }

        toolRegistry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = "list_reminders",
                description = "列出当前对话的提醒与旧提醒记录。",
                parameters = mapOf("limit" to "最多返回数量,默认 20"),
                required = emptySet(),
                category = "built-in",
                parameterTypes = mapOf("limit" to "integer"),
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) { args, execution ->
            // 读取失败时不能把空列表当作没有提醒。
            val limit = args["limit"]?.toIntOrNull()?.takeIf { it > 0 } ?: 20
            val list = withContext(Dispatchers.IO) {
                val origin = reminderStore.captureOrigin(execution?.sessionId, execution?.assistantId)
                reminderStore.list()
                    .filter { it.origin == null || origin?.canOpenChat == true && it.matchesOrigin(origin) }
                    .sortedWith(compareBy<ReminderEntry> { it.agreementTerminal }.thenBy { it.triggerAtMillis })
                    .take(limit)
            }
            if (reminderStore.consumeError() != null) return@registerOutcomeWithContext ToolOutcome.ok(context.getString(R.string.notes_reminder_file_error))
            if (list.isEmpty()) return@registerOutcomeWithContext ToolOutcome.ok(context.getString(R.string.tool_reminder_list_empty))
            val sb = StringBuilder(context.getString(R.string.tool_reminder_list_header, list.size))
            val sdf = SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL_SEC, Locale.getDefault())
            list.forEach {
                sb.appendLine(
                    context.getString(
                        R.string.tool_reminder_list_item,
                        it.id,
                        sdf.format(Date(it.triggerAtMillis)),
                        it.title,
                        context.getString(it.reminderStatusLabel()),
                    ),
                )
            }
            ToolOutcome.ok(sb.toString().trimEnd())
        }
    }

    internal fun parseReminderTime(input: String): Long? = CalendarSemantics.parseTime(input, java.time.ZoneId.systemDefault())?.epochMillis
}
