package io.zer0.muse.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import io.zer0.common.Logger
import io.zer0.muse.R
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ApprovalNotificationPostOutcome {
    POSTED,
    NOT_ACTIONABLE,
    MISSING,
    SCOPE_CHANGED,
    NOTIFICATIONS_BLOCKED,
    FAILED,
}

/**
 * 发布审批提醒前重新读取权威状态，避免迟到的重复回调把已结算记录重新弹出来。
 * 通知只携带受控跳转，不提供审批动作按钮。
 */
class ApprovalNotificationPublisher(
    private val context: Context,
    private val notifications: MuseNotificationManager,
    private val states: ApprovalNotificationStateSource,
    private val now: () -> Long = System::currentTimeMillis,
    private val notificationManager: NotificationManager? =
        context.getSystemService(NotificationManager::class.java),
) {
    suspend fun publish(identity: ApprovalNotificationIdentity): ApprovalNotificationPostOutcome =
        deliveryLock.withLock {
            val target = ApprovalNotificationTarget(identity)
            when (val state = states.read(identity).effectiveAt(now())) {
                is ApprovalNotificationState.Pending -> publishPending(target, state)
                is ApprovalNotificationState.Closed -> {
                    cancelLocked(target)
                    ApprovalNotificationPostOutcome.NOT_ACTIONABLE
                }
                ApprovalNotificationState.Missing -> {
                    cancelLocked(target)
                    ApprovalNotificationPostOutcome.MISSING
                }
                ApprovalNotificationState.ScopeChanged -> {
                    cancelLocked(target)
                    ApprovalNotificationPostOutcome.SCOPE_CHANGED
                }
            }
        }

    suspend fun cancel(identity: ApprovalNotificationIdentity) = deliveryLock.withLock {
        cancelLocked(ApprovalNotificationTarget(identity))
    }

    private fun publishPending(
        target: ApprovalNotificationTarget,
        state: ApprovalNotificationState.Pending,
    ): ApprovalNotificationPostOutcome {
        notifications.ensureChannels()
        val manager = notificationManager ?: return ApprovalNotificationPostOutcome.FAILED
        if (!manager.areNotificationsEnabled()) {
            cancelLocked(target)
            return ApprovalNotificationPostOutcome.NOTIFICATIONS_BLOCKED
        }
        val channel = manager.getNotificationChannel(MuseNotificationManager.CHANNEL_CHAT_COMPLETED)
        if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) {
            cancelLocked(target)
            return ApprovalNotificationPostOutcome.NOTIFICATIONS_BLOCKED
        }

        return try {
            val notification = buildNotification(target, state)
            cancelLegacyLocked(target)
            manager.notify(target.requestKey, NOTIFICATION_ID, notification)
            ApprovalNotificationPostOutcome.POSTED
        } catch (denied: SecurityException) {
            NotificationPermissionBus.needed.value = true
            Logger.w(TAG, "Approval notification permission denied", denied)
            ApprovalNotificationPostOutcome.NOTIFICATIONS_BLOCKED
        } catch (error: Exception) {
            Logger.w(TAG, "Could not post approval notification", error)
            ApprovalNotificationPostOutcome.FAILED
        }
    }

    private fun buildNotification(
        target: ApprovalNotificationTarget,
        state: ApprovalNotificationState.Pending,
    ): Notification {
        val title = context.getString(R.string.notif_chat_pending_approval_title)
        val publicVersion = NotificationCompat.Builder(context, MuseNotificationManager.CHANNEL_CHAT_COMPLETED)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        val builder = NotificationCompat.Builder(context, MuseNotificationManager.CHANNEL_CHAT_COMPLETED)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentIntent(notifications.buildMainActivityPendingIntent(target))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setPublicVersion(publicVersion)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setShowWhen(false)
            .setLocalOnly(true)
        if (state.expiresAtEpochMs > 0L) {
            val remaining = state.expiresAtEpochMs - now()
            if (remaining > 0L) builder.setTimeoutAfter(remaining)
        }
        return builder.build()
    }

    private fun cancelLocked(target: ApprovalNotificationTarget) {
        val manager = notificationManager ?: return
        try {
            manager.cancel(target.requestKey, NOTIFICATION_ID)
            cancelLegacyLocked(target)
        } catch (error: Exception) {
            Logger.w(TAG, "Could not cancel approval notification", error)
        }
    }

    private fun cancelLegacyLocked(target: ApprovalNotificationTarget) {
        val manager = notificationManager ?: return
        try {
            manager.cancel(target.identity.legacyRequestKey, LEGACY_ID)
        } catch (error: Exception) {
            Logger.w(TAG, "Could not cancel legacy approval notification", error)
        }
    }

    companion object {
        private const val TAG = "ApprovalNotice"
        private val deliveryLock = Mutex()
        internal const val NOTIFICATION_ID = 1007
        private const val LEGACY_ID = 1005
    }
}
