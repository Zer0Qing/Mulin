package io.zer0.muse.data.agentbot

import io.zer0.muse.schedule.CronExpression

internal data class RoutinePlanEdit(
    val title: String,
    val goal: String,
    val steps: String,
    val stepByStep: Boolean,
    val trigger: RoutineTriggerSettings,
)

internal data class RoutineTriggerSettings(val type: String, val expression: String) {
    val isEvent: Boolean get() = type == RoutineTriggerType.NOTIFICATION || type == RoutineTriggerType.CHANNEL
    private val hasValidShape: Boolean get() = type in RoutineTriggerType.all && expression.length <= MAX_EXPRESSION_LENGTH
    val isValid: Boolean get() = hasValidShape && (type != RoutineTriggerType.CRON || parsedCron() != null)

    fun normalized(): RoutineTriggerSettings = copy(
        expression = if (type == RoutineTriggerType.MANUAL) "" else expression.trim(),
    )

    fun evaluate(timestamp: Long, eventText: String): RoutineTriggerPreview {
        if (!hasValidShape) return RoutineTriggerPreview.Invalid
        return when (type) {
            RoutineTriggerType.MANUAL -> RoutineTriggerPreview.Manual
            RoutineTriggerType.CRON -> {
                val time = parsedCron()?.nextRunAfter(timestamp) ?: return RoutineTriggerPreview.Invalid
                if (time == CronExpression.NO_MATCH) {
                    RoutineTriggerPreview.NoOccurrence
                } else {
                    RoutineTriggerPreview.Scheduled(time)
                }
            }
            RoutineTriggerType.NOTIFICATION, RoutineTriggerType.CHANNEL -> {
                if (eventText.isBlank()) {
                    RoutineTriggerPreview.NeedsSample
                } else {
                    evaluateEvent(eventText)
                }
            }
            else -> RoutineTriggerPreview.Invalid
        }
    }

    private fun parsedCron(): CronExpression? = try {
        CronExpression.parse(expression)
    } catch (_: IllegalArgumentException) {
        // A partially typed expression is an invalid input state in the editor.
        null
    }

    fun evaluateEvent(text: String): RoutineTriggerPreview {
        if (!isEvent || !isValid) return RoutineTriggerPreview.Invalid
        val keywords = expression.split(",", "，", ";", "|").map(String::trim).filter(String::isNotEmpty)
        if (keywords.isEmpty()) return RoutineTriggerPreview.AnyEvent
        val selected = keywords.firstOrNull { text.contains(it, ignoreCase = true) }
        return if (selected == null) RoutineTriggerPreview.NoMatch else RoutineTriggerPreview.Matched(selected)
    }

    companion object {
        const val MAX_EXPRESSION_LENGTH = 256
    }
}

internal val BotRoutineEntity.triggerSettings: RoutineTriggerSettings
    get() = RoutineTriggerSettings(triggerType, triggerExpr)

internal data class RoutineEventMatch(
    val eventId: String,
    val source: RoutineDispatchSource,
    val label: String,
    val occurredAt: Long,
    val keyword: String?,
)

internal fun BotRoutineEntity.matchRoutineEvent(
    eventId: String,
    eventType: String,
    label: String,
    text: String,
    occurredAt: Long,
    now: Long,
): RoutineEventMatch? {
    val earliest = maxOf(createdAt, updatedAt, lastRunAt, now - 24 * 60 * 60 * 1000L)
    if (!enabled || isScopedSkillRoutine || triggerType != eventType || occurredAt <= earliest ||
        occurredAt > now || eventId.isBlank()
    ) {
        return null
    }
    val source = when (eventType) {
        RoutineTriggerType.NOTIFICATION -> RoutineDispatchSource.NOTIFICATION
        RoutineTriggerType.CHANNEL -> RoutineDispatchSource.CHANNEL
        else -> return null
    }
    return when (val match = triggerSettings.evaluateEvent("$label $text")) {
        RoutineTriggerPreview.AnyEvent -> RoutineEventMatch(eventId, source, label, occurredAt, null)
        is RoutineTriggerPreview.Matched -> RoutineEventMatch(eventId, source, label, occurredAt, match.keyword)
        else -> null
    }
}

internal sealed interface RoutineTriggerPreview {
    data object Manual : RoutineTriggerPreview
    data class Scheduled(val nextAt: Long) : RoutineTriggerPreview
    data object NeedsSample : RoutineTriggerPreview
    data object AnyEvent : RoutineTriggerPreview
    data class Matched(val keyword: String) : RoutineTriggerPreview
    data object NoMatch : RoutineTriggerPreview
    data object NoOccurrence : RoutineTriggerPreview
    data object Invalid : RoutineTriggerPreview
}

internal data class RoutineDryRun(
    val trigger: RoutineTriggerPreview,
    val steps: List<String>,
    val input: String,
    val validPlan: Boolean,
) {
    companion object {
        fun inspect(routine: BotRoutineEntity, input: String, sample: String, now: Long): RoutineDryRun {
            val steps = RoutineWorkflowPlan.stepsFrom(routine.stepsSummary)
            val validPlan = routine.goalPrompt.isNotBlank() &&
                input.length <= RoutineWorkflowPlan.MAX_VALUE_LENGTH &&
                (!routine.runStepByStep || !routine.isSkillBacked && RoutineWorkflowPlan.isValid(steps))
            return RoutineDryRun(
                trigger = routine.triggerSettings.evaluate(now, sample),
                steps = steps.take(RoutineWorkflowPlan.MAX_STEPS).ifEmpty { listOf(routine.goalPrompt) },
                input = routineWorkflowValue(input),
                validPlan = validPlan,
            )
        }
    }
}
