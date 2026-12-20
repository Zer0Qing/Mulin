package io.zer0.muse.backup

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.withoutVerificationValues
import io.zer0.common.VerificationPrivacy
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchivePrivacyTest {
    @get:Rule val temp = TemporaryFolder()
    private val marker = "TEST-" + UUID.randomUUID()
    private val mixed = "保留这段文字。验证码：$marker\n订单号 203144，金额 6500。"

    @Test
    fun preserveSafeParagraphsWithoutRewritingHistory() {
        val original = UIMessage(role = MessageRole.USER, content = mixed, quotedContent = mixed)
        val copy = original.withoutVerificationValues()
        assertTrue(copy.content.startsWith("保留这段文字。"))
        assertTrue(copy.content.endsWith("\n订单号 203144，金额 6500。"))
        assertFalse(copy.content.contains(marker))
        assertFalse(copy.quotedContent.orEmpty().contains(marker))
        assertEquals(mixed, original.content)
        assertTrue(VerificationPrivacy.refuseInput(mixed))
        val ordinary = "订单号 203144\n验证码过期了吗？\n金额 6500，请在原站完成验证。"
        assertEquals(ordinary, VerificationPrivacy.readable(ordinary))
        assertFalse(VerificationPrivacy.refuseInput(ordinary))
        ArchivePrivacy.requireSafe(buildJsonObject { put("content", ordinary) }, protectedOutput = false)
    }

    @Test
    fun neverTruncateDestinationOnPrivacyOrSerializationFailure() = runBlocking {
        val destination = temp.newFile().apply { writeText("good") }
        val original = destination.readBytes()
        var opened = false
        for (privateRecord in listOf(true, false)) {
            val failure = runCatching {
                publishBackup(BackupScratch(temp.newFile()), { opened = true; destination.outputStream().use { target -> it.copyTo(target) } }) { output ->
                    output.write("ordinary".toByteArray())
                    if (privateRecord) ArchivePrivacy.requireSafe(buildJsonObject { put("text", mixed) }, false)
                    error("synthetic write failure")
                }
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            if (privateRecord) assertTrue(failure?.message.orEmpty().contains("密码"))
            assertFalse(opened)
            assertTrue(original.contentEquals(destination.readBytes()))
        }
    }

    @Test
    fun textualAttachmentSplitAcrossChunksRequiresProtectedOutput() {
        val prefix = "ordinary\n验".toByteArray()
        val suffix = "证码：$marker".toByteArray()
        val scan = ArchivePrivacy.Attachment("session_files/note.txt", false)
        scan.checkChunk(prefix, prefix.size)
        assertTrue(runCatching { scan.checkChunk(suffix, suffix.size) }.isFailure)
        val encrypted = ArchivePrivacy.Attachment("session_files/note.txt", true)
        encrypted.checkChunk(prefix, prefix.size)
        encrypted.checkChunk(suffix, suffix.size)
    }

    @Test
    fun encryptedScratchReopensWithoutChangingRowsOrAttachmentBytes() = runBlocking {
        val bytes = ByteArray(300_000) { (it % 251).toByte() } + mixed.toByteArray()
        val file = temp.newFile()
        BackupScratch(file).use { scratch ->
            scratch.write { it.write(bytes) }
            assertFalse(file.readText().contains(marker))
            scratch.consume { staged ->
                repeat(2) { assertTrue(bytes.contentEquals(staged.validatedBackupInput().use { it.readBytes() })) }
            }
        }
        assertFalse(file.exists())
    }

    @Test
    fun keepAdjacentOrderNumberAndPlainQuestion() {
        val prompt = "订单 203144 验证码：$marker\r\n后续段落 483056"
        val copy = VerificationPrivacy.readable(prompt)
        assertTrue(copy.startsWith("订单 203144 "))
        assertTrue(copy.endsWith("\r\n后续段落 483056"))
        assertFalse(marker in copy)
        listOf("密码是什么？", "验证码过期了吗？", "OTP is expired", "203144", "订单 203144\n请输入验证码").forEach {
            assertEquals(it, VerificationPrivacy.readable(it))
            assertFalse(VerificationPrivacy.refuseInput(it))
        }
    }

    @Test
    fun attachmentStagingWithholdsSensitiveBytesAndFailsBeforeReplacingOriginal() {
        val file = temp.newFile()
        val target = temp.newFile().apply { writeText("prior") }
        val staged = FramedBackupCrypto.TemporaryFile(file)
        staged.output().use { it.write(mixed.encodeToByteArray()) }
        assertFalse(marker in file.readText())
        val original = file.readBytes()
        file.writeBytes(original.copyOf(original.size - 1))
        assertTrue(runCatching { staged.publish(target) }.isFailure)
        assertEquals("prior", target.readText())
        file.writeBytes(original)
        staged.publish(target)
        assertEquals(mixed, target.readText())
    }

    @Test
    fun protectBranchDraftAndOpaqueAttachmentWithoutRewriting() {
        val root = temp.newFolder()
        ArchivePrivacy.requireReplaceable(root)
        val branch = java.io.File(root, "conversation_tree_snapshots/example.json.drafts/root.json")
        branch.parentFile?.mkdirs()
        branch.writeText(mixed)
        assertTrue(runCatching { ArchivePrivacy.requireReplaceable(root) }.isFailure)
        assertEquals(mixed, branch.readText())
        val bytes = mixed.encodeToByteArray()
        val check = ArchivePrivacy.Attachment("workspace/file", false)
        assertTrue(runCatching { check.checkChunk(bytes, bytes.size) }.isFailure)
    }

    @Test
    fun structuredHistoryKeepsUnrelatedArguments() {
        val args = buildJsonObject {
            put("otp", marker)
            put("order", "203144")
        }.toString()
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "历史",
            toolCalls = listOf(io.zer0.ai.core.ToolCall("fixture", "read", args)),
        )
        val projected = message.withoutVerificationValues().toolCalls.orEmpty().single().arguments
        assertFalse(marker in projected)
        assertTrue("203144" in projected)
        assertEquals(args, message.toolCalls.orEmpty().single().arguments)
    }

    @Test
    fun groupedChallengesAndAdjacentProseKeepIndependentNumbers() {
        val cases = listOf(
            "271 049 is your OTP",
            "OTP is 271 049",
            "271 049 是您的验证码",
            "271-049 is your verification code",
            "27 10 is your OTP",
            "验证码是 ２７１ ０４９",
            "OTP is 2 7 1 0 4 9",
            "OTP271 049",
            "OTP: 271 04",
            "123 456 78 is your OTP",
            "認証コードは271 049",
            "인증번호는 271 049",
            "código de verificación es 271 049",
            "271 049 es su código de verificación",
        )
        for (challenge in cases) {
            val text = "前文。\n$challenge\n尾文。"
            assertEquals("前文。\n${VerificationPrivacy.HIDDEN}\n尾文。", VerificationPrivacy.readable(text))
            assertTrue(VerificationPrivacy.refuseInput(text))
            assertTrue(VerificationPrivacy.privateNotification(text))
            assertTrue(ArchivePrivacy.privateValue(buildJsonObject { put("content", text) }))
        }
        for (challenge in listOf(
            "验证码：270114",
            "验证码：271 049",
            "OTP 271049",
            "OTP: 27 10 49",
            "OTP: 271 04",
        )) {
            assertEquals("${VerificationPrivacy.HIDDEN} 2026 年订单", VerificationPrivacy.readable("$challenge 2026 年订单"))
        }
        assertEquals(
            "${VerificationPrivacy.HIDDEN} 2026",
            VerificationPrivacy.readable("OTP: 271 049 2026"),
        )
        val token = "TEST" + (270000 + 114)
        assertEquals("${VerificationPrivacy.HIDDEN}这段保留。", VerificationPrivacy.readable("password=$token" + "这段保留。"))
        assertEquals("${VerificationPrivacy.HIDDEN}保留", VerificationPrivacy.readable("password=\"$token 中文\"保留"))
        assertEquals(
            "前文。\r\n${VerificationPrivacy.HIDDEN} 2026 年订单\r\n尾文。",
            VerificationPrivacy.readable("前文。\r\n验证码是 27 10 2026 年订单\r\n尾文。"),
        )
        for (ordinary in listOf(
            "订单 203144，2026 年 6 月 4 日。验证码过期后重试。\r\n普通数字 483056",
            "订单 203144，验证码稍后发送",
            "OTP is invalid",
            "验证码将于 2026 年过期",
            "271 049 是普通数字",
        )) {
            assertEquals(ordinary, VerificationPrivacy.readable(ordinary))
            assertFalse(VerificationPrivacy.refuseInput(ordinary))
            assertFalse(ArchivePrivacy.privateValue(buildJsonObject { put("content", ordinary) }))
        }
    }
}
