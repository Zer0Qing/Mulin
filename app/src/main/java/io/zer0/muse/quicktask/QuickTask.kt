package io.zer0.muse.quicktask

import io.zer0.common.AppJson
import io.zer0.muse.tools.reminder.ReminderEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID

@Serializable
internal enum class QuickTaskAction { CALENDAR, TODO, CHECKLIST }

@Serializable
internal enum class QuickTaskStatus { REVIEW, SAVED, HANDED_OFF, NEEDS_CHECK, CALENDAR_CONFIRMED }

@Serializable
internal enum class QuickTaskMaterial { ANY, TEXT, FILE }

@Serializable
internal data class QuickTaskTemplateOptions(
    val material: QuickTaskMaterial = QuickTaskMaterial.ANY,
    val showSource: Boolean = false,
)

@Serializable
internal data class QuickTaskDraft(
    val title: String = "",
    val whenText: String = "",
    val location: String = "",
    val items: List<String> = emptyList(),
    val endText: String = "",
) {
    fun start(clock: Clock): Long? = dateTime(whenText, clock)
    fun end(clock: Clock): Long? = dateTime(endText, clock)

    private fun dateTime(text: String, clock: Clock): Long? = try {
        LocalDateTime.parse(text.trim().replace(' ', 'T')).atZone(clock.zone).toInstant().toEpochMilli()
    } catch (error: DateTimeException) {
        null
    }
}

@Serializable
internal data class QuickTaskReceipt(
    val id: String,
    val action: QuickTaskAction,
    val source: String,
    val draft: QuickTaskDraft,
    val reminderMinutes: Int,
    val savedRuleApplied: Boolean,
    val status: QuickTaskStatus = QuickTaskStatus.REVIEW,
    val checkedItems: Set<Int> = emptySet(),
    val reminderAt: Long? = null,
    val sample: Boolean = false,
    val options: QuickTaskTemplateOptions = QuickTaskTemplateOptions(),
    val reminderNeedsReview: Boolean = false,
    val reminderCancelled: Boolean = false,
    val materialId: String? = null,
) {
    fun withListItems(items: List<String>): QuickTaskReceipt {
        require(action != QuickTaskAction.CALENDAR && QuickTaskDrafts.validEditedItems(items))
        val completed = checkedItems.mapNotNull(draft.items::getOrNull).toSet()
        val checked = items.indices.filterTo(mutableSetOf()) { items[it] in completed }
        return copy(draft = draft.copy(items = items), status = QuickTaskStatus.SAVED, checkedItems = checked)
    }
}

internal sealed interface QuickTaskReminderState {
    data object Unset : QuickTaskReminderState
    data object Cancelled : QuickTaskReminderState
    data object Review : QuickTaskReminderState
    data object ScheduleFailed : QuickTaskReminderState
    data class Scheduled(val alarm: ReminderEntry) : QuickTaskReminderState
    data class DeliveryFailed(val alarm: ReminderEntry) : QuickTaskReminderState
    data class Delivered(val alarm: ReminderEntry) : QuickTaskReminderState
}

internal fun QuickTaskReceipt.reminderState(alarm: ReminderEntry?): QuickTaskReminderState {
    if (reminderCancelled) return QuickTaskReminderState.Cancelled
    val at = reminderAt ?: return QuickTaskReminderState.Unset
    if (reminderNeedsReview || alarm == null || alarm.triggerAtMillis != at) return QuickTaskReminderState.Review
    return when {
        alarm.retainedDelivery -> QuickTaskReminderState.Delivered(alarm)
        alarm.deliveryFailed -> QuickTaskReminderState.DeliveryFailed(alarm)
        alarm.scheduleError != null -> QuickTaskReminderState.ScheduleFailed
        alarm.alarmLive -> QuickTaskReminderState.Scheduled(alarm)
        else -> QuickTaskReminderState.Review
    }
}

@Serializable
internal data class QuickTaskTemplate(
    val id: String,
    val name: String,
    val action: QuickTaskAction,
    val options: QuickTaskTemplateOptions = QuickTaskTemplateOptions(),
)

@Serializable
internal data class SharedTaskTemplate(
    val version: Int,
    val action: QuickTaskAction,
    val options: QuickTaskTemplateOptions = QuickTaskTemplateOptions(),
)

internal object QuickTaskTemplateFile {
    const val MIME = "application/x-muse-task-template"
    const val EXTENSION = ".muse-task"
    const val MAX_BYTES = 1024
    private const val VERSION = 1
    private val strictJson = Json { ignoreUnknownKeys = false }

    fun encode(template: QuickTaskTemplate) = strictJson.encodeToString(
        SharedTaskTemplate.serializer(),
        SharedTaskTemplate(VERSION, template.action, template.options),
    )

    fun decode(text: String): SharedTaskTemplate {
        require(text.encodeToByteArray().size <= MAX_BYTES)
        val portable = strictJson.decodeFromString(SharedTaskTemplate.serializer(), text)
        require(portable.version == VERSION)
        return portable
    }
}

internal object QuickTaskDrafts {
    const val SOURCE_LIMIT = 12_000
    const val MAX_ITEMS = 30
    const val ITEM_LIMIT = 300
    fun validEditedItems(items: List<String>): Boolean =
        items.size in 1..MAX_ITEMS && items.all { it.isNotBlank() && it.length <= ITEM_LIMIT } &&
            items.distinct().size == items.size

    const val DEFAULT_LEAD = 1_440
    val reminderOptions = listOf(0, 15, 60, 120, 1_440)
    private val date = Regex("""(?<![\d:：])(?:(\d{4})[年/.\-])?(\d{1,2})[月/.\-](\d{1,2})(?:日|号)?(?![\d:：])""")
    private val time = Regex("""(?<!\d)(\d{1,2})(?:[:：](\d{2})|点(?:(\d{1,2})分?)?)(?!\d)""")
    private val location = Regex(
        """^\s*(?:活动地点|地点|地址|Location|Venue|場所|장소|Lugar|Local|Место|Ort|Lieu)(?:\s*[:：]\s*|\s+)(.+)""",
        RegexOption.IGNORE_CASE,
    )
    private val namedTitle = Regex(
        """^\s*(?:活动名称|活动|主题|Title|Event|予定|행사|Evento|Событие|Termin|Événement)\s*[:：]\s*(.+)""",
        RegexOption.IGNORE_CASE,
    )
    private val bullet = Regex("""^\s*(?:(?:[-*•·]|\d+[.)、])\s*|\[[ xX]\]\s*)+""")
    private val todo = Regex(
        """^(?:待办[：:]?|任务[：:]|请|记得|务必|需要|提交|发送|联系|确认|准备|购买|完成|安排|检查|办理|TODO\b[:：]?|Please\b|Remember to\b|Submit\b|Send\b|Contact\b|Confirm\b|Prepare\b|Buy\b|Finish\b|Schedule\b|Check\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val timeRangeSeparator = Regex("""^[\s~～—–-]*(?:至|到|to)?[\s~～—–-]*$""", RegexOption.IGNORE_CASE)
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun build(
        action: QuickTaskAction,
        text: String,
        clock: Clock,
        savedLead: Int?,
        sample: Boolean = false,
        options: QuickTaskTemplateOptions = QuickTaskTemplateOptions(),
    ): QuickTaskReceipt {
        val source = text.trim().take(SOURCE_LIMIT)
        val lines = source.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val title = lines.firstNotNullOfOrNull { namedTitle.find(it)?.groupValues?.get(1) }
            ?: lines.firstOrNull { date.find(it) == null && location.find(it) == null }.orEmpty()
        val draft = when (action) {
            QuickTaskAction.CALENDAR -> {
                val (start, end) = dateTimes(lines, clock)
                QuickTaskDraft(
                    title = title.take(160),
                    whenText = start,
                    location = lines.firstNotNullOfOrNull { location.find(it)?.groupValues?.get(1) }.orEmpty().take(240),
                    endText = end,
                )
            }
            QuickTaskAction.TODO, QuickTaskAction.CHECKLIST ->
                QuickTaskDraft(items = items(listCandidates(lines, action)))
        }
        val rule = savedLead?.takeIf { action == QuickTaskAction.CALENDAR && it in reminderOptions }
        return QuickTaskReceipt(
            UUID.randomUUID().toString(),
            action,
            source,
            draft,
            rule ?: DEFAULT_LEAD,
            savedRuleApplied = rule != null,
            sample = sample,
            options = options,
        )
    }

    private fun listCandidates(lines: List<String>, action: QuickTaskAction): List<String> = lines.filter {
        action == QuickTaskAction.CHECKLIST || it.startsWith("[ ]") || bullet.containsMatchIn(it) || todo.containsMatchIn(it)
    }.map { bullet.replaceFirst(it, "").trim() }.filter(String::isNotBlank)

    private fun items(candidates: List<String>): List<String> = candidates.map { it.take(ITEM_LIMIT) }.distinct().take(MAX_ITEMS)

    fun editableItems(receipt: QuickTaskReceipt): List<String> {
        if (receipt.status != QuickTaskStatus.REVIEW || receipt.action == QuickTaskAction.CALENDAR) return receipt.draft.items
        val lines = receipt.source.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val candidates = listCandidates(lines, receipt.action)
        // 仅还原自动提取时超长的原始条目，保留用户改过的清单及其他来源的回执。
        return if (items(candidates) == receipt.draft.items) candidates.distinct() else receipt.draft.items
    }

    private fun dateTimes(lines: List<String>, clock: Clock): Pair<String, String> {
        val candidates = lines.flatMap { line -> date.findAll(line).map { it.groupValues.drop(1) }.toList() }.distinct()
        val (year, month, day) = candidates.singleOrNull() ?: return "" to ""
        val times = lines.flatMap { line -> time.findAll(line).map { line to it }.toList() }
        val hourMinute = times.map { it.second.groupValues.drop(1) }.distinct()
        val first = hourMinute.firstOrNull() ?: return "" to ""
        val range = if (hourMinute.size == 2 && times.size == 2 && times[0].first == times[1].first) {
            val between = times[0].first.substring(times[0].second.range.last + 1, times[1].second.range.first)
            between.isNotBlank() && timeRangeSeparator.matches(between)
        } else {
            false
        }
        if (hourMinute.size > 1 && !range) return "" to ""
        return try {
            val today = LocalDate.now(clock)
            val eventDate = LocalDate.of(year.toIntOrNull() ?: today.year, month.toInt(), day.toInt())
            val start = parseLocalTime(first)
            val end = if (range) parseLocalTime(hourMinute[1]).takeIf { it > start } else null
            LocalDateTime.of(eventDate, start).format(formatter) to
                end?.let { LocalDateTime.of(eventDate, it).format(formatter) }.orEmpty()
        } catch (error: DateTimeException) {
            "" to ""
        }
    }

    private fun parseLocalTime(parts: List<String>): LocalTime {
        val (hour, minutes, chineseMinutes) = parts
        return LocalTime.of(hour.toInt(), minutes.toIntOrNull() ?: chineseMinutes.toIntOrNull() ?: 0)
    }
}

@Serializable
internal data class QuickTaskLibrary(
    val receipts: List<QuickTaskReceipt> = emptyList(),
    val templates: List<QuickTaskTemplate> = emptyList(),
    val calendarLead: Int? = null,
    val widgetTemplateId: String? = null,
    val materials: List<QuickTaskInboxMaterial> = emptyList(),
)

internal object QuickTaskLibraryCodec {
    fun decode(raw: String): QuickTaskLibrary = AppJson.decodeFromString(QuickTaskLibrary.serializer(), raw)
    fun encode(library: QuickTaskLibrary): String = AppJson.encodeToString(QuickTaskLibrary.serializer(), library)
}
