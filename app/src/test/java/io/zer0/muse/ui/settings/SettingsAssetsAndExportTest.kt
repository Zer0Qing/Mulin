package io.zer0.muse.ui.settings

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.crash.buildStandardMetadata
import io.zer0.muse.data.analytics.LocalAnalyticsTracker
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.debug.DebugLogStore
import io.zer0.muse.license.LicenseRepository
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SettingsAssetsAndExportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyShippedLicenseGroupResolvesToAReadableBody() = runBlocking {
        val repository = LicenseRepository(context)
        val groups = repository.loadManifest().groupedByLicense()
        assertTrue(groups.keys.containsAll(listOf("apache-2.0", "unrar", "ml-kit-terms")))
        groups.keys.forEach { assertFalse(it, repository.loadLicenseText(it).isNullOrBlank()) }
        assertNull(repository.loadLicenseText("unknown"))
    }

    @Test
    fun filteredDebugExportsAreIndependentEvenInTheSameSecond() {
        DebugLogStore.init(context)
        DebugLogStore.clear()
        DebugLogStore.log("WARN", "included", "visible")
        DebugLogStore.log("INFO", "excluded", "hidden")
        val selected = DebugLogStore.getAll().filter { it.level == "WARN" }
        val first = checkNotNull(DebugLogStore.exportToFile(selected))
        val second = checkNotNull(DebugLogStore.exportToFile(DebugLogStore.getAll()))
        try {
            assertNotEquals(first, second)
            assertEquals(selected.map { it.formatLine() }, first.readLines())
            assertFalse(first.readText().contains("hidden"))
            assertNull(DebugLogStore.exportToFile(emptyList()))
            DebugLogStore.clear()
            assertTrue(first.isFile)
        } finally {
            first.delete()
            second.delete()
            DebugLogStore.clear()
        }
    }

    @Test
    fun feedbackCopiesOnlyWhenTheMailChooserCannotStart() {
        val clipboard = checkNotNull(context.getSystemService(android.content.ClipboardManager::class.java))
        val mail = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:"))
        val handler = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = "fixture.mail"
                name = "Mail"
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "fixture.mail" }
            }
            isDefault = true
        }
        val manager = org.robolectric.Shadows.shadowOf(context.packageManager)
        manager.addResolveInfoForIntent(mail, handler)
        var launches = 0
        var rejected = false
        val host = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                launches++
                if (rejected) throw ActivityNotFoundException()
            }
        }
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("test", "unchanged"))
        sendFeedback(host, "fixture-version")
        assertEquals(1, launches)
        assertEquals("unchanged", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        rejected = true
        sendFeedback(host, "fixture-version")
        assertEquals(2, launches)
        assertTrue(clipboard.primaryClip?.getItemAt(0)?.text.toString().contains("fixture-version"))
    }

    @Test
    fun launcherFailuresAreReturnedToTheCaller() {
        val failing = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                throw ActivityNotFoundException()
            }
        }
        assertFalse(openDownloadPage(failing, UpdateNotifier.buildOfficialDownloadIntent()))
        assertFalse(ShareIntentHelper.tryStartChooser(failing, Intent(Intent.ACTION_SEND), null))
        val accepted = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                assertEquals(Intent.ACTION_CHOOSER, intent.action)
            }
        }
        assertTrue(ShareIntentHelper.tryStartChooser(accepted, Intent(Intent.ACTION_SEND), null))
    }

    @Test
    fun crashDisclosureIncludesArchitectureAndSentFields() {
        assertEquals(
            setOf("timestamp", "device_brand", "device_model", "android_version", "device_abi", "app_version"),
            buildStandardMetadata(context).keys,
        )
        assertTrue(context.getString(R.string.settings_crash_confirm_dialog_content, 1).contains("ABI"))
        assertTrue(context.getString(R.string.settings_crash_privacy_content).contains("ABI"))
    }

    @Test
    fun localCountsReadPersistedSessionsAndOnlyUserMessages() = runBlocking {
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
        try {
            db.sessionDao().insert(SessionEntity(id = "one", title = "fixture", createdAt = 1, updatedAt = 2))
            listOf("USER", "ASSISTANT").forEachIndexed { index, role ->
                db.messageDao().upsert(
                    MessageEntity(
                        id = role,
                        sessionId = "one",
                        role = role,
                        content = "sample",
                        createdAt = index.toLong(),
                        seq = index.toLong() + 1,
                    ),
                )
            }
            assertEquals(1, db.sessionDao().count())
            assertEquals(1, db.messageDao().countUserMessages())
        } finally {
            db.close()
        }
    }

    @Test
    fun twoLaunchesIncrementOnlyTheLocalLaunchCounterTwice() = runBlocking {
        val tracker = LocalAnalyticsTracker(context)
        val before = tracker.getSnapshot()
        repeat(2) { tracker.trackLaunch() }
        val after = tracker.getSnapshot()
        assertEquals(before.launchCount + 2, after.launchCount)
        assertEquals(1, after.dauToday)
        assertEquals(1, after.mauMonth)
    }
}
