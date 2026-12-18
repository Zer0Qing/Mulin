package io.zer0.muse.data.artifact

import io.zer0.common.Hashing
import io.zer0.muse.workspace.WorkspaceFileSnapshot
import io.zer0.muse.workspace.WorkspaceHistoryOwner
import io.zer0.muse.workspace.WorkspaceHistoryPoint
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspaceTextRevision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceDeliveryTest {
    private val path = "notes/report.pdf"
    private val delivered = "draft-A".encodeToByteArray()
    private val digest = Hashing.sha256Hex(delivered)

    private fun card(reference: WorkspaceFileArtifact, language: String? = "pdf") = ArtifactEntity(
        id = "card-1",
        sessionId = "session-1",
        messageId = "message-1",
        title = "Report",
        type = WORKSPACE_FILE_ARTIFACT_TYPE,
        content = reference.encode(),
        language = language,
        createdAt = 1_700_000_000_000L,
        updatedAt = 1_700_000_000_000L,
    )

    private fun reference(sha: String? = digest, step: String? = "tool-call-1") = WorkspaceFileArtifact(
        path = path,
        fileName = "report.pdf",
        mimeType = "application/pdf",
        sizeBytes = delivered.size.toLong(),
        contentSha256 = sha,
        generationStep = step,
    )

    @Test
    fun deliveryRecordKeepsDigestSizeOriginAndStep() {
        val file = reference()
        val record = workspaceDeliveryRecord(card(file), file)

        assertEquals("card-1", record.artifactId)
        assertEquals("session-1", record.sessionId)
        assertEquals("message-1", record.messageId)
        assertEquals("local", record.sourceHost)
        assertEquals(WorkspaceMount.MAIN_ID, record.mountId)
        assertEquals("notes/report.pdf", record.relativePath)
        assertEquals("report.pdf", record.fileName)
        assertEquals("application/pdf", record.mimeType)
        assertEquals(digest, record.digestSha256)
        assertEquals(delivered.size.toLong(), record.sizeBytes)
        assertEquals("tool-call-1", record.step)
        assertEquals(1_700_000_000_000L, record.deliveredAtEpochMs)
        assertTrue(record.hasDigest)
        assertEquals("$digest:${delivered.size}", record.versionKey)
    }

    @Test
    fun deliveryLocationSplitsMountPrefixAndRelativePath() {
        assertEquals("main" to "notes/report.pdf", workspaceDeliveryLocation("notes/report.pdf"))
        assertEquals("external" to "docs/a.pdf", workspaceDeliveryLocation("external:/docs/a.pdf"))
    }

    @Test
    fun deliveryFieldsRoundTripThroughTheStoredReference() {
        val reference = reference()
        val delivery = reference.delivery
        assertNotNull(delivery)
        assertEquals(digest, delivery?.sha256)
        assertEquals(delivered.size.toLong(), delivery?.sizeBytes)
        assertEquals("main", delivery?.mountId)
        assertEquals("notes/report.pdf", delivery?.relativePath)
        assertEquals("tool-call-1", delivery?.step)
        assertEquals("$digest:${delivered.size}", delivery?.version)

        // 编码时随引用一起写入已有 content 字段，解码后保持一致
        val decoded = requireNotNull(WorkspaceFileArtifact.decode(reference.encode()))
        assertEquals(reference, decoded)
        assertEquals(digest, decoded.delivery?.sha256)
        assertEquals("tool-call-1", decoded.generationStep)

        // 旧格式 JSON（没有 generationStep / delivery 字段）按原字段补出交付记录，步骤记为 unknown
        val legacyJson = """{"path":"notes/report.pdf","fileName":"report.pdf","mimeType":"application/pdf",""" +
            """"sizeBytes":7,"contentSha256":"$digest"}"""
        val legacy = requireNotNull(WorkspaceFileArtifact.decode(legacyJson))
        assertEquals(delivery?.copy(step = WORKSPACE_DELIVERY_UNKNOWN_STEP), legacy.delivery)
        assertEquals(WORKSPACE_DELIVERY_UNKNOWN_STEP, legacy.delivery?.step)
        assertNull(legacy.generationStep)
    }

    @Test
    fun realGenerationStepIsRecordedAndMissingStepIsUnknownNotExtension() {
        val withStep = reference(step = "tool-call-42")
        assertEquals("tool-call-42", withStep.delivery?.step)
        assertEquals("tool-call-42", workspaceDeliveryRecord(card(withStep), withStep).step)

        val withoutStep = reference(step = null)
        assertEquals(WORKSPACE_DELIVERY_UNKNOWN_STEP, withoutStep.delivery?.step)
        assertEquals(WORKSPACE_DELIVERY_UNKNOWN_STEP, workspaceDeliveryRecord(card(withoutStep), withoutStep).step)
        val blankStep = reference(step = "   ")
        assertEquals(WORKSPACE_DELIVERY_UNKNOWN_STEP, blankStep.delivery?.step)
        // 没有步骤时不能拿文件扩展名（pdf/docx/xlsx/chart）顶替
        assertEquals(
            WORKSPACE_DELIVERY_UNKNOWN_STEP,
            WorkspaceFileDelivery.of(path, "report.pdf", "application/pdf", delivered.size.toLong(), digest, null)?.step,
        )
    }

    @Test
    fun moveKeepsDeliveryOriginWhilePathFollowsTheFile() {
        val moved = requireNotNull(reference().afterMove("main", "notes/report.pdf", "archive/report.pdf", false))
        assertEquals("archive/report.pdf", moved.path)
        assertEquals("notes/report.pdf", moved.delivery?.relativePath)
        assertEquals("archive/report.pdf", workspaceDeliveryLocation(moved.path).second)
        val record = workspaceDeliveryRecord(card(moved), moved)
        assertEquals("notes/report.pdf", record.relativePath)
        assertEquals(digest, record.digestSha256)
    }

    @Test
    fun legacyCardWithoutDigestStaysUnverifiable() {
        val record = workspaceDeliveryRecord(card(reference(sha = null), language = null), reference(sha = null))

        assertNull(record.digestSha256)
        assertNull(record.versionKey)
        assertFalse(record.hasDigest)
        assertEquals("tool-call-1", record.step)
        val unknown = workspaceDeliveryRecord(card(reference(sha = null, step = null), language = null), reference(sha = null, step = null))
        assertEquals(WORKSPACE_DELIVERY_UNKNOWN_STEP, unknown.step)
    }

    @Test
    fun historyMatchingReusesOnlyTheExactDeliveredVersion() {
        val owner = WorkspaceHistoryOwner("session-1", "assistant-1")
        val written = WorkspaceFileSnapshot(
            resourceId = "resource",
            path = path,
            versionToken = "v1",
            contentSha256 = digest,
            sizeBytes = delivered.size.toLong(),
            ownerAssistantId = "assistant-1",
            sourceDevice = "local",
        )
        val revision = WorkspaceTextRevision(
            id = "revision-1",
            owner = owner,
            rootIdentity = "root",
            written = written,
            atEpochMs = 10L,
            before = "draft-0",
            beforeDigest = Hashing.sha256Hex("draft-0"),
            after = "draft-A",
        )

        assertEquals(
            WorkspaceDeliveryHistoryVersion("revision-1", WorkspaceHistoryPoint.AFTER),
            matchDeliveryHistoryVersion(listOf(revision), path, digest, delivered.size.toLong()),
        )
        val beforeDigest = Hashing.sha256Hex("draft-0")
        assertEquals(
            WorkspaceDeliveryHistoryVersion("revision-1", WorkspaceHistoryPoint.BEFORE),
            matchDeliveryHistoryVersion(listOf(revision), path, beforeDigest, "draft-0".toByteArray().size.toLong()),
        )
        // 同名等长替换后的内容不是交付版本
        assertNull(matchDeliveryHistoryVersion(listOf(revision), path, Hashing.sha256Hex("draft-B"), delivered.size.toLong()))
        assertNull(matchDeliveryHistoryVersion(listOf(revision), "notes/other.pdf", digest, delivered.size.toLong()))
        assertNull(matchDeliveryHistoryVersion(listOf(revision), path, "not-a-digest", delivered.size.toLong()))
    }
}
