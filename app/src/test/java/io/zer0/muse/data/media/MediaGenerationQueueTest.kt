package io.zer0.muse.data.media

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.image.ImageService
import io.zer0.ai.video.VideoGenerationService
import io.zer0.ai.video.VideoTaskReference
import io.zer0.common.AppJson
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Synthetic checks for paid-submission queueing in [MediaGenerationManager]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaGenerationQueueTest : MediaGenerationManagerTestFixture() {

    private val pngBase64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="

    private fun imageProvider(id: String) = ProviderConfig(
        id = id,
        displayName = id,
        type = ProviderType.OPENAI,
        apiKey = "fixture",
        models = listOf(Model(id = "gpt-image-1", name = "Image", providerId = id, outputModalities = setOf("image"))),
    )

    @Test
    fun paidImageSubmissionsRespectGlobalAndPerProviderLimits() = runBlocking {
        val providerA = imageProvider("p_a")
        val providerB = imageProvider("p_b")
        val settings: SettingsRepository = mockk()
        coEvery { settings.getProviderById("p_a") } returns providerA
        coEvery { settings.getProviderById("p_b") } returns providerB
        val service: ImageService = mockk()
        val files: MediaAssetStorage = mockk()
        coEvery { files.persistStudioImage(any(), any()) } returns
            StudioImageWrite.Saved(StoredMediaFile("image.png", mimeType = "image/png"))
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val activeByProvider = ConcurrentHashMap<String, AtomicInteger>()
        val peakByProvider = ConcurrentHashMap<String, AtomicInteger>()
        val started = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        coEvery { service.generate(any(), any(), any()) } coAnswers {
            val provider = arg<ProviderConfig>(2)
            val current = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, current) }
            val perProvider = activeByProvider.computeIfAbsent(provider.id) { AtomicInteger() }.incrementAndGet()
            peakByProvider.computeIfAbsent(provider.id) { AtomicInteger() }.updateAndGet { maxOf(it, perProvider) }
            started.incrementAndGet()
            try {
                gate.await()
                listOf("data:image/png;base64,$pngBase64")
            } finally {
                active.decrementAndGet()
                activeByProvider.getValue(provider.id).decrementAndGet()
            }
        }
        val manager = MediaGenerationManager(context, dao, files, settings, service, mockk(relaxed = true))
        val ids = List(3) { index ->
            manager.submitImageTask(StudioImageRequest("a-$index", providerA.id, "gpt-image-1"))
        } + List(3) { index ->
            manager.submitImageTask(StudioImageRequest("b-$index", providerB.id, "gpt-image-1"))
        }
        try {
            withTimeout(5_000) {
                while (started.get() < 4) delay(10)
            }
            delay(150)
            assertEquals(4, started.get())
            assertTrue(peak.get() <= 4)
            assertTrue(peakByProvider.values.all { it.get() <= 2 })
            gate.complete(Unit)
            withTimeout(5_000) {
                dao.observeAllTasks().first { rows ->
                    rows.size == ids.size && rows.all { it.status == MediaGenTaskEntity.STATUS_SUCCEEDED }
                }
            }
            assertTrue(peak.get() <= 4)
            assertTrue(peakByProvider.values.all { it.get() <= 2 })
        } finally {
            gate.complete(Unit)
        }
        coVerify(exactly = 6) { service.generate(any(), any(), any()) }
    }

    @Test
    fun cancellingQueuedImageTaskNeverSubmitsOrMarksAccepted() = runBlocking {
        val provider = imageProvider("p_queue")
        val settings: SettingsRepository = mockk()
        coEvery { settings.getProviderById(provider.id) } returns provider
        val service: ImageService = mockk()
        val files: MediaAssetStorage = mockk()
        coEvery { files.persistStudioImage(any(), any()) } returns
            StudioImageWrite.Saved(StoredMediaFile("image.png", mimeType = "image/png"))
        val prompts = ConcurrentHashMap.newKeySet<String>()
        val started = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        coEvery { service.generate(any(), any(), any()) } coAnswers {
            prompts += arg<String>(0)
            started.incrementAndGet()
            gate.await()
            listOf("data:image/png;base64,$pngBase64")
        }
        val manager = MediaGenerationManager(context, dao, files, settings, service, mockk(relaxed = true))
        val first = manager.submitImageTask(StudioImageRequest("first", provider.id, "gpt-image-1"))
        val second = manager.submitImageTask(StudioImageRequest("second", provider.id, "gpt-image-1"))
        try {
            withTimeout(5_000) {
                while (started.get() < 2) delay(10)
            }
            val queued = manager.submitImageTask(StudioImageRequest("queued", provider.id, "gpt-image-1"))
            delay(200)
            assertEquals(2, started.get())
            assertTrue(manager.cancelTask(queued))
            val cancelled = requireNotNull(dao.getTaskById(queued))
            assertEquals(MediaGenTaskEntity.STATUS_CANCELLED, cancelled.status)
            val request = AppJson.decodeFromString(StudioImageRequest.serializer(), cancelled.paramsJson)
            assertFalse(request.imageRequestInterrupted)
            assertNull(request.receivedImageCount)
            assertEquals(MediaTaskRecovery.RETRY, mediaTaskRecovery(cancelled))
            assertFalse(prompts.contains("queued"))
            gate.complete(Unit)
            withTimeout(5_000) {
                dao.observeAllTasks().first { rows ->
                    rows.count { it.status == MediaGenTaskEntity.STATUS_SUCCEEDED } == 2
                }
            }
            assertEquals(2, started.get())
            assertFalse(prompts.contains("queued"))
            assertEquals(MediaGenTaskEntity.STATUS_CANCELLED, dao.getTaskById(queued)?.status)
            coVerify(exactly = 2) { service.generate(any(), any(), any()) }
        } finally {
            gate.complete(Unit)
        }
        assertTrue(dao.getTaskById(first)?.status == MediaGenTaskEntity.STATUS_SUCCEEDED)
        assertTrue(dao.getTaskById(second)?.status == MediaGenTaskEntity.STATUS_SUCCEEDED)
    }

    @Test
    fun cancellingQueuedVideoTaskKeepsSubmissionPendingFalse() = runBlocking {
        val providerId = "p_video_queue"
        val provider = ProviderConfig(providerId, providerId, type = ProviderType.OPENAI, apiKey = "fixture")
        val settings: SettingsRepository = mockk()
        coEvery { settings.getProviderById(providerId) } returns provider
        val service: VideoGenerationService = mockk()
        val prompts = ConcurrentHashMap.newKeySet<String>()
        val started = AtomicInteger()
        val gate = Channel<Result<String>>(Channel.UNLIMITED)
        coEvery { service.generateVideo(any(), any(), any(), any(), any()) } coAnswers {
            prompts += arg<io.zer0.ai.video.VideoGenRequest>(1).prompt
            started.incrementAndGet()
            gate.receive()
        }
        val manager = MediaGenerationManager(context, dao, storage, settings, mockk(relaxed = true), service)
        val first = manager.submitVideoTask(StudioVideoRequest("first", providerId, "model"))
        val second = manager.submitVideoTask(StudioVideoRequest("second", providerId, "model"))
        try {
            withTimeout(5_000) {
                while (started.get() < 2) delay(10)
            }
            val queued = manager.submitVideoTask(StudioVideoRequest("queued", providerId, "model"))
            delay(200)
            assertEquals(2, started.get())
            assertTrue(manager.cancelTask(queued))
            val cancelled = requireNotNull(dao.getTaskById(queued))
            assertEquals(MediaGenTaskEntity.STATUS_CANCELLED, cancelled.status)
            val request = AppJson.decodeFromString(StudioVideoRequest.serializer(), cancelled.paramsJson)
            assertEquals(false, request.submissionPending)
            assertFalse(isVideoSubmissionUncertain(cancelled))
            assertEquals(MediaTaskRecovery.RETRY, mediaTaskRecovery(cancelled))
            assertFalse(prompts.contains("queued"))
            gate.send(Result.failure(IllegalStateException("fixture stop")))
            gate.send(Result.failure(IllegalStateException("fixture stop")))
            withTimeout(5_000) {
                dao.observeAllTasks().first { rows ->
                    rows.count { it.status == MediaGenTaskEntity.STATUS_FAILED } == 2
                }
            }
            assertEquals(2, started.get())
            assertFalse(prompts.contains("queued"))
            coVerify(exactly = 2) { service.generateVideo(any(), any(), any(), any(), any()) }
        } finally {
            gate.close()
        }
        assertEquals(MediaGenTaskEntity.STATUS_FAILED, dao.getTaskById(first)?.status)
        assertEquals(MediaGenTaskEntity.STATUS_FAILED, dao.getTaskById(second)?.status)
    }

    @Test
    fun videoQueryAndDownloadRetriesProceedWhilePaidImageSlotsAreFull() = runBlocking {
        val providerA = imageProvider("p_full_a")
        val providerB = imageProvider("p_full_b")
        val videoProviderId = "p_video_ready"
        val videoProvider = ProviderConfig(videoProviderId, videoProviderId, type = ProviderType.OPENAI, apiKey = "fixture")
        val settings: SettingsRepository = mockk()
        coEvery { settings.getProviderById("p_full_a") } returns providerA
        coEvery { settings.getProviderById("p_full_b") } returns providerB
        coEvery { settings.getProviderById(videoProviderId) } returns videoProvider
        val imageService: ImageService = mockk()
        val videoService: VideoGenerationService = mockk()
        val files: MediaAssetStorage = mockk()
        coEvery { files.persistStudioImage(any(), any()) } returns
            StudioImageWrite.Saved(StoredMediaFile("image.png", mimeType = "image/png"))
        val videoUrl = "https://example.invalid/ready.mp4"
        val reference = VideoTaskReference("remote-ready", videoProviderId, "fixture", "https://example.invalid", null)
        coEvery { files.persistVideo(videoUrl, any()) } returns StoredMediaFile("ready.mp4", mimeType = "video/mp4")
        coEvery { videoService.resumeVideo(any(), any(), reference, any(), any()) } returns Result.success(videoUrl)
        val started = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        coEvery { imageService.generate(any(), any(), any()) } coAnswers {
            started.incrementAndGet()
            gate.await()
            listOf("data:image/png;base64,$pngBase64")
        }
        val queryTask = failedRetryFixture("query-video", MediaGenTaskEntity.KIND_VIDEO, videoProviderId, "model")
            .copy(
                paramsJson = AppJson.encodeToString(
                    StudioVideoRequest.serializer(),
                    StudioVideoRequest("q", videoProviderId, "model", remoteTask = reference),
                ),
            )
        val downloadTask = failedRetryFixture("download-video", MediaGenTaskEntity.KIND_VIDEO, videoProviderId, "model")
            .copy(
                paramsJson = AppJson.encodeToString(
                    StudioVideoRequest.serializer(),
                    StudioVideoRequest("d", videoProviderId, "model", resultUrl = videoUrl),
                ),
            )
        dao.upsertTask(queryTask)
        dao.upsertTask(downloadTask)
        val manager = MediaGenerationManager(context, dao, files, settings, imageService, videoService)
        val blocked = listOf(providerA, providerB).flatMap { provider ->
            List(2) { index -> manager.submitImageTask(StudioImageRequest("blocked-$index", provider.id, "gpt-image-1")) }
        }
        try {
            withTimeout(5_000) {
                while (started.get() < 4) delay(10)
            }
            assertEquals(queryTask.id, manager.retryTask(queryTask.id, expectedUpdatedAt = queryTask.updatedAt))
            assertEquals(downloadTask.id, manager.retryTask(downloadTask.id, expectedUpdatedAt = downloadTask.updatedAt))
            withTimeout(5_000) {
                dao.observeAllTasks().first { rows ->
                    rows.first { it.id == queryTask.id }.status == MediaGenTaskEntity.STATUS_SUCCEEDED &&
                        rows.first { it.id == downloadTask.id }.status == MediaGenTaskEntity.STATUS_SUCCEEDED
                }
            }
            // 四个付费生图槽仍被占满时，查询与下载重试已完成。
            assertEquals(4, started.get())
            gate.complete(Unit)
            withTimeout(5_000) {
                dao.observeAllTasks().first { rows ->
                    rows.count { it.id in blocked && it.status == MediaGenTaskEntity.STATUS_SUCCEEDED } == 4
                }
            }
        } finally {
            gate.complete(Unit)
        }
        coVerify(exactly = 0) { videoService.generateVideo(any(), any(), any(), any(), any()) }
    }
}
