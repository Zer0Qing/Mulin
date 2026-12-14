package io.zer0.muse.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_SCRIM_TAG
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class SingleMessageShareConfirmationDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val chooser = AtomicReference<Intent>()
    private val chooserAttempts = AtomicInteger()
    private val message = mutableStateOf("message" to "")
    private val exportDirectory get() = context.cacheDir.resolve("export")
    private var existingExports = emptySet<File>()
    private var exportDirectoryExisted = false

    @Before
    fun recordExistingExports() {
        exportDirectoryExisted = exportDirectory.exists()
        existingExports = exportDirectory.listFiles().orEmpty().toSet()
    }

    @After
    fun removeFixtureExports() {
        newExports().filter { it.name.startsWith("Mulin-message-") && it.extension == "txt" }
            .forEach { check(it.delete()) }
        if (!exportDirectoryExisted && exportDirectory.listFiles()?.isEmpty() == true) {
            check(exportDirectory.delete())
        }
    }

    private fun newExports() = exportDirectory.listFiles().orEmpty()
        .filterNot(existingExports::contains)

    private fun assertNoNewExport() {
        assertTrue(newExports().isEmpty())
        if (!exportDirectoryExisted) assertFalse(exportDirectory.exists())
    }

    @Test
    fun shortTextAndExactUtf8LimitGoStraightToChooser() {
        val exactLimit = "汉".repeat(32_768)
        showMessage("Short reply")

        for (body in listOf("Short reply", exactLimit)) {
            compose.runOnIdle { message.value = "message" to body }
            text(R.string.chat_share_message_text).performClick()
            val intent = takeShareIntent()
            assertEquals(body, intent.getStringExtra(Intent.EXTRA_TEXT))
            assertFalse(intent.hasExtra(Intent.EXTRA_STREAM))
            text(R.string.ux91_shareone_file_title).assertDoesNotExist()
            assertNoNewExport()
        }
        assertEquals(2, chooserAttempts.get())
    }

    @Test
    fun longTextCanBeDismissedWithoutAnIntentOrAnyExportFile() {
        showMessage("汉".repeat(32_768) + "x")

        openConfirmation()
        text(R.string.common_cancel).performClick()
        assertDismissedBeforeSharing()

        openConfirmation()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        assertDismissedBeforeSharing()

        openConfirmation()
        compose.onNodeWithTag(MUSE_DIALOG_SCRIM_TAG).performTouchInput {
            click(Offset(width * 0.03f, center.y))
        }
        assertDismissedBeforeSharing()
    }

    @Test
    fun confirmedFileContainsExactlyTheSanitizedMessageBody() {
        val body = "汉".repeat(32_768) + "🔖"
        showMessage("$body\n\n<think>Private fixture</think>")

        openConfirmation()
        text(R.string.ux91_shareone_choose_recipient).performClick()
        val intent = takeShareIntent()
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/plain", intent.type)
        assertNull(intent.getStringExtra(Intent.EXTRA_TEXT))
        val uri = requireNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals("content", uri.scheme)
        assertEquals(1, intent.clipData?.itemCount)
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val actual = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
        assertArrayEquals(body.encodeToByteArray(), actual)
        val exports = newExports()
        assertEquals(1, exports.size)
        assertTrue(exports.single().name.endsWith(".txt"))
        assertEquals(1, chooserAttempts.get())
    }

    @Test
    fun changingTheMessageOrItsBodyDiscardsAnOpenConfirmation() {
        val body = "汉".repeat(32_768) + "x"
        showMessage(body)

        openConfirmation()
        compose.runOnIdle { message.value = "different-message" to body }
        assertDismissedBeforeSharing()

        openConfirmation()
        compose.runOnIdle { message.value = "different-message" to "$body edited" }
        assertDismissedBeforeSharing()
    }

    @Test
    fun aFailedChooserLeavesNoReadableCopy() {
        showMessage("汉".repeat(32_768) + "x", failChooser = true)
        openConfirmation()
        text(R.string.ux91_shareone_choose_recipient).performClick()
        compose.waitUntil(5_000) { chooserAttempts.get() == 1 && exportDirectory.exists() && newExports().isEmpty() }
        assertNull(chooser.get())
        text(R.string.ux91_shareone_file_title).assertDoesNotExist()
    }

    private fun showMessage(body: String, failChooser: Boolean = false) {
        message.value = "message" to body
        compose.setContent {
            val base = LocalContext.current
            val recording = remember(base) {
                object : ContextWrapper(base) {
                    override fun startActivity(intent: Intent) {
                        check(intent.action == Intent.ACTION_CHOOSER)
                        chooserAttempts.incrementAndGet()
                        if (failChooser) throw ActivityNotFoundException()
                        chooser.set(intent)
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides recording) {
                MuseTheme {
                    val (id, rawBody) = message.value
                    val share = rememberSingleMessageShare(id, chatShareBody(rawBody, isUser = false))
                    Button(onClick = share) { Text(stringResource(R.string.chat_share_message_text)) }
                }
            }
        }
    }

    private fun openConfirmation() {
        text(R.string.chat_share_message_text).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(context.getString(R.string.ux91_shareone_file_title))
                .fetchSemanticsNodes().isNotEmpty()
        }
        text(R.string.ux91_shareone_file_scope).assertIsDisplayed()
        assertNothingShared()
    }

    private fun assertDismissedBeforeSharing() {
        text(R.string.ux91_shareone_file_title).assertDoesNotExist()
        assertNothingShared()
    }

    private fun assertNothingShared() {
        assertEquals(0, chooserAttempts.get())
        assertNull(chooser.get())
        assertNoNewExport()
    }

    private fun takeShareIntent(): Intent {
        compose.waitUntil(5_000) { chooser.get() != null }
        val wrapper = requireNotNull(chooser.getAndSet(null))
        assertEquals(Intent.ACTION_CHOOSER, wrapper.action)
        return requireNotNull(wrapper.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
    }

    private fun text(id: Int) = compose.onNodeWithText(context.getString(id))
}
