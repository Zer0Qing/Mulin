package io.zer0.muse.schedule

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.schedule.ScheduledTaskNoticeStatus
import io.zer0.muse.data.schedule.scheduledNoticeStatus
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class Ui107SchedulePersistenceTest {
    @Test
    fun concurrentConfirmationsCreateOneScheduleAndDeletionCannotReplayIt() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseDb::class.java).build()
        try {
            val dao = db.scheduledTaskDao()
            val task = ScheduledTaskEntity("confirmed-request", "Review notes", interval = "once", nextRunAt = 200_000L)
            val saves = List(2) { async { Ui107ScheduleCreation.save(dao, task) } }.awaitAll()
            assertEquals(1, saves.count { it })
            assertEquals(task, dao.getById(task.id))
            assertTrue(dao.deleteWithHistory(task.id))
            assertFalse(Ui107ScheduleCreation.save(dao, task))
            assertNull(dao.getById(task.id))
        } finally {
            db.close()
        }
    }

    @Test
    fun cancelledNoticeIsRecordedAndNeverPostedAfterPermissionReturns() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseDb::class.java).build()
        try {
            val task = ScheduledTaskEntity("group", "Group result")
            db.scheduledTaskDao().upsert(task)
            val executions = db.scheduledTaskExecutionDao()
            val run = ScheduledTaskExecutionEntity("receipt", task.id, noticeTitle = task.name, noticeDueAt = 100L)
            executions.insert(run)
            var allowsNotification = false
            var posts = 0
            val delivery = ScheduledNoticeDelivery(
                executions,
                enabled = { true },
                post = {
                    posts++
                    ScheduledNoticeDelivery.PostResult.POSTED
                },
                now = { 100L },
                mayPost = { allowsNotification },
            )
            delivery.drain()
            assertEquals(ScheduledTaskNoticeStatus.CANCELLED, executions.getExecution(task.id, run.id)?.scheduledNoticeStatus)
            allowsNotification = true
            delivery.drain()
            assertEquals(0, posts)
        } finally {
            db.close()
        }
    }
}
