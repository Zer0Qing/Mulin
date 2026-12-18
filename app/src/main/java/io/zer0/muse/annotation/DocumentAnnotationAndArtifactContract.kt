package io.zer0.muse.annotation

import io.zer0.common.Hashing

/**
 * 统一的文档溯源模型，串联原文件版本、选区范围、引用正文、批注与产物标识。
 */
data class DocumentProvenance(
    val fileId: String,
    val fileVersionDigest: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val quotedText: String,
    val annotationId: String?,
    val artifactId: String?,
    val pageNumber: Int? = null,
) {
    init {
        require(fileId.isNotBlank()) { "fileId 不能为空" }
        require(fileVersionDigest.isNotBlank()) { "fileVersionDigest 不能为空" }
        require(selectionStart >= 0) { "selectionStart 不能为负数" }
        require(selectionEnd >= selectionStart) { "selectionEnd 不能小于 selectionStart" }
        require(pageNumber == null || pageNumber >= 1) { "pageNumber 必须从 1 开始" }
    }
}

/**
 * 文档本地批注记录。
 *
 * [sharedWithAssistant] 默认为 false，只有用户显式勾选授权后助手才可读取，避免跨会话静默泄露批注。
 */
data class DocumentAnnotationRecord(
    val provenance: DocumentProvenance,
    val noteText: String,
    val prefixContext: String = "",
    val suffixContext: String = "",
    val sharedWithAssistant: Boolean = false,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
    /** 选区所在段落的摘要；文档改版后先按段落核对，对不上再用前后文上下文消歧。 */
    val paragraphDigest: String = "",
)

/** 经过显式授权过滤后提供给助手读取的批注视图。 */
data class SharedAnnotationView(
    val record: DocumentAnnotationRecord,
    val matchesCurrentVersion: Boolean,
)

/** 助手读取指定文档批注时的过滤结果。 */
data class AssistantAnnotationSelection(
    val fileId: String,
    val readableAnnotations: List<SharedAnnotationView>,
    val unsharedCount: Int,
)

/** 文档修订后批注重定位的状态分类。 */
enum class ReanchorStatus {
    EXACT,
    REANCHORED,
    STALE_ANCHOR,
}

/** 重定位成功时的匹配置信度来源。 */
enum class ReanchorConfidence {
    IDENTICAL_OFFSET,
    CONTEXT_VERIFIED,
    UNIQUE_EXACT_QUOTE,
}

/** 批注锚点失效（无法安全重定位）的具体原因。 */
enum class StaleAnchorReason {
    EMPTY_QUOTE,
    DOCUMENT_EMPTY,
    QUOTE_NOT_FOUND,
    AMBIGUOUS_MATCH,
}

/**
 * 文档换版后的批注重定位结果。
 *
 * 无法唯一定位时显式返回 [StaleAnchor]，绝不静默跳到错误段落。
 */
sealed interface ReanchorResult {
    val status: ReanchorStatus
    val originalProvenance: DocumentProvenance
    val currentVersionDigest: String
    val sharedWithAssistant: Boolean

    data class Anchored(
        override val status: ReanchorStatus,
        override val originalProvenance: DocumentProvenance,
        override val currentVersionDigest: String,
        override val sharedWithAssistant: Boolean,
        val startOffset: Int,
        val endOffset: Int,
        val confidence: ReanchorConfidence,
        val versionChanged: Boolean,
    ) : ReanchorResult

    data class StaleAnchor(
        val reason: StaleAnchorReason,
        override val originalProvenance: DocumentProvenance,
        override val currentVersionDigest: String,
        override val sharedWithAssistant: Boolean,
        val detail: String,
    ) : ReanchorResult {
        override val status: ReanchorStatus = ReanchorStatus.STALE_ANCHOR
    }
}

/** Markdown 结构检查发现的问题类型。 */
enum class MarkdownIssueKind {
    HEADING_LEVEL_JUMP,
    UNCLOSED_CODE_FENCE,
    MALFORMED_LINK,
}

/** 单条 Markdown 结构诊断项（行号为 1-based）。 */
data class MarkdownStructuralIssue(
    val lineNumber: Int,
    val kind: MarkdownIssueKind,
    val message: String,
    val snippet: String,
) {
    init {
        require(lineNumber >= 1) { "lineNumber 必须为 1-based 正整数" }
    }
}

/**
 * Markdown 结构检查报告。
 *
 * 检查结果仅作定位提示，不阻断用户保存原文档，因此 [saveable] 始终保持为 true。
 */
data class MarkdownInspectionReport(
    val issues: List<MarkdownStructuralIssue>,
    val saveable: Boolean = true,
)

/** 文档结构化属性视图。 */
data class DocumentProperties(
    val title: String?,
    val tags: List<String>,
)

/** 文档属性补丁：null 字段表示保留原值，非 null 字段执行更新。 */
data class DocumentPropertyPatch(
    val title: String? = null,
    val tags: List<String>? = null,
)

/** 属性更新被拒绝的原因。 */
enum class PropertyUpdateRejectReason {
    READ_ONLY_DOCUMENT,
    MALFORMED_FRONTMATTER_UNCLOSED,
    MALFORMED_FRONTMATTER_SYNTAX,
    INVALID_PROPERTY_VALUE,
}

/** 结构化属性编辑结果，拒绝时完整保留原文，成功时确保正文逐字符不受改动。 */
sealed interface PropertyUpdateResult {
    data class Updated(
        val updatedDocument: String,
        val properties: DocumentProperties,
        val preservedBody: String,
    ) : PropertyUpdateResult

    data class Rejected(
        val reason: PropertyUpdateRejectReason,
        val originalDocument: String,
        val preservedBody: String?,
        val detail: String,
    ) : PropertyUpdateResult
}

/**
 * 文档溯源、修订漂移批注重定位、Markdown 结构检查与 Frontmatter 安全编辑契约。
 */
object DocumentAnnotationAndArtifactContract {

    private const val DEFAULT_CONTEXT_WINDOW = 32

    private const val PARAGRAPH_MATCH_BONUS = 1024
    private const val PARAGRAPH_DIGEST_LENGTH = 16

    /** 带批注导出件：原件保持不变，批注另存一份导出件。 */
    data class AnnotationExportPair(
        val original: String,
        val annotated: String,
        val originalDigest: String,
        val annotatedDigest: String,
    )

    /**
     * 生成带批注的导出件，与原件分开保存。
     *
     * 原件逐字符不变（摘要与原件相同）；批注只出现在导出件末尾。
     */
    fun exportAnnotatedCopy(
        documentContent: String,
        annotations: List<DocumentAnnotationRecord>,
    ): AnnotationExportPair {
        val valid = annotations.filter { it.provenance.quotedText.isNotBlank() || it.noteText.isNotBlank() }
        val annotated = if (valid.isEmpty()) {
            documentContent
        } else {
            documentContent.trimEnd() + "\n\n---\n" + valid.joinToString("\n") { record ->
                "- > ${record.provenance.quotedText.take(60)}｜${record.noteText}"
            } + "\n"
        }
        return AnnotationExportPair(
            original = documentContent,
            annotated = annotated,
            originalDigest = computeDocumentDigest(documentContent),
            annotatedDigest = computeDocumentDigest(annotated),
        )
    }

    /** 计算文档内容的稳定 SHA-256 版本摘要。 */
    fun computeDocumentDigest(content: String): String = Hashing.sha256Hex(content)

    /** 基于文档全文与选区构造带前后文语境的批注记录（默认不向助手开放）。 */
    fun createAnnotationRecord(
        fileId: String,
        documentContent: String,
        selectionStart: Int,
        selectionEnd: Int,
        noteText: String,
        annotationId: String,
        artifactId: String? = null,
        pageNumber: Int? = null,
    ): DocumentAnnotationRecord {
        require(selectionStart in 0..documentContent.length) { "selectionStart 越界: $selectionStart" }
        require(selectionEnd in selectionStart..documentContent.length) { "selectionEnd 越界: $selectionEnd" }
        val prefixStart = (selectionStart - DEFAULT_CONTEXT_WINDOW).coerceAtLeast(0)
        val suffixEnd = (selectionEnd + DEFAULT_CONTEXT_WINDOW).coerceAtMost(documentContent.length)
        val provenance = DocumentProvenance(
            fileId = fileId,
            fileVersionDigest = computeDocumentDigest(documentContent),
            selectionStart = selectionStart,
            selectionEnd = selectionEnd,
            quotedText = documentContent.substring(selectionStart, selectionEnd),
            annotationId = annotationId,
            artifactId = artifactId,
            pageNumber = pageNumber,
        )
        return DocumentAnnotationRecord(
            provenance = provenance,
            noteText = noteText,
            prefixContext = documentContent.substring(prefixStart, selectionStart),
            suffixContext = documentContent.substring(selectionEnd, suffixEnd),
            sharedWithAssistant = false,
            paragraphDigest = paragraphDigestAt(documentContent, selectionStart),
        )
    }

    /** 选区所在段落（空行分隔）的摘要。 */
    internal fun paragraphDigestAt(content: String, offset: Int): String =
        computeDocumentDigest(paragraphAt(content, offset)).take(PARAGRAPH_DIGEST_LENGTH)

    private fun paragraphAt(content: String, offset: Int): String {
        if (content.isEmpty()) return ""
        val safe = offset.coerceIn(0, content.length)
        val previousBreak = content.lastIndexOf("\n\n", (safe - 1).coerceAtLeast(0))
        val start = if (safe == 0 || previousBreak < 0) 0 else previousBreak + 2
        val nextBreak = content.indexOf("\n\n", safe)
        val end = if (nextBreak < 0) content.length else nextBreak
        return content.substring(start.coerceAtMost(safe), end.coerceAtLeast(start.coerceAtMost(safe))).trim()
    }

    /** 显式切换单条批注是否对助手可见。 */
    fun setAssistantSharing(
        record: DocumentAnnotationRecord,
        sharedWithAssistant: Boolean,
    ): DocumentAnnotationRecord = record.copy(sharedWithAssistant = sharedWithAssistant)

    /** 校验助手是否有权读取某条批注（必须同时匹配目标文件且显式授权）。 */
    fun canAssistantReadAnnotation(
        record: DocumentAnnotationRecord,
        targetFileId: String,
    ): Boolean = record.sharedWithAssistant && record.provenance.fileId == targetFileId

    /** 按显式授权边界筛选可供助手读取的文档批注，并标注与当前文档版本是否一致。 */
    fun selectAnnotationsForAssistant(
        annotations: List<DocumentAnnotationRecord>,
        targetFileId: String,
        currentVersionDigest: String? = null,
    ): AssistantAnnotationSelection {
        val readable = mutableListOf<SharedAnnotationView>()
        var unshared = 0
        for (record in annotations) {
            if (record.provenance.fileId != targetFileId) continue
            if (!record.sharedWithAssistant) {
                unshared += 1
                continue
            }
            val matchesVersion = currentVersionDigest == null ||
                record.provenance.fileVersionDigest == currentVersionDigest
            readable.add(SharedAnnotationView(record = record, matchesCurrentVersion = matchesVersion))
        }
        return AssistantAnnotationSelection(
            fileId = targetFileId,
            readableAnnotations = readable,
            unsharedCount = unshared,
        )
    }

    /**
     * 在文档增删或改写段落后，通过精确引用文本与前后文语境重新定位批注锚点。
     *
     * 若引用已被删除、改写或出现多处无法消歧的重复片段，标记为 [ReanchorResult.StaleAnchor]，
     * 绝不静默跳到近似或错误位置。
     */
    fun reanchorAnnotation(
        annotation: DocumentAnnotationRecord,
        currentContent: String,
        currentVersionDigest: String = computeDocumentDigest(currentContent),
    ): ReanchorResult {
        val provenance = annotation.provenance
        val quote = provenance.quotedText
        if (quote.isEmpty()) {
            return staleAnchor(StaleAnchorReason.EMPTY_QUOTE, annotation, currentVersionDigest, "原批注引用片段为空，无法定位")
        }
        if (currentContent.isEmpty()) {
            return staleAnchor(StaleAnchorReason.DOCUMENT_EMPTY, annotation, currentVersionDigest, "当前文档正文为空，原批注位置已失效")
        }
        val occurrences = buildList {
            var searchFrom = 0
            while (searchFrom <= currentContent.length - quote.length) {
                val found = currentContent.indexOf(quote, startIndex = searchFrom)
                if (found < 0) break
                add(found)
                searchFrom = found + 1
            }
        }
        return when (occurrences.size) {
            0 -> staleAnchor(
                StaleAnchorReason.QUOTE_NOT_FOUND,
                annotation,
                currentVersionDigest,
                "文档改版后未找到原始引用片段，已标记为失效锚点",
            )
            1 -> buildAnchoredSingle(annotation, currentContent, currentVersionDigest, occurrences[0])
            else -> resolveMultipleOccurrences(annotation, currentContent, currentVersionDigest, occurrences)
        }
    }

    /**
     * 对 Markdown 文档执行非阻塞结构检查，返回带精确 1-based 行号的诊断列表。
     *
     * 检测内容：跳级标题、未闭合代码块围栏、格式错误的链接；始终保持文档可保存。
     */
    fun inspectMarkdownDocument(markdown: String): MarkdownInspectionReport =
        MarkdownStructureInspector.inspect(markdown)

    /**
     * 安全更新 Markdown 文档的结构化 Frontmatter 属性（title / tags）。
     *
     * 只读文档或损坏的 Frontmatter 会被明确拒绝且不改写正文；合法更新保证正文逐字符保持不变。
     */
    fun updateDocumentProperties(
        rawDocument: String,
        patch: DocumentPropertyPatch,
        isReadOnly: Boolean = false,
    ): PropertyUpdateResult = FrontmatterPropertyEditor.update(rawDocument, patch, isReadOnly)

    private fun staleAnchor(
        reason: StaleAnchorReason,
        annotation: DocumentAnnotationRecord,
        currentVersionDigest: String,
        detail: String,
    ): ReanchorResult.StaleAnchor = ReanchorResult.StaleAnchor(
        reason = reason,
        originalProvenance = annotation.provenance,
        currentVersionDigest = currentVersionDigest,
        sharedWithAssistant = annotation.sharedWithAssistant,
        detail = detail,
    )

    private fun buildAnchoredSingle(
        annotation: DocumentAnnotationRecord,
        currentContent: String,
        currentVersionDigest: String,
        index: Int,
    ): ReanchorResult.Anchored {
        val provenance = annotation.provenance
        val endOffset = index + provenance.quotedText.length
        val versionChanged = currentVersionDigest != provenance.fileVersionDigest
        val sameOffset = index == provenance.selectionStart && endOffset == provenance.selectionEnd
        val contextScore = scoreOccurrenceContext(currentContent, index, endOffset, annotation)
        val status = if (sameOffset) ReanchorStatus.EXACT else ReanchorStatus.REANCHORED
        val confidence = when {
            sameOffset -> ReanchorConfidence.IDENTICAL_OFFSET
            contextScore > 0 -> ReanchorConfidence.CONTEXT_VERIFIED
            else -> ReanchorConfidence.UNIQUE_EXACT_QUOTE
        }
        return ReanchorResult.Anchored(
            status = status,
            originalProvenance = provenance,
            currentVersionDigest = currentVersionDigest,
            sharedWithAssistant = annotation.sharedWithAssistant,
            startOffset = index,
            endOffset = endOffset,
            confidence = confidence,
            versionChanged = versionChanged,
        )
    }

    private fun resolveMultipleOccurrences(
        annotation: DocumentAnnotationRecord,
        currentContent: String,
        currentVersionDigest: String,
        occurrences: List<Int>,
    ): ReanchorResult {
        val provenance = annotation.provenance
        val versionChanged = currentVersionDigest != provenance.fileVersionDigest
        if (!versionChanged && provenance.selectionStart in occurrences) {
            return ReanchorResult.Anchored(
                status = ReanchorStatus.EXACT,
                originalProvenance = provenance,
                currentVersionDigest = currentVersionDigest,
                sharedWithAssistant = annotation.sharedWithAssistant,
                startOffset = provenance.selectionStart,
                endOffset = provenance.selectionEnd,
                confidence = ReanchorConfidence.IDENTICAL_OFFSET,
                versionChanged = false,
            )
        }
        var bestScore = 0
        var bestIndex = -1
        var tiedCount = 0
        for (candidate in occurrences) {
            val score = scoreOccurrenceContext(
                currentContent,
                candidate,
                candidate + provenance.quotedText.length,
                annotation,
            )
            if (score > bestScore) {
                bestScore = score
                bestIndex = candidate
                tiedCount = 1
            } else if (score == bestScore && score > 0) {
                tiedCount += 1
            }
        }
        if (bestScore <= 0 || tiedCount != 1 || bestIndex < 0) {
            return staleAnchor(
                StaleAnchorReason.AMBIGUOUS_MATCH,
                annotation,
                currentVersionDigest,
                "文档中存在多处相同引用且前后文不足以唯一定位，已标记为失效锚点",
            )
        }
        val endOffset = bestIndex + provenance.quotedText.length
        val sameOffset = bestIndex == provenance.selectionStart && endOffset == provenance.selectionEnd
        return ReanchorResult.Anchored(
            status = if (sameOffset) ReanchorStatus.EXACT else ReanchorStatus.REANCHORED,
            originalProvenance = provenance,
            currentVersionDigest = currentVersionDigest,
            sharedWithAssistant = annotation.sharedWithAssistant,
            startOffset = bestIndex,
            endOffset = endOffset,
            confidence = ReanchorConfidence.CONTEXT_VERIFIED,
            versionChanged = versionChanged,
        )
    }

    private fun scoreOccurrenceContext(
        content: String,
        startOffset: Int,
        endOffset: Int,
        annotation: DocumentAnnotationRecord,
    ): Int {
        var score = 0
        if (annotation.paragraphDigest.isNotEmpty() &&
            paragraphDigestAt(content, startOffset) == annotation.paragraphDigest
        ) {
            score += PARAGRAPH_MATCH_BONUS
        }
        var pIdx = annotation.prefixContext.length - 1
        var leftIdx = startOffset - 1
        while (pIdx >= 0 && leftIdx >= 0 && annotation.prefixContext[pIdx] == content[leftIdx]) {
            score += 1
            pIdx -= 1
            leftIdx -= 1
        }
        var sIdx = 0
        var rightIdx = endOffset
        while (sIdx < annotation.suffixContext.length && rightIdx < content.length &&
            annotation.suffixContext[sIdx] == content[rightIdx]
        ) {
            score += 1
            sIdx += 1
            rightIdx += 1
        }
        return score
    }
}

private object MarkdownStructureInspector {

    private val ATX_HEADING_REGEX = Regex("^ {0,3}(#{1,6})(?:[ \\t]+.*|$)")

    fun inspect(markdown: String): MarkdownInspectionReport {
        val lines = markdown.split("\n").map { it.removeSuffix("\r") }
        var startIndex = 0
        if (lines.isNotEmpty() && lines[0].trimEnd() == "---") {
            for (i in 1 until lines.size) {
                val trimmed = lines[i].trimEnd()
                if (trimmed == "---" || trimmed == "...") {
                    startIndex = i + 1
                    break
                }
            }
        }
        val issues = mutableListOf<MarkdownStructuralIssue>()
        var openFenceChar: Char? = null
        var openFenceLength = 0
        var openFenceLine = 0
        var lastHeadingLevel = 0

        for (index in startIndex until lines.size) {
            val lineNumber = index + 1
            val line = lines[index]
            if (openFenceChar != null) {
                if (isClosingFence(line, openFenceChar, openFenceLength)) {
                    openFenceChar = null
                    openFenceLength = 0
                    openFenceLine = 0
                }
                continue
            }
            val openingFence = parseOpeningFence(line)
            if (openingFence != null) {
                openFenceChar = openingFence.first
                openFenceLength = openingFence.second
                openFenceLine = lineNumber
                continue
            }
            val headingMatch = ATX_HEADING_REGEX.matchEntire(line)
            if (headingMatch != null) {
                val headingLevel = headingMatch.groupValues[1].length
                if (lastHeadingLevel > 0 && headingLevel > lastHeadingLevel + 1) {
                    issues.add(
                        MarkdownStructuralIssue(
                            lineNumber = lineNumber,
                            kind = MarkdownIssueKind.HEADING_LEVEL_JUMP,
                            message = "标题层级从 H$lastHeadingLevel 直接跳到 H$headingLevel",
                            snippet = line.trim(),
                        ),
                    )
                }
                lastHeadingLevel = headingLevel
            }
            collectMalformedLinksOnLine(line, lineNumber, issues)
        }
        if (openFenceChar != null) {
            issues.add(
                MarkdownStructuralIssue(
                    lineNumber = openFenceLine,
                    kind = MarkdownIssueKind.UNCLOSED_CODE_FENCE,
                    message = "第 $openFenceLine 行开启的代码块围栏未闭合",
                    snippet = lines[openFenceLine - 1].trim(),
                ),
            )
        }
        return MarkdownInspectionReport(issues = issues, saveable = true)
    }

    private fun parseOpeningFence(line: String): Pair<Char, Int>? {
        val leadingSpaces = line.takeWhile { it == ' ' }.length
        val rest = if (leadingSpaces <= 3) line.substring(leadingSpaces) else ""
        val firstChar = rest.firstOrNull()
        val fenceLen = if (firstChar == '`' || firstChar == '~') rest.takeWhile { it == firstChar }.length else 0
        val valid = firstChar != null && fenceLen >= 3 && (firstChar != '`' || !rest.substring(fenceLen).contains('`'))
        return if (valid) firstChar to fenceLen else null
    }

    private fun isClosingFence(line: String, fenceChar: Char, minLength: Int): Boolean {
        val leadingSpaces = line.takeWhile { it == ' ' }.length
        if (leadingSpaces > 3) return false
        val rest = line.substring(leadingSpaces)
        val count = rest.takeWhile { it == fenceChar }.length
        return count >= minLength && rest.substring(count).all { it == ' ' || it == '\t' }
    }

    private fun collectMalformedLinksOnLine(
        rawLine: String,
        lineNumber: Int,
        issues: MutableList<MarkdownStructuralIssue>,
    ) {
        val sanitized = maskInlineCodeSpans(rawLine)
        var cursor = 0
        while (cursor < sanitized.length) {
            val closeBracketParen = sanitized.indexOf("](", startIndex = cursor)
            if (closeBracketParen < 0) break
            val openBracket = sanitized.lastIndexOf('[', startIndex = closeBracketParen - 1)
            val prevClosing = sanitized.lastIndexOf(']', startIndex = closeBracketParen - 1)
            if (openBracket < 0 || openBracket < prevClosing) {
                issues.add(
                    MarkdownStructuralIssue(
                        lineNumber = lineNumber,
                        kind = MarkdownIssueKind.MALFORMED_LINK,
                        message = "链接缺少匹配的左方括号 '['",
                        snippet = rawLine.trim(),
                    ),
                )
                cursor = closeBracketParen + 2
                continue
            }
            val destStart = closeBracketParen + 2
            val closeParen = findMatchingLinkParen(sanitized, destStart)
            if (closeParen < 0) {
                issues.add(
                    MarkdownStructuralIssue(
                        lineNumber = lineNumber,
                        kind = MarkdownIssueKind.MALFORMED_LINK,
                        message = "链接缺少闭合右括号 ')'",
                        snippet = rawLine.trim(),
                    ),
                )
                break
            }
            val destinationIssue = validateLinkDestination(sanitized.substring(destStart, closeParen).trim())
            if (destinationIssue != null) {
                issues.add(
                    MarkdownStructuralIssue(
                        lineNumber = lineNumber,
                        kind = MarkdownIssueKind.MALFORMED_LINK,
                        message = destinationIssue,
                        snippet = rawLine.trim(),
                    ),
                )
            }
            cursor = closeParen + 1
        }
    }

    private fun maskInlineCodeSpans(line: String): String {
        val chars = line.toCharArray()
        var index = 0
        while (index < chars.size) {
            if (chars[index] != '`') {
                index += 1
                continue
            }
            var tickCount = 0
            while (index + tickCount < chars.size && chars[index + tickCount] == '`') {
                tickCount += 1
            }
            var scan = index + tickCount
            var closeIndex = -1
            while (scan < chars.size) {
                if (chars[scan] != '`') {
                    scan += 1
                    continue
                }
                var run = 0
                while (scan + run < chars.size && chars[scan + run] == '`') {
                    run += 1
                }
                if (run == tickCount) {
                    closeIndex = scan
                    break
                }
                scan += run
            }
            if (closeIndex < 0) {
                index += tickCount
                continue
            }
            for (pos in index until closeIndex + tickCount) {
                chars[pos] = ' '
            }
            index = closeIndex + tickCount
        }
        return String(chars)
    }

    private fun findMatchingLinkParen(line: String, startOffset: Int): Int {
        var depth = 1
        var index = startOffset
        var inAngle = false
        while (index < line.length) {
            val ch = line[index]
            if (ch == '\\' && index + 1 < line.length) {
                index += 2
                continue
            }
            if (ch == '<' && depth == 1) inAngle = true
            if (ch == '>' && inAngle) inAngle = false
            if (!inAngle) {
                if (ch == '(') depth += 1
                if (ch == ')') {
                    depth -= 1
                    if (depth == 0) return index
                }
            }
            index += 1
        }
        return -1
    }

    private fun validateLinkDestination(destination: String): String? {
        if (destination.isEmpty()) return "链接目标地址为空"
        if (destination.startsWith("<") && destination.endsWith(">")) return null
        val firstSpace = destination.indexOfFirst { it.isWhitespace() }
        if (firstSpace < 0) return null
        val trailing = destination.substring(firstSpace).trim()
        val quotedDouble = trailing.length >= 2 && trailing.startsWith("\"") && trailing.endsWith("\"")
        val quotedSingle = trailing.length >= 2 && trailing.startsWith("'") && trailing.endsWith("'")
        val wrappedParen = trailing.length >= 2 && trailing.startsWith("(") && trailing.endsWith(")")
        val hasValidTitle = quotedDouble || quotedSingle || wrappedParen
        return if (hasValidTitle) null else "链接地址包含未转义空白或格式无效"
    }
}

private object FrontmatterPropertyEditor {

    private val FRONTMATTER_KEY_REGEX = Regex("^[A-Za-z0-9_.-]+$")
    private const val YAML_SPECIAL_CHARS = ":#\"'[]{}"

    private sealed interface FrontmatterSplit {
        data object Unclosed : FrontmatterSplit
        data class Parsed(
            val hasFrontmatter: Boolean,
            val frontmatterLines: List<String>,
            val preservedBody: String,
            val lineSeparator: String,
        ) : FrontmatterSplit
    }

    private sealed interface FrontmatterEntry {
        data class Raw(val line: String) : FrontmatterEntry
        data class Scalar(val key: String, val rawValue: String) : FrontmatterEntry
        data class ListBlock(val key: String, val items: List<String>) : FrontmatterEntry
    }

    fun update(
        rawDocument: String,
        patch: DocumentPropertyPatch,
        isReadOnly: Boolean,
    ): PropertyUpdateResult {
        if (isReadOnly) {
            return PropertyUpdateResult.Rejected(
                reason = PropertyUpdateRejectReason.READ_ONLY_DOCUMENT,
                originalDocument = rawDocument,
                preservedBody = (splitFrontmatterAndBody(rawDocument) as? FrontmatterSplit.Parsed)?.preservedBody,
                detail = "只读文档不允许修改属性",
            )
        }
        val title = patch.title
        val patchError = when {
            title != null && (title.isBlank() || title.contains('\n') || title.contains('\r')) ->
                "文档标题不能为空或包含换行符"
            patch.tags?.any { it.isBlank() || it.contains('\n') || it.contains('\r') } == true ->
                "文档标签不能为空或包含换行符"
            else -> null
        }
        if (patchError != null) {
            return PropertyUpdateResult.Rejected(
                reason = PropertyUpdateRejectReason.INVALID_PROPERTY_VALUE,
                originalDocument = rawDocument,
                preservedBody = (splitFrontmatterAndBody(rawDocument) as? FrontmatterSplit.Parsed)?.preservedBody,
                detail = patchError,
            )
        }
        return when (val split = splitFrontmatterAndBody(rawDocument)) {
            is FrontmatterSplit.Unclosed -> PropertyUpdateResult.Rejected(
                reason = PropertyUpdateRejectReason.MALFORMED_FRONTMATTER_UNCLOSED,
                originalDocument = rawDocument,
                preservedBody = null,
                detail = "Frontmatter 缺少结束分隔线 '---'，已取消写入以保护正文",
            )
            is FrontmatterSplit.Parsed -> applyPatch(rawDocument, split, patch)
        }
    }

    private fun splitFrontmatterAndBody(rawDocument: String): FrontmatterSplit {
        val lineSep = if (rawDocument.contains("\r\n")) "\r\n" else "\n"
        val firstLf = rawDocument.indexOf('\n')
        val firstLine = (if (firstLf < 0) rawDocument else rawDocument.substring(0, firstLf)).removeSuffix("\r")
        if (firstLine.trimEnd() != "---") {
            return FrontmatterSplit.Parsed(
                hasFrontmatter = false,
                frontmatterLines = emptyList(),
                preservedBody = rawDocument,
                lineSeparator = lineSep,
            )
        }
        if (firstLf < 0) return FrontmatterSplit.Unclosed
        val fmLines = mutableListOf<String>()
        var cursor = firstLf + 1
        while (cursor <= rawDocument.length) {
            val nextLf = rawDocument.indexOf('\n', startIndex = cursor)
            val lineEnd = if (nextLf < 0) rawDocument.length else nextLf
            val line = rawDocument.substring(cursor, lineEnd).removeSuffix("\r")
            val trimmed = line.trimEnd()
            if (trimmed == "---" || trimmed == "...") {
                val bodyStart = if (nextLf < 0) rawDocument.length else nextLf + 1
                return FrontmatterSplit.Parsed(
                    hasFrontmatter = true,
                    frontmatterLines = fmLines,
                    preservedBody = rawDocument.substring(bodyStart),
                    lineSeparator = lineSep,
                )
            }
            fmLines.add(line)
            if (nextLf < 0) break
            cursor = nextLf + 1
        }
        return FrontmatterSplit.Unclosed
    }

    private fun applyPatch(
        rawDocument: String,
        split: FrontmatterSplit.Parsed,
        patch: DocumentPropertyPatch,
    ): PropertyUpdateResult {
        val entries = parseEntries(split.frontmatterLines)
            ?: return PropertyUpdateResult.Rejected(
                reason = PropertyUpdateRejectReason.MALFORMED_FRONTMATTER_SYNTAX,
                originalDocument = rawDocument,
                preservedBody = split.preservedBody,
                detail = "Frontmatter 存在无法解析的损坏字段，已拒绝覆盖以保护正文",
            )
        if (patch.title != null) {
            upsert(entries, "title", FrontmatterEntry.Scalar("title", formatYamlScalar(patch.title.trim())))
        }
        if (patch.tags != null) {
            val cleaned = patch.tags.map { it.trim() }
            val replacement = if (cleaned.isEmpty()) {
                FrontmatterEntry.Scalar("tags", "[]")
            } else {
                FrontmatterEntry.ListBlock("tags", cleaned)
            }
            upsert(entries, "tags", replacement)
        }
        val rendered = renderEntries(entries)
        val sep = split.lineSeparator
        val header = if (rendered.isEmpty()) "---$sep---" else "---$sep${rendered.joinToString(sep)}$sep---"
        val updatedDoc = if (split.preservedBody.isEmpty() && !split.hasFrontmatter) {
            header
        } else {
            "$header$sep${split.preservedBody}"
        }
        return PropertyUpdateResult.Updated(
            updatedDocument = updatedDoc,
            properties = extractProperties(entries),
            preservedBody = split.preservedBody,
        )
    }

    private fun parseEntries(lines: List<String>): MutableList<FrontmatterEntry>? {
        val entries = mutableListOf<FrontmatterEntry>()
        var valid = true
        var index = 0
        while (index < lines.size && valid) {
            val line = lines[index]
            if (line.isBlank() || line.trimStart().startsWith("#")) {
                entries.add(FrontmatterEntry.Raw(line))
                index += 1
                continue
            }
            val colonIndex = if (line.startsWith("\t") || line.trimStart().startsWith("-")) -1 else line.indexOf(':')
            val key = if (colonIndex > 0) line.substring(0, colonIndex).trim() else ""
            val rawValue = if (colonIndex > 0) line.substring(colonIndex + 1).trim() else ""
            val unclosedList = rawValue.startsWith("[") && !rawValue.endsWith("]")
            val unclosedDouble = rawValue.startsWith("\"") && (rawValue.length < 2 || !rawValue.endsWith("\""))
            val unclosedSingle = rawValue.startsWith("'") && (rawValue.length < 2 || !rawValue.endsWith("'"))
            val invalidSyntax = unclosedList || unclosedDouble || unclosedSingle
            if (colonIndex <= 0 || !FRONTMATTER_KEY_REGEX.matches(key) || invalidSyntax) {
                valid = false
                continue
            }
            if (rawValue.isEmpty()) {
                val items = mutableListOf<String>()
                var cursor = index + 1
                while (cursor < lines.size) {
                    val trimmed = lines[cursor].trimStart()
                    if (!trimmed.startsWith("- ") && trimmed != "-") break
                    items.add(unquoteYamlScalar(trimmed.removePrefix("-").trim()))
                    cursor += 1
                }
                if (items.isNotEmpty()) {
                    entries.add(FrontmatterEntry.ListBlock(key, items))
                    index = cursor
                    continue
                }
            }
            entries.add(FrontmatterEntry.Scalar(key, rawValue))
            index += 1
        }
        return if (valid) entries else null
    }

    private fun upsert(entries: MutableList<FrontmatterEntry>, key: String, replacement: FrontmatterEntry) {
        val existingIdx = entries.indexOfFirst { entry ->
            when (entry) {
                is FrontmatterEntry.Scalar -> entry.key == key
                is FrontmatterEntry.ListBlock -> entry.key == key
                is FrontmatterEntry.Raw -> false
            }
        }
        if (existingIdx >= 0) entries[existingIdx] = replacement else entries.add(replacement)
    }

    private fun renderEntries(entries: List<FrontmatterEntry>): List<String> = buildList {
        for (entry in entries) {
            when (entry) {
                is FrontmatterEntry.Raw -> add(entry.line)
                is FrontmatterEntry.Scalar -> {
                    add(if (entry.rawValue.isEmpty()) "${entry.key}:" else "${entry.key}: ${entry.rawValue}")
                }
                is FrontmatterEntry.ListBlock -> {
                    add("${entry.key}:")
                    for (item in entry.items) add("  - ${formatYamlScalar(item)}")
                }
            }
        }
    }

    private fun extractProperties(entries: List<FrontmatterEntry>): DocumentProperties {
        var title: String? = null
        var tags: List<String> = emptyList()
        for (entry in entries) {
            when (entry) {
                is FrontmatterEntry.Scalar -> {
                    if (entry.key == "title") title = unquoteYamlScalar(entry.rawValue)
                    if (entry.key == "tags") tags = parseInlineTags(entry.rawValue)
                }
                is FrontmatterEntry.ListBlock -> {
                    if (entry.key == "tags") tags = entry.items
                }
                is FrontmatterEntry.Raw -> Unit
            }
        }
        return DocumentProperties(title = title, tags = tags)
    }

    private fun parseInlineTags(rawValue: String): List<String> {
        val trimmed = rawValue.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            return if (trimmed.isEmpty()) emptyList() else listOf(unquoteYamlScalar(trimmed))
        }
        val inner = trimmed.substring(1, trimmed.length - 1).trim()
        return buildList {
            if (inner.isNotEmpty()) {
                for (part in inner.split(",")) {
                    val item = unquoteYamlScalar(part.trim())
                    if (item.isNotEmpty()) add(item)
                }
            }
        }
    }

    private fun formatYamlScalar(value: String): String {
        val hasSpecial = value.any { it in YAML_SPECIAL_CHARS }
        val needsQuotes = hasSpecial || value.startsWith("-") || value.startsWith(" ") || value.endsWith(" ")
        return if (needsQuotes) {
            "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        } else {
            value
        }
    }

    private fun unquoteYamlScalar(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"") ->
                trimmed.substring(1, trimmed.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
            trimmed.length >= 2 && trimmed.startsWith("'") && trimmed.endsWith("'") ->
                trimmed.substring(1, trimmed.length - 1)
            else -> trimmed
        }
    }
}
