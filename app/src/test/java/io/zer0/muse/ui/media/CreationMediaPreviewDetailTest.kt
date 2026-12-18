package io.zer0.muse.ui.media

import io.zer0.muse.data.media.GeneratedMediaKind
import io.zer0.muse.data.media.MediaArtifactKind
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaStorageRoot
import io.zer0.muse.data.media.describeMediaArtifact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** H69：视频详情与图片详情共用同一组参数、源文件、存储位置与生成时间。 */
class CreationMediaPreviewDetailTest {

    @Test
    fun `video asset descriptor exposes kind source storage parameters and time`() {
        val asset = MediaGenAssetEntity(
            id = "video-1",
            taskId = "task-1",
            kind = MediaGenTaskEntity.KIND_VIDEO,
            localPath = "videos/video-1.mp4",
            mimeType = "video/mp4",
            width = 1280,
            height = 720,
            durationMs = 6_000L,
            prompt = "waves at dusk",
            modelId = "video-model",
            providerId = "prov-v",
            createdAt = 1_700_000_000_000L,
        )

        val descriptor = asset.mediaArtifactDescriptor()
        assertEquals(MediaArtifactKind.ORIGINAL, descriptor.kind)
        assertEquals(GeneratedMediaKind.VIDEO, descriptor.mediaKind)
        assertEquals(MediaStorageRoot.ORIGINALS, descriptor.storageRoot)
        assertEquals("1280×720", descriptor.generationParams?.aspectRatio)
        assertEquals(6, descriptor.generationParams?.durationSec)

        val detail = describeMediaArtifact(descriptor)
        assertTrue(detail.parameterSummary.contains("prov-v/video-model"))
        assertTrue(detail.parameterSummary.contains("时长 6 秒"))
        assertTrue(detail.sourceDescription.contains("原始生成文件"))
        assertTrue(detail.storageLocation.contains("videos/video-1.mp4"))
        assertTrue(detail.survivesCacheClear)
        assertEquals(1_700_000_000_000L, detail.generatedAtMs)
    }
}
