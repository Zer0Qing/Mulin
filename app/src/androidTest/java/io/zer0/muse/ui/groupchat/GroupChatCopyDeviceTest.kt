package io.zer0.muse.ui.groupchat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class GroupChatCopyDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val chooser = AtomicReference<Intent>()

    @Test
    fun authoredTextCanBeSelectedWhilePhotoOnlySelectionLeavesClipboardAlone() {
        val body = "User text with <think>literal markup</think>"
        val text = message("Author", body, senderType = "user")
        val photo = message("Author", "", senderType = "user").copy(
            imageBase64Json = """["data:image/png;base64,${testImage()}"]""",
        )
        withGroup(listOf(text, photo)) { clipboard ->
            val copyLabel = label(R.string.common_copy)
            val selectTextLabel = label(R.string.action_select_text)
            openTextMenu(body)
            compose.onNodeWithText(copyLabel).performClick()
            waitForClipboard(clipboard, body)
            openTextMenu(body)
            compose.onNodeWithText(selectTextLabel).performScrollTo().performClick()
            compose.onNode(hasText(body) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithContentDescription(label(R.string.common_close)).performClick()

            val imageLabel = label(R.string.groupchat_image)
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasContentDescription(imageLabel), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(imageLabel, useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed().performTouchInput { longClick() }
            compose.onNodeWithText(copyLabel).assertDoesNotExist()
            compose.onNodeWithText(selectTextLabel).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.groupchat_select)).performScrollTo().performClick()
            compose.onNodeWithText(copyLabel).assertIsNotEnabled()
            assertEquals(body, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }
    }

    @Test
    fun selectAllRespectsFoldedRepliesAndBothCardsCanBeDeselectedBeforeSharing() {
        val first = message("First", "First group note")
        val second = message("Second", "Second group note")
        val concealed = message("Third", "Folded group note")
        val last = message("Fourth", "Final group note")
        val summary = message("Host", "Meeting summary", type = "summary")
        val vote = message("Voter", "Choice A", type = "vote")
        withGroup(listOf(first, second, concealed, last, summary, vote)) { clipboard ->
            val copyLabel = label(R.string.common_copy)
            val moreLabel = label(R.string.settings_mcp_more)
            compose.onNodeWithText(copyLabel).performClick()
            waitForClipboard(clipboard, summary.body)

            openTextMenu(last.body)
            compose.onNodeWithText(label(R.string.groupchat_select)).performScrollTo().performClick()
            compose.onNodeWithText(moreLabel).performClick()
            compose.onNodeWithText(label(R.string.groupchat_select_all)).performClick()
            compose.onNodeWithText(label(R.string.groupchat_selected_count, 5)).assertIsDisplayed()
            compose.onNodeWithText(copyLabel).performClick()
            waitForClipboard(clipboard, exported(first, second, last, summary, vote))

            compose.onNodeWithText(summary.body).performClick()
            compose.onNodeWithText(vote.body).performClick()
            compose.onNodeWithText(label(R.string.groupchat_selected_count, 3)).assertIsDisplayed()
            compose.onNodeWithText(moreLabel).performClick()
            compose.onNodeWithText(label(R.string.common_share)).performClick()
            compose.waitUntil(5_000) { chooser.get() != null }
            val wrapper = requireNotNull(chooser.getAndSet(null))
            val shared = requireNotNull(wrapper.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(exported(first, second, last), shared.getStringExtra(Intent.EXTRA_TEXT))
        }
    }

    private fun withGroup(messages: List<GroupChatMessageEntity>, action: (ClipboardManager) -> Unit) {
        val database = GlobalContext.get().get<MuseDb>()
        val chatId = UUID.randomUUID().toString()
        val group = GroupChatEntity(chatId, "Group copy fixture", memberIdsJson = "[]")
        runBlocking {
            database.groupChatDao().insert(group)
            database.groupChatMessageDao().insertAll(
                messages.mapIndexed { index, message ->
                    message.copy(chatId = chatId, timestamp = index.toLong() + 1)
                },
            )
        }
        val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
        try {
            compose.setContent {
                val base = LocalContext.current
                val recording = remember(base) {
                    object : ContextWrapper(base) {
                        override fun startActivity(intent: Intent) {
                            if (intent.action == Intent.ACTION_CHOOSER) chooser.set(intent) else super.startActivity(intent)
                        }
                    }
                }
                CompositionLocalProvider(LocalContext provides recording) {
                    MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) }
                }
            }
            val lastText = messages.last { it.body.isNotBlank() }.body
            compose.waitUntil(8_000) { compose.onAllNodes(hasText(lastText)).fetchSemanticsNodes().isNotEmpty() }
            val saved = clipboard.primaryClip
            try {
                clipboard.setPrimaryClip(ClipData.newPlainText(null, "Group test starts with an existing clipboard"))
                action(clipboard)
            } finally {
                if (saved == null) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(saved)
            }
        } finally {
            runBlocking {
                database.groupChatMessageDao().deleteByChat(chatId)
                database.groupChatDao().deleteById(chatId)
            }
        }
    }

    private fun openTextMenu(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().performTouchInput {
            // Start a separate gesture after the preceding menu action or text selection.
            advanceEventTime(500)
            doubleClick()
        }
        compose.waitUntil(
            5_000,
        ) { compose.onAllNodes(hasText(label(R.string.chat_message_menu_actions))).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForClipboard(clipboard: ClipboardManager, text: String) {
        compose.waitUntil(5_000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == text }
    }

    private fun label(id: Int, vararg args: Int): String =
        if (args.isEmpty()) context.getString(id) else context.getString(id, args.single())

    private fun exported(vararg messages: GroupChatMessageEntity) = messages.joinToString("\n\n") { "${it.senderName}: ${it.body}" }

    private fun testImage(): String {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun message(name: String, body: String, senderType: String = "assistant", type: String = "normal") =
        GroupChatMessageEntity(UUID.randomUUID().toString(), "", senderType, name, name, body, messageType = type)
}
