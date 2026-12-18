package io.zer0.muse.annotation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentAnnotationAndArtifactContractTest {

    @Test
    fun createAnnotationRecordLinksUnifiedProvenanceAndDefaultsToPrivateFromAssistant() {
        val doc = "第一段背景介绍。\n核心结论：批注必须绑定文件版本摘要。\n结尾备注。"
        val quote = "批注必须绑定文件版本摘要"
        val start = doc.indexOf(quote)
        val end = start + quote.length

        val record = DocumentAnnotationAndArtifactContract.createAnnotationRecord(
            fileId = "file_doc_1",
            documentContent = doc,
            selectionStart = start,
            selectionEnd = end,
            noteText = "核对版本号规则",
            annotationId = "ann_100",
            artifactId = "art_200",
            pageNumber = 2,
        )

        assertEquals("file_doc_1", record.provenance.fileId)
        assertEquals(DocumentAnnotationAndArtifactContract.computeDocumentDigest(doc), record.provenance.fileVersionDigest)
        assertEquals(start, record.provenance.selectionStart)
        assertEquals(end, record.provenance.selectionEnd)
        assertEquals(quote, record.provenance.quotedText)
        assertEquals("ann_100", record.provenance.annotationId)
        assertEquals("art_200", record.provenance.artifactId)
        assertEquals(2, record.provenance.pageNumber)
        assertFalse(record.sharedWithAssistant)
        assertFalse(DocumentAnnotationAndArtifactContract.canAssistantReadAnnotation(record, "file_doc_1"))

        val optedIn = DocumentAnnotationAndArtifactContract.setAssistantSharing(record, true)
        assertTrue(optedIn.sharedWithAssistant)
        assertTrue(DocumentAnnotationAndArtifactContract.canAssistantReadAnnotation(optedIn, "file_doc_1"))
        assertFalse(DocumentAnnotationAndArtifactContract.canAssistantReadAnnotation(optedIn, "file_other"))
    }

    @Test
    fun selectAnnotationsForAssistantEnforcesOptInFileBoundaryAndVersionCheck() {
        val v1 = "版本一正文内容。"
        val v2 = "版本二正文内容。"
        val v2Digest = DocumentAnnotationAndArtifactContract.computeDocumentDigest(v2)
        val privateAnn = DocumentAnnotationAndArtifactContract.createAnnotationRecord(
            fileId = "file_a",
            documentContent = v1,
            selectionStart = 0,
            selectionEnd = 3,
            noteText = "仅自己可见",
            annotationId = "ann_private",
        )
        val sharedOldAnn = DocumentAnnotationAndArtifactContract.setAssistantSharing(
            DocumentAnnotationAndArtifactContract.createAnnotationRecord(
                fileId = "file_a",
                documentContent = v1,
                selectionStart = 3,
                selectionEnd = 5,
                noteText = "已授权旧版本批注",
                annotationId = "ann_shared_v1",
            ),
            sharedWithAssistant = true,
        )
        val otherFileAnn = DocumentAnnotationAndArtifactContract.setAssistantSharing(
            DocumentAnnotationAndArtifactContract.createAnnotationRecord(
                fileId = "file_b",
                documentContent = v2,
                selectionStart = 0,
                selectionEnd = 3,
                noteText = "其他文件批注",
                annotationId = "ann_other_file",
            ),
            sharedWithAssistant = true,
        )

        val selection = DocumentAnnotationAndArtifactContract.selectAnnotationsForAssistant(
            annotations = listOf(privateAnn, sharedOldAnn, otherFileAnn),
            targetFileId = "file_a",
            currentVersionDigest = v2Digest,
        )

        assertEquals("file_a", selection.fileId)
        assertEquals(1, selection.unsharedCount)
        assertEquals(1, selection.readableAnnotations.size)
        assertEquals("ann_shared_v1", selection.readableAnnotations[0].record.provenance.annotationId)
        assertFalse(selection.readableAnnotations[0].matchesCurrentVersion)
    }

    @Test
    fun reanchorAnnotationTracksQuoteAcrossInsertedParagraphs() {
        val original = "引言段落。\n重要条款：所有变更必须保留原件。\n附录说明。"
        val quote = "所有变更必须保留原件"
        val start = original.indexOf(quote)
        val record = DocumentAnnotationAndArtifactContract.createAnnotationRecord(
            fileId = "file_spec",
            documentContent = original,
            selectionStart = start,
            selectionEnd = start + quote.length,
            noteText = "关键约束",
            annotationId = "ann_shift",
        )

        val revised = "引言段落。\n新增的前置说明段落，长度较长用于制造显著偏移。\n重要条款：所有变更必须保留原件。\n附录说明。"
        val result = DocumentAnnotationAndArtifactContract.reanchorAnnotation(record, revised)

        check(result is ReanchorResult.Anchored) { "Expected Anchored, got $result" }
        assertEquals(ReanchorStatus.REANCHORED, result.status)
        assertEquals(ReanchorConfidence.CONTEXT_VERIFIED, result.confidence)
        assertTrue(result.versionChanged)
        assertEquals(quote, revised.substring(result.startOffset, result.endOffset))
        assertTrue(result.startOffset > start)
    }

    @Test
    fun reanchorAnnotationDisambiguatesDuplicateQuotesUsingSurroundingContext() {
        val original = "章节甲：状态机必须显式收敛。\n章节乙：状态机必须显式收敛。\n"
        val secondStart = original.lastIndexOf("状态机必须显式收敛")
        val record = DocumentAnnotationAndArtifactContract.createAnnotationRecord(
            fileId = "file_dup",
            documentContent = original,
            selectionStart = secondStart,
            selectionEnd = secondStart + "状态机必须显式收敛".length,
            noteText = "指向章节乙",
            annotationId = "ann_second",
        )

        val revised = "前言补充。\n章节甲：状态机必须显式收敛。\n中间新段落。\n章节乙：状态机必须显式收敛。\n结尾。"
        val result = DocumentAnnotationAndArtifactContract.reanchorAnnotation(record, revised)

        check(result is ReanchorResult.Anchored) { "Expected Anchored, got $result" }
        assertEquals(ReanchorStatus.REANCHORED, result.status)
        assertEquals(ReanchorConfidence.CONTEXT_VERIFIED, result.confidence)
        val expectedSecond = revised.lastIndexOf("状态机必须显式收敛")
        assertEquals(expectedSecond, result.startOffset)
    }

    @Test
    fun reanchorAnnotationReturnsStaleAnchorInsteadOfSilentWrongJump() {
        val original = "第一段：验收标准必须可执行。\n"
        val quote = "验收标准必须可执行"
        val start = original.indexOf(quote)
        val record = DocumentAnnotationAndArtifactContract.createAnnotationRecord(
            fileId = "file_stale",
            documentContent = original,
            selectionStart = start,
            selectionEnd = start + quote.length,
            noteText = "核查该条款",
            annotationId = "ann_stale",
        )

        val deletedResult = DocumentAnnotationAndArtifactContract.reanchorAnnotation(
            record,
            "第一段：原条款已被完全替换为新措辞。\n",
        )
        check(deletedResult is ReanchorResult.StaleAnchor) { "Expected StaleAnchor, got $deletedResult" }
        assertEquals(ReanchorStatus.STALE_ANCHOR, deletedResult.status)
        assertEquals(StaleAnchorReason.QUOTE_NOT_FOUND, deletedResult.reason)

        val noContextRecord = record.copy(prefixContext = "", suffixContext = "")
        val ambiguousDoc = "A：验收标准必须可执行。\nB：验收标准必须可执行。\n"
        val ambiguousResult = DocumentAnnotationAndArtifactContract.reanchorAnnotation(noContextRecord, ambiguousDoc)
        check(ambiguousResult is ReanchorResult.StaleAnchor) { "Expected StaleAnchor, got $ambiguousResult" }
        assertEquals(StaleAnchorReason.AMBIGUOUS_MATCH, ambiguousResult.reason)
    }

    @Test
    fun inspectMarkdownDocumentReportsExactLineNumbersAndKeepsDocumentSaveable() {
        val markdown = listOf(
            "---",
            "title: 测试文档",
            "---",
            "# 一级标题",
            "正常段落含合法链接 [官网](https://example.com \"说明\") 和行内代码 `[忽略](`。",
            "### 跳级到三级标题",
            "这里有一个空目标链接 [空链接]()。",
            "这里有未闭合链接 [断链](https://example.com/path",
            "这里有带未转义空格的链接 [文档](my doc.md)。",
            "```kotlin",
            "# 代码块里的注释不是标题",
            "val s = \"[代码块里的假链接](\"",
        ).joinToString("\n")

        val report = DocumentAnnotationAndArtifactContract.inspectMarkdownDocument(markdown)

        assertTrue(report.saveable)
        val byLineAndKind = report.issues.map { it.lineNumber to it.kind }
        assertTrue(byLineAndKind.contains(6 to MarkdownIssueKind.HEADING_LEVEL_JUMP))
        assertTrue(byLineAndKind.contains(7 to MarkdownIssueKind.MALFORMED_LINK))
        assertTrue(byLineAndKind.contains(8 to MarkdownIssueKind.MALFORMED_LINK))
        assertTrue(byLineAndKind.contains(9 to MarkdownIssueKind.MALFORMED_LINK))
        assertTrue(byLineAndKind.contains(10 to MarkdownIssueKind.UNCLOSED_CODE_FENCE))
        assertEquals(5, report.issues.size)
    }

    @Test
    fun inspectMarkdownDocumentProducesZeroIssuesForValidStructuredMarkdown() {
        val validMarkdown = listOf(
            "# 标题一",
            "## 标题二",
            "正文包含 [标准链接](https://example.com) 与 [带空格路径](<notes/my file.md>)。",
            "```python",
            "#### 代码注释不触发跳级",
            "```",
            "### 标题三",
        ).joinToString("\n")

        val report = DocumentAnnotationAndArtifactContract.inspectMarkdownDocument(validMarkdown)

        assertTrue(report.saveable)
        assertTrue(report.issues.isEmpty())
    }

    @Test
    fun updateDocumentPropertiesUpdatesTitleAndTagsWhilePreservingBodyByteForByte() {
        val body = "\n# 正文标题\n\n第一段包含   保留空格与缩进。\n```text\nraw: [unparsed\n```\n"
        val original = "---\ntitle: 旧标题\nauthor: alice\n# 保留注释\ntags: [draft, old]\n---\n$body"

        val result = DocumentAnnotationAndArtifactContract.updateDocumentProperties(
            rawDocument = original,
            patch = DocumentPropertyPatch(
                title = "新标题: 修订版",
                tags = listOf("release", "verified"),
            ),
            isReadOnly = false,
        )

        check(result is PropertyUpdateResult.Updated) { "Expected Updated, got $result" }
        assertEquals("新标题: 修订版", result.properties.title)
        assertEquals(listOf("release", "verified"), result.properties.tags)
        assertEquals(body, result.preservedBody)
        assertTrue(result.updatedDocument.endsWith("---\n$body"))
        assertTrue(result.updatedDocument.contains("author: alice"))
        assertTrue(result.updatedDocument.contains("# 保留注释"))
    }

    @Test
    fun updateDocumentPropertiesAddsFrontmatterWhenAbsentWithoutTouchingBody() {
        val body = "# 纯正文\n第二行正文。"

        val result = DocumentAnnotationAndArtifactContract.updateDocumentProperties(
            rawDocument = body,
            patch = DocumentPropertyPatch(title = "补充标题", tags = listOf("notes")),
        )

        check(result is PropertyUpdateResult.Updated) { "Expected Updated, got $result" }
        assertEquals(body, result.preservedBody)
        assertTrue(result.updatedDocument.endsWith("---\n$body"))
    }

    @Test
    fun updateDocumentPropertiesRejectsReadOnlyAndMalformedFrontmatterWithoutOverwritingBody() {
        val validDoc = "---\ntitle: 只读\n---\n# 原始内容\n"
        val readOnlyResult = DocumentAnnotationAndArtifactContract.updateDocumentProperties(
            rawDocument = validDoc,
            patch = DocumentPropertyPatch(title = "尝试篡改"),
            isReadOnly = true,
        )
        check(readOnlyResult is PropertyUpdateResult.Rejected) { "Expected Rejected, got $readOnlyResult" }
        assertEquals(PropertyUpdateRejectReason.READ_ONLY_DOCUMENT, readOnlyResult.reason)
        assertEquals(validDoc, readOnlyResult.originalDocument)

        val unclosedDoc = "---\ntitle: 缺少闭合\n# 正文不应被吞掉\n"
        val unclosedResult = DocumentAnnotationAndArtifactContract.updateDocumentProperties(
            rawDocument = unclosedDoc,
            patch = DocumentPropertyPatch(title = "修复"),
        )
        check(unclosedResult is PropertyUpdateResult.Rejected) { "Expected Rejected, got $unclosedResult" }
        assertEquals(PropertyUpdateRejectReason.MALFORMED_FRONTMATTER_UNCLOSED, unclosedResult.reason)
        assertEquals(unclosedDoc, unclosedResult.originalDocument)

        val corruptedSyntaxDoc = "---\ntitle: 正常\ntags: [未闭合列表\n---\n重要正文不能丢失"
        val corruptedResult = DocumentAnnotationAndArtifactContract.updateDocumentProperties(
            rawDocument = corruptedSyntaxDoc,
            patch = DocumentPropertyPatch(title = "新标题"),
        )
        check(corruptedResult is PropertyUpdateResult.Rejected) { "Expected Rejected, got $corruptedResult" }
        assertEquals(PropertyUpdateRejectReason.MALFORMED_FRONTMATTER_SYNTAX, corruptedResult.reason)
        assertEquals(corruptedSyntaxDoc, corruptedResult.originalDocument)
        assertEquals("重要正文不能丢失", corruptedResult.preservedBody)
    }
}
