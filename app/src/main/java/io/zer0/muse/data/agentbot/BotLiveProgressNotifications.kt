package io.zer0.muse.data.agentbot

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.os.PowerManager
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.notification.BotLiveProgressNotificationTarget
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.NotificationPostReceipts

internal data class BotLiveProgressPage(
    val botId: String,
    val originSessionId: String,
    val spaceId: String,
    val generation: Long,
) {
    fun owns(binding: BotLiveBinding): Boolean = botId == binding.botId &&
        originSessionId == binding.originSessionId && spaceId == binding.spaceId && generation == binding.generation
}

internal class BotLiveProgressVisibility {
    private val pages = mutableMapOf<AutoCloseable, BotLiveProgressPage>()

    @Synchronized
    fun enter(page: BotLiveProgressPage): AutoCloseable {
        val lease = object : AutoCloseable {
            override fun close() {
                synchronized(this@BotLiveProgressVisibility) { pages.remove(this) }
            }
        }
        pages[lease] = page
        return lease
    }

    @Synchronized
    fun whileHidden(binding: BotLiveBinding, block: () -> Unit) {
        if (pages.values.none { it.owns(binding) }) block()
    }

    @Synchronized
    fun isVisible(page: BotLiveProgressPage): Boolean = page in pages.values
}

internal data class BotLiveProgressNotice(
    val eventId: String,
    val binding: BotLiveBinding,
    @StringRes val text: Int,
    val createdAt: Long,
    val terminalOutcome: BotTaskReceiptOutcome? = null,
) {
    fun occurrence(fallback: String): String {
        if (terminalOutcome == null || binding.runId.isBlank()) return fallback
        return BotTaskReceiptIdentity(binding.botId, binding.originSessionId, binding.taskId, binding.runId).noticeKey()
    }
}

internal class BotLiveProgressNotifications(
    private val context: Context,
    private val visibility: BotLiveProgressVisibility,
) {
    private val manager = MuseNotificationManager(context)

    fun post(notice: BotLiveProgressNotice, policy: String, allowed: () -> Boolean) {
        val target = BotLiveProgressNotificationTarget(notice.binding.originSessionId, notice.eventId)
        val notifications = context.getSystemService(NotificationManager::class.java) ?: return
        val unlocked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
        val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive != false
        NotificationPostReceipts.post(context, notice.occurrence(target.requestKey)) {
            visibility.whileHidden(notice.binding) {
                val channel = notifications.getNotificationChannel(MuseNotificationManager.CHANNEL_CHAT_COMPLETED)
                if (policy !in setOf("always", "when_unfocused") ||
                    (policy == "when_unfocused" && unlocked && interactive && manager.isAppForeground()) ||
                    !notifications.areNotificationsEnabled() || channel == null ||
                    channel.importance == NotificationManager.IMPORTANCE_NONE || !allowed() ||
                    ProcessWriteGate.restoring || ProcessWriteGate.generation != notice.binding.generation
                ) {
                    return@whileHidden
                }
                val notification = NotificationCompat.Builder(context, channel.id)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(context.getString(R.string.bot_live_progress_notice_title))
                    .setContentText(context.getString(notice.text))
                    .setContentIntent(manager.buildMainActivityPendingIntent(target))
                    .setOnlyAlertOnce(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setAutoCancel(true)
                    .build()
                synchronized(ProcessWriteGate) {
                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != notice.binding.generation) {
                        return@synchronized
                    }
                    try {
                        notifications.notify(target.requestKey, NOTICE_ID, notification)
                    } catch (denied: SecurityException) {
                        Logger.w("BotLiveProgress", "System notification permission changed before posting", denied)
                    }
                }
            }
            // The conversation already holds the update. A suppressed alert must stay suppressed on replay.
            true
        }
    }

    private companion object {
        const val NOTICE_ID = 1
    }
}
