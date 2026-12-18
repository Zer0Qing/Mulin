package io.zer0.muse.data.media

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.image.ImageService
import io.zer0.ai.video.VideoGenRequest
import io.zer0.ai.video.VideoGenerationService
import io.zer0.ai.video.VideoTaskReference
import io.zer0.common.AppJson
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.common.SsrfGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress

/** Unit tests for [MediaGenerationManager] lifecycle: submission, local persistence, cancellation, and startup recovery. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaGenerationManagerTest {

    private lateinit var context: Context
    private lateinit var db: MuseDb
    private lateinit var dao: MediaGenDao
    private lateinit var storage: MediaAssetStorage

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.mediaGenDao()
        storage = MediaAssetStorage(context, OkHttpClient())
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "media_studio").deleteRecursively()
    }

    @Test
    fun studioHistoryFiltersNonStudioHiddenAndFailedTasksBeforePagination() = runBlocking {
        val original = MediaGenTaskEntity(
            id = "studio",
            kind = MediaGenTaskEntity.KIND_IMAGE,
            status = MediaGenTaskEntity.STATUS_SUCCEEDED,
            prompt = "fixture",
            providerId = "provider",
            modelId = "model",
            createdAt = 1,
            updatedAt = 1,
        )
        listOf(
            original,
            original.copy(id = "studio-video", kind = MediaGenTaskEntity.KIND_VIDEO, updatedAt = 2),
            original.copy(id = "workflow", source = MediaGenTaskEntity.SOURCE_WORKFLOW, updatedAt = 3),
            original.copy(id = "hidden", hiddenFromRecent = true, updatedAt = 4),
            original.copy(id = "failed", status = MediaGenTaskEntity.STATUS_FAILED, updatedAt = 5),
        ).forEach { dao.upsertTask(it) }

        assertEquals(listOf("studio-video"), dao.observeStudioHistory("", limit = 1).first().map { it.id })
        assertEquals(listOf("studio"), dao.observeStudioHistory(MediaGenTaskEntity.KIND_IMAGE, limit = 10).first().map { it.id })
    }

    @Test
    fun studioDoesNotSubmitAfterReviewedVideoModelIsRemoved() = runBlocking {
        val settings: SettingsRepository = mockk(relaxed = true)
        coEvery { settings.getProviderById("p_vid") } returns ProviderConfig(
            id = "p_vid", displayName = "Video", type = ProviderType.OPENAI, apiKey = "fixture",
        )
        val videoService = mockk<VideoGenerationService>()
        val manager = MediaGenerationManager(context, dao, storage, settings, mockk(relaxed = true), videoService)
        val taskId = manager.submitVideoTask(
            StudioVideoRequest("fixture", "p_vid", "removed-video", requireAvailableModel = true),
        )
        val failed = withTimeout(5_000) {
            dao.observeAllTasks().first { rows -> rows.any { it.id == taskId && it.status == MediaGenTaskEntity.STATUS_FAILED } }
                .single { it.id == taskId }
        }
        assertEquals(context.getString(io.zer0.muse.R.string.settings_video_gen_no_model), failed.errorMessage)
        coVerify(exactly = 0) { videoService.generateVideo(any(), any(), any(), any(), any()) }
    }

    @Test
    fun mixedImageResultsKeepSuccessAndRecordActualParametersWithoutInlineData() = runBlocking {
        val files = mockk<MediaAssetStorage>()
        val original = File(context.cacheDir, "studio-original.jpg").apply { writeBytes(byteArrayOf(1)) }
        val inline = "data:image/jpeg;base64,AQ=="
        coEvery { files.persistReferenceImage(inline, any()) } returns original.absolutePath
        coEvery { files.persistImage("one", any()) } returns StoredMediaFile("saved.jpg", mimeType = "image/jpeg")
        coEvery { files.persistImage("two", any()) } returns null
        val manager = MediaGenerationManager(context, dao, files, mockk(), mockk(), mockk())
        val params = io.zer0.ai.image.ImageGenParams(
            model = "image",
            size = "16:9",
            quality = "hd",
            style = "natural",
            n = 2,
            responseFormat = "b64_json",
            referenceImageUri = inline,
        )
        val urls = manager.recordExternalImageResult(
            "draw",
            "provider",
            params.model,
            listOf("one", "two"),
            source = MediaGenTaskEntity.SOURCE_TOOL,
            params = params,
        )
        assertEquals(listOf("file://saved.jpg", "two"), urls)
        val task = dao.getAllTasks().single()
        assertEquals(MediaGenTaskEntity.STATUS_FAILED, task.status)
        assertEquals(context.getString(io.zer0.muse.R.string.media_images_partial_save, 2, 1), task.errorMessage)
        assertEquals(task.paramsJson, dao.getAllAssets().single().paramsJson)
        assertTrue(!task.paramsJson.contains(inline))
        val request = AppJson.decodeFromString(StudioImageRequest.serializer(), task.paramsJson)
        assertEquals("16:9", request.size)
        assertEquals("hd", request.quality)
        assertEquals(2, request.n)
        assertEquals("natural", request.style)
        assertEquals("b64_json", request.responseFormat)
        assertTrue(request.requiresOriginalReference)
        assertEquals(original.absolutePath, task.referenceImagePath)
        original.delete()
        assertEquals(MediaTaskRecovery.REFERENCES_REQUIRED, mediaTaskRecovery(task))
        assertNull(manager.retryTask(task.id))
        manager.recordExternalImageResult("draw", "provider", params.model, listOf("two"), params = params.copy(referenceImageUri = null))
        val failed = dao.getAllTasks().single { it.source == MediaGenTaskEntity.SOURCE_CHAT }
        assertEquals(MediaGenTaskEntity.STATUS_FAILED, failed.status)
        assertEquals(context.getString(io.zer0.muse.R.string.media_images_partial_save, 1, 0), failed.errorMessage)
        assertEquals(1, dao.getAllAssets().size)
    }

    @Test
    fun externalChatImageRetryUsesTheOriginalParametersAndPrivateReference() = runBlocking {
        val provider = ProviderConfig("fixture", "fixture", type = ProviderType.OPENAI, apiKey = "fixture")
        val settings = mockk<SettingsRepository>()
        val service = mockk<ImageService>()
        coEvery { settings.getProviderById(provider.id) } returns provider
        coEvery { service.generate(any(), any(), provider) } returns emptyList()
        val manager = MediaGenerationManager(context, dao, storage, settings, service, mockk(relaxed = true))
        val png = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().use { output ->
            check(png.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        }
        png.recycle()
        val reference = "data:image/png;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        val params = io.zer0.ai.image.ImageGenParams(
            model = "gpt-image-1",
            size = "1536x1024",
            n = 2,
            quality = "high",
            referenceImageUri = reference,
        )
        manager.recordExternalImageResult("draw", provider.id, params.model, listOf("invalid"), params = params)
        val task = dao.getAllTasks().single()
        assertNotNull(task.referenceImagePath)
        val cached = checkNotNull(task.referenceImagePath)
        assertEquals(android.net.Uri.fromFile(File(cached)).toString(), manager.reuseReference(task.id, required = true))
        assertEquals(task.id, manager.retryTask(task.id))
        withTimeout(5_000) {
            dao.observeAllTasks().first { tasks ->
                tasks.any { it.id == task.id && it.updatedAt > task.updatedAt && it.status == MediaGenTaskEntity.STATUS_FAILED }
            }
        }
        val expected = params.copy(referenceImageUri = storage.readFileAsDataUri(cached))
        coVerify(exactly = 1) { service.generate("draw", expected, provider) }
        Unit
    }

    @Test
    fun galleryFiltersBeforeLimitsAndFavoriteTogglesAreAtomic() = runBlocking {
        val asset = MediaGenAssetEntity(
            id = "old", taskId = "old", kind = MediaGenTaskEntity.KIND_IMAGE, localPath = "old",
            mimeType = "image/png", prompt = "fixture", modelId = "model", providerId = "provider",
            createdAt = 0L, favorite = true,
        )
        dao.insertAssets(
            listOf(asset) + (1..200).map {
                asset.copy(id = "video-$it", kind = MediaGenTaskEntity.KIND_VIDEO, createdAt = it.toLong(), favorite = false)
            },
        )
        assertEquals(listOf(asset), dao.observeGallery("", true, 200).first())
        assertEquals(listOf(asset), dao.observeGallery(MediaGenTaskEntity.KIND_IMAGE, false, 200).first())
        assertEquals(201, dao.observeGallery("", false, 201).first().size)
        List(2) { async { dao.toggleAssetFavorite(asset.id) } }.awaitAll()
        assertEquals(true, dao.getAssetById(asset.id)?.favorite)
        val running = failedRetryFixture("old", MediaGenTaskEntity.KIND_IMAGE, "provider", "model")
            .copy(status = MediaGenTaskEntity.STATUS_RUNNING, createdAt = 0)
        dao.upsertTask(running)
        (1..100).forEach {
            dao.upsertTask(running.copy(id = "new-$it", status = MediaGenTaskEntity.STATUS_FAILED, createdAt = it.toLong()))
        }
        assertEquals(listOf(running), dao.observeActiveTasks().first())
        assertEquals(100, dao.observeRecoverableTasks(MediaGenTaskEntity.KIND_IMAGE, 101).first().size)
        assertTrue(dao.observeRecoverableTasks(MediaGenTaskEntity.KIND_VIDEO, 5).first().isEmpty())
    }

    @Test
    fun referenceVideoRecoveryRequiresTheOriginalUntilItsCacheIsReadable() {
        val reference = File(context.cacheDir, "video-recovery-reference.png")
        reference.delete()
        val request = StudioVideoRequest("fixture", "provider", "model", submissionPending = false, requiresOriginalReferences = true)
        val task = MediaGenTaskEntity(
            id = "reference-recovery", kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_FAILED,
            prompt = "fixture", providerId = "provider", modelId = "model",
            paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request),
            referenceImagePath = reference.absolutePath, createdAt = 1L, updatedAt = 1L,
        )
        assertEquals(MediaTaskRecovery.REFERENCES_REQUIRED, mediaTaskRecovery(task))
        val legacyRequest = request.copy(requiresOriginalReferences = false)
        assertEquals(
            MediaTaskRecovery.REFERENCES_REQUIRED,
            mediaTaskRecovery(
                task.copy(
                    paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), legacyRequest),
                ),
            ),
        )
        reference.writeBytes(byteArrayOf(1))
        try {
            assertEquals(MediaTaskRecovery.RETRY, mediaTaskRecovery(task))
        } finally {
            reference.delete()
        }
    }

    @Test
    fun unavailableReferencePreventsNewTasksAndRetries() = runBlocking {
        val manager = MediaGenerationManager(context, dao, storage, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        val missing = File(context.cacheDir, "missing-reference.png")
        val reference = missing.absolutePath
        val image = StudioImageRequest("fixture", "provider", "gpt-image-1", referenceImageUri = reference)
        val video = StudioVideoRequest("fixture", "provider", "video-model", referenceImageUri = reference)
        assertTrue(runCatching { manager.submitImageTask(image) }.exceptionOrNull() is MediaReferenceUnavailableException)
        assertTrue(runCatching { manager.submitVideoTask(video) }.exceptionOrNull() is MediaReferenceUnavailableException)
        assertTrue(dao.observeAllTasks().first().isEmpty())

        val task = MediaGenTaskEntity(
            id = "image-reference-lost",
            kind = MediaGenTaskEntity.KIND_IMAGE,
            status = MediaGenTaskEntity.STATUS_FAILED,
            prompt = image.prompt,
            providerId = image.providerId,
            modelId = image.modelId,
            referenceImagePath = missing.absolutePath,
            createdAt = 1,
            updatedAt = 1,
        )
        dao.upsertTask(task)
        assertEquals(MediaTaskRecovery.REFERENCES_REQUIRED, mediaTaskRecovery(task))
        assertNull(manager.retryTask(task.id))
        assertEquals(listOf(task), dao.observeAllTasks().first())
    }

    @Test
    fun cachedReferenceIsSentOnlyToAModelThatSupportsIt() = runBlocking {
        val imageService: ImageService = mockk()
        val settings: SettingsRepository = mockk(relaxed = true)
        val providerId = "image-reference-provider"
        val provider = ProviderConfig(
            id = providerId,
            displayName = "Reference fixture",
            type = ProviderType.OPENAI,
            apiKey = "fixture",
            models = listOf("dall-e-3", "gpt-image-1").map { Model(it, providerId = providerId, outputModalities = setOf("image")) },
        )
        val reference = File(context.cacheDir, "reference # 1.png")
        reference.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1))
        try {
            coEvery { settings.getProviderById(providerId) } returns provider
            coEvery { imageService.generate(any(), any(), provider) } returns emptyList()
            val manager = MediaGenerationManager(context, dao, storage, settings, imageService, mockk(relaxed = true))
            val request = StudioImageRequest("fixture", providerId, "dall-e-3", referenceImageUri = reference.absolutePath)
            val excludedId = manager.submitImageTask(request)
            withTimeout(5_000) {
                dao.observeAllTasks().first { tasks -> tasks.any { it.id == excludedId && it.status == MediaGenTaskEntity.STATUS_FAILED } }
            }
            coVerify(exactly = 0) { imageService.generate(any(), any(), any()) }

            val includedId = manager.submitImageTask(request.copy(modelId = "gpt-image-1"))
            withTimeout(5_000) {
                dao.observeAllTasks().first { tasks -> tasks.any { it.id == includedId && it.status == MediaGenTaskEntity.STATUS_FAILED } }
            }
            val expected = storage.readFileAsDataUri(reference.absolutePath)
            coVerify(exactly = 1) { imageService.generate(any(), match { it.referenceImageUri == expected }, provider) }
        } finally {
            reference.delete()
        }
    }

    @Test
    fun taskNumberLookupFindsOlderProviderMatchesAndPrefersAnExactLocalNumber() = runBlocking {
        val remoteNumber = "remote-shared-71"
        val reference = VideoTaskReference(remoteNumber, "fixture", "fixture", "https://example.invalid", null)
        val request = StudioVideoRequest("first provider fixture", "first-provider", "first-model", remoteTask = reference)
        val encoded = AppJson.encodeToString(StudioVideoRequest.serializer(), request)
        val first = MediaGenTaskEntity(
            id = "old-first", kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_SUCCEEDED,
            prompt = request.prompt, providerId = request.providerId, modelId = request.modelId,
            paramsJson = encoded, createdAt = 1L, updatedAt = 1L,
        )
        val second = first.copy(
            id = "old-second",
            providerId = "second-provider",
            paramsJson = encoded.replace("\"$remoteNumber\"", "\"\\u0072emote-shared-71\""),
            createdAt = 2L,
        )
        val unrelated = first.copy(
            id = "different-number",
            prompt = remoteNumber,
            paramsJson = AppJson.encodeToString(
                StudioVideoRequest.serializer(),
                request.copy(prompt = remoteNumber, remoteTask = reference.copy(taskId = "different-$remoteNumber")),
            ),
        )
        dao.upsertTask(first)
        dao.upsertTask(second)
        dao.upsertTask(unrelated)
        dao.upsertTask(first.copy(id = "corrupt", paramsJson = "{ \"remoteTask\": \"$remoteNumber\""))
        repeat(101) { index ->
            dao.upsertTask(first.copy(id = "new-$index", kind = MediaGenTaskEntity.KIND_IMAGE, paramsJson = "{}", createdAt = 100L + index))
        }

        val manager = MediaGenerationManager(context, dao, storage, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        assertTrue(manager.observeTasks().first().none { it.id == first.id || it.id == second.id })
        assertEquals(listOf(second.id, first.id), manager.observeTasksByNumber("  $remoteNumber  ").first().map { it.id })
        assertEquals(listOf(first.id), manager.observeTasksByNumber(first.id).first().map { it.id })
        assertTrue(manager.observeTasksByNumber("shared-71").first().isEmpty())

        val exactLocal = first.copy(id = remoteNumber, kind = MediaGenTaskEntity.KIND_IMAGE, paramsJson = "{}")
        dao.upsertTask(exactLocal)
        assertEquals(listOf(exactLocal.id), manager.observeTasksByNumber(remoteNumber).first().map { it.id })
    }

    @Test
    fun imageRetriesUseTheOriginalNumberAndRejectClicksFromAnOlderFailure() = runBlocking {
        val providerId = "image-retry-provider"
        val modelId = "gpt-image-1"
        val provider = ProviderConfig(providerId, providerId, type = ProviderType.OPENAI, apiKey = "fixture")
        val settings: SettingsRepository = mockk()
        val imageService: ImageService = mockk()
        val started = Channel<Unit>(Channel.UNLIMITED)
        val finish = Channel<Unit>(Channel.UNLIMITED)
        coEvery { settings.getProviderById(providerId) } returns provider
        coEvery { imageService.generate(any(), any(), provider) } coAnswers {
            started.send(Unit)
            finish.receive()
            emptyList()
        }
        val manager = MediaGenerationManager(context, dao, storage, settings, imageService, mockk(relaxed = true))
        val original = failedRetryFixture("image-retry", MediaGenTaskEntity.KIND_IMAGE, providerId, modelId)
        dao.upsertTask(original)
        try {
            val attempts = List(12) {
                async { manager.retryTask(original.id, expectedUpdatedAt = original.updatedAt) }
            }.awaitAll()
            assertEquals(listOf(original.id), attempts.filterNotNull())
            withTimeout(5_000) { started.receive() }
            assertEquals(MediaGenTaskEntity.STATUS_RUNNING, dao.getTaskById(original.id)?.status)
            assertEquals(listOf(original.id), dao.observeAllTasks().first().map { it.id })
            finish.send(Unit)

            val failedAgain = withTimeout(5_000) {
                requireNotNull(
                    manager.observeTaskWithAssets(original.id).first {
                        it?.task?.status == MediaGenTaskEntity.STATUS_FAILED && it.task.updatedAt > original.updatedAt
                    },
                ).task
            }
            assertNull(manager.retryTask(original.id, expectedUpdatedAt = original.updatedAt))
            withTimeout(5_000) {
                while (manager.retryTask(original.id, expectedUpdatedAt = failedAgain.updatedAt) == null) delay(10)
                started.receive()
            }
            coVerify(exactly = 2) { imageService.generate(any(), any(), provider) }
            finish.send(Unit)
            withTimeout(5_000) {
                manager.observeTaskWithAssets(original.id).first {
                    it?.task?.status == MediaGenTaskEntity.STATUS_FAILED && it.task.updatedAt > failedAgain.updatedAt
                }
            }
            assertEquals(listOf(original.id), dao.observeAllTasks().first().map { it.id })
        } finally {
            finish.close()
            started.close()
        }
    }

    @Test
    fun retryingAnUnsubmittedVideoKeepsItsLocalNumberAndSavesTheNewRemoteCheckpoint() = runBlocking {
        val providerId = "video-retry-provider"
        val modelId = "fixture-video"
        val provider = ProviderConfig(providerId, providerId, type = ProviderType.OPENAI, apiKey = "fixture")
        val settings: SettingsRepository = mockk()
        val videoService: VideoGenerationService = mockk()
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val reference = VideoTaskReference("provider-retry-number", providerId, "fixture", "https://example.invalid", null)
        coEvery { settings.getProviderById(providerId) } returns provider
        coEvery { videoService.generateVideo(any(), any(), any(), any(), any()) } coAnswers {
            entered.complete(Unit)
            finish.await()
            arg<suspend (VideoTaskReference) -> Unit>(4).invoke(reference)
            Result.failure(IllegalStateException("Fixture poll failed"))
        }
        val manager = MediaGenerationManager(context, dao, storage, settings, mockk(relaxed = true), videoService)
        val request = StudioVideoRequest("fixture", providerId, modelId, duration = 10, submissionPending = false)
        val original = failedRetryFixture("video-retry", MediaGenTaskEntity.KIND_VIDEO, providerId, modelId)
            .copy(paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request))
        dao.upsertTask(original)
        try {
            val attempts = List(8) {
                async { manager.retryTask(original.id, expectedUpdatedAt = original.updatedAt) }
            }.awaitAll()
            assertEquals(listOf(original.id), attempts.filterNotNull())
            withTimeout(5_000) { entered.await() }
            finish.complete(Unit)
            val saved = withTimeout(5_000) {
                requireNotNull(
                    manager.observeTaskWithAssets(original.id).first {
                        it?.task?.status == MediaGenTaskEntity.STATUS_FAILED && it.task.updatedAt > original.updatedAt
                    },
                ).task
            }
            assertEquals(reference.taskId, mediaRemoteVideoId(saved))
            assertEquals(MediaTaskRecovery.QUERY_VIDEO, mediaTaskRecovery(saved))
            assertEquals(listOf(original.id), dao.observeAllTasks().first().map { it.id })
            coVerify(exactly = 1) {
                videoService.generateVideo(any(), match { it.duration == 10 && it.numFrames == 0 }, any(), any(), any())
            }
        } finally {
            finish.complete(Unit)
        }
    }

    @Test
    fun hidingAFailedVideoPreservesItsCheckpointAndRestoringAllowsTheOriginalTaskToResume() = runBlocking {
        val providerId = "restore-test"
        val reference = VideoTaskReference("remote-hidden", providerId, "fixture", "https://example.invalid", null)
        val request = StudioVideoRequest("fixture", providerId, "fixture-video", remoteTask = reference)
        val original = failedRetryFixture("hidden-video", MediaGenTaskEntity.KIND_VIDEO, providerId, request.modelId)
            .copy(paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request), errorMessage = "Fixture poll failed")
        dao.upsertTask(original)
        val provider = ProviderConfig(providerId, providerId, type = ProviderType.OPENAI)
        val settings: SettingsRepository = mockk()
        val service: VideoGenerationService = mockk()
        coEvery { settings.getProviderById(providerId) } returns provider
        coEvery { service.resumeVideo(provider, any(), reference, any(), any()) } returns Result.failure(IllegalStateException("Still offline"))
        val manager = MediaGenerationManager(context, dao, storage, settings, mockk(relaxed = true), service)

        assertTrue(manager.setTaskHidden(original.id, original.updatedAt, hidden = true))
        val hidden = manager.observeHiddenTasks().first().single()
        assertEquals(original, hidden.copy(updatedAt = original.updatedAt, hiddenFromRecent = false))
        assertTrue(manager.observeTasks().first().isEmpty())
        assertEquals(hidden, manager.observeTasksByNumber(reference.taskId).first().single())
        assertNull(manager.retryTask(hidden.id, expectedUpdatedAt = hidden.updatedAt))
        assertEquals(false, manager.setTaskHidden(hidden.id, original.updatedAt, hidden = false))
        coVerify(exactly = 0) { service.resumeVideo(any(), any(), any(), any(), any()) }

        assertTrue(manager.setTaskHidden(hidden.id, hidden.updatedAt, hidden = false))
        val restored = manager.observeTasks().first().single()
        assertEquals(original, restored.copy(updatedAt = original.updatedAt))
        assertTrue(manager.observeHiddenTasks().first().isEmpty())
        assertEquals(restored.id, manager.retryTask(restored.id, expectedUpdatedAt = restored.updatedAt))
        withTimeout(5_000) {
            manager.observeTaskWithAssets(restored.id).first {
                it?.task?.status == MediaGenTaskEntity.STATUS_FAILED && it.task.updatedAt > restored.updatedAt
            }
        }
        assertEquals(false, manager.setTaskHidden(restored.id, restored.updatedAt, hidden = true))
        coVerify(exactly = 1) { service.resumeVideo(provider, any(), reference, any(), any()) }
        coVerify(exactly = 0) { service.generateVideo(any(), any(), any(), any(), any()) }
    }

    private fun failedRetryFixture(id: String, kind: String, provider: String, model: String) = MediaGenTaskEntity(
        id = id,
        kind = kind,
        status = MediaGenTaskEntity.STATUS_FAILED,
        prompt = "fixture",
        providerId = provider,
        modelId = model,
        createdAt = 1L,
        updatedAt = 2L,
    )

    @Test
    fun `uncertain video submission cannot be retried automatically`() = runBlocking {
        val now = System.currentTimeMillis()
        val request = StudioVideoRequest("prompt", "p_vid", "model", submissionPending = true)
        dao.upsertTask(
            MediaGenTaskEntity(
                id = "unknown", kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_RUNNING,
                prompt = request.prompt, providerId = request.providerId, modelId = request.modelId,
                paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request), createdAt = now, updatedAt = now,
            ),
        )
        val videoService: VideoGenerationService = mockk()
        val manager = MediaGenerationManager(context, dao, storage, mockk(relaxed = true), mockk(relaxed = true), videoService)

        assertNull(manager.retryTask("unknown"))
        assertTrue(isVideoSubmissionUncertain(requireNotNull(dao.getTaskById("unknown"))))
        coVerify(exactly = 0) { videoService.generateVideo(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `legacy or unreadable video task without a remote identity is treated as uncertain`() = runBlocking {
        val now = System.currentTimeMillis()
        val legacy = MediaGenTaskEntity(
            id = "legacy", kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_FAILED,
            prompt = "prompt", providerId = "p_vid", modelId = "model",
            paramsJson = """{"prompt":"prompt","providerId":"p_vid","modelId":"model"}""",
            createdAt = now, updatedAt = now,
        )
        assertTrue(isVideoSubmissionUncertain(legacy))
        assertTrue(isVideoSubmissionUncertain(legacy.copy(paramsJson = "invalid")))
        dao.upsertTask(legacy)
        val videoService: VideoGenerationService = mockk()
        val manager = MediaGenerationManager(context, dao, storage, mockk(relaxed = true), mockk(relaxed = true), videoService)

        assertNull(manager.retryTask(legacy.id))
        coVerify(exactly = 0) { videoService.generateVideo(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `saved video task survives manager recreation`() = runBlocking {
        val reference = VideoTaskReference("remote-2", "provider", "fingerprint", "https://example.com", null)
        val settings: SettingsRepository = mockk(relaxed = true)
        val videoService: VideoGenerationService = mockk()
        coEvery { settings.getProviderById("p_vid") } returns ProviderConfig(
            id = "p_vid", displayName = "Vid", type = ProviderType.OPENAI, apiKey = "key",
        )
        coEvery { videoService.generateVideo(any(), any(), any(), any(), any()) } coAnswers {
            arg<suspend (VideoTaskReference) -> Unit>(4).invoke(reference)
            Result.failure(IllegalStateException("interrupted"))
        }
        coEvery { videoService.resumeVideo(any(), any(), any(), any(), any()) } returns Result.failure(IllegalStateException("offline"))
        val first = MediaGenerationManager(context, dao, storage, settings, mockk(relaxed = true), videoService)
        val taskId = first.submitVideoTask(StudioVideoRequest("prompt", "p_vid", "model"))
        repeat(100) {
            if (dao.getTaskById(taskId)?.status == MediaGenTaskEntity.STATUS_RUNNING) delay(20)
        }
        val saved = requireNotNull(dao.getTaskById(taskId))
        assertEquals(reference, AppJson.decodeFromString(StudioVideoRequest.serializer(), saved.paramsJson).remoteTask)

        val second = MediaGenerationManager(context, dao, storage, settings, mockk(relaxed = true), videoService)
        assertEquals(taskId, second.retryTask(taskId))
        repeat(100) {
            if (dao.getTaskById(taskId)?.status == MediaGenTaskEntity.STATUS_RUNNING) delay(20)
        }
        coVerify(exactly = 1) { videoService.generateVideo(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { videoService.resumeVideo(any(), any(), reference, any(), any()) }
    }

    @Test
    fun `retry queries saved video task without submitting another`() = runBlocking {
        val now = System.currentTimeMillis()
        val reference = VideoTaskReference("remote-1", "provider", "fingerprint", "https://example.com", null)
        val request = StudioVideoRequest("prompt", "p_vid", "model", remoteTask = reference)
        dao.upsertTask(
            MediaGenTaskEntity(
                id = "local-1", kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_FAILED,
                prompt = request.prompt, providerId = request.providerId, modelId = request.modelId,
                paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request), createdAt = now, updatedAt = now,
            ),
        )
        val settings: SettingsRepository = mockk(relaxed = true)
        val videoService: VideoGenerationService = mockk()
        coEvery { settings.getProviderById("p_vid") } returns ProviderConfig(
            id = "p_vid", displayName = "Vid", type = ProviderType.OPENAI, apiKey = "key",
        )
        coEvery { videoService.resumeVideo(any(), any(), any(), any(), any()) } returns Result.failure(IllegalStateException("offline"))
        val manager = MediaGenerationManager(context, dao, storage, settings, mockk(relaxed = true), videoService)

        assertEquals("local-1", manager.retryTask("local-1"))
        repeat(50) {
            if (dao.getTaskById("local-1")?.status != MediaGenTaskEntity.STATUS_RUNNING) return@repeat
            delay(20)
        }
        coVerify(exactly = 1) { videoService.resumeVideo(any(), any(), reference, any(), any()) }
        coVerify(exactly = 0) { videoService.generateVideo(any(), any(), any(), any(), any()) }
        assertEquals(MediaGenTaskEntity.STATUS_FAILED, dao.getTaskById("local-1")?.status)
    }

    @Test
    fun `video completion stores asset only while task is running`() = runBlocking {
        val now = System.currentTimeMillis()
        val task = MediaGenTaskEntity(
            id = "atomic-video",
            kind = MediaGenTaskEntity.KIND_VIDEO,
            status = MediaGenTaskEntity.STATUS_RUNNING,
            prompt = "prompt",
            providerId = "provider",
            modelId = "model",
            createdAt = now,
            updatedAt = now,
        )
        val asset = MediaGenAssetEntity(
            id = "asset", taskId = task.id, kind = task.kind, localPath = "video.mp4",
            mimeType = "video/mp4", prompt = task.prompt, providerId = task.providerId,
            modelId = task.modelId, createdAt = now,
        )
        dao.upsertTask(task)
        dao.finishRunningTask(task.id, MediaGenTaskEntity.STATUS_CANCELLED, null, now)

        assertEquals(false, dao.finishRunningTaskWithAssets(task.id, listOf(asset), now))
        assertEquals(MediaGenTaskEntity.STATUS_CANCELLED, dao.getTaskById(task.id)?.status)
        assertTrue(dao.getAllAssets().isEmpty())

        dao.upsertTask(task)
        assertEquals(true, dao.finishRunningTaskWithAssets(task.id, listOf(asset), now))
        assertEquals(MediaGenTaskEntity.STATUS_SUCCEEDED, dao.getTaskById(task.id)?.status)
        assertEquals(listOf(asset.id), dao.getAllAssets().map { it.id })
        assertEquals(0, dao.finishRunningTask(task.id, MediaGenTaskEntity.STATUS_CANCELLED, null, now))
    }

    @Test
    fun `retry after download failure uses saved video URL without querying or resubmitting`() = runBlocking {
        val now = System.currentTimeMillis()
        val videoUrl = "https://example.com/video.mp4"
        val request = StudioVideoRequest("prompt", "p_vid", "model", resultUrl = videoUrl)
        dao.upsertTask(
            MediaGenTaskEntity(
                id = "download-failed", kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_FAILED,
                prompt = request.prompt, providerId = request.providerId, modelId = request.modelId,
                paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request), createdAt = now, updatedAt = now,
            ),
        )
        val settings: SettingsRepository = mockk(relaxed = true)
        val videoService: VideoGenerationService = mockk()
        val download: MediaAssetStorage = mockk()
        coEvery { download.persistVideo(videoUrl, any()) } returns
            StoredMediaFile(localPath = "video.mp4", mimeType = "video/mp4")
        val manager = MediaGenerationManager(context, dao, download, settings, mockk(relaxed = true), videoService)

        assertEquals("download-failed", manager.retryTask("download-failed"))
        withTimeout(5_000) {
            while (dao.getTaskById("download-failed")?.status == MediaGenTaskEntity.STATUS_RUNNING) delay(20)
        }
        assertEquals(MediaGenTaskEntity.STATUS_SUCCEEDED, dao.getTaskById("download-failed")?.status)
        assertEquals(1, dao.getAllAssets().size)
        coVerify(exactly = 0) { settings.getProviderById(any()) }
        coVerify(exactly = 0) { videoService.generateVideo(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { videoService.resumeVideo(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `refreshing an expired download link uses the original remote task`() = runBlocking {
        val now = System.currentTimeMillis()
        val oldUrl = "https://example.com/expired.mp4"
        val newUrl = "https://example.com/renewed.mp4"
        val reference = VideoTaskReference("remote-id", "provider", "fingerprint", "https://example.com", null)
        val request = StudioVideoRequest("prompt", "p_vid", "model", remoteTask = reference, resultUrl = oldUrl)
        val task = MediaGenTaskEntity(
            id = "expired", kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_FAILED,
            prompt = request.prompt, providerId = request.providerId, modelId = request.modelId,
            paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request), createdAt = now, updatedAt = now,
        )
        dao.upsertTask(task)
        val settings: SettingsRepository = mockk()
        coEvery { settings.getProviderById("p_vid") } returns ProviderConfig(
            id = "p_vid", displayName = "Vid", type = ProviderType.OPENAI, apiKey = "key",
        )
        val videoService: VideoGenerationService = mockk()
        coEvery { videoService.resumeVideo(any(), any(), reference, any(), any()) } returns Result.success(newUrl)
        val download: MediaAssetStorage = mockk()
        coEvery { download.persistVideo(newUrl, any()) } returns
            StoredMediaFile(localPath = "renewed.mp4", mimeType = "video/mp4")
        val manager = MediaGenerationManager(context, dao, download, settings, mockk(relaxed = true), videoService)

        assertEquals(task.id, manager.retryTask(task.id, refreshVideoLink = true))
        withTimeout(5_000) {
            while (dao.getTaskById(task.id)?.status == MediaGenTaskEntity.STATUS_RUNNING) delay(20)
        }
        val saved = requireNotNull(dao.getTaskById(task.id))
        val savedRequest = AppJson.decodeFromString(StudioVideoRequest.serializer(), saved.paramsJson)
        assertEquals(MediaGenTaskEntity.STATUS_SUCCEEDED, saved.status)
        assertEquals(newUrl, savedRequest.resultUrl)
        assertEquals(reference, savedRequest.remoteTask)
        assertEquals(newUrl, dao.getAllAssets().single().remoteUrl)
        coVerify(exactly = 0) { download.persistVideo(oldUrl, any()) }
        coVerify(exactly = 0) { videoService.generateVideo(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `tool video with a failed download keeps a task that only retries the download`() = runBlocking {
        val videoUrl = "https://example.com/tool-result.mp4"
        val settings: SettingsRepository = mockk()
        val videoService: VideoGenerationService = mockk()
        val download: MediaAssetStorage = mockk()
        coEvery { download.persistVideo(videoUrl, any()) } returnsMany listOf(
            null,
            StoredMediaFile(localPath = "tool-result.mp4", mimeType = "video/mp4"),
        )
        val manager = MediaGenerationManager(context, dao, download, settings, mockk(relaxed = true), videoService)

        assertEquals(videoUrl, manager.recordExternalVideoResult("prompt", "provider", "model", videoUrl))
        val task = dao.getAllTasks().single()
        assertEquals(MediaGenTaskEntity.SOURCE_TOOL, task.source)
        assertEquals(MediaGenTaskEntity.STATUS_FAILED, task.status)
        assertEquals(MediaTaskRecovery.DOWNLOAD_VIDEO, mediaTaskRecovery(task))
        assertTrue(dao.getAllAssets().isEmpty())

        assertEquals(task.id, manager.retryTask(task.id))
        withTimeout(5_000) {
            while (dao.getTaskById(task.id)?.status == MediaGenTaskEntity.STATUS_RUNNING) delay(20)
        }
        assertEquals(MediaGenTaskEntity.STATUS_SUCCEEDED, dao.getTaskById(task.id)?.status)
        assertEquals(task.id, dao.getAllAssets().single().taskId)
        assertNull(manager.retryTask(task.id))
        coVerify(exactly = 2) { download.persistVideo(videoUrl, any()) }
        coVerify(exactly = 0) { settings.getProviderById(any()) }
        coVerify(exactly = 0) { videoService.generateVideo(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { videoService.resumeVideo(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `chat video saves the task before polling and resumes it with the same local id`() = runBlocking {
        val provider = ProviderConfig(id = "chat-provider", displayName = "Video", type = ProviderType.OPENAI, apiKey = "key")
        val reference = VideoTaskReference("remote", "adapter", "fingerprint", "https://example.com", null)
        val sourceRequest = VideoGenRequest(
            "chat request",
            "model",
            duration = 10,
            resolution = "1080p",
            aspectRatio = "9:16",
            referenceImages = listOf("https://example.com/reference-1.png", "https://example.com/reference-2.png"),
        )
        val settings: SettingsRepository = mockk()
        coEvery { settings.getProviderById(provider.id) } returns provider
        val service: VideoGenerationService = mockk()
        coEvery { service.generateVideo(provider, sourceRequest, any(), any(), any()) } coAnswers {
            val running = dao.getAllTasks().single()
            assertEquals(MediaGenTaskEntity.SOURCE_TOOL, running.source)
            val request = AppJson.decodeFromString(StudioVideoRequest.serializer(), running.paramsJson)
            assertEquals(true, request.submissionPending)
            assertEquals(10, request.duration)
            assertTrue(sourceRequest.referenceImages.none { running.paramsJson.contains(it) })
            arg<suspend (VideoTaskReference) -> Unit>(4).invoke(reference)
            Result.failure(IllegalStateException("offline"))
        }
        val videoUrl = "https://example.com/ready.mp4"
        coEvery { service.resumeVideo(provider, any(), reference, any(), any()) } returns Result.success(videoUrl)
        val download: MediaAssetStorage = mockk()
        coEvery { download.persistVideo(videoUrl, any()) } returns StoredMediaFile("ready.mp4", mimeType = "video/mp4")

        val first = MediaGenerationManager(context, dao, download, settings, mockk(relaxed = true), service)
        val result = first.generateToolVideo(provider, sourceRequest)
        assertEquals(MediaTaskRecovery.QUERY_VIDEO, result.recovery)
        assertNull(result.localUri)
        val reopened = MediaGenerationManager(context, dao, download, settings, mockk(relaxed = true), service)
        assertEquals(result.taskId, reopened.retryTask(result.taskId))
        val found = withTimeout(5_000) {
            reopened.observeTaskWithAssets(result.taskId).first { it?.task?.status == MediaGenTaskEntity.STATUS_SUCCEEDED }
        }
        assertEquals(result.taskId, requireNotNull(found).assets.single().taskId)
        coVerify(exactly = 1) { service.generateVideo(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { service.resumeVideo(provider, any(), reference, any(), any()) }
    }

    @Test
    fun `workflow video resumes the original provider job and rejects a replacement request`() = runBlocking {
        val owner = WorkflowMediaOwner("origin-session", "automation-step")
        val provider = ProviderConfig(id = "workflow-video", displayName = "Video", type = ProviderType.OPENAI)
        val request = VideoGenRequest("workflow clip", "model")
        val reference = VideoTaskReference("remote-workflow", "adapter", "fingerprint", "https://example.com", null)
        val service: VideoGenerationService = mockk()
        coEvery { service.generateVideo(provider, request, any(), any(), any()) } coAnswers {
            assertEquals(MediaGenTaskEntity.SOURCE_WORKFLOW, dao.getAllTasks().single().source)
            arg<suspend (VideoTaskReference) -> Unit>(4).invoke(reference)
            Result.failure(IllegalStateException("offline"))
        }
        val url = "https://example.com/workflow.mp4"
        coEvery { service.resumeVideo(provider, request, reference, any(), any()) } returns Result.success(url)
        val files: MediaAssetStorage = mockk()
        coEvery { files.persistVideo(url, any()) } returns StoredMediaFile("workflow.mp4", mimeType = "video/mp4")
        val first = MediaGenerationManager(context, dao, files, mockk(), mockk(), service)
        assertNull(first.generateWorkflowVideo(owner, provider, request) { false })
        assertTrue(dao.getAllTasks().isEmpty())
        val interrupted = requireNotNull(first.generateWorkflowVideo(owner, provider, request) { true })
        val id = owner.mediaTaskId(MediaGenTaskEntity.KIND_VIDEO)
        assertEquals(id, interrupted.task.id)
        assertTrue(canResumeWorkflowMedia(interrupted.task))

        val reopened = MediaGenerationManager(context, dao, files, mockk(), mockk(), service)
        assertNull(reopened.generateWorkflowVideo(owner, provider, request.copy(prompt = "replacement")) { true })
        val completed = requireNotNull(reopened.generateWorkflowVideo(owner, provider, request) { true })
        assertEquals(id, completed.assets.single().taskId)
        assertEquals(completed, reopened.generateWorkflowVideo(owner, provider, request) { true })
        coVerify(exactly = 1) { service.generateVideo(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { service.resumeVideo(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { files.persistVideo(url, any()) }
    }

    @Test
    fun `dismissing a workflow video with unknown submission does not allow resubmission`() = runBlocking {
        val owner = WorkflowMediaOwner("conversation", "step")
        val provider = ProviderConfig(id = "workflow-video", displayName = "Video", type = ProviderType.OPENAI)
        val request = VideoGenRequest("clip", "model")
        val service: VideoGenerationService = mockk()
        coEvery { service.generateVideo(provider, request, any(), any(), any()) } returns Result.failure(IllegalStateException("uncertain"))
        val manager = MediaGenerationManager(context, dao, storage, mockk(), mockk(), service)
        val first = requireNotNull(manager.generateWorkflowVideo(owner, provider, request) { true })
        assertTrue(isVideoSubmissionUncertain(first.task))
        manager.deleteTask(first.task.id)
        assertTrue(dao.observeAllTasks().first().isEmpty())
        val second = requireNotNull(manager.generateWorkflowVideo(owner, provider, request) { true })
        assertEquals(MediaGenTaskEntity.STATUS_DISMISSED, second.task.status)
        assertNull(manager.retryTask(first.task.id))
        coVerify(exactly = 1) { service.generateVideo(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `stopping chat video retains a late remote reference for later query`() = runBlocking {
        val provider = ProviderConfig(id = "chat-provider", displayName = "Video", type = ProviderType.OPENAI)
        val reference = VideoTaskReference("late-remote", "adapter", "fingerprint", "https://example.com", null)
        val responseStarted = CompletableDeferred<String>()
        val finishResponse = CompletableDeferred<Unit>()
        val service: VideoGenerationService = mockk()
        coEvery { service.generateVideo(any(), any(), any(), any(), any()) } coAnswers {
            val submitted = arg<suspend (VideoTaskReference) -> Unit>(4)
            withContext(NonCancellable) {
                responseStarted.complete(dao.getAllTasks().single().id)
                finishResponse.await()
                submitted(reference)
            }
            Result.failure(IllegalStateException("stopped"))
        }
        val manager = MediaGenerationManager(context, dao, storage, mockk(), mockk(relaxed = true), service)
        val executing = async { manager.generateToolVideo(provider, VideoGenRequest("prompt", "model")) }
        try {
            val taskId = withTimeout(5_000) { responseStarted.await() }
            assertTrue(manager.cancelTask(taskId))
            assertEquals(MediaGenTaskEntity.STATUS_CANCELLED, dao.getTaskById(taskId)?.status)
            assertEquals(false, manager.cancelTask(taskId))
            finishResponse.complete(Unit)
            val result = withTimeout(5_000) { executing.await() }
            assertEquals(MediaGenTaskEntity.STATUS_CANCELLED, result.status)
            assertEquals(MediaTaskRecovery.QUERY_VIDEO, result.recovery)
            val task = requireNotNull(dao.getTaskById(taskId))
            assertEquals(reference, AppJson.decodeFromString(StudioVideoRequest.serializer(), task.paramsJson).remoteTask)
        } finally {
            finishResponse.complete(Unit)
        }
    }

    @Test
    fun `init marks stale QUEUED and RUNNING tasks as FAILED`() = runBlocking {
        val now = System.currentTimeMillis()
        dao.upsertTask(
            MediaGenTaskEntity(
                id = "stale_1",
                kind = MediaGenTaskEntity.KIND_VIDEO,
                status = MediaGenTaskEntity.STATUS_RUNNING,
                prompt = "stale",
                providerId = "p1",
                modelId = "m1",
                createdAt = now,
                updatedAt = now,
            ),
        )
        MediaGenerationManager(
            context = context,
            dao = dao,
            storage = storage,
            settings = mockk(relaxed = true),
            imageService = mockk(relaxed = true),
            videoGenerationService = mockk(relaxed = true),
        )
        delay(200)
        val restored = dao.getTaskById("stale_1")
        assertNotNull(restored)
        assertEquals(MediaGenTaskEntity.STATUS_FAILED, restored?.status)
    }

    @Test
    fun `submitImageTask persists task, local PNG asset, and toggles favorite`() = runBlocking {
        val settings: SettingsRepository = mockk(relaxed = true)
        val imageService: ImageService = mockk()
        val provider = ProviderConfig(
            id = "p_img",
            displayName = "Img",
            type = ProviderType.OPENAI,
            apiKey = "sk-test",
            // 生产里 providersFlow 会用统一能力注册表补齐输出模态；这里直接给出，
            // 否则显式选择的模型会被判成"不能出图"。
            models = listOf(
                Model(
                    id = "gpt-image-1",
                    name = "GPT Image",
                    providerId = "p_img",
                    outputModalities = setOf("text", "image"),
                ),
            ),
        )
        coEvery { settings.getProviderById("p_img") } returns provider
        val pngBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        coEvery { imageService.generate(any(), any(), any()) } returns listOf("data:image/png;base64,$pngBase64")

        val manager = MediaGenerationManager(
            context = context,
            dao = dao,
            storage = storage,
            settings = settings,
            imageService = imageService,
            videoGenerationService = mockk(relaxed = true),
        )
        val taskId = manager.submitImageTask(
            StudioImageRequest(
                prompt = "minimal pixel",
                providerId = "p_img",
                modelId = "gpt-image-1",
            ),
        )
        // Wait for background IO coroutine completion
        var attempts = 0
        while (dao.getTaskById(taskId)?.status == MediaGenTaskEntity.STATUS_RUNNING && attempts < 50) {
            delay(50)
            attempts++
        }
        val task = dao.getTaskById(taskId)
        assertEquals(MediaGenTaskEntity.STATUS_SUCCEEDED, task?.status)

        val assets = manager.observeAssets().first()
        assertEquals(1, assets.size)
        val asset = assets.first()
        assertTrue(File(asset.localPath).exists())

        manager.toggleFavorite(asset.id)
        assertEquals(true, dao.getAssetById(asset.id)?.favorite)

        manager.deleteAsset(asset.id)
        assertTrue(manager.observeAssets().first().isEmpty())
    }

    @Test
    fun studioRetriesOnlyMissingDownloadsAndKeepsThePublishedFavorite() = runBlocking {
        val provider = ProviderConfig(
            id = "studio-download",
            displayName = "Studio",
            type = ProviderType.OPENAI,
            apiKey = "fixture",
            models = listOf(
                Model(
                    id = "gpt-image-1",
                    name = "Image",
                    providerId = "studio-download",
                    outputModalities = setOf("image"),
                ),
            ),
        )
        val settings = mockk<SettingsRepository>()
        val service = mockk<ImageService>()
        val files = mockk<MediaAssetStorage>()
        val first = "https://first.invalid/image"
        val second = "https://second.invalid/image"
        coEvery { settings.getProviderById(provider.id) } returns provider
        coEvery { service.generate(any(), any(), provider) } returns listOf(first, second)
        coEvery { files.persistStudioImage(first, any()) } returns
            StudioImageWrite.Saved(StoredMediaFile("first.png", mimeType = "image/png"))
        coEvery { files.persistStudioImage(second, any()) } returnsMany listOf(
            StudioImageWrite.RetryDownload, StudioImageWrite.Saved(StoredMediaFile("second.png", mimeType = "image/png")),
        )
        val manager = MediaGenerationManager(context, dao, files, settings, service, mockk())
        val taskId = manager.submitImageTask(StudioImageRequest("fixture", provider.id, "gpt-image-1", n = 2))
        val partial = withTimeout(5_000) {
            requireNotNull(manager.observeTaskWithAssets(taskId).first { it?.task?.status == MediaGenTaskEntity.STATUS_FAILED })
        }
        val asset = partial.assets.single()
        manager.toggleFavorite(asset.id)
        assertEquals(MediaTaskRecovery.IMAGE_LINK_UNAVAILABLE, mediaTaskRecovery(partial.task))
        assertTrue(!partial.task.paramsJson.contains(second))
        withTimeout(5_000) {
            while (manager.retryTask(taskId, expectedUpdatedAt = partial.task.updatedAt) == null) delay(10)
        }
        val finished = withTimeout(5_000) {
            requireNotNull(manager.observeTaskWithAssets(taskId).first { it?.task?.status == MediaGenTaskEntity.STATUS_SUCCEEDED })
        }
        assertEquals(2, finished.assets.size)
        assertTrue(finished.assets.single { it.id == asset.id }.favorite)
        coVerify(exactly = 1) { files.persistStudioImage(first, any()) }
        coVerify(exactly = 2) { files.persistStudioImage(second, any()) }
        coVerify(exactly = 1) { service.generate(any(), any(), provider) }
    }

    @Test
    fun studioSeparatesTransientDownloadsFromExpiredLinksAndInvalidImages() = runBlocking {
        SsrfGuard.setResolverForTest { arrayOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }
        try {
            var requests = 0
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val builder = Response.Builder().request(chain.request())
                    .protocol(Protocol.HTTP_1_1).message("Fixture")
                when (++requests) {
                    1 -> builder.code(503).body(ByteArray(0).toResponseBody())
                    2 -> builder.code(403).body(ByteArray(0).toResponseBody())
                    else -> builder.code(200).body("<html>Not an image</html>".toResponseBody())
                }.build()
            }.build()
            val store = MediaAssetStorage(context, client)
            val source = "https://result.invalid/image"
            assertEquals(StudioImageWrite.RetryDownload, store.persistStudioImage(source, "transient"))
            assertEquals(StudioImageWrite.Unavailable, store.persistStudioImage(source, "expired"))
            assertEquals(StudioImageWrite.Unavailable, store.persistStudioImage(source, "invalid"))
            assertTrue(File(context.filesDir, "media_studio/images").listFiles().orEmpty().isEmpty())
            assertEquals(3, requests)
        } finally {
            SsrfGuard.resetForTest()
        }
    }

    @Test
    fun tenImagesRetryOnlyTheOneFailedDownloadWithoutAnotherPaidRequest() = runBlocking {
        val provider = ProviderConfig(
            id = "batch", displayName = "Batch", type = ProviderType.OPENAI, apiKey = "fixture",
            models = listOf(Model(id = "gpt-image-1", name = "Image", providerId = "batch", outputModalities = setOf("image"))),
        )
        val settings = mockk<SettingsRepository>()
        val service = mockk<ImageService>()
        val files = mockk<MediaAssetStorage>()
        val urls = List(10) { "https://example.invalid/image/$it" }
        coEvery { settings.getProviderById(provider.id) } returns provider
        coEvery { service.generate(any(), any(), provider) } returns urls
        urls.forEachIndexed { index, source ->
            val saved = StudioImageWrite.Saved(StoredMediaFile("$index.png", mimeType = "image/png"))
            if (index == 4) {
                coEvery { files.persistStudioImage(source, any()) } returnsMany listOf(StudioImageWrite.RetryDownload, saved)
            } else {
                coEvery { files.persistStudioImage(source, any()) } returns saved
            }
        }
        val manager = MediaGenerationManager(context, dao, files, settings, service, mockk())
        val id = manager.submitImageTask(StudioImageRequest("fixture", provider.id, "gpt-image-1", n = 10))
        val partial = withTimeout(5_000) {
            requireNotNull(manager.observeTaskWithAssets(id).first { it?.task?.status == MediaGenTaskEntity.STATUS_FAILED })
        }
        assertEquals(9, partial.assets.size)
        val finished = withTimeout(5_000) {
            while (manager.retryTask(id, expectedUpdatedAt = partial.task.updatedAt) == null) delay(10)
            requireNotNull(manager.observeTaskWithAssets(id).first { it?.task?.status == MediaGenTaskEntity.STATUS_SUCCEEDED })
        }
        assertEquals(10, finished.assets.size)
        assertTrue(finished.assets.map { it.id }.containsAll(partial.assets.map { it.id }))
        coVerify(exactly = 1) { service.generate(any(), any(), provider) }
        urls.forEachIndexed { index, source ->
            coVerify(exactly = if (index == 4) 2 else 1) { files.persistStudioImage(source, any()) }
        }
    }

    @Test
    fun interruptedBatchCannotRegenerateOrReplaceItsOriginalReceipt() = runBlocking {
        val service = mockk<ImageService>()
        val manager = MediaGenerationManager(context, dao, storage, mockk(), service, mockk())
        val request = StudioImageRequest("fixture", "fixture", "model", n = 10, imageRequestInterrupted = true)
        val task = failedRetryFixture("interrupted-batch", MediaGenTaskEntity.KIND_IMAGE, request.providerId, request.modelId)
            .copy(
                source = MediaGenTaskEntity.SOURCE_STUDIO,
                paramsJson = AppJson.encodeToString(StudioImageRequest.serializer(), request),
            )
        dao.upsertTask(task)
        assertEquals(MediaTaskRecovery.SUBMISSION_UNCERTAIN, mediaTaskRecovery(task))
        assertNull(manager.retryTask(task.id, expectedUpdatedAt = task.updatedAt))
        assertEquals(task, dao.getTaskById(task.id))
        coVerify(exactly = 0) { service.generate(any(), any(), any()) }
    }

    @Test
    fun studioResultReceiptWithoutDownloadLinksCannotRegenerate() = runBlocking {
        val service = mockk<ImageService>()
        val manager = MediaGenerationManager(context, dao, storage, mockk(), service, mockk())
        val task = failedRetryFixture("expired-images", MediaGenTaskEntity.KIND_IMAGE, "fixture", "gpt-image-1")
            .copy(
                source = MediaGenTaskEntity.SOURCE_STUDIO,
                paramsJson = AppJson.encodeToString(
                    StudioImageRequest.serializer(),
                    StudioImageRequest("fixture", "fixture", "gpt-image-1", receivedImageCount = 2),
                ),
            )
        dao.upsertTask(task)
        assertNull(manager.retryTask(task.id, expectedUpdatedAt = task.updatedAt))
        coVerify(exactly = 0) { service.generate(any(), any(), any()) }
    }

    @Test
    fun `workflow image reuses one generation and reads only the published asset bytes`() = runBlocking {
        val owner = WorkflowMediaOwner("conversation", "step")
        val provider = ProviderConfig(
            id = "workflow-image",
            displayName = "Image",
            type = ProviderType.OPENAI,
            apiKey = "test-key",
            models = listOf(
                Model(
                    id = "gpt-image-1",
                    name = "Image",
                    providerId = "workflow-image",
                    outputModalities = setOf("text", "image"),
                ),
            ),
        )
        val request = StudioImageRequest("a pixel", provider.id, "gpt-image-1")
        val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        val imageService: ImageService = mockk()
        val settings: SettingsRepository = mockk()
        coEvery { settings.getProviderById(provider.id) } returns provider
        coEvery { imageService.generate(any(), any(), provider) } returns listOf("data:image/png;base64,$png")
        val manager = MediaGenerationManager(context, dao, storage, settings, imageService, mockk())
        val one = async { manager.generateWorkflowImage(owner, request) { true } }
        val two = async { manager.generateWorkflowImage(owner, request) { true } }
        val first = requireNotNull(one.await())
        assertEquals(first, two.await())
        val asset = first.assets.single()
        val bytes = requireNotNull(manager.readWorkflowAsset(asset, 1_024))
        assertEquals(ReviewedMediaFormat.PNG, bytes.format)
        assertTrue(bytes.bytes.contentEquals(java.util.Base64.getDecoder().decode(png)))
        assertNull(manager.readWorkflowAsset(asset, 4))
        assertNull(manager.readWorkflowAsset(asset.copy(id = "different-asset"), 1_024))
        assertNull(manager.readWorkflowAsset(asset.copy(kind = MediaGenTaskEntity.KIND_VIDEO, mimeType = "video/mp4"), 1_024))
        assertTrue(owner.copy(sessionId = "other").mediaTaskId(MediaGenTaskEntity.KIND_IMAGE) != asset.taskId)
        coVerify(exactly = 1) { imageService.generate(any(), any(), provider) }
    }

    @Test
    fun cancelledDownloadBatchKeepsAcceptedLinksAndRetryOnlyDownloads() = runBlocking {
        val provider = ProviderConfig(
            id = "batch-cancel", displayName = "Batch", type = ProviderType.OPENAI, apiKey = "fixture",
            models = listOf(Model(id = "gpt-image-1", name = "Image", providerId = "batch-cancel", outputModalities = setOf("image"))),
        )
        val settings = mockk<SettingsRepository>()
        val service = mockk<ImageService>()
        val files = mockk<MediaAssetStorage>()
        val urls = List(3) { "https://example.invalid/cancel/$it" }
        coEvery { settings.getProviderById(provider.id) } returns provider
        coEvery { service.generate(any(), any(), provider) } returns urls
        val blocked = CompletableDeferred<Unit>()
        val enteredSecond = CompletableDeferred<Unit>()
        val secondCalls = java.util.concurrent.atomic.AtomicInteger()
        coEvery { files.persistStudioImage(urls[0], any()) } returns
            StudioImageWrite.Saved(StoredMediaFile("0.png", mimeType = "image/png"))
        coEvery { files.persistStudioImage(urls[1], any()) } coAnswers {
            if (secondCalls.incrementAndGet() == 1) {
                enteredSecond.complete(Unit)
                blocked.await()
            }
            StudioImageWrite.Saved(StoredMediaFile("1.png", mimeType = "image/png"))
        }
        coEvery { files.persistStudioImage(urls[2], any()) } returns
            StudioImageWrite.Saved(StoredMediaFile("2.png", mimeType = "image/png"))
        val manager = MediaGenerationManager(context, dao, files, settings, service, mockk(relaxed = true))
        val id = manager.submitImageTask(StudioImageRequest("fixture", provider.id, "gpt-image-1", n = 3))
        withTimeout(5_000) { enteredSecond.await() }
        assertTrue(manager.cancelTask(id))
        val cancelled = withTimeout(5_000) {
            requireNotNull(manager.observeTaskWithAssets(id).first { it?.task?.status == MediaGenTaskEntity.STATUS_CANCELLED }).task
        }
        assertTrue(id in manager.imageDownloadTasks.value)
        assertEquals(MediaTaskRecovery.DOWNLOAD_IMAGES, mediaTaskRecovery(cancelled, canDownloadImages = true))
        assertEquals(id, manager.retryTask(id, expectedUpdatedAt = cancelled.updatedAt))
        withTimeout(5_000) {
            requireNotNull(manager.observeTaskWithAssets(id).first { it?.task?.status == MediaGenTaskEntity.STATUS_SUCCEEDED })
        }
        assertEquals(3, dao.getAllAssets().size)
        coVerify(exactly = 1) { service.generate(any(), any(), provider) }
    }

    @Test
    fun `cancelTask marks running video task CANCELLED`() = runBlocking {
        val settings: SettingsRepository = mockk(relaxed = true)
        val videoService: VideoGenerationService = mockk()
        val gate = CompletableDeferred<Result<String>>()
        coEvery { settings.getProviderById("p_vid") } returns ProviderConfig(
            id = "p_vid",
            displayName = "Vid",
            type = ProviderType.OPENAI,
            apiKey = "sk-test",
        )
        coEvery { videoService.generateVideo(any(), any(), any(), any(), any()) } coAnswers { gate.await() }

        val manager = MediaGenerationManager(
            context = context,
            dao = dao,
            storage = storage,
            settings = settings,
            imageService = mockk(relaxed = true),
            videoGenerationService = videoService,
        )
        val taskId = manager.submitVideoTask(
            StudioVideoRequest(
                prompt = "flying car",
                providerId = "p_vid",
                modelId = "sora-2",
            ),
        )
        delay(100)
        manager.cancelTask(taskId)
        delay(150)
        assertEquals(MediaGenTaskEntity.STATUS_CANCELLED, dao.getTaskById(taskId)?.status)
    }
}
