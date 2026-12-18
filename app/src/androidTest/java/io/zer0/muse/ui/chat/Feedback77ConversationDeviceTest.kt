package io.zer0.muse.ui.chat

import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class Feedback77ConversationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun classicConversationKeepsOrderedPhotosAndReplyBubbles() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val model = koin.get<ChatViewModel>()
        val previous = runBlocking { settings.homeLayoutModeFlow.first() to settings.getChatPreferences() }
        val previousSession = model.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val localModel = Model("offline-gallery-$providerId", providerId = providerId)
        val title = "海边散步"
        val photos = listOf(0xFF447C9D.toInt(), 0xFFE39D51.toInt(), 0xFF427963.toInt()).map(::samplePhoto)
        val first = "今天的光线很柔和。"
        val second = "把蓝色那张放在第一张吧。"
        val user = UIMessage(role = MessageRole.USER, content = "", imageBase64List = photos)
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "$first $second",
            mood = "Vibe: 想起清晨的海风\nSparks: 三张照片连成了一次散步",
        )
        try {
            runBlocking {
                settings.saveHomeLayoutMode(HomeLayoutMode.MUSE_CLASSIC)
                settings.updateChatPreferences {
                    it.copy(showAssistantReplyBubbles = true, translucentMoodBackground = true)
                }
                settings.upsertProvider(
                    ProviderConfig(
                        providerId,
                        "离线相册",
                        type = ProviderType.OPENAI,
                        apiKey = "fixture",
                        baseUrl = "http://127.0.0.1:1/v1",
                        models = listOf(localModel),
                    ),
                )
                settings.saveSessionProviderOverride(sessionId, providerId)
                settings.saveSessionModelOverride(sessionId, localModel.id)
                val now = System.currentTimeMillis()
                database.sessionDao().insert(SessionEntity(sessionId, title, now, now, ignoreMemory = true))
                sessions.appendMessage(sessionId, user)
                sessions.appendMessage(sessionId, reply)
                assertEquals(photos, sessions.getRecentMessages(sessionId, 10).first { it.id == user.id }.imageBase64List)
            }
            compose.setContent { MuseTheme(darkTheme = false) { ChatScreen(onOpenProviderSettings = {}, onBack = {}, viewModel = model) } }
            compose.runOnIdle { model.switchSession(sessionId) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(model.snapshot) == sessionId && !model.snapshot.isSwitchingSession &&
                    model.snapshot.chatPreferences.showAssistantReplyBubbles && model.snapshot.activeProviderId == providerId &&
                    model.snapshot.selectedModelId == localModel.id
            }
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithText(first, substring = true).assertIsDisplayed()
            compose.onNodeWithText(second, substring = true).assertIsDisplayed()
            compose.onNodeWithText("$first $second").assertDoesNotExist()
            val indexLabel = compose.activity.getString(R.string.chat_image_page_cd, 1, 3)
            compose.onNodeWithContentDescription(indexLabel).assertIsDisplayed()
            captureFeedback77("classic-gallery-reply") { compose.onRoot().captureToImage().asAndroidBitmap() }
        } finally {
            runBlocking {
                settings.saveHomeLayoutMode(previous.first)
                settings.updateChatPreferences { previous.second }
                settings.saveSessionModelOverride(sessionId, null)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.deleteProvider(providerId)
            }
            compose.runOnIdle {
                if (previousSession != null) model.switchSession(previousSession)
                model.deleteSession(sessionId)
            }
        }
    }

    @Test
    fun reorderedPhotosKeepTheirDraftOrderInTheRequestAndSentMessage() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val model = koin.get<ChatViewModel>()
        val previous = model.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val fixtureModel = Model("ordered-photos-$providerId", providerId = providerId, supportsVision = true)
        val context = compose.activity.applicationContext
        val photos = listOf(0xFF447C9D.toInt(), 0xFFE39D51.toInt(), 0xFF427963.toInt()).map { color ->
            context.cacheDir.resolve("${UUID.randomUUID()}.jpg").apply {
                writeBytes(Base64.decode(samplePhoto(color), Base64.NO_WRAP))
            }
        }
        try {
            ChatReplyTestServer(listOf("The photo order is clear.")).use { server ->
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            id = providerId,
                            displayName = "Offline photo ordering",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(fixtureModel),
                        ),
                    )
                    settings.saveSessionProviderOverride(sessionId, providerId)
                    settings.saveSessionModelOverride(sessionId, fixtureModel.id)
                    val now = System.currentTimeMillis()
                    database.sessionDao().insert(SessionEntity(sessionId, "Photo order", now, now, ignoreMemory = true))
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = model) } }
                compose.runOnIdle { model.switchSession(sessionId) }
                compose.waitUntil(15_000) {
                    effectiveChatSessionId(model.snapshot) == sessionId && !model.snapshot.isSwitchingSession &&
                        model.snapshot.activeProviderId == providerId && model.snapshot.selectedModelId == fixtureModel.id
                }
                val importJob = compose.runOnIdle {
                    val recipient = requireNotNull(model.visualAttachmentRecipient())
                    model.pickVisualAttachments(VisualAttachmentRequest(recipient), photos.map(Uri::fromFile), context)
                }
                runBlocking { importJob.join() }
                val imported = model.snapshot.pendingImages
                assertEquals(3, imported.distinct().size)
                val reordered = listOf(imported[1], imported[0], imported[2])
                compose.runOnIdle {
                    model.updateInput("Read these photos in order.")
                    assertTrue(model.movePendingImage(imported, 0, 1))
                    assertEquals(reordered, model.snapshot.pendingImages)
                }
                compose.waitUntil(15_000) {
                    runBlocking {
                        val draft = ChatInputDraft.decode(sessions.readComposerDraft(sessionId))
                        sessions.readDraftImages(draft.imageRefs) == reordered
                    }
                }
                compose.runOnIdle { model.send() }
                compose.waitUntil(15_000) { server.requests.size == 1 }
                server.awaitResponses()
                val request = Json.parseToJsonElement(server.requests.single()).jsonObject
                val user = request.getValue("messages").jsonArray.map { it.jsonObject }
                    .last { it.getValue("role").jsonPrimitive.content == "user" }
                val sent = user.getValue("content").jsonArray.map { it.jsonObject }.mapNotNull {
                    it["image_url"]?.jsonObject?.getValue("url")?.jsonPrimitive?.content?.substringAfter(',')
                }
                assertEquals(reordered, sent)
                compose.waitUntil(15_000) {
                    !model.snapshot.isStreaming && runBlocking {
                        sessions.getRecentMessages(sessionId, 10).any { it.role == MessageRole.ASSISTANT }
                    }
                }
                assertEquals(
                    reordered,
                    runBlocking {
                        sessions.getRecentMessages(sessionId, 10).single { it.role == MessageRole.USER }.imageBase64List
                    },
                )
                assertEquals(1, server.requests.size)
            }
        } finally {
            compose.runOnIdle { previous?.let(model::switchSession) }
            runBlocking {
                settings.saveSessionModelOverride(sessionId, null)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.deleteProvider(providerId)
                sessions.deleteSession(sessionId)
            }
            photos.forEach { it.delete() }
        }
    }

    private fun samplePhoto(color: Int): String {
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
                Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            bitmap.recycle()
        }
    }
}

internal fun captureFeedback77(name: String, screenshot: () -> Bitmap) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    if (InstrumentationRegistry.getArguments().getString("feedback77Screenshots") == "true") {
        val bitmap = screenshot()
        try {
            instrumentation.targetContext.cacheDir.resolve("feedback77-$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
