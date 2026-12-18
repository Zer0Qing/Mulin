package io.zer0.muse.data.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPipelineAndCleanupContractTest {

    private fun sampleParams(kind: GeneratedMediaKind = GeneratedMediaKind.VIDEO) = MediaGenerationParams(
        providerId = "provider-media",
        modelId = "model-v2",
        mediaKind = kind,
        prompt = "清晨的森林光影",
        aspectRatio = "16:9",
        durationSec = 5,
    )

    @Test
    fun `reconnect queries existing remote job instead of resubmitting when accepted or unknown`() {
        val stagesRequiringQuery = listOf(
            MediaJobStage.ACCEPTED,
            MediaJobStage.GENERATING,
            MediaJobStage.DOWNLOADING,
            MediaJobStage.UNKNOWN_REMOTE_STATE,
        )

        for (stage in stagesRequiringQuery) {
            val job = MediaGenerationJobRecord(
                jobId = "job-$stage",
                sourceSessionId = "sess-1",
                remoteJobId = if (stage == MediaJobStage.UNKNOWN_REMOTE_STATE) null else "remote-123",
                localAssetRef = null,
                generationParams = sampleParams(),
                stage = stage,
                submittedToRemote = true,
                updatedAtMs = 1000L,
            )
            val action = reconcileMediaJobOnReconnect(job)
            check(action is MediaReconnectAction.QueryExistingRemoteJob) {
                "Stage $stage must query existing remote job"
            }
            assertFalse("Must never auto resubmit paid request", action.allowResubmit)
            assertEquals(stage, action.currentStage)
        }
    }

    @Test
    fun `saved job with deleted local source file reports asset invalidated instead of thumbnail done`() {
        val thumbnailOnlyRef = LocalMediaAssetRef(
            assetId = "asset-1",
            localPath = "/storage/media/out.mp4",
            remoteUrl = "https://cdn.example.test/out.mp4",
            cloudSaved = true,
            localSaved = true,
            localFileExists = false,
            thumbnailOnly = true,
        )
        val job = MediaGenerationJobRecord(
            jobId = "job-saved-missing",
            sourceSessionId = "sess-2",
            remoteJobId = "remote-999",
            localAssetRef = thumbnailOnlyRef,
            generationParams = sampleParams(),
            stage = MediaJobStage.SAVED,
            submittedToRemote = true,
            updatedAtMs = 2000L,
        )

        val action = reconcileMediaJobOnReconnect(job)
        check(action is MediaReconnectAction.LocalAssetInvalidated)
        assertTrue(action.canRedownloadFromCloud)
    }

    @Test
    fun `failed job preserves generation params and awaits explicit user retry`() {
        val params = sampleParams(GeneratedMediaKind.IMAGE)
        val job = MediaGenerationJobRecord(
            jobId = "job-failed",
            sourceSessionId = "sess-3",
            remoteJobId = null,
            localAssetRef = null,
            generationParams = params,
            stage = MediaJobStage.FAILED,
            submittedToRemote = false,
            updatedAtMs = 3000L,
            failureReason = "CONTENT_POLICY_REJECTED",
        )

        val action = reconcileMediaJobOnReconnect(job)
        check(action is MediaReconnectAction.AwaitExplicitUserRetry)
        assertFalse(action.allowAutoResubmit)
        assertEquals(params, action.preserveDraftParams)
    }

    @Test
    fun `partial batch retry only retries failed or missing slots`() {
        val validAsset = LocalMediaAssetRef(
            assetId = "ok-0",
            localPath = "/tmp/img0.png",
            remoteUrl = null,
            cloudSaved = false,
            localSaved = true,
            localFileExists = true,
        )
        val cloudOnlyAsset = LocalMediaAssetRef(
            assetId = "cloud-4",
            localPath = "/tmp/img4.png",
            remoteUrl = "https://cdn.example.test/img4.png",
            cloudSaved = true,
            localSaved = true,
            localFileExists = false,
        )
        val plan = planBatchMediaRetry(
            batchJobId = "batch-1",
            slots = listOf(
                MediaBatchSlot(slotIndex = 0, stage = MediaJobStage.SAVED, localAssetRef = validAsset),
                MediaBatchSlot(slotIndex = 1, stage = MediaJobStage.FAILED, failureReason = "TIMEOUT"),
                MediaBatchSlot(slotIndex = 2, stage = MediaJobStage.UNKNOWN_REMOTE_STATE, remoteJobId = "r-2"),
                MediaBatchSlot(slotIndex = 3, stage = MediaJobStage.CANCELLED),
                MediaBatchSlot(slotIndex = 4, stage = MediaJobStage.SAVED, localAssetRef = cloudOnlyAsset),
                MediaBatchSlot(slotIndex = 5, stage = MediaJobStage.GENERATING, remoteJobId = "r-5"),
            ),
        )

        assertEquals(listOf(0), plan.completedSlotIndices)
        assertEquals(listOf(2, 5), plan.queryExistingSlotIndices)
        assertEquals(listOf(1, 3), plan.retrySlotIndices)
        assertEquals(listOf(4), plan.redownloadSlotIndices)
    }

    @Test
    fun `capability gate blocks unsupported reference image missing cli and text model vision claim`() {
        val refBlocked = checkMediaGenerationCapability(
            MediaCapabilityCheckInput(
                requestedKind = GeneratedMediaKind.IMAGE,
                modelSupportsRequestedKind = true,
                requiresReferenceImage = true,
                modelSupportsReferenceImage = false,
            ),
        )
        check(refBlocked is MediaCapabilityCheckResult.Blocked)
        assertEquals(MediaCapabilityBlockReason.REFERENCE_IMAGE_NOT_SUPPORTED, refBlocked.reason)
        assertTrue(refBlocked.preserveDraft)
        assertFalse(refBlocked.countAsSuccess)

        val cliBlocked = checkMediaGenerationCapability(
            MediaCapabilityCheckInput(
                requestedKind = GeneratedMediaKind.IMAGE,
                modelSupportsRequestedKind = true,
                requiresReferenceImage = false,
                modelSupportsReferenceImage = false,
                usesExternalCli = true,
                externalCliInstalled = true,
                externalCliLoggedIn = false,
            ),
        )
        check(cliBlocked is MediaCapabilityCheckResult.Blocked)
        assertEquals(MediaCapabilityBlockReason.EXTERNAL_CLI_NOT_LOGGED_IN, cliBlocked.reason)

        val visionBlocked = checkMediaGenerationCapability(
            MediaCapabilityCheckInput(
                requestedKind = GeneratedMediaKind.IMAGE,
                modelSupportsRequestedKind = true,
                requiresReferenceImage = false,
                modelSupportsReferenceImage = false,
                isTextOnlyModelReceivingImage = true,
            ),
        )
        check(visionBlocked is MediaCapabilityCheckResult.Blocked)
        assertEquals(MediaCapabilityBlockReason.TEXT_MODEL_REJECTED_IMAGE_INPUT, visionBlocked.reason)
    }

    @Test
    fun `cleanup preview strictly protects session and knowledge doc references and matches execution`() {
        val candidates = listOf(
            GeneratedMediaCleanupCandidate(
                assetId = "reclaim-old-unreferenced",
                sizeBytes = 4_000L,
                ageDays = 8,
                isGeneratedAsset = true,
            ),
            GeneratedMediaCleanupCandidate(
                assetId = "protected-by-session",
                sizeBytes = 5_000L,
                ageDays = 8,
                isGeneratedAsset = true,
                referencedBySessionIds = setOf("sess-1"),
            ),
            GeneratedMediaCleanupCandidate(
                assetId = "protected-by-kb",
                sizeBytes = 6_000L,
                ageDays = 8,
                isGeneratedAsset = true,
                referencedByKnowledgeDocIds = setOf("doc-9"),
            ),
            GeneratedMediaCleanupCandidate(
                assetId = "protected-exported",
                sizeBytes = 3_000L,
                ageDays = 10,
                isGeneratedAsset = true,
                isExportedByUser = true,
            ),
            GeneratedMediaCleanupCandidate(
                assetId = "protected-fresh",
                sizeBytes = 2_000L,
                ageDays = 3,
                isGeneratedAsset = true,
            ),
            GeneratedMediaCleanupCandidate(
                assetId = "protected-non-generated",
                sizeBytes = 7_000L,
                ageDays = 30,
                isGeneratedAsset = false,
            ),
        )

        val preview = buildMediaCleanupPreview(
            candidates = candidates,
            policy = MediaCleanupPolicy(retentionDays = 7),
        )

        assertEquals(listOf("reclaim-old-unreferenced"), preview.reclaimableAssetIds)
        assertEquals(1, preview.reclaimableCount)
        assertEquals(4_000L, preview.reclaimableBytes)
        assertEquals(5, preview.protectedCount)
        assertEquals(23_000L, preview.protectedBytes)

        val byId = preview.protectedEntries.associateBy { it.assetId }
        assertTrue(MediaProtectionReason.REFERENCED_BY_SESSION in byId.getValue("protected-by-session").reasons)
        assertTrue(MediaProtectionReason.REFERENCED_BY_KNOWLEDGE_DOC in byId.getValue("protected-by-kb").reasons)
        assertTrue(MediaProtectionReason.EXPORTED_BY_USER in byId.getValue("protected-exported").reasons)
        assertTrue(MediaProtectionReason.WITHIN_RETENTION_WINDOW in byId.getValue("protected-fresh").reasons)
        assertTrue(MediaProtectionReason.NOT_GENERATED_ASSET in byId.getValue("protected-non-generated").reasons)

        val executed = applyMediaCleanupPreview(candidates, preview)
        assertEquals(preview.reclaimableAssetIds, executed.deletedAssetIds)
        assertEquals(preview.reclaimableBytes, executed.freedBytes)
        assertEquals(5, executed.retainedAssetIds.size)
        assertTrue("protected-by-session" in executed.retainedAssetIds)
        assertTrue("protected-by-kb" in executed.retainedAssetIds)
    }

    @Test
    fun `talkback preview status formatter includes index total duration and playback state`() {
        val videoLabel = formatMediaPreviewAccessibilityStatus(
            MediaPreviewAccessibilityInput(
                mediaKind = GeneratedMediaKind.VIDEO,
                indexOneBased = 2,
                totalCount = 5,
                durationMs = 85_000L,
                playbackState = MediaPreviewPlaybackState.PLAYING,
                title = "森林短片",
            ),
        )
        assertTrue(videoLabel.contains("视频"))
        assertTrue(videoLabel.contains("第 2 项"))
        assertTrue(videoLabel.contains("共 5 项"))
        assertTrue(videoLabel.contains("01:25"))
        assertTrue(videoLabel.contains("正在播放"))
        assertTrue(videoLabel.contains("森林短片"))

        val imageLabel = formatMediaPreviewAccessibilityStatus(
            MediaPreviewAccessibilityInput(
                mediaKind = GeneratedMediaKind.IMAGE,
                indexOneBased = 1,
                totalCount = 3,
                durationMs = null,
                playbackState = MediaPreviewPlaybackState.STATIC_IMAGE,
            ),
        )
        assertTrue(imageLabel.contains("图片"))
        assertTrue(imageLabel.contains("第 1 项"))
        assertTrue(imageLabel.contains("共 3 项"))
        assertTrue(imageLabel.contains("静态预览"))
        assertFalse(imageLabel.contains("时长"))
    }
}
