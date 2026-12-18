package io.zer0.muse.feedback

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FeedbackAndroidFallbackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun legacyDraftMigratesVerbatimOnlyForExperienceAndDoesNotReturnAfterClear() = runBlocking {
        val legacy = context.getSharedPreferences("settings_feedback_draft", Context.MODE_PRIVATE)
        val original = " 旧稿 🧪\n"
        assertTrue(legacy.edit().putString("draft", original).commit())
        val persistence = SharedPreferencesFeedbackDraftPersistence(context)
        assertEquals("", persistence.load(FeedbackType.ISSUE).message)
        assertEquals(original, persistence.load(FeedbackType.EXPERIENCE).message)
        assertFalse(legacy.contains("draft"))
        val pending = FeedbackPending("fixture", FeedbackContent(original, "", null))
        assertTrue(persistence.save(FeedbackType.EXPERIENCE, StoredFeedbackDraft(message = original, pending = pending)))
        val reopened = SharedPreferencesFeedbackDraftPersistence(context)
        assertEquals(pending, reopened.load(FeedbackType.EXPERIENCE).pending)
        assertTrue(reopened.save(FeedbackType.EXPERIENCE, StoredFeedbackDraft()))
        assertEquals(StoredFeedbackDraft(), persistence.load(FeedbackType.EXPERIENCE))
    }

    @Test
    fun missingEmailClientCopiesTextEvenWhenAttachmentsExist() {
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        val link = Uri.parse("content://fixture/screenshot.png")
        val clipboard = checkNotNull(host.getSystemService(ClipboardManager::class.java))
        val result = FeedbackEmailFallback.launch(host, "fixture@example.invalid", "Fixture", "body 🧪  ", listOf(link), "Mail")
        assertEquals(FeedbackEmailLaunchResult.COPIED, result)
        assertEquals("body 🧪  ", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun attachmentMailCopyCleanupKeepsDraftsAndOtherExports() = runBlocking {
        val store = AndroidFeedbackAttachmentStore(context)
        val id = UUID.randomUUID().toString()
        val source = File(context.filesDir, "feedback_attachments/$id.txt").apply {
            parentFile?.mkdirs()
            writeText("Synthetic log")
        }
        val attachment = FeedbackAttachment(
            id, FeedbackAttachmentKind.DEBUG_LOG, "debug-log.txt", "text/plain",
            source.length(), feedbackSha256(source.readBytes()), source.name,
        )
        val mail = File(context.cacheDir, "feedback_mail")
        val unavailable = store.prepareMailCopies(listOf(attachment.copy(sha256 = "different")))
        assertEquals(null, unavailable)
        assertTrue(mail.listFiles().orEmpty().isEmpty())
        val openedCopy = File(mail, "opened-fixture").apply { mkdirs() }
        val unusedCopy = File(mail, "unused-fixture").apply { mkdirs() }
        File(openedCopy, "debug-log.txt").writeText("Synthetic open mail")
        File(unusedCopy, "debug-log.txt").writeText("Synthetic unused mail")
        store.discardMailCopies(AndroidFeedbackAttachmentStore.FeedbackMailCopies(unusedCopy, emptyList()))
        assertFalse(unusedCopy.exists())
        assertTrue(openedCopy.exists())
        assertTrue(store.verify(attachment))
    }

    @Test
    fun mailChooserWithAttachmentsTargetsEmailAppsAndNeverCopiesOnLaunch() {
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        val links = listOf(Uri.parse("content://fixture/screenshot.png"), Uri.parse("content://fixture/debug-log.txt"))
        val manager = shadowOf(host.packageManager)
        val component = ComponentName("fixture.mail", "fixture.mail.Compose")
        manager.addOrUpdateActivity(ActivityInfo().apply {
            packageName = component.packageName
            name = component.className
            exported = true
            applicationInfo = ApplicationInfo().apply { packageName = component.packageName }
        })
        manager.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SENDTO).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("mailto")
        })
        manager.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SEND_MULTIPLE).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataType("*/*")
        })
        val clipboard = checkNotNull(host.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "untouched"))
        val result = FeedbackEmailFallback.launch(host, "fixture@example.invalid", "Fixture", "body", links, "Mail")
        assertEquals(FeedbackEmailLaunchResult.OPENED, result)
        assertEquals("untouched", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        val chooser = shadowOf(host).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val target = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals("fixture.mail", target.`package`)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, target.action)
        assertEquals(links, target.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertTrue(target.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }
}
