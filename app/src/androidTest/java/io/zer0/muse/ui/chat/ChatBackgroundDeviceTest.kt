package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.ChatBackgroundSelection
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.agentbot.AgentBotScreen
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.common.feedback.MuseToastHost
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.settings.ChatBackgroundResult
import io.zer0.muse.ui.settings.ChatBackgroundStore
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ChatBackgroundDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun chatPickerKeepsItsOriginalSessionAndPreservesTheOldImageOnFailure() {
        val koin = GlobalContext.get()
        val settings = koin.get<SettingsRepository>()
        val database = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val previousSession = viewModel.snapshot.currentSessionId
        val first = SessionEntity(UUID.randomUUID().toString(), "Background source", 1, 1)
        val second = SessionEntity(UUID.randomUUID().toString(), "Background next", 1, 1)
        val image = File(context.cacheDir, "${first.id}.png")
        val invalid = File(context.cacheDir, "${first.id}_invalid.png")
        val oversized = File(context.cacheDir, "${first.id}_oversized.png")
        val picker = BackgroundPicker()

        fun backgrounds() = runBlocking { settings.sessionChatBackgroundFlow.first() }
        fun open(session: SessionEntity) {
            compose.runOnIdle { viewModel.switchSession(session.id) }
            compose.waitUntil(10_000) {
                effectiveChatSessionId(viewModel.snapshot) == session.id && !viewModel.snapshot.isSwitchingSession
            }
        }
        fun openMenuAction(action: Int) {
            compose.onNodeWithContentDescription(context.getString(R.string.chat_top_menu_cd)).performClick()
            compose.tapChatSheetAction(context.getString(action))
        }
        fun deliver(file: File) {
            compose.waitUntil(10_000) { picker.requestCode.get() != 0 }
            compose.runOnUiThread { picker.deliver(Uri.fromFile(file)) }
        }

        try {
            writeImage(image, Color.BLUE)
            invalid.writeText("invalid image")
            RandomAccessFile(oversized, "rw").use { it.setLength(ChatBackgroundStore.MAX_IMAGE_MIB * 1024L * 1024L + 1L) }
            runBlocking {
                database.sessionDao().insert(first)
                database.sessionDao().insert(second)
            }
            compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
            compose.setContent {
                MuseTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        Box {
                            ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel)
                            MuseToastHost()
                        }
                    }
                }
            }
            open(first)
            openMenuAction(R.string.chat_set_background)
            open(second)
            deliver(image)
            compose.waitUntil(10_000) { backgrounds()[first.id] != null }
            assertNull(backgrounds()[second.id])
            val firstPath = requireNotNull(backgrounds()[first.id])
            val firstFile = fileAt(firstPath)
            assertTrue(firstFile.isFile)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(firstFile.absolutePath, bounds)
            assertEquals(1920, maxOf(bounds.outWidth, bounds.outHeight))

            open(first)
            openMenuAction(R.string.chat_replace_background)
            deliver(invalid)
            val badImage = context.getString(R.string.settings_chat_background_failed)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(badImage)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(firstPath, backgrounds()[first.id])
            assertTrue(firstFile.isFile)

            val tooLarge = runBlocking {
                ChatBackgroundStore.update(
                    context,
                    settings,
                    selection(first.id, firstPath),
                    Uri.fromFile(oversized),
                )
            }
            assertEquals(ChatBackgroundResult.TOO_LARGE, tooLarge)
            assertEquals(firstPath, backgrounds()[first.id])

            writeImage(image, Color.RED)
            openMenuAction(R.string.chat_replace_background)
            deliver(image)
            compose.waitUntil(10_000) { backgrounds()[first.id]?.let { it != firstPath } == true && !firstFile.exists() }
            val replacement = requireNotNull(backgrounds()[first.id])
            assertNotEquals(firstPath, replacement)
            val stale = runBlocking {
                ChatBackgroundStore.update(context, settings, selection(first.id, firstPath), Uri.fromFile(image))
            }
            assertEquals(ChatBackgroundResult.STALE, stale)
            assertEquals(replacement, backgrounds()[first.id])
            assertTrue(fileAt(replacement).isFile)

            openMenuAction(R.string.chat_clear_background)
            compose.waitUntil(10_000) { backgrounds()[first.id] == null && !fileAt(replacement).exists() }
            assertFalse(backgrounds().containsKey(second.id))
        } finally {
            compose.runOnIdle { previousSession?.let(viewModel::switchSession) }
            runBlocking {
                val paths = settings.sessionChatBackgroundFlow.first()
                for (session in listOf(first, second)) {
                    val path = paths[session.id]
                    if (path != null) ChatBackgroundStore.update(context, settings, selection(session.id, path), null)
                    database.sessionDao().deleteById(session.id)
                }
            }
            listOf(image, invalid, oversized).forEach { it.delete() }
        }
    }

    @Test
    fun agentToolsOpenTheBackgroundControlsForTheBoundConversation() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val assistants = koin.get<AssistantRepository>()
        val settings = koin.get<SettingsRepository>()
        val agent = koin.get<AgentBotViewModel>()
        val assistant = AssistantEntity(UUID.randomUUID().toString(), "Background fixture")
        val session = SessionEntity(
            UUID.randomUUID().toString(),
            "Agent background fixture",
            1,
            1,
            assistantId = assistant.id,
            isAgentSession = true,
        )
        val image = File(context.cacheDir, "${session.id}.png")
        val picker = BackgroundPicker()
        var profileOpen by mutableStateOf(false)
        fun path() = runBlocking { settings.sessionChatBackgroundFlow.first()[session.id] }
        fun inDialog(resource: Int) = compose.onNode(
            hasText(context.getString(resource)) and hasAnyAncestor(isDialog()),
        )

        try {
            writeImage(image, Color.GREEN)
            runBlocking {
                assistants.upsert(assistant)
                database.sessionDao().insert(session)
            }
            compose.runOnUiThread {
                compose.activity.enableEdgeToEdge()
                agent.bind(assistant.id, session.id)
            }
            compose.waitUntil(10_000) { agent.boundSessionId.value == session.id }
            compose.setContent {
                MuseTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        AgentBotScreen(
                            onOpenSearch = {},
                            viewModel = agent,
                            assistantName = assistant.name,
                            leadingIcon = MuseIcons.sliders,
                            leadingLabel = context.getString(R.string.home_settings_cd),
                            onLeadingClick = {},
                            profileOpen = profileOpen,
                            onProfileOpenChange = { profileOpen = it },
                        )
                    }
                }
            }
            compose.onNodeWithContentDescription(context.getString(R.string.agent_hub_plus_cd)).performClick()
            compose.onNodeWithText(context.getString(R.string.chat_conversation_background))
                .performSemanticsAction(SemanticsActions.OnClick)
            inDialog(R.string.chat_background_choose_image).performClick()
            compose.waitUntil(10_000) { picker.requestCode.get() != 0 }
            compose.runOnUiThread { picker.deliver(Uri.fromFile(image)) }
            compose.waitUntil(10_000) { path() != null }
            val saved = fileAt(requireNotNull(path()))
            assertTrue(saved.isFile)
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(context.getString(R.string.chat_background_remove_image)) and hasAnyAncestor(isDialog()))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            inDialog(R.string.chat_background_remove_image).performClick()
            compose.waitUntil(10_000) { path() == null && !saved.exists() }
        } finally {
            compose.runOnIdle { agent.bind("default", "") }
            runBlocking {
                val existing = settings.sessionChatBackgroundFlow.first()[session.id]
                if (existing != null) ChatBackgroundStore.update(context, settings, selection(session.id, existing), null)
                database.sessionDao().deleteById(session.id)
                assistants.delete(assistant.id)
            }
            image.delete()
        }
    }

    private fun selection(id: String, previous: String?) =
        ChatBackgroundSelection(ChatBackgroundTarget.Conversation(id), previous, ProcessWriteGate.generation)

    private fun fileAt(path: String) = File(requireNotNull(Uri.parse(path).path))

    private fun writeImage(file: File, color: Int) {
        val bitmap = Bitmap.createBitmap(2400, 160, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private class BackgroundPicker : ActivityResultRegistryOwner {
        val requestCode = AtomicInteger()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                assertEquals("image/*", input)
                this@BackgroundPicker.requestCode.set(requestCode)
            }
        }

        fun deliver(image: Uri) {
            check(activityResultRegistry.dispatchResult(requestCode.getAndSet(0), image))
        }
    }
}
