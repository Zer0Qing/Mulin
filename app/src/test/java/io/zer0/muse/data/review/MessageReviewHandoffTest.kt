package io.zer0.muse.data.review

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class MessageReviewHandoffTest {

    @Test
    fun reviewDoesNotCopyCredentialsIntoStoredEvidenceOrPrompt() {
        val user = msg(MessageRole.USER, "请核对 password=syntheticPwd", seq = 1)
        val command = msg(
            MessageRole.ASSISTANT, seq = 2,
            toolCallInfo = ToolCallInfo("terminal_exec", """{"command":"check Authorization: Bearer syntheticHeader"}""", "exit=0 token=syntheticResult", true),
        )
        val source = msg(MessageRole.ASSISTANT, "已完成 api_key=syntheticKey", seq = 3)
        val evidence = requireNotNull(MessageReviewExtractor.extract(listOf(user, command, source), source.id.toString()))
        assertFalse(evidence.toString().contains("synthetic"))
        assertFalse(MessageReviewPrompt.userPrompt(evidence).contains("synthetic"))
        assertEquals(0, evidence.commands.single().exitCode)
    }

    @Test
    fun extractsGoalConstraintsFilesCommandsAndVerificationFromToolEvidence() {
        val user = msg(MessageRole.USER, "请把报告整理好，不要改原始数据\n必须保留引用\n输出到 report.md", seq = 1)
        val write = msg(
            MessageRole.ASSISTANT,
            seq = 2,
            toolCallInfo = ToolCallInfo(
                toolName = "workspace_write",
                arguments = """{"path":"report.md","content":"x"}""",
                result = "OK: 已写入 report.md(1 字符)",
                isSuccess = true,
            ),
        )
        val command = msg(
            MessageRole.ASSISTANT,
            seq = 3,
            toolCallInfo = ToolCallInfo(
                toolName = "terminal_exec",
                arguments = """{"command":"pytest -q"}""",
                result = "exit=0\n3 passed",
                isSuccess = true,
            ),
        )
        val source = msg(MessageRole.ASSISTANT, "已完成报告，测试通过。", seq = 4)

        val handoff = requireNotNull(
            MessageReviewExtractor.extract(listOf(user, write, command, source), source.id.toString()),
        )

        assertEquals("请把报告整理好，不要改原始数据", handoff.goal?.text)
        assertEquals(1L, handoff.goal?.source?.seq ?: -1L)
        assertTrue(handoff.constraints.any { it.text.contains("不要改原始数据") })
        assertTrue(handoff.constraints.any { it.text.contains("必须保留引用") })
        assertEquals(listOf("report.md"), handoff.files.map { it.text })
        assertEquals(ReviewVerification.PASSED, handoff.files.single().verification)
        assertEquals("workspace_write", handoff.files.single().source.toolName)
        assertEquals(2L, handoff.files.single().source.seq)

        val extractedCommand = handoff.commands.single()
        assertEquals("pytest -q", extractedCommand.command)
        assertEquals(0, extractedCommand.exitCode ?: -1)
        assertEquals(ReviewVerification.PASSED, extractedCommand.verification)
        assertEquals("terminal_exec", extractedCommand.source.toolName)
        assertEquals(1, handoff.passedCommands)
        assertEquals(0, handoff.failedCommands)
        assertEquals(0, handoff.unverifiedCommands)
        assertTrue(handoff.completed.any { it.text.contains("report.md") })
        assertTrue(handoff.completed.any { it.text.contains("exit=0") })

        // 助手的“已完成/测试通过”只进待验证，绝不算验证通过或已完成证据。
        assertTrue(
            handoff.pending.any {
                it.text.contains("已完成报告") && it.verification == ReviewVerification.UNVERIFIED
            },
        )
        assertFalse(handoff.completed.any { it.text.contains("已完成报告") })
    }

    @Test
    fun assistantSelfClaimsWithoutToolEvidenceStayUnverified() {
        val user = msg(MessageRole.USER, "整理文档", seq = 1)
        val source = msg(MessageRole.ASSISTANT, "已完成整理，已通过测试。", seq = 2)

        val handoff = requireNotNull(
            MessageReviewExtractor.extract(listOf(user, source), source.id.toString()),
        )

        assertTrue(handoff.files.isEmpty())
        assertTrue(handoff.completed.isEmpty())
        assertTrue(handoff.commands.isEmpty())
        assertEquals(0, handoff.passedCommands)
        val claim = handoff.pending.single()
        assertEquals(ReviewVerification.UNVERIFIED, claim.verification)
        assertEquals(2L, claim.source.seq)
        assertTrue(claim.detail.contains("仅助手自述"))
    }

    @Test
    fun separatesPassedFailedAndMissingExitCodes() {
        val user = msg(MessageRole.USER, "跑检查", seq = 1)
        val ok = msg(
            MessageRole.ASSISTANT,
            seq = 2,
            toolCallInfo = ToolCallInfo("terminal_exec", """{"command":"echo ok"}""", "exit=0\nok", true),
        )
        val failed = msg(
            MessageRole.ASSISTANT,
            seq = 3,
            toolCallInfo = ToolCallInfo("terminal_exec", """{"command":"npm test"}""", "exit=2\nfail", false),
        )
        val shellFailed = msg(
            MessageRole.ASSISTANT,
            seq = 4,
            toolCallInfo = ToolCallInfo("execute_shell", """{"command":"ls /nope"}""", "[退出码 3]\nfailed", false),
        )
        val pythonFailed = msg(
            MessageRole.ASSISTANT,
            seq = 5,
            toolCallInfo = ToolCallInfo(
                "execute_python_script",
                """{"code":"print(1)"}""",
                "Traceback...\nProcess exited with exit code 1",
                false,
            ),
        )
        val noCode = msg(
            MessageRole.ASSISTANT,
            seq = 6,
            toolCallInfo = ToolCallInfo("terminal_exec", """{"command":"python check.py"}""", "all good", true),
        )
        val source = msg(MessageRole.ASSISTANT, "检查结束", seq = 7)

        val handoff = requireNotNull(
            MessageReviewExtractor.extract(
                listOf(user, ok, failed, shellFailed, pythonFailed, noCode, source),
                source.id.toString(),
            ),
        )

        assertEquals(5, handoff.commands.size)
        assertEquals(listOf(0, 2, 3, 1, null), handoff.commands.map { it.exitCode })
        assertEquals(
            listOf(
                ReviewVerification.PASSED,
                ReviewVerification.FAILED,
                ReviewVerification.FAILED,
                ReviewVerification.FAILED,
                ReviewVerification.UNVERIFIED,
            ),
            handoff.commands.map { it.verification },
        )
        assertEquals(1, handoff.passedCommands)
        assertEquals(3, handoff.failedCommands)
        assertEquals(1, handoff.unverifiedCommands)
        assertTrue(handoff.pending.any { it.text.contains("npm test") && it.verification == ReviewVerification.FAILED })
        assertTrue(
            handoff.pending.any {
                it.text.contains("python check.py") && it.verification == ReviewVerification.UNVERIFIED
            },
        )
        assertTrue(handoff.completed.any { it.text.contains("echo ok") })
    }

    @Test
    fun stagedWorkspaceWriteIsNotCountedAsCompletedFile() {
        val user = msg(MessageRole.USER, "改文档", seq = 1)
        val staged = msg(
            MessageRole.ASSISTANT,
            seq = 2,
            toolCallInfo = ToolCallInfo(
                "workspace_write",
                """{"path":"notes.md","content":"x"}""",
                "OK: 候选已暂存 notes.md (cand-1)，目标尚未修改",
                true,
            ),
        )
        val source = msg(MessageRole.ASSISTANT, "完成", seq = 3)

        val handoff = requireNotNull(
            MessageReviewExtractor.extract(listOf(user, staged, source), source.id.toString()),
        )

        assertTrue(handoff.files.isEmpty())
        assertTrue(handoff.completed.isEmpty())
        val item = handoff.pending.first { it.text.contains("notes.md") }
        assertEquals(ReviewVerification.UNVERIFIED, item.verification)
        assertTrue(item.text.contains("候选尚未落盘"))
    }

    @Test
    fun failedFileWriteGoesToPendingNotCompleted() {
        val user = msg(MessageRole.USER, "编辑", seq = 1)
        val failed = msg(
            MessageRole.ASSISTANT,
            seq = 2,
            toolCallInfo = ToolCallInfo(
                "workspace_edit",
                """{"path":"draft.md","old_string":"a","new_string":"b"}""",
                "Error: 找不到该片段",
                false,
            ),
        )
        val source = msg(MessageRole.ASSISTANT, "改好了", seq = 3)

        val handoff = requireNotNull(
            MessageReviewExtractor.extract(listOf(user, failed, source), source.id.toString()),
        )

        assertTrue(handoff.files.isEmpty())
        assertTrue(handoff.completed.isEmpty())
        val item = handoff.pending.first { it.text.contains("workspace_edit") }
        assertEquals(ReviewVerification.FAILED, item.verification)
        assertEquals("workspace_edit", item.source.toolName)
    }

    @Test
    fun ignoresMessagesBeforeTheLatestUserMessage() {
        val oldCommand = msg(
            MessageRole.ASSISTANT,
            seq = 1,
            toolCallInfo = ToolCallInfo("terminal_exec", """{"command":"old-test"}""", "exit=0\nold", true),
        )
        val oldReply = msg(MessageRole.ASSISTANT, "旧结论已完成", seq = 2)
        val user = msg(MessageRole.USER, "新目标", seq = 3)
        val source = msg(MessageRole.ASSISTANT, "新回复已完成", seq = 4)

        val handoff = requireNotNull(
            MessageReviewExtractor.extract(
                listOf(oldCommand, oldReply, user, source),
                source.id.toString(),
            ),
        )

        assertEquals("新目标", handoff.goal?.text)
        assertTrue(handoff.commands.isEmpty())
        assertTrue(handoff.completed.isEmpty())
        assertTrue(handoff.pending.none { it.text.contains("旧结论") })
        assertTrue(handoff.pending.any { it.text.contains("新回复") })
    }

    @Test
    fun bindsPersistedToolResultsOnlyToIncludedAssistantMessages() {
        val user = msg(MessageRole.USER, "写文件", seq = 1)
        val source = msg(MessageRole.ASSISTANT, "写好了", seq = 2)
        val persistedForSource = msg(
            MessageRole.ASSISTANT,
            seq = 3,
            toolCallInfo = ToolCallInfo(
                "write_file",
                """{"path":"appendix.md"}""",
                "OK: saved",
                true,
            ),
            parentMessageId = source.id.toString(),
        )
        val persistedForOther = msg(
            MessageRole.ASSISTANT,
            seq = 4,
            toolCallInfo = ToolCallInfo(
                "write_file",
                """{"path":"secret.md"}""",
                "OK: saved",
                true,
            ),
            parentMessageId = Uuid.random().toString(),
        )

        val handoff = requireNotNull(
            MessageReviewExtractor.extract(
                messages = listOf(user, source),
                sourceMessageId = source.id.toString(),
                persistedToolResults = listOf(persistedForSource, persistedForOther),
            ),
        )

        assertEquals(listOf("appendix.md"), handoff.files.map { it.text })
        assertTrue(handoff.completed.none { it.text.contains("secret.md") })
    }

    @Test
    fun rejectsMissingOrNonAssistantSource() {
        val user = msg(MessageRole.USER, "目标", seq = 1)
        assertNull(MessageReviewExtractor.extract(listOf(user), "missing"))
        assertNull(MessageReviewExtractor.extract(listOf(user), user.id.toString()))
    }

    @Test
    fun digestIsStableAndChangesWhenEvidenceChanges() {
        val user = msg(MessageRole.USER, "目标", seq = 1)
        val command = msg(
            MessageRole.ASSISTANT,
            seq = 2,
            toolCallInfo = ToolCallInfo("terminal_exec", """{"command":"check"}""", "exit=0\nok", true),
        )
        val source = msg(MessageRole.ASSISTANT, "完成", seq = 3)
        val first = requireNotNull(MessageReviewExtractor.extract(listOf(user, command, source), source.id.toString()))
        val again = requireNotNull(MessageReviewExtractor.extract(listOf(user, command, source), source.id.toString()))
        val changedCommand = command.copy(
            toolCallInfo = command.toolCallInfo?.copy(result = "exit=1\nfailed", isSuccess = false),
        )
        val changed = requireNotNull(
            MessageReviewExtractor.extract(listOf(user, changedCommand, source), source.id.toString()),
        )

        assertEquals(first.digest, again.digest)
        assertNotEquals(first.digest, changed.digest)
        assertEquals(first.digest, MessageReviewExtractor.digestOf(first))
    }

    private fun msg(
        role: MessageRole,
        content: String = "",
        seq: Long = 0,
        toolCallInfo: ToolCallInfo? = null,
        parentMessageId: String? = null,
        id: Uuid = Uuid.random(),
    ): UIMessage = UIMessage(
        id = id,
        role = role,
        content = content,
        seq = seq,
        createdAt = seq,
        toolCallInfo = toolCallInfo,
        parentMessageId = parentMessageId,
    )
}
