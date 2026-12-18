package io.zer0.muse.tools

import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract.Instances
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.context.PhoneContext
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.ToolAlertPriority
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SchedulePlatformRegressionTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun reminderTimePreservesSecondsAndRequiresCompleteValidDates() {
        val registrar = ReminderToolsRegistrar(context, ToolRegistry(context))
        val local = LocalDateTime.of(2099, 1, 3, 9, 10, 45)
        assertEquals(local.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), registrar.parseReminderTime("2099-01-03 09:10:45"))
        assertEquals(Instant.parse("2099-01-03T01:10:45Z").toEpochMilli(), registrar.parseReminderTime("2099-01-03T09:10:45+08:00"))
        assertNull(registrar.parseReminderTime("2099-02-29 09:10"))
        assertNull(registrar.parseReminderTime("2099-01-03 09:10 garbage"))
    }

    @Test
    fun invalidDaysDoNotLaunchClockAndRequestsDoNotClaimCompletion() = runBlocking {
        val launched = mutableListOf<Intent>()
        val clock = PhoneToolsImpl(object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                launched.add(intent)
            }
        })
        val input = mapOf("hour" to "10", "minute" to "20", "label" to "fixture")
        for (value in listOf("XYZ", "MON,XYZ", "MON,")) {
            assertTrue(clock.execSetAlarm(input + ("days_of_week" to value)).startsWith("[失败]"))
        }
        assertTrue(launched.isEmpty())
        assertEquals(context.getString(R.string.schedule_alarm_requested, "10", "20", "fixture", ""), clock.execSetAlarm(input))
        assertEquals(context.getString(R.string.schedule_timer_requested, 90, "fixture"), clock.execSetTimer(input + ("seconds" to "90")))
        assertEquals(2, launched.size)
        assertEquals(listOf(2, 6), alarmDays("mon, FRI,MON"))
    }

    @Test
    fun allDayEventsRetainUtcDatesAndNoCursorDiffersFromNoRows() {
        val resolver = mockk<ContentResolver>()
        val provider = object : ContextWrapper(context) {
            override fun getContentResolver() = resolver
            override fun checkPermission(permission: String, pid: Int, uid: Int) = PackageManager.PERMISSION_GRANTED
        }
        every { resolver.query(any<Uri>(), any(), any(), any(), any()) } returns null
        assertEquals(PhoneContext.Availability.UNAVAILABLE, PhoneContextTool.loadCalendar(provider, 2).availability)
        val empty = MatrixCursor(arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY))
        every { resolver.query(any<Uri>(), any(), any(), any(), any()) } returns empty
        val emptyResult = PhoneContextTool.loadCalendar(provider, 2)
        assertEquals(PhoneContext.Availability.AVAILABLE, emptyResult.availability)
        assertTrue(emptyResult.items.isEmpty())
        val original = TimeZone.getDefault()
        try {
            for (zone in listOf("America/Los_Angeles", "Asia/Singapore")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                val day = LocalDate.now()
                val cursor = MatrixCursor(arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY))
                cursor.addRow(
                    arrayOf<Any>("fixture", CalendarSemantics.utcMidnight(day), CalendarSemantics.utcMidnight(day.plusDays(2)), 1),
                )
                every { resolver.query(any<Uri>(), any(), any(), any(), any()) } returns cursor
                assertTrue(PhoneContextTool.loadCalendar(provider, 2).items.single().contains("$day ~ ${day.plusDays(1)}"))
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun notifySeparatesPrioritiesAndReportsSystemRejection() {
        val manager = MuseNotificationManager(context)
        val system = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val shadow = Shadows.shadowOf(system)
        val args = mapOf("title" to "fixture", "body" to "message")
        manager.ensureChannels()
        shadow.setNotificationsEnabled(false)
        assertTrue(NotifyTool.execute(args, manager).startsWith("[失败]"))
        shadow.setNotificationsEnabled(true)
        for (priority in listOf("urgent", "urgent", "normal", "low")) {
            assertTrue(NotifyTool.execute(args + ("priority" to priority), manager).contains("submitted"))
        }
        val alerts = system.activeNotifications.filter { it.tag?.startsWith("tool:") == true }
        assertEquals(4, alerts.size)
        assertEquals(ToolAlertPriority.entries.map { it.channel }.toSet(), alerts.map { it.notification.channelId }.toSet())
        system.deleteNotificationChannel(ToolAlertPriority.NORMAL.channel)
        assertTrue(NotifyTool.execute(args, manager).startsWith("[失败]"))
        val broken = mockk<MuseNotificationManager>()
        every { broken.postToolAlert(any(), any(), any()) } throws SecurityException()
        assertTrue(NotifyTool.execute(args, broken).startsWith("[失败]"))
    }
}
