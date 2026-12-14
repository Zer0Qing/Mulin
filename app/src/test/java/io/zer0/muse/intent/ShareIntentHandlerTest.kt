package io.zer0.muse.intent

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.assistant.AssistantCardExporter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v2.x: ShareIntentHandler 角色包接收分支测试。
 *
 * 覆盖: VIEW + application/x-muse-assistant → ImportAssistantCard;
 * 其他 mime 不误触发; 既有 ACTION_SEND 文本路径回归不受影响。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ShareIntentHandlerTest {

    private val context = mockk<Context>(relaxed = true)

    @Test
    fun liveProgressDeepLinkRequiresExactlyOneTarget() = runBlocking {
        val handler = ShareIntentHandler(context)
        val target = io.zer0.muse.notification.BotLiveProgressNotificationTarget(
            sessionId = "fixture-session",
            eventId = "f158464c-0ad0-4098-a37f-5430572853e2",
        )
        suspend fun handle(uri: Uri) = handler.handle(Intent(Intent.ACTION_VIEW, uri))
        assertEquals(
            ShareIntentHandler.ShareResult.OpenSession(target.sessionId, liveProgressEventId = target.eventId),
            handle(target.deepLink),
        )
        val key = io.zer0.muse.notification.BotLiveProgressNotificationTarget.EVENT_QUERY_PARAMETER
        for (unexpected in listOf(key, "agentTaskId")) {
            assertEquals(
                ShareIntentHandler.ShareResult.None,
                handle(target.deepLink.buildUpon().appendQueryParameter(unexpected, target.eventId).build()),
            )
        }
    }

    @Test
    fun `web search deep link opens the dedicated settings destination`() = runBlocking {
        val handler = ShareIntentHandler(context)
        assertEquals(
            ShareIntentHandler.ShareResult.OpenSettingsWebSearch,
            handler.handle(Intent(Intent.ACTION_VIEW, Uri.parse("muse://settings/web-search"))),
        )
        assertEquals(
            ShareIntentHandler.ShareResult.OpenSettings,
            handler.handle(Intent(Intent.ACTION_VIEW, Uri.parse("muse://settings"))),
        )
    }

    @Test
    fun `view intent with pack mime returns ImportAssistantCard`() = runBlocking {
        val intent = mockk<Intent>(relaxed = true)
        val uri = mockk<Uri>(relaxed = true)
        every { intent.action } returns Intent.ACTION_VIEW
        every { intent.data } returns uri
        every { intent.type } returns AssistantCardExporter.MIME_TYPE

        val result = ShareIntentHandler(context).handle(intent)

        assertTrue("应返回 ImportAssistantCard,实际: $result", result is ShareIntentHandler.ShareResult.ImportAssistantCard)
        assertEquals(
            uri,
            (result as ShareIntentHandler.ShareResult.ImportAssistantCard).uri,
        )
    }

    @Test
    fun `view intent with unrelated mime is not treated as card import`() = runBlocking {
        val intent = mockk<Intent>(relaxed = true)
        val uri = mockk<Uri>(relaxed = true)
        every { intent.action } returns Intent.ACTION_VIEW
        every { intent.data } returns uri
        every { intent.type } returns "application/pdf"

        val result = ShareIntentHandler(context).handle(intent)

        assertTrue("非角色包 mime 不应触发导入,实际: $result", result !is ShareIntentHandler.ShareResult.ImportAssistantCard)
    }

    @Test
    fun `send text path still prefills (regression)`() = runBlocking {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "分享的文本")

        val result = ShareIntentHandler(context).handle(intent)

        assertTrue("应走预填路径,实际: $result", result is ShareIntentHandler.ShareResult.PrefillText)
        assertEquals("分享的文本", (result as ShareIntentHandler.ShareResult.PrefillText).text)
    }

    @Test
    fun styledSelectionAndClipOnlyTextCreateIndependentDraftRequests() = runBlocking {
        val handler = ShareIntentHandler(context)
        val styled = android.text.SpannableString("Selected")
        val selected = Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, styled)
        assertEquals(ShareIntentHandler.ShareResult.PrefillText("Selected"), handler.handle(selected))
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            val intent = Intent(action).apply { clipData = ClipData.newPlainText("caption", styled) }
            assertEquals(ShareIntentHandler.ShareResult.PrefillText("Selected"), handler.handle(intent))
            intent.putExtra(Intent.EXTRA_TEXT, "Explicit")
            assertEquals(ShareIntentHandler.ShareResult.PrefillText("Explicit"), handler.handle(intent))
        }
    }

    @Test
    fun equalLaunchesRemainDistinctAndReattachingUsesTheSameDraft() = runBlocking {
        val result = ShareIntentHandler.ShareResult.PrefillText("same")
        val queue = LaunchRequests()
        queue.enqueue { result }
        queue.enqueue { result }
        val first = requireNotNull(queue.head)
        var created = 0
        val expected = DraftDelivery("recipient", 0)
        repeat(2) {
            assertEquals(
                expected,
                first.deliver {
                    created++
                    expected
                },
            )
        }
        assertEquals(1, created)
        queue.consume(first)
        queue.consume(first)
        val second = requireNotNull(queue.head)
        assertTrue(first !== second)
        queue.consume(second)
        assertEquals(null, queue.head)
    }

    @Test
    fun pendingCardIsRetainedUntilItsOwnPreviewFinishes() {
        val bridge = io.zer0.muse.data.assistant.AssistantCardImportBridge
        val uri = Uri.parse("content://example/card")
        bridge.offer(uri)
        val first = bridge.pending.value.single()
        bridge.offer(uri)
        bridge.consume(first)
        bridge.consume(first)
        val second = bridge.pending.value.single()
        assertTrue(first !== second)
        bridge.consume(second)
        assertTrue(bridge.pending.value.isEmpty())
    }

    @Test
    fun sharedFilesRetainTheCaptionAndDeduplicateUriSources() = runBlocking {
        val first = Uri.parse("content://muse-fixture/share/one")
        val second = Uri.parse("content://muse-fixture/share/two")
        val clipOnly = Uri.parse("content://muse-fixture/share/three")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(first, second))
            .putExtra(Intent.EXTRA_TEXT, "Read together")
            .apply {
                clipData = ClipData.newRawUri("Shared files", first).apply {
                    addItem(ClipData.Item(clipOnly))
                }
            }

        assertEquals(
            ShareIntentHandler.ShareResult.PrefillFiles("Read together", listOf(first, second, clipOnly)),
            ShareIntentHandler(context).handle(intent),
        )
    }
}
