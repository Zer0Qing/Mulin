package io.zer0.muse.schedule

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.schedule.SCHEDULED_NOTICE_CANCELLED
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.notification.QueuedNotificationDelivery

internal class ScheduledNoticeDelivery(
    executions: ScheduledTaskExecutionDao,
    enabled: suspend () -> Boolean,
    post: (ScheduledTaskExecutionEntity) -> PostResult,
    now: () -> Long = System::currentTimeMillis,
    mayPost: suspend (ScheduledTaskExecutionEntity) -> Boolean = { true },
) {
    enum class PostResult { POSTED, RETRY, DEFERRED }

    private val delivery = QueuedNotificationDelivery<ScheduledTaskExecutionEntity>(
        loadDue = { at, limit ->
            executions.dueNotices(at, limit).map { QueuedNotificationDelivery.Pending(it, it.noticeDueAt, it.noticeAttempts) }
        },
        enabled = enabled,
        prepare = { notice ->
            val generation = ProcessWriteGate.generation
            if (!mayPost(notice)) {
                val canCancel = enabled() && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
                if (canCancel) {
                    executions.recordNoticeAttempt(notice.id, notice.noticeDueAt, SCHEDULED_NOTICE_CANCELLED)
                }
                val cancelled: () -> QueuedNotificationDelivery.PostResult = {
                    if (canCancel) QueuedNotificationDelivery.PostResult.HANDLED else QueuedNotificationDelivery.PostResult.DEFERRED
                }
                cancelled
            } else {
                {
                    when (post(notice)) {
                        PostResult.POSTED -> QueuedNotificationDelivery.PostResult.HANDLED
                        PostResult.RETRY -> QueuedNotificationDelivery.PostResult.RETRY
                        PostResult.DEFERRED -> QueuedNotificationDelivery.PostResult.DEFERRED
                    }
                }
            }
        },
        record = { notice, expected, next -> executions.recordNoticeAttempt(notice.id, expected, next) },
        now = now,
    )

    suspend fun drain() = delivery.drain()
}
