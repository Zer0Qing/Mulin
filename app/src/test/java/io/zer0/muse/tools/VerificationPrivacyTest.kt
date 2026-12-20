package io.zer0.muse.tools

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.withoutVerificationValues
import io.zer0.common.AppJson
import io.zer0.common.PiiEngine
import io.zer0.common.VerificationPrivacy
import io.zer0.muse.data.notification.NotificationHistoryStore
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VerificationPrivacyTest {
    @get:Rule val temp = TemporaryFolder()
    private val marker = "TEST-" + UUID.randomUUID()
    private val challenge = "验证码：$marker"

    @Test
    fun challengeIsNotAQuantityOrStatusQuestion() {
        listOf(challenge, "OTP is $marker", "verification_code=$marker", "驗\u200B證碼：$marker", "动态口令为$marker", "Your code is $marker", "OTP DEMOTEXT").forEach {
            assertTrue(VerificationPrivacy.refuseInput(it))
            assertTrue(VerificationPrivacy.privateNotification(it))
        }
        listOf("订单号 203144", "金额 6500", "2026-12-21", "验证码过期了吗", "OTP is expired", "what is a verification code?", "203144").forEach {
            assertFalse(VerificationPrivacy.refuseInput(it))
        }
    }

    @Test
    fun notificationBodyHiddenBeforeTruncationAndOnReopen() {
        assertFalse(VerificationPrivacy.privateNotification("hotpot order 203144"))
        val file = temp.newFile()
        val now = System.currentTimeMillis()
        NotificationHistoryStore(file).use {
            it.append(NotificationHistoryStore.Entry(now, "fixture", "x".repeat(150) + "OTP", marker))
            it.append(NotificationHistoryStore.Entry(now, "fixture", "订单", "203144"))
        }
        assertFalse(file.readText().contains(marker))
        NotificationHistoryStore(file).use {
            assertEquals(listOf("203144", ""), it.recent().map { row -> row.text })
        }
    }

    @Test
    fun mixedHistoryProjectsWithoutMutatingOriginal() {
        val call = ToolCall("test", "read", """{"otp":"$marker"}""")
        val original = UIMessage(role = MessageRole.USER, content = challenge, reasoning = challenge, toolCalls = listOf(call))
        val safe = original.withoutVerificationValues()
        assertFalse(AppJson.encodeToString(UIMessage.serializer(), safe).contains(marker))
        assertEquals(challenge, original.content)
        assertEquals("203144", original.copy(content = "203144").withoutVerificationValues().content)
    }

    @Test
    fun modelMemoryPreviewLogsAndStreamingFilesWithholdPayload() {
        val raw = """{"text":"$challenge"}"""
        val capture = ToolOutputCapture(temp.root, "test", inlineLimitChars = 8)
        capture.append("ordinary ".repeat(200))
        capture.append("验")
        capture.append("证码：")
        capture.append(marker)
        listOf(
            PiiEngine.scrubMemory(challenge).cleaned,
            PiiEngine.maskMemory(challenge).masked,
            PiiEngine.scrubForLogs(challenge),
            ToolDataPrivacy.safeArgumentsForPreview("read", raw),
            ToolDataPrivacy.safeResultForPersistence("read", raw),
            capture.finish("", ""),
        ).forEach { assertFalse(it.contains(marker)) }
        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun normalStreamRemainsCompleteAcrossUnicodeAndChunkBoundaries() {
        val source = "ordinary 203144 🟢 ".repeat(2000)
        val captured = captureTextStream(source.reader(), temp.root, "read", previewLimitChars = 128)
        assertEquals(source.take(128), captured.preview)
        assertEquals(source, captured.savedFile?.readText())
    }

    @Test
    fun handoffIsScopedAndNoResendIsAutomated() {
        val generation = VerificationPrivacy.generation
        val other = VerificationPrivacy.enter()
        try {
            VerificationPrivacy.enter().use {
                other.close()
                other.close()
                assertTrue(VerificationPrivacy.active)
                assertTrue(VerificationPrivacy.refuseInput("203144"))
                assertFalse(VerificationPrivacy.refuseInput("进度如何"))
            }
        } finally {
            other.close()
        }
        assertFalse(VerificationPrivacy.active)
        assertTrue(generation != VerificationPrivacy.generation)
        assertTrue(VerificationPrivacy.refuseTool("验证码已过期，重新发送"))
        assertTrue(VerificationPrivacy.refuseTool("resend verification code"))
        assertFalse(VerificationPrivacy.refuseTool("read order 203144"))
    }
}
