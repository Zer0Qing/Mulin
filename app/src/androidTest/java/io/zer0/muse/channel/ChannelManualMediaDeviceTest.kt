package io.zer0.muse.channel

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.channel.ChannelTakeoverChatScreen
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.net.ConnectException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ChannelManualMediaDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun takeoverScreenRecoversThePendingTextWithoutResendingTheDocument() {
        val target = ApplicationProvider.getApplicationContext<Context>()
        val files = target.cacheDir.resolve("manual-media-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) {
            override fun getFilesDir() = files
            override fun getApplicationContext(): Context = this
        }
        val owner = "fixture-media-${UUID.randomUUID()}"
        val repository = GlobalContext.get().get<AssistantRepository>()
        val journal = ChannelInboxJournal()
        journal.attach(files.resolve("inbox.json"), files.resolve("ledger.json"))
        val attachments = AtomicInteger()
        val texts = AtomicInteger()
        val connectionAvailable = AtomicBoolean(false)
        val sender = object : ChannelSender {
            override suspend fun sendText(config: ChannelConfig, text: String, targetOverride: String?): Result<Unit> =
                error("A manual attachment reply requires its original source")

            override suspend fun sendText(
                config: ChannelConfig,
                text: String,
                targetOverride: String?,
                contextTokenOverride: String?,
                sourceEventIdOverride: String?,
                sourceEventSequenceOverride: Int?,
            ): Result<Unit> {
                if (!connectionAvailable.get()) return Result.failure(ConnectException("fixture offline"))
                assertEquals(owner, config.assistantId)
                assertEquals("ou_fixture", targetOverride)
                assertEquals("om_fixture", sourceEventIdOverride)
                assertEquals("A synthetic comment", text)
                texts.incrementAndGet()
                return Result.success(Unit)
            }
        }
        val manager = ChannelManager(
            context,
            mapOf(ChannelPlatform.FEISHU to sender),
            bindingValidator = { ChannelValidationResult(ok = true) },
            inboxJournal = journal,
            botAvailable = { it == owner },
            mediaTransport = { config, media, destination, current ->
                assertTrue(current())
                assertEquals(owner, config.assistantId)
                assertEquals("om_fixture", destination.sourceMessageId)
                assertEquals("ou_fixture", destination.target)
                assertEquals(MediaKind.DOCUMENT, media.kind)
                attachments.incrementAndGet()
                Result.success(Unit)
            },
        )
        try {
            val route = runBlocking {
                repository.upsert(AssistantEntity(owner, "Media fixture"))
                ChannelConversationStore.attach(context)
                ChannelContactMetaStore.attach(context)
                val draft =
                    ChannelConfig("fixture-media", ChannelPlatform.FEISHU, appId = "app", appSecret = "fixture", assistantId = owner)
                assertTrue(manager.connectNew(draft).ok)
                val channel = manager.channels.value.single()
                val route = ManualMediaRoute(channel.id, channel.replyRouteId, "ou_fixture")
                val source = ChannelInbox.Source(
                    "FEISHU",
                    route.target,
                    channel.id,
                    "event",
                    replyRouteId = route.replyRouteId,
                    replyPolicyVersion = channel.replyPolicyVersion,
                    anchor = ChannelMessageAnchor("om_fixture"),
                )
                assertTrue(ChannelInbox.recordWithJournal(journal, source, "Fixture inbound", ""))
                val file = files.resolve("fixture.txt").apply { writeText("synthetic attachment") }
                val media = OutboundMedia.LocalFile(MediaKind.DOCUMENT, file.path, file.name, "text/plain")
                assertFalse(manager.sendManualMedia(route, UUID.randomUUID().toString(), "A synthetic comment", media).ok)
                route
            }
            compose.setContent {
                MuseTheme {
                    ChannelTakeoverChatScreen(
                        route.channelId,
                        route.target,
                        onBack = {},
                        openedRouteId = route.replyRouteId,
                        manager = manager,
                    )
                }
            }
            val partial = target.getString(R.string.channel_manual_media_partial)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(partial).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(partial).assertIsDisplayed()
            val screenshot = compose.onRoot().captureToImage().asAndroidBitmap()
            target.cacheDir.resolve("channel-partial-media.png").outputStream().use {
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            connectionAvailable.set(true)
            val send = requireNotNull(
                compose.onNodeWithText(target.getString(R.string.channel_manual_media_retry_text))
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action,
            )
            compose.runOnIdle {
                send()
                send()
            }
            compose.waitUntil(8_000) {
                texts.get() == 1 && compose.onAllNodesWithText(partial).fetchSemanticsNodes().isEmpty()
            }
            assertEquals(1, attachments.get())
            assertEquals(1, texts.get())
        } finally {
            runBlocking { repository.delete(owner) }
        }
    }
}
