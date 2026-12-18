package io.zer0.muse.feedback

import io.zer0.muse.debug.DebugLogStore
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID

class FeedbackServiceContractTest {
    @Test
    fun androidSenderAndLocalServiceAgreeOnJsonAttachmentsAndDeduplication() = runBlocking {
        val port = System.getProperty("feedback.integration.port")?.toIntOrNull()?.takeIf { it in 1..65535 }
        assumeNotNull(port)
        val endpoint = "http://127.0.0.1:$port/api/v1/feedback".toHttpUrl()
        val files = MemoryFiles()
        val sender = FeedbackHttpSender(OkHttpClient(), endpoint, files)
        val png = files.add(bytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl2dnAAAAAASUVORK5CYII=",
        ))
        val debugLog = createSyntheticDebugLog()
        val logBytes = debugLog.encodeToByteArray()
        assertEquals(debugLog, feedbackLogPreviewChunks(debugLog).joinToString(""))
        System.getProperty("feedback.integration.logFixture")?.let { File(it).writeBytes(logBytes) }
        val log = files.add(FeedbackAttachmentKind.DEBUG_LOG, logBytes)
        val requests = listOf(
            create(FeedbackType.EXPERIENCE, "Synthetic 中文 🧪"),
            create(FeedbackType.ISSUE, "Synthetic issue"),
            create(FeedbackType.ISSUE, "", png),
            create(FeedbackType.ISSUE, "", log),
            create(FeedbackType.ISSUE, "", png, log),
        )
        for (request in requests) {
            val first = sender.send(request)
            assertTrue("Type ${request.type}, attachments ${request.content.attachments.size}: $first", first is FeedbackSendResult.Sent)
            assertEquals(first, sender.send(request))
        }
        val original = requests.last()
        assertEquals(
            FeedbackSendResult.Conflict,
            sender.send(original.copy(content = original.content.copy(attachments = listOf(png)))),
        )
        val invalid = files.add(bytes = "synthetic non-image".encodeToByteArray())
        assertEquals(FeedbackSendResult.Rejected, sender.send(create(FeedbackType.ISSUE, "", invalid)))
    }

    private fun createSyntheticDebugLog(): String {
        DebugLogStore.clear()
        return try {
            val failure = IOException("Fixture private request body 🧪").apply {
                stackTrace = arrayOf(StackTraceElement(
                    "io.zer0.muse.ui.chat.ChatStreamCoordinator", "persistInterruptedAssistant", "SourceFile", 553,
                ))
            }
            DebugLogStore.log("ERROR", "ChatVM", "persistInterruptedAssistant upsertMessage failed", failure)
            checkNotNull(FeedbackDebugLogExporter.build(DebugLogStore.getAll())).also {
                assertTrue(it.contains("event=chat_interrupted_snapshot_write_failed"))
                assertTrue(it.contains("site=ChatStreamCoordinator.persistInterruptedAssistant:553"))
                assertTrue(!it.contains("Fixture private request body"))
            }
        } finally {
            DebugLogStore.clear()
        }
    }

    private fun create(type: FeedbackType, message: String, vararg files: FeedbackAttachment): FeedbackSubmission =
        FeedbackSubmission(type, UUID.randomUUID().toString(), FeedbackContent(message, "", null, files.toList()))
}
