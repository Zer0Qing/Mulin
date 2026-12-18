package io.zer0.muse.notification

import android.net.Uri

/**
 * Muse 自有通知的点击目标。
 *
 * 通知只能携带一个 PendingIntent；把目标集中成受控的深链，避免各个
 * Worker/Service 自己拼回首页 Intent，导致点击后丢失上下文。
 */
sealed interface MuseNotificationTarget {
    val deepLink: Uri
    val requestKey: String

    data object Home : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://home")
        override val requestKey: String = "home"
    }

    data object DailyBriefing : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://daily-briefing")
        override val requestKey: String = "daily-briefing"
    }

    data object Chat : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://chat")
        override val requestKey: String = "chat"
    }

    data class Session(val sessionId: String) : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://session/${Uri.encode(sessionId)}")
        override val requestKey: String = "session:$sessionId"
    }

    data class ToolApproval(val sessionId: String, val callId: String) : MuseNotificationTarget {
        override val deepLink: Uri get() = Session(sessionId).deepLink.buildUpon()
            .appendQueryParameter("approvalCallId", callId).build()
        override val requestKey: String = "tool-approval:$sessionId:$callId"
    }

    data class ToolStage(
        val sessionId: String,
        val stageId: String,
        val approvalCallId: String?,
        val stoppable: Boolean,
    ) : MuseNotificationTarget {
        override val deepLink: Uri get() = approvalCallId?.let { ToolApproval(sessionId, it).deepLink }
            ?: Session(sessionId).deepLink
        override val requestKey: String = "tool-stage:$stageId"
    }

    data class AgentDecision(val sessionId: String, val taskId: String) : MuseNotificationTarget {
        override val deepLink: Uri =
            Uri.parse("muse://session/${Uri.encode(sessionId)}")
                .buildUpon()
                .appendQueryParameter("agentDecisionTaskId", taskId)
                .build()
        override val requestKey: String = "agent-decision:$sessionId:$taskId"
    }

    data class AgentTaskCompletion(val sessionId: String, val taskId: String, val runId: String) : MuseNotificationTarget {
        override val deepLink: Uri = Session(sessionId).deepLink.buildUpon()
            .appendQueryParameter("agentTaskId", taskId)
            .appendQueryParameter("agentTaskRunId", runId)
            .build()
        override val requestKey: String = "agent-task-result:$sessionId:$taskId:$runId"
    }

    data class RoutineWorkflowResult(val sessionId: String, val runId: String) : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://session/${Uri.encode(sessionId)}")
            .buildUpon().appendQueryParameter("routineWorkflowRunId", runId).build()
        override val requestKey: String = "routine-workflow:$sessionId:$runId"
    }

    data class ProactiveOutcome(val sessionId: String, val outcomeId: String) : MuseNotificationTarget {
        override val deepLink: Uri =
            Uri.parse("muse://session/${Uri.encode(sessionId)}")
                .buildUpon()
                .appendQueryParameter("proactiveOutcomeId", outcomeId)
                .build()
        override val requestKey: String = "proactive:$sessionId:$outcomeId"
    }

    data class ProactiveInbox(val outcomeId: String) : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://inbox").buildUpon()
            .appendQueryParameter("proactiveOutcomeId", outcomeId)
            .build()
        override val requestKey: String = "proactive-inbox:$outcomeId"
    }

    data object UserInbox : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://inbox")
        override val requestKey: String = "user-inbox"
    }

    data class ReminderOccurrence(val id: String) : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://reminder/${Uri.encode(id)}")
        override val requestKey: String = "reminder:$id"
    }

    data object ScheduledTasks : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://scheduled-tasks")
        override val requestKey: String = "scheduled-tasks"
    }

    data class ScheduledTask(val taskId: String, val executionId: String? = null) : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://scheduled-task/${Uri.encode(taskId)}").let { taskUri ->
            if (executionId == null) taskUri else taskUri.buildUpon().appendQueryParameter("executionId", executionId).build()
        }
        override val requestKey: String = if (executionId == null) "scheduled-task:$taskId" else "scheduled-task:$taskId:$executionId"
    }

    data object QuickNotes : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://quick-notes")
        override val requestKey: String = "quick-notes"
    }

    data class QuickNote(val noteId: String) : MuseNotificationTarget {
        override val deepLink = Uri.parse("muse://quick-note/${Uri.encode(noteId)}")
        override val requestKey: String = "quick-note:$noteId"
    }

    data class QuickTask(val receiptId: String) : MuseNotificationTarget {
        override val deepLink = Uri.parse("muse://quick-task/${Uri.encode(receiptId)}")
        override val requestKey: String = "quick-task:$receiptId"
    }

    data object SettingsData : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://settings-data")
        override val requestKey: String = "settings-data"
    }

    data object ConnectionService : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://connection-service")
        override val requestKey: String = "connection-service"
    }

    data object CloudBackup : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://cloud-backup")
        override val requestKey: String = "cloud-backup"
    }

    data object SettingsAgent : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://settings-agent")
        override val requestKey: String = "settings-agent"
    }

    data object SettingsModel : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://settings-model")
        override val requestKey: String = "settings-model"
    }

    data object SettingsAbout : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://settings-about")
        override val requestKey: String = "settings-about"
    }

    data object Memory : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://memory")
        override val requestKey: String = "memory"
    }

    data object Knowledge : MuseNotificationTarget {
        override val deepLink: Uri = Uri.parse("muse://knowledge")
        override val requestKey: String = "knowledge"
    }

    data object KnowledgeBaseManage : MuseNotificationTarget {
        override val deepLink = Uri.parse("muse://knowledge-bases")
        override val requestKey: String = "knowledge-bases"
    }
}
