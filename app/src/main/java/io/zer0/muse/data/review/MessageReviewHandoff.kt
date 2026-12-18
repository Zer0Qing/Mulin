package io.zer0.muse.data.review

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.muse.transformer.stripThinkTags
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 从保留消息和工具结果提取可追溯的交接内容。
 *
 * 规则：
 * - 范围限当前可见分支里“最近一条用户消息 → 源消息”之间的消息；
 * - 文件改动与“已完成”只认工具结果，源消息里“已完成/测试通过”等自述一律进入待验证；
 * - 命令只在存在明确数字退出码时才算验证通过（0）或验证失败（非 0）；没有退出码即未验证；
 * - 每项都带 [ReviewSourceRef]，可回看到具体消息与工具。
 */
internal object MessageReviewExtractor {
    private const val GOAL_TEXT_MAX = 300
    private const val GOAL_DETAIL_MAX = 1200
    private const val ITEM_TEXT_MAX = 240
    private const val DETAIL_MAX = 600
    private const val COMMAND_TEXT_MAX = 400
    private const val SOURCE_EXCERPT_MAX = 1200
    private const val MAX_CONSTRAINTS = 6
    private const val MAX_FILES = 10
    private const val MAX_COMPLETED = 10
    private const val MAX_PENDING = 10
    private const val MAX_COMMANDS = 10

    private val constraintPattern = Regex(
        """(?i)(不要|不得|不能|禁止|勿|只能|仅|必须|务必|保留|不改|别改|限制|只读|do not|don't|never|must|only|keep|without)""",
    )
    private val claimPattern = Regex(
        """(?i)(已完成|完成|已修复|已实现|已解决|已通过|已验证|已测试|已处理|已生成|已整理|已更新|已写入|已保存|测试通过|构建成功|验证通过|\bdone\b|\bcompleted\b|\bfixed\b|\bverified\b|\bpassed\b|all tests pass)""",
    )
    private val exitPatterns = listOf(
        Regex("""(?im)^\s*(?:\[Termux\]\s*)?exit\s*=\s*(-?\d+)"""),
        Regex("""(?i)\[退出码\s*(-?\d+)\]"""),
        Regex("""(?i)退出码(?:为|是|[:：])?\s*(-?\d+)"""),
        Regex("""(?i)\bexit\s*code\s*[:=]?\s*(-?\d+)"""),
        Regex("""(?i)\bexit\s+status\s*[:=]?\s*(-?\d+)"""),
        Regex("""(?i)"exitCode"\s*:\s*(-?\d+)"""),
        Regex("""(?i)"exit_code"\s*:\s*(-?\d+)"""),
    )

    private val fileMutationTools = setOf(
        "workspace_write",
        "workspace_edit",
        "workspace_delete",
        "workspace_mkdir",
        "workspace_move",
        "workspace_copy",
        "workspace_generate_file",
        "write_file",
    )

    private val commandTools = setOf(
        "terminal_exec",
        "termux_exec",
        "execute_shell",
        "execute_node_script",
        "execute_python_script",
        "run_command",
        "device_shell",
    )

    private val bearer = Regex("""(?i)\bBearer\s+[^\s"',;]+""")
    private fun safeText(value: String): String =
        io.zer0.muse.tools.ToolDataPrivacy.redactText(bearer.replace(value, "Bearer [redacted]"))

    fun extract(
        messages: List<UIMessage>,
        sourceMessageId: String,
        persistedToolResults: List<UIMessage> = emptyList(),
    ): MessageReviewHandoff? {
        val sourceIndex = messages.indexOfLast { it.id.toString() == sourceMessageId }
        if (sourceIndex < 0) return null
        val source = messages[sourceIndex]
        if (source.role != MessageRole.ASSISTANT) return null
        val userIndex = (sourceIndex downTo 0).firstOrNull { index ->
            val message = messages[index]
            message.role == MessageRole.USER && message.content.isNotBlank()
        }
        val start = userIndex ?: maxOf(0, sourceIndex - 12)
        val span = messages.subList(start, sourceIndex + 1)

        val goalMessage = userIndex?.let { messages[it] }
        val goal = goalMessage?.let { message ->
            val clean = safeText(message.content).trim()
            ReviewHandoffItem(
                text = clean.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }
                    .orEmpty().take(GOAL_TEXT_MAX),
                detail = clean.take(GOAL_DETAIL_MAX),
                source = refOf(message),
            )
        }

        val constraints = mutableListOf<ReviewHandoffItem>()
        val seenConstraints = mutableSetOf<String>()
        var omitted = 0
        for (message in span) {
            if (message.role != MessageRole.USER || message.content.isBlank()) continue
            for (line in safeText(message.content).lines().map { it.trim() }) {
                if (line.length !in 2..240 || !constraintPattern.containsMatchIn(line)) continue
                if (!seenConstraints.add(line)) continue
                if (constraints.size >= MAX_CONSTRAINTS) {
                    omitted++
                    continue
                }
                constraints += ReviewHandoffItem(
                    text = line.take(ITEM_TEXT_MAX),
                    detail = line.take(DETAIL_MAX),
                    source = refOf(message),
                )
            }
        }

        val toolMessages = collectToolMessages(span, persistedToolResults)
        val files = mutableListOf<ReviewHandoffItem>()
        val completed = mutableListOf<ReviewHandoffItem>()
        val pending = mutableListOf<ReviewHandoffItem>()
        val commands = mutableListOf<ReviewCommand>()

        for (message in toolMessages) {
            val info = message.toolCallInfo ?: continue
            val tool = info.toolName.trim()
            val args = parseArguments(info.arguments)
            val result = safeText(info.result.orEmpty()).trim()
            val sourceRef = refOf(message, tool)

            if (tool in fileMutationTools) {
                val targets = fileTargets(args)
                val summary = targets.ifEmpty { listOf(tool) }.joinToString(", ")
                val failed = !info.isSuccess || looksLikeError(result)
                val staged = result.contains("候选已暂存") || result.contains("目标尚未修改")
                when {
                    failed -> {
                        if (pending.size >= MAX_PENDING) {
                            omitted++
                        } else {
                            pending += ReviewHandoffItem(
                                text = "$tool: $summary".take(ITEM_TEXT_MAX),
                                detail = result.ifBlank { "工具报告失败，无输出" }.take(DETAIL_MAX),
                                verification = ReviewVerification.FAILED,
                                source = sourceRef,
                            )
                        }
                    }
                    staged -> {
                        if (pending.size >= MAX_PENDING) {
                            omitted++
                        } else {
                            pending += ReviewHandoffItem(
                                text = "$tool: $summary（候选尚未落盘）".take(ITEM_TEXT_MAX),
                                detail = result.take(DETAIL_MAX),
                                verification = ReviewVerification.UNVERIFIED,
                                source = sourceRef,
                            )
                        }
                    }
                    else -> {
                        val detail = "$tool: $result".take(DETAIL_MAX)
                        if (files.size >= MAX_FILES) {
                            omitted++
                        } else {
                            files += ReviewHandoffItem(
                                text = summary.take(ITEM_TEXT_MAX),
                                detail = detail,
                                verification = ReviewVerification.PASSED,
                                source = sourceRef,
                            )
                        }
                        val completedItem = ReviewHandoffItem(
                            text = "${toolActionLabel(tool)}：$summary".take(ITEM_TEXT_MAX),
                            detail = detail,
                            verification = ReviewVerification.PASSED,
                            source = sourceRef,
                        )
                        if (completed.size >= MAX_COMPLETED) {
                            omitted++
                        } else {
                            completed += completedItem
                        }
                    }
                }
            }

            if (tool in commandTools) {
                val command = (args["command"] ?: args["cmd"] ?: args["code"] ?: args["script"] ?: args["input"])
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: tool
                val exitCode = parseExitCode(result)
                val verification = when {
                    exitCode == 0 && info.isSuccess -> ReviewVerification.PASSED
                    exitCode != null -> ReviewVerification.FAILED
                    !info.isSuccess -> ReviewVerification.FAILED
                    else -> ReviewVerification.UNVERIFIED
                }
                val detail = result.take(DETAIL_MAX)
                val commandItem = ReviewCommand(
                    command = command.take(COMMAND_TEXT_MAX),
                    exitCode = exitCode,
                    verification = verification,
                    detail = detail,
                    source = sourceRef,
                )
                if (commands.size >= MAX_COMMANDS) {
                    omitted++
                } else {
                    commands += commandItem
                }
                val summary = commandSummary(command, exitCode, verification)
                if (verification == ReviewVerification.PASSED) {
                    if (completed.size >= MAX_COMPLETED) {
                        omitted++
                    } else {
                        completed += ReviewHandoffItem(
                            text = summary.take(ITEM_TEXT_MAX),
                            detail = detail,
                            verification = ReviewVerification.PASSED,
                            source = sourceRef,
                        )
                    }
                } else {
                    if (pending.size >= MAX_PENDING) {
                        omitted++
                    } else {
                        pending += ReviewHandoffItem(
                            text = summary.take(ITEM_TEXT_MAX),
                            detail = detail,
                            verification = verification,
                            source = sourceRef,
                        )
                    }
                }
            }
        }

        // 助手自述永远不算验证证据，单独归入待验证。
        val seenClaims = mutableSetOf<String>()
        for (message in span) {
            if (message.role != MessageRole.ASSISTANT || message.toolCallInfo != null || message.content.isBlank()) continue
            for (line in safeText(message.content).lines().map { it.trim() }) {
                if (line.length < 2 || !claimPattern.containsMatchIn(line)) continue
                val normalized = line.replace(Regex("""\s+"""), " ").trim().trimEnd('。', '.', '!', '！')
                    .take(ITEM_TEXT_MAX)
                if (normalized.length < 2 || !seenClaims.add(normalized)) continue
                if (pending.size >= MAX_PENDING) {
                    omitted++
                    continue
                }
                pending += ReviewHandoffItem(
                    text = normalized,
                    detail = ("仅助手自述，无工具结果或明确退出码佐证。原文：" + line.take(DETAIL_MAX)),
                    verification = ReviewVerification.UNVERIFIED,
                    source = refOf(message),
                )
            }
        }

        val handoff = MessageReviewHandoff(
            goal = goal,
            constraints = constraints,
            files = files,
            completed = completed,
            pending = pending,
            commands = commands,
            omittedCount = omitted,
            sourceMessageExcerpt = safeText(source.content).trim().take(SOURCE_EXCERPT_MAX),
            sourceSeq = effectiveSeq(source),
        )
        return withDigest(handoff)
    }

    fun digestOf(handoff: MessageReviewHandoff): String =
        Hashing.sha256Hex(AppJson.encodeToString(MessageReviewHandoff.serializer(), handoff.copy(digest = "")))

    fun withDigest(handoff: MessageReviewHandoff): MessageReviewHandoff = handoff.copy(digest = digestOf(handoff))

    private fun collectToolMessages(span: List<UIMessage>, persisted: List<UIMessage>): List<UIMessage> {
        val includedAssistantIds = span
            .filter { it.role == MessageRole.ASSISTANT }
            .flatMap { message -> listOfNotNull(message.id.toString(), message.storedKey?.id) }
            .toSet()
        val byId = LinkedHashMap<String, UIMessage>()
        span.forEach { message ->
            if (message.toolCallInfo != null) byId.putIfAbsent(message.id.toString(), message)
        }
        persisted.forEach { message ->
            val info = message.toolCallInfo ?: return@forEach
            if (info.toolName.isBlank()) return@forEach
            val parent = message.parentMessageId ?: return@forEach
            if (parent in includedAssistantIds) byId.putIfAbsent(message.id.toString(), message)
        }
        return byId.values.sortedWith(compareBy<UIMessage>({ effectiveSeq(it) }, { it.createdAt }))
    }

    private fun effectiveSeq(message: UIMessage): Long = if (message.commitSeq > 0) message.commitSeq else message.seq

    private fun refOf(message: UIMessage, toolName: String? = null): ReviewSourceRef = ReviewSourceRef(
        messageId = message.storedKey?.id ?: message.id.toString(),
        seq = effectiveSeq(message),
        role = message.role.name,
        toolName = toolName,
    )

    private fun parseArguments(raw: String): Map<String, String> {
        val obj = runCatching { AppJson.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyMap()
        return obj.mapNotNull { (key, value) ->
            val text = (value as? JsonPrimitive)?.content ?: return@mapNotNull null
            key to safeText(text)
        }.toMap()
    }

    private fun fileTargets(args: Map<String, String>): List<String> {
        val path = (args["path"] ?: args["file_path"] ?: args["target_path"] ?: args["filename"])
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val from = args["from"]?.trim()?.takeIf { it.isNotEmpty() }
        val to = args["to"]?.trim()?.takeIf { it.isNotEmpty() }
        val moved = if (from != null && to != null) "$from -> $to" else null
        return listOfNotNull(
            path,
            moved,
            from?.takeIf { moved == null },
            to?.takeIf { moved == null },
        )
    }

    private fun parseExitCode(result: String): Int? {
        for (pattern in exitPatterns) {
            val value = pattern.find(result)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
            // -1 在既有执行器里表示“没拿到退出码”，不是命令退出码。
            if (value >= 0) return value
        }
        return null
    }

    private fun looksLikeError(result: String): Boolean {
        val trimmed = result.trimStart()
        return trimmed.startsWith("Error", ignoreCase = true) || trimmed.startsWith("[错误]")
    }

    private fun toolActionLabel(tool: String): String = when (tool) {
        "workspace_write", "write_file" -> "写入"
        "workspace_edit" -> "编辑"
        "workspace_delete" -> "删除"
        "workspace_mkdir" -> "创建目录"
        "workspace_move" -> "移动"
        "workspace_copy" -> "复制"
        "workspace_generate_file" -> "生成文件"
        else -> tool
    }

    private fun commandSummary(command: String, exitCode: Int?, verification: ReviewVerification): String {
        val firstLine = command.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
            .take(ITEM_TEXT_MAX)
        val status = when (verification) {
            ReviewVerification.PASSED -> if (exitCode != null) "exit=$exitCode" else "验证通过"
            ReviewVerification.FAILED -> if (exitCode != null) "exit=$exitCode" else "失败（无明确退出码）"
            ReviewVerification.UNVERIFIED -> "未验证（无明确退出码）"
        }
        return "$firstLine → $status"
    }
}

/** 交接摘要转成复核请求；只包含最小交接内容，不含完整会话或系统提示。 */
internal object MessageReviewPrompt {
    const val MAX_USER_PROMPT_CHARS = 12_000

    val SYSTEM_PROMPT: String = """
        你是只读复核助手。你只能根据用户消息里提供的交接摘要做复核。
        禁止调用任何工具、执行命令、读取或修改文件、访问网络；也不要声称自己执行过这些操作。
        原助手的自述（例如“已完成”“已通过”“测试通过”）一律不算验证。
        只有带明确退出码的命令才算验证证据：退出码 0 为验证通过，非 0 为验证失败；没有明确退出码的命令为未验证。
        请指出哪些结论有证据支持、哪些存在分歧、哪些仍未验证。
        只返回一个 JSON 对象，不要 Markdown 代码块，格式：
        {"verdict":"CONFIRMED|ISSUES|UNVERIFIED","summary":"简要结论","findings":[{"kind":"AGREEMENT|DISAGREEMENT|UNVERIFIED","summary":"意见","sources":["来源消息 #1"]}]}
        findings 最多 10 条；summary 不超过 600 字；sources 只能引用交接摘要里出现过的来源标注。
        使用与交接目标相同的语言作答。
    """.trimIndent()

    fun sourceLabel(source: ReviewSourceRef): String {
        val tool = source.toolName?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        return "来源消息 #${source.seq}$tool"
    }

    fun allSourceLabels(handoff: MessageReviewHandoff): Set<String> = buildSet {
        handoff.goal?.let { add(sourceLabel(it.source)) }
        handoff.constraints.forEach { add(sourceLabel(it.source)) }
        handoff.files.forEach { add(sourceLabel(it.source)) }
        handoff.completed.forEach { add(sourceLabel(it.source)) }
        handoff.pending.forEach { add(sourceLabel(it.source)) }
        handoff.commands.forEach { add(sourceLabel(it.source)) }
    }

    fun userPrompt(handoff: MessageReviewHandoff): String = buildString {
        appendLine("请只读复核以下交接摘要（这不是完整对话，只依据这里的证据）。")
        appendLine("原消息：#${handoff.sourceSeq}")
        appendLine("原消息摘录：")
        appendLine(handoff.sourceMessageExcerpt.ifBlank { "无" })
        appendLine("目标：")
        appendClauseItem(handoff.goal)
        appendLine("明确限制：")
        appendClauseItems(handoff.constraints)
        appendLine("文件改动（工具证据）：")
        appendClauseItems(handoff.files)
        appendLine("已完成（仅限工具证据，不含助手自述）：")
        appendClauseItems(handoff.completed)
        appendLine("待验证 / 失败 / 未验证：")
        appendClauseItems(handoff.pending)
        appendLine("命令与退出码：")
        if (handoff.commands.isEmpty()) {
            appendLine("- 无")
        } else {
            handoff.commands.forEach { command ->
                val exit = command.exitCode?.let { "退出码 $it" } ?: "无明确退出码"
                val verification = when (command.verification) {
                    ReviewVerification.PASSED -> "验证通过"
                    ReviewVerification.FAILED -> "验证失败"
                    ReviewVerification.UNVERIFIED -> "未验证"
                }
                appendLine(
                    "- ${command.command.take(300)} | $exit | $verification | ${sourceLabel(command.source)}",
                )
            }
        }
        if (handoff.omittedCount > 0) appendLine("另有 ${handoff.omittedCount} 项因长度限制未列出。")
        appendLine("请指出：哪些结论有证据支持，哪些存在分歧，哪些仍未验证。")
    }.take(MAX_USER_PROMPT_CHARS)

    private fun StringBuilder.appendClauseItem(item: ReviewHandoffItem?) {
        if (item == null) {
            appendLine("- 无")
            return
        }
        val verification = item.verification?.let { value ->
            " | " + when (value) {
                ReviewVerification.PASSED -> "验证通过"
                ReviewVerification.FAILED -> "验证失败"
                ReviewVerification.UNVERIFIED -> "未验证"
            }
        }.orEmpty()
        appendLine("- ${item.text.take(300)}$verification | ${sourceLabel(item.source)}")
    }

    private fun StringBuilder.appendClauseItems(items: List<ReviewHandoffItem>) {
        if (items.isEmpty()) {
            appendLine("- 无")
            return
        }
        items.forEach { appendClauseItem(it) }
    }
}

/** 解析复核助手返回的结构化结论；解析失败时降级为未验证并保留原文摘要。 */
internal object MessageReviewParser {
    private const val MAX_FINDINGS = 12
    private const val MAX_SUMMARY_CHARS = 1200
    private const val MAX_FINDING_SUMMARY_CHARS = 500

    @kotlinx.serialization.Serializable
    internal data class RawResponse(
        val verdict: String = "",
        val summary: String = "",
        val findings: List<RawFinding> = emptyList(),
    )

    @kotlinx.serialization.Serializable
    internal data class RawFinding(
        val kind: String = "",
        val summary: String = "",
        val sources: List<String> = emptyList(),
    )

    fun parse(raw: String, handoff: MessageReviewHandoff): MessageReviewResult {
        val text = stripThinkTags(raw).trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        val decoded = if (start >= 0 && end > start) {
            runCatching {
                AppJson.decodeFromString(RawResponse.serializer(), text.substring(start, end + 1))
            }.getOrNull()
        } else {
            null
        }
        if (decoded == null) {
            return MessageReviewResult(
                verdict = MessageReviewVerdict.UNVERIFIED,
                summary = text.take(MAX_SUMMARY_CHARS).ifBlank { "复核未返回可解析内容" },
                findings = emptyList(),
            )
        }
        val knownSources = MessageReviewPrompt.allSourceLabels(handoff)
        val findings = decoded.findings.take(MAX_FINDINGS).mapNotNull { finding ->
            val summary = finding.summary.trim().take(MAX_FINDING_SUMMARY_CHARS)
            if (summary.isBlank()) return@mapNotNull null
            MessageReviewFinding(
                kind = when (finding.kind.trim().uppercase()) {
                    "AGREEMENT", "AGREE", "CONFIRMED", "PASS" -> MessageReviewFindingKind.AGREEMENT
                    "DISAGREEMENT", "DISAGREE", "ISSUE", "ISSUES", "CONFLICT", "FAIL" ->
                        MessageReviewFindingKind.DISAGREEMENT
                    else -> MessageReviewFindingKind.UNVERIFIED
                },
                summary = summary,
                sources = finding.sources
                    .map { it.trim() }
                    .filter { it in knownSources }
                    .distinct()
                    .take(4),
            )
        }
        val rawVerdict = when (decoded.verdict.trim().uppercase()) {
            "CONFIRMED", "CONFIRM", "PASS", "VERIFIED", "AGREE" -> MessageReviewVerdict.CONFIRMED
            "ISSUES", "ISSUE", "DISAGREE", "DISAGREEMENT", "DISAGREEMENTS", "FAIL", "FAILED" ->
                MessageReviewVerdict.ISSUES
            else -> MessageReviewVerdict.UNVERIFIED
        }
        return MessageReviewResult(
            verdict = when {
                rawVerdict == MessageReviewVerdict.CONFIRMED && decoded.summary.isBlank() && findings.isEmpty() ->
                    if (handoff.failedCommands > 0) MessageReviewVerdict.ISSUES else MessageReviewVerdict.UNVERIFIED
                else -> normalizeVerdict(rawVerdict, handoff)
            },
            summary = decoded.summary.trim().take(MAX_SUMMARY_CHARS).ifBlank { "复核未返回摘要" },
            findings = findings,
        )
    }

    /** 自述不是验证：没有明确退出码 0 的命令时不能判为通过，有失败命令时只能算发现问题。 */
    private fun normalizeVerdict(verdict: MessageReviewVerdict, handoff: MessageReviewHandoff): MessageReviewVerdict =
        when {
            verdict != MessageReviewVerdict.CONFIRMED -> verdict
            handoff.failedCommands > 0 -> MessageReviewVerdict.ISSUES
            handoff.passedCommands == 0 -> MessageReviewVerdict.UNVERIFIED
            else -> verdict
        }
}
