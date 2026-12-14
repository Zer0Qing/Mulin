package io.zer0.muse.channel

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelManualMediaFlowTest {
    @get:Rule val directory = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var oldCipher: SecureKeyCipher
    private lateinit var journal: ChannelInboxJournal
    private val receipts = mutableListOf<String>()
    private var textFailure: Exception? = null
    private var mediaFailure: Exception? = null
    private var available = setOf("owner-a", "owner-b")
    private var now = System.currentTimeMillis()
    private var beforeUpload: suspend () -> Unit = {}

    @Before
    fun attach() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val files = directory.newFolder("application")
        context = object : ContextWrapper(app) {
            override fun getFilesDir(): File = files
            override fun getApplicationContext(): Context = this
        }
        oldCipher = SecureKeyStore.delegate
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String): String = "fixture:$plain"
            override suspend fun decrypt(stored: String): String = stored.removePrefix("fixture:")
        }
        ChannelConversationStore.attach(context)
        ChannelContactMetaStore.attach(context)
        journal = ChannelInboxJournal(nowMillis = { now })
        journal.attach(files.resolve("inbox.json"), files.resolve("events.json"))
    }

    @After
    fun restoreCipher() {
        SecureKeyStore.delegate = oldCipher
    }

    @Test
    fun `restart retries text only and keeps the original thread and anchor`() = runBlocking {
        val manager = manager()
        val config = connect(manager, ChannelPlatform.TELEGRAM)
        val route = route(config, "-100123#topic:7")
        record(config, route.target, "201")
        val id = UUID.randomUUID().toString()
        textFailure = ConnectException("offline before delivery")
        val first = manager.sendManualMedia(route, id, "message", attachment(MediaKind.IMAGE))
        assertFalse(first.ok)
        assertTrue(ChannelContactMetaStore.isAiPaused(config.replyScope, route.target))
        assertFalse(ChannelContactMetaStore.isAiPaused(config.replyScope, "-100123#topic:8"))
        assertEquals(ManualMediaStage.TEXT_READY, manager.manualMediaStatus(route)?.stage)
        assertEquals(listOf("media:owner-a:-100123#topic:7:201:IMAGE"), receipts)

        val restarted = manager()
        restarted.refresh()
        record(config, route.target, "202")
        textFailure = null
        assertTrue(restarted.sendManualMedia(route, id).ok)
        assertTrue(restarted.sendManualMedia(route, id).ok)
        assertNull(restarted.manualMediaStatus(route))
        assertEquals(listOf("media:owner-a:-100123#topic:7:201:IMAGE", "text:owner-a:-100123#topic:7:201"), receipts)
        val turns = requireNotNull(ChannelConversationStore.conversation(config.replyScope, route.target)).turns
        assertEquals(listOf("image", ""), turns.map { it.mediaKind })
        ChannelConversationStore.clear(config.replyScope, route.target)
        assertNull(restarted.manualMediaStatus(route))
        assertNull(ChannelConversationStore.conversation(config.replyScope, route.target))
        assertFalse(config.proactiveEnabled)
    }

    @Test
    fun `unknown attachment or text delivery cannot be replayed`() = runBlocking {
        val manager = manager()
        val config = connect(manager, ChannelPlatform.FEISHU)
        val route = route(config, "ou_peer")
        record(config, route.target, "om_first")
        val id = UUID.randomUUID().toString()
        mediaFailure = SocketTimeoutException("no receipt")
        assertTrue(manager.sendManualMedia(route, id, "message", attachment()).deliveryUncertain)
        mediaFailure = null
        val restarted = manager().also { it.refresh() }
        assertTrue(restarted.sendManualMedia(route, id).deliveryUncertain)
        assertEquals(ManualMediaStage.ATTACHMENT_SENDING, restarted.manualMediaStatus(route)?.stage)
        assertTrue(restarted.dismissManualMedia(route, id))

        val next = UUID.randomUUID().toString()
        textFailure = SocketTimeoutException("no text receipt")
        assertTrue(restarted.sendManualMedia(route, next, "another message", attachment()).deliveryUncertain)
        textFailure = null
        assertTrue(restarted.sendManualMedia(route, next).deliveryUncertain)
        assertEquals(ManualMediaStage.TEXT_SENDING, restarted.manualMediaStatus(route)?.stage)
        assertEquals(listOf("media:owner-a:ou_peer:om_first:DOCUMENT"), receipts)
    }

    @Test
    fun `transfer during upload blocks old recipient action and cannot resume under the new owner`() = runBlocking {
        val manager = manager()
        val config = connect(manager, ChannelPlatform.FEISHU)
        val oldRoute = route(config, "oc_room#topic:om_root")
        record(config, oldRoute.target, "om_reply")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        beforeUpload = {
            started.complete(Unit)
            release.await()
        }
        val id = UUID.randomUUID().toString()
        val inFlight = async { manager.sendManualMedia(oldRoute, id, "message", attachment()) }
        withTimeout(5_000) { started.await() }
        try {
            assertTrue(manager.saveEditedBinding(config.copy(assistantId = "owner-b")).ok)
        } finally {
            release.complete(Unit)
        }
        assertFalse(inFlight.await().ok)
        val changed = manager.channels.value.single()
        assertFalse(manager.sendManualMedia(oldRoute, id).ok)
        assertFalse(manager.sendManualMedia(route(changed, oldRoute.target), id).ok)
        assertTrue(receipts.isEmpty())
        available = emptySet()
        assertFalse(manager.sendManualMedia(route(changed, oldRoute.target), UUID.randomUUID().toString(), "", attachment()).ok)
    }

    @Test
    fun `ClawBot retry after restart uses the original private reply token`() = runBlocking {
        val manager = manager()
        val config = connect(manager, ChannelPlatform.WECLAW)
        val route = route(config, "wechat-peer")
        record(config, route.target, "first", contextToken = "original")
        val id = UUID.randomUUID().toString()
        mediaFailure = ConnectException("offline before delivery")
        assertFalse(manager.sendManualMedia(route, id, "message", attachment()).ok)
        record(config, route.target, "next", contextToken = "different")
        mediaFailure = null
        val restarted = manager().also { it.refresh() }
        assertTrue(restarted.sendManualMedia(route, id).ok)
        assertEquals(
            listOf("media:owner-a:wechat-peer:first:DOCUMENT", "text:owner-a:wechat-peer:first"),
            receipts,
        )
    }

    @Test
    fun `rate limit and original deadline survive reload so a new message cannot extend the draft`() = runBlocking {
        val manager = manager()
        val config = connect(manager, ChannelPlatform.TELEGRAM)
        val route = route(config, "123")
        record(config, route.target, "201", deadline = now + 10_000)
        val id = UUID.randomUUID().toString()
        mediaFailure = ChannelHttpFailure(429, 8_000)
        assertFalse(manager.sendManualMedia(route, id, "", attachment()).ok)
        assertEquals(now + 8_000, manager.manualMediaStatus(route)?.retryAfter)

        val restarted = manager().also { it.refresh() }
        mediaFailure = null
        now += 3_000
        assertFalse(restarted.sendManualMedia(route, id).ok)
        assertTrue(receipts.isEmpty())
        now += 8_000
        record(config, route.target, "202")
        assertFalse(restarted.sendManualMedia(route, id).ok)
        assertEquals(ManualMediaStage.BLOCKED, restarted.manualMediaStatus(route)?.stage)
        assertTrue(receipts.isEmpty())
    }

    private fun manager() = ChannelManager(
        context,
        setOf(ChannelPlatform.TELEGRAM, ChannelPlatform.FEISHU, ChannelPlatform.WECLAW).associateWith { sender },
        bindingValidator = { ChannelValidationResult(ok = true) },
        inboxJournal = journal,
        nowMillis = { now },
        botAvailable = { it in available },
        mediaTransport = { config, file, destination, canSend ->
            beforeUpload()
            val error = mediaFailure
            when {
                !canSend() -> Result.failure(ChannelWorkflowFileRouteChanged())
                error != null -> Result.failure(error)
                else -> {
                    if (config.platform == ChannelPlatform.WECLAW) assertEquals("original", destination.replyContext)
                    receipts += "media:${config.assistantId}:${destination.target}:${destination.sourceMessageId}:${file.kind}"
                    Result.success(Unit)
                }
            }
        },
    )

    private val sender = object : ChannelSender {
        override suspend fun sendText(config: ChannelConfig, text: String, targetOverride: String?): Result<Unit> =
            error("Source routing is required")

        override suspend fun sendText(
            config: ChannelConfig,
            text: String,
            targetOverride: String?,
            contextTokenOverride: String?,
            sourceEventIdOverride: String?,
            sourceEventSequenceOverride: Int?,
        ): Result<Unit> {
            val error = textFailure
            if (error != null) return Result.failure(error)
            if (config.platform == ChannelPlatform.WECLAW) assertEquals("original", contextTokenOverride)
            receipts += "text:${config.assistantId}:$targetOverride:$sourceEventIdOverride"
            return Result.success(Unit)
        }
    }

    private suspend fun connect(manager: ChannelManager, platform: ChannelPlatform): ChannelConfig {
        val secret = if (platform == ChannelPlatform.TELEGRAM) "123:fixture" else "fixture"
        assertTrue(
            manager.connectNew(
                ChannelConfig(
                    "attachment-route",
                    platform,
                    assistantId = "owner-a",
                    appId = "synthetic",
                    appSecret = secret,
                ),
            ).ok,
        )
        return manager.channels.value.single()
    }

    private fun route(config: ChannelConfig, peer: String) = ManualMediaRoute(config.id, config.replyRouteId, peer)

    private fun attachment(kind: MediaKind = MediaKind.DOCUMENT): OutboundMedia.LocalFile {
        val file = directory.newFile().apply { writeText("synthetic attachment") }
        val name = if (kind == MediaKind.IMAGE) "fixture.png" else "fixture.txt"
        val mime = if (kind == MediaKind.IMAGE) "image/png" else "text/plain"
        return OutboundMedia.LocalFile(kind, file.path, name, mime)
    }

    private suspend fun record(config: ChannelConfig, peer: String, id: String, contextToken: String = "", deadline: Long? = null) {
        now += 1
        val source = ChannelInbox.Source(
            config.platform.name,
            peer,
            config.id,
            id,
            replyRouteId = config.replyRouteId,
            replyPolicyVersion = config.replyPolicyVersion,
            anchor = ChannelMessageAnchor(id, platformTimeMillis = now, expiresAtMillis = deadline),
            encryptedReplyContextToken = protectWeClawReplyContextToken(contextToken),
        )
        assertTrue(ChannelInbox.recordWithJournal(journal, source, "fixture message", ""))
    }
}
