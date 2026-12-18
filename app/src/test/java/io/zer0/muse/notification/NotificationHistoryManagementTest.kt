package io.zer0.muse.notification

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import io.zer0.muse.data.notification.NotificationHistoryStore
import kotlinx.serialization.builtins.ListSerializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class NotificationHistoryManagementTest {
    private val listener = MuseNotificationListenerService
    private val filter = NotificationHistoryFilter(" Parcel ", "com.example.delivery", unreadOnly = true, activeOnly = true)
    private lateinit var context: Context
    private lateinit var manager: NotificationManager
    private lateinit var component: ComponentName
    private lateinit var controller: ServiceController<MuseNotificationListenerService>
    private var postedAt = 0L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        component = ComponentName(context, MuseNotificationListenerService::class.java)
        shadowOf(manager).setNotificationListenerAccessGranted(component, true)
        controller = Robolectric.buildService(MuseNotificationListenerService::class.java).create()
        postedAt = System.currentTimeMillis() - 1_000L
    }

    @After
    fun tearDown() {
        controller.destroy()
        shadowOf(manager).setNotificationListenerAccessGranted(component, false)
        listener.initialize(context)
    }

    @Test
    fun threeOfFortyTwoUseTheSameSelectionForExportAndRead() {
        seedFortyTwo()
        val before = listener.recentNotifications.value
        val selected = filter.select(before)
        val versions = selected.mapTo(mutableSetOf()) { it.historyVersion }
        assertTrue(listener.canExportHistory(versions))
        val export = requireNotNull(listener.exportHistory(versions))
        val exported = AppJson.decodeFromString(ListSerializer(NotificationRecord.serializer()), export)
        assertEquals(42, before.size)
        assertEquals(3, selected.size)
        assertEquals(selected.map { it.sourceKey }, exported.map { it.sourceKey })
        assertFalse(export.contains("historyVersion"))
        assertEquals(NotificationHistoryChange.Applied, listener.markHistoryRead(versions))
        val after = listener.recentNotifications.value
        assertEquals(39, after.count { !it.isRead })
        assertEquals(selected.map { it.sourceKey }.toSet(), after.filter { it.isRead }.map { it.sourceKey }.toSet())
        assertTrue(filter.select(after).isEmpty())
        assertEquals(42, after.size)
    }

    @Test
    fun filterExcludesEachNonmatchingCondition() {
        val visible = NotificationRecord("com.example.delivery", "Order", "Parcel", postedAt)
        val records = listOf(
            visible,
            visible.copy(packageName = "com.example.other"),
            visible.copy(text = "Invoice"),
            visible.copy(isActive = false),
            visible.copy(isRead = true),
        )
        assertEquals(listOf(visible), filter.select(records))
    }

    @Test
    fun clearReconfirmsNewArrivalsAndKeepsLivePostsWithOlderTimestamps() {
        seedFortyTwo()
        val plan = requireNotNull(listener.prepareHistoryClear(filter))
        assertEquals(42, plan.totalCount)
        assertEquals(39, plan.outsideFilterCount)

        post(100, "Parcel arrived")
        assertEquals(NotificationHistoryChange.Changed, listener.clearHistory(plan))
        assertEquals(43, listener.recentNotifications.value.size)
        val updated = requireNotNull(listener.prepareHistoryClear(filter))
        assertEquals(43, updated.totalCount)
        assertEquals(39, updated.outsideFilterCount)
        assertEquals(NotificationHistoryChange.Applied, listener.clearHistory(updated))
        assertTrue(listener.recentNotifications.value.isEmpty())
        assertTrue(listener.readAuthorizedHistory(context, 500).orEmpty().isEmpty())

        post(1, "Parcel updated after clear", at = postedAt + 1)
        post(101, "Delayed delivery", at = postedAt - 1)
        assertEquals(
            setOf("Parcel updated after clear", "Delayed delivery"),
            listener.recentNotifications.value.map { it.title }.toSet(),
        )
    }

    @Test
    fun sameIdAndTimeUpdateInvalidatesSelectionAndConfirmation() {
        post(1, "Parcel one")
        post(2, "Parcel two")
        val records = listener.recentNotifications.value
        val original = records.single { it.title == "Parcel one" }
        val selection = records.mapTo(mutableSetOf()) { it.historyVersion }
        val plan = requireNotNull(listener.prepareHistoryClear(filter))

        post(1, "Parcel updated", at = original.timestamp)
        assertFalse(listener.canExportHistory(selection))
        assertNull(listener.exportHistory(selection))
        assertEquals(NotificationHistoryChange.Changed, listener.markHistoryRead(selection))
        assertFalse(listener.delete(original))
        assertEquals(NotificationHistoryChange.Changed, listener.clearHistory(plan))
        assertEquals(setOf("Parcel updated", "Parcel two"), listener.recentNotifications.value.map { it.title }.toSet())
        assertTrue(listener.recentNotifications.value.none { it.isRead })
    }

    @Test
    fun emptyFilterCanStillManageHistoryAndClearCountsHistoryOnlyRecords() {
        val file = File(context.filesDir, NotificationHistoryStore.FILE_NAME)
        NotificationHistoryStore(file).use { store ->
            store.append(NotificationHistoryStore.Entry(postedAt, "com.example.archived", sourceKey = "old"))
            store.append(NotificationHistoryStore.Entry(postedAt + 1, "com.example.archived", sourceKey = "old"))
        }
        post(1, "Unmatched")

        assertNull(listener.exportHistory(emptySet()))
        assertEquals(NotificationHistoryChange.Changed, listener.markHistoryRead(emptySet()))
        val plan = requireNotNull(listener.prepareHistoryClear(filter))
        assertEquals(2, plan.totalCount)
        assertEquals(2, plan.outsideFilterCount)
        assertEquals(NotificationHistoryChange.Applied, listener.clearHistory(plan))
        val empty = requireNotNull(listener.prepareHistoryClear(filter))
        assertEquals(0, empty.totalCount)
        assertEquals(NotificationHistoryChange.Changed, listener.clearHistory(empty))
    }

    @Test
    fun unavailableHistoryFailsBeforeChangingTheRecentRecords() {
        val file = File(context.filesDir, NotificationHistoryStore.FILE_NAME)
        assertTrue(file.mkdir())
        val blocker = File(file, "blocker").apply { writeText("blocked") }
        try {
            post(1, "Parcel")
            assertNull(listener.prepareHistoryClear(filter))
            val records = listener.recentNotifications.value
            val plan = NotificationHistoryClearPlan.capture(filter, 0L, records, emptyList())
            assertEquals(NotificationHistoryChange.Failed, listener.clearHistory(plan))
            assertEquals(records, listener.recentNotifications.value)
        } finally {
            blocker.delete()
            file.delete()
        }
    }

    @Test
    fun failedPreferenceCommitLeavesSelectionAndJournalIntact() {
        var rejectWrites = false
        val wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val prefs = super.getSharedPreferences(name, mode)
                return object : SharedPreferences by prefs {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = prefs.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun putString(key: String?, value: String?) = apply { editor.putString(key, value) }
                            override fun putStringSet(key: String?, values: Set<String>?) = apply { editor.putStringSet(key, values) }
                            override fun putLong(key: String?, value: Long) = apply { editor.putLong(key, value) }
                            override fun commit(): Boolean = !rejectWrites && editor.commit()
                        }
                    }
                }
            }
        }
        val historyFile = File(context.filesDir, NotificationHistoryStore.FILE_NAME)
        NotificationHistoryStore(historyFile).use { store ->
            store.append(NotificationHistoryStore.Entry(postedAt, "com.example.archived", sourceKey = "old"))
        }
        listener.initialize(wrapped)
        post(1, "Parcel")
        val selection = setOf(listener.recentNotifications.value.single().historyVersion)
        val plan = requireNotNull(listener.prepareHistoryClear(filter))
        rejectWrites = true
        try {
            assertEquals(NotificationHistoryChange.Failed, listener.markHistoryRead(selection))
            assertEquals(NotificationHistoryChange.Failed, listener.clearHistory(plan))
            assertFalse(listener.recentNotifications.value.single().isRead)
            assertTrue(NotificationHistoryStore(historyFile).use { it.recent() }.any { it.sourceKey == "old" })
        } finally {
            rejectWrites = false
        }
    }

    @Test
    fun revokedAccessRejectsAPreviouslyValidExportReadAndClear() {
        post(1, "Parcel")
        val selected = setOf(listener.recentNotifications.value.single().historyVersion)
        val plan = requireNotNull(listener.prepareHistoryClear(filter))
        shadowOf(manager).setNotificationListenerAccessGranted(component, false)

        assertNull(listener.exportHistory(selected))
        assertEquals(NotificationHistoryChange.Failed, listener.markHistoryRead(selected))
        assertEquals(NotificationHistoryChange.Failed, listener.clearHistory(plan))
    }

    private fun seedFortyTwo() {
        repeat(42) { id ->
            post(id = id, title = if (id < 3) "Parcel $id" else "Other $id")
        }
    }

    private fun post(id: Int, title: String, at: Long = postedAt + id) {
        val pkg = "com.example.delivery"
        val notification = Notification.Builder(context, "test").setContentTitle(title).build()
        controller.get().onNotificationPosted(
            StatusBarNotification(pkg, pkg, id, null, 1000, 0, 0, notification, Process.myUserHandle(), at),
        )
    }
}
