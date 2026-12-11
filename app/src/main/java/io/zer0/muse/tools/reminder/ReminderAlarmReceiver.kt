package io.zer0.muse.tools.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.zer0.common.Logger

/**
 * v1.136: 定时提醒闹钟接收器。
 *
 * AlarmManager 到点时触发本 Receiver，由 [ReminderStore] 投递通知并记录结果。
 */
class ReminderAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val expected = intent.getLongExtra(EXTRA_TRIGGER_AT, 0L)
        runCatching { ReminderStore(context).deliverScheduled(id, expected) }
            .onFailure { Logger.w(TAG, "读取或投递提醒失败", it) }
    }

    companion object {
        private const val TAG = "ReminderAlarmReceiver"

        const val EXTRA_ID = "reminder_id"
        const val EXTRA_TITLE = "reminder_title"
        const val EXTRA_MESSAGE = "reminder_message"
        const val EXTRA_TARGET_TYPE = "reminder_target_type"
        const val EXTRA_TARGET_ID = "reminder_target_id"
        const val EXTRA_TRIGGER_AT = "reminder_trigger_at"
        const val TARGET_HOME = "home"
        const val TARGET_QUICK_NOTE = "quick_note"
        const val TARGET_QUICK_TASK = "quick_task"
        internal const val QUICK_TASK_PREFIX = "quick-task-"
    }
}
