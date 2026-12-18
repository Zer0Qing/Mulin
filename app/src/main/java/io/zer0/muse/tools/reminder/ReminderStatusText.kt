package io.zer0.muse.tools.reminder

import androidx.annotation.StringRes
import io.zer0.muse.R

@StringRes
internal fun ReminderEntry.reminderStatusLabel(): Int = when {
    missedWindow -> R.string.tool_reminder_status_missed_window
    notified -> R.string.reminder_notified
    deliveryFailed -> R.string.tool_reminder_status_undelivered
    scheduleError != null -> R.string.tool_reminder_status_unscheduled
    alarmLive && scheduledExact -> R.string.tool_reminder_status_scheduled
    alarmLive -> R.string.tool_reminder_status_inexact
    else -> R.string.tool_reminder_status_lost
}
