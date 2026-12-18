package io.zer0.muse.data.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H69：成品原件、编辑副本与临时缓存分开；清缓存不碰原件；切库只影响新文件。
 */
class MediaArtifactSeparationTest {

    private fun params(refs: List<String> = emptyList()) = MediaGenerationParams(
        providerId = "prov-a",
        modelId = "img-model",
        mediaKind = GeneratedMediaKind.IMAGE,
        prompt = "a cat",
        aspectRatio = "1:1",
        referenceAssetIds = refs,
    )

    private fun original(id: String, at: Long = 1_000L) = MediaArtifactDescriptor(
        artifactId = id,
        kind = MediaArtifactKind.ORIGINAL,
        mediaKind = GeneratedMediaKind.IMAGE,
        storageRoot = MediaStorageRoot.ORIGINALS,
        storagePath = "images/$id.png",
        sizeBytes = 2048L,
        generationParams = params(),
        generatedAtMs = at,
    )

    @Test
    fun `detail describes origin, parameters and storage location per kind`() {
        val edit = MediaArtifactDescriptor(
            artifactId = "edit-1",
            kind = MediaArtifactKind.EDIT_COPY,
            mediaKind = GeneratedMediaKind.IMAGE,
            storageRoot = MediaStorageRoot.EDITS,
            storagePath = "edits/edit-1.png",
            sizeBytes = 1024L,
            originArtifactId = "orig-1",
            generatedAtMs = 2_000L,
        )
        val detail = describeMediaArtifact(edit)

        assertEquals(MediaArtifactKind.EDIT_COPY, detail.kind)
        assertTrue(detail.sourceDescription.contains("orig-1"))
        assertTrue(detail.storageLocation.contains("EDITS"))
        assertTrue(detail.storageLocation.contains("edits/edit-1.png"))
        assertTrue(detail.parameterSummary.contains("无生成参数记录") || detail.parameterSummary.isNotBlank())
        assertTrue(detail.survivesCacheClear)

        val originalDetail = describeMediaArtifact(original("orig-1").copy(referenceAssetIds = listOf("ref-9")))
        assertEquals(MediaArtifactKind.ORIGINAL, originalDetail.kind)
        assertTrue(originalDetail.sourceDescription.contains("ref-9"))
        assertTrue(originalDetail.parameterSummary.contains("prov-a/img-model"))
        assertTrue(originalDetail.parameterSummary.contains("1:1"))

        val cacheDetail = describeMediaArtifact(
            MediaArtifactDescriptor(
                artifactId = "cache-1",
                kind = MediaArtifactKind.TEMP_CACHE,
                mediaKind = GeneratedMediaKind.VIDEO,
                storageRoot = MediaStorageRoot.CACHE,
                storagePath = "cache/cache-1.part",
                sizeBytes = 512L,
                originArtifactId = "orig-1",
            ),
        )
        assertFalse("临时缓存清掉后仍可重建", cacheDetail.survivesCacheClear)
        assertTrue(cacheDetail.sourceDescription.contains("orig-1"))
    }

    @Test
    fun `clearing cache never removes originals or edit copies`() {
        val artifacts = listOf(
            original("orig-1"),
            MediaArtifactDescriptor(
                artifactId = "edit-1",
                kind = MediaArtifactKind.EDIT_COPY,
                mediaKind = GeneratedMediaKind.IMAGE,
                storageRoot = MediaStorageRoot.EDITS,
                storagePath = "edits/edit-1.png",
                sizeBytes = 1000L,
                originArtifactId = "orig-1",
                generatedAtMs = 2_000L,
            ),
            MediaArtifactDescriptor(
                artifactId = "cache-free",
                kind = MediaArtifactKind.TEMP_CACHE,
                mediaKind = GeneratedMediaKind.IMAGE,
                storageRoot = MediaStorageRoot.CACHE,
                storagePath = "cache/cache-free.part",
                sizeBytes = 500L,
            ),
            MediaArtifactDescriptor(
                artifactId = "cache-referenced",
                kind = MediaArtifactKind.TEMP_CACHE,
                mediaKind = GeneratedMediaKind.IMAGE,
                storageRoot = MediaStorageRoot.CACHE,
                storagePath = "cache/cache-referenced.part",
                sizeBytes = 600L,
                messageReferenceIds = setOf("msg-42"),
            ),
            MediaArtifactDescriptor(
                artifactId = "cache-selected",
                kind = MediaArtifactKind.TEMP_CACHE,
                mediaKind = GeneratedMediaKind.IMAGE,
                storageRoot = MediaStorageRoot.CACHE,
                storagePath = "cache/cache-selected.part",
                sizeBytes = 700L,
                isCurrentSelection = true,
            ),
        )

        val plan = planMediaCacheClear(artifacts)

        assertEquals(listOf("cache-free"), plan.removableArtifactIds)
        assertEquals(listOf("orig-1"), plan.keptOriginals)
        assertEquals(listOf("edit-1"), plan.keptEditCopies)
        assertEquals(listOf("cache-referenced", "cache-selected"), plan.keptReferencedCache)
    }

    @Test
    fun `switching library only routes new files to the new library`() {
        val before = original("orig-before", at = 1_000L)
        val after = original("orig-after", at = 5_000L)
        val editedAfter = MediaArtifactDescriptor(
            artifactId = "edit-after",
            kind = MediaArtifactKind.EDIT_COPY,
            mediaKind = GeneratedMediaKind.IMAGE,
            storageRoot = MediaStorageRoot.EDITS,
            storagePath = "edits/edit-after.png",
            sizeBytes = 800L,
            originArtifactId = "orig-after",
            generatedAtMs = 6_000L,
        )

        val plan = planMediaLibrarySwitch(
            newLibraryId = "lib-2",
            artifacts = listOf(before, after, editedAfter),
            cutoverAtMs = 3_000L,
        )

        assertEquals("lib-2", plan.newLibraryId)
        assertEquals(listOf("orig-before"), plan.stayInPreviousLibrary)
        assertEquals(listOf("orig-after", "edit-after"), plan.newLibraryReceives)
    }
}
