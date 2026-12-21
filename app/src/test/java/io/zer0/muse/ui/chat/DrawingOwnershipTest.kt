package io.zer0.muse.ui.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.ai.image.ImageGenParams
import io.zer0.ai.image.ImageService
import io.zer0.muse.R
import io.zer0.muse.data.ImageGenConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DrawingOwnershipTest {
    private class Access(override val coroutineScope: CoroutineScope) : ChatStateAccessor {
        override var snapshot = ChatUiState().copy(currentSessionId = "A")
        override var messagesSnapshot = emptyList<UIMessage>()
        override fun update(transform: (ChatUiState) -> ChatUiState) {
            snapshot = transform(snapshot)
        }
        override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) {
            messagesSnapshot = transform(messagesSnapshot)
        }
    }

    @Test
    fun ownerSwitchClearsDrawingAndImportKeepsTheLatestControls() {
        val old = ChatUiState().copy(currentSessionId = "A").copy(
            isDrawMode = true,
            imageGenParams = ImageGenParams(size = "16:9", n = 3, quality = "hd").withImportedReference("private"),
        )
        assertEquals(3, old.imageGenParams.n)
        assertEquals("hd", old.imageGenParams.quality)
        assertEquals("16:9", old.imageGenParams.size)
        val next = old.copy(currentSessionId = "B")
        assertFalse(next.isDrawMode)
        assertNull(next.imageGenParams.referenceImageUri)
        assertEquals(ImageGenParams(), next.imageGenParams)
        assertTrue(DrawingOwner("A", "one") != DrawingOwner("A", "two"))
    }

    @Test
    fun drawingRejectsOrdinaryAttachmentsAndEmptyPrompts() {
        assertFalse(canSubmitDrawing("", 1, 0))
        assertFalse(canSubmitDrawing("draw", 1, 0))
        assertFalse(canSubmitDrawing("draw", 0, 1))
        assertFalse(canSubmitDrawing(" ", 0, 0))
        assertTrue(canSubmitDrawing("draw", 0, 0))
    }

    @Test
    fun failureLeavesAnnotationRetryableAndLimitsAreExplicit() = runBlocking {
        var visible = listOf("source")
        val publish: (List<String>) -> Boolean = {
            visible = it
            true
        }
        assertFalse(storeAnnotationCopy(visible, "copy", { false }, publish))
        assertEquals(listOf("source"), visible)
        assertTrue(storeAnnotationCopy(visible, "copy", { true }, publish))
        assertEquals(listOf("source", "copy"), visible)
        assertEquals(0, annotationLimit(63, 511))
        assertEquals(R.string.media_annotation_full, annotationLimit(64, 0))
        assertEquals(R.string.media_annotation_long, annotationLimit(1, 512))
    }

    @Test
    fun stoppingOneDrawingDropsLateResultsAndAllowsANewRequest() = runBlocking {
        val access = Access(this)
        val repository = mockk<SessionRepository>(relaxed = true)
        val service = mockk<ImageService>()
        val settings = mockk<SettingsRepository>()
        val provider = ProviderConfig("fixture", "fixture", type = ProviderType.OPENAI, apiKey = "fixture")
        coEvery { settings.get() } returns provider
        every { settings.providersFlow } returns flowOf(listOf(provider))
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        coEvery { service.generate("first", any(), provider) } coAnswers {
            started.complete(Unit)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { finish.await() }
            listOf("late")
        }
        coEvery { service.generate("second", any(), provider) } returns listOf("new")
        val coordinator = ImageGenCoordinator(
            access,
            service,
            settings,
            repository,
            mockk(),
            mockk(),
            ApplicationProvider.getApplicationContext<Context>(),
        )
        val owner = DrawingOwner("A", "branch")
        fun draw(prompt: String) = coordinator.generateImage(
            prompt, owner, null, ImageGenParams(), ImageGenConfig(provider.id, "gpt-image-1"),
            isCurrent = { true },
            submit = { user ->
                access.messagesSnapshot = access.messagesSnapshot + user
                CompletableDeferred(true)
            },
            rebuild = {},
            addError = { _, message -> error(message) },
        )
        draw("first")
        try {
            withTimeout(5000) { started.await() }
            assertTrue(coordinator.cancelImageGeneration(owner))
            assertTrue(coordinator.drawings.value.isEmpty())
            draw("second")
        } finally {
            finish.complete(Unit)
        }
        withTimeout(5000) { coordinator.drawings.first { it.isEmpty() } }
        assertEquals(listOf("new"), access.messagesSnapshot.last().imageUrls)
        coVerify(exactly = 1) { repository.saveDrawingReply("A", any(), any(), any()) }
        Unit
    }

    @Test
    fun lateReplyUsesOriginalParametersAndWritesOnlyToA() = runBlocking {
        val access = Access(this)
        val repository = mockk<SessionRepository>(relaxed = true)
        val service = mockk<ImageService>()
        val settings = mockk<SettingsRepository>()
        val provider = ProviderConfig("fixture", "fixture", type = ProviderType.OPENAI, apiKey = "fixture")
        coEvery { settings.get() } returns provider
        every { settings.providersFlow } returns flowOf(listOf(provider))
        val started = CompletableDeferred<ImageGenParams>()
        val finish = CompletableDeferred<List<String>>()
        coEvery { service.generate(any(), any(), provider) } coAnswers {
            started.complete(secondArg<ImageGenParams>())
            finish.await()
        }
        val coordinator = ImageGenCoordinator(
            access,
            service,
            settings,
            repository,
            mockk(),
            mockk(),
            ApplicationProvider.getApplicationContext<Context>(),
        )
        val owner = DrawingOwner("A", "branch")
        val request = ImageGenParams(model = "gpt-image-1", n = 2, referenceImageUri = "A-image")
        val config = ImageGenConfig(providerId = provider.id, modelId = request.model)
        fun launchDrawing() = coordinator.generateImage(
            "prompt", owner, "parent", request, config,
            isCurrent = { access.snapshot.currentSessionId == "A" },
            submit = { user ->
                access.messagesSnapshot = listOf(user)
                CompletableDeferred(true)
            },
            rebuild = { error("B must not be rebuilt") },
            addError = { _, message -> error(message) },
        )
        launchDrawing()
        launchDrawing()
        assertEquals(request, withTimeout(5000) { started.await() })
        val question = access.messagesSnapshot.single()
        assertEquals("parent", question.parentMessageId)
        access.snapshot = access.snapshot.copy(currentSessionId = "B").copy(imageGenParams = request.withImportedReference("B-image"))
        access.messagesSnapshot = emptyList()
        assertFalse(coordinator.cancelImageGeneration(DrawingOwner("B", "branch")))
        finish.complete(listOf("result"))
        withTimeout(5000) { coordinator.drawings.first { it.isEmpty() } }
        assertEquals("B-image", access.snapshot.imageGenParams.referenceImageUri)
        assertTrue(access.messagesSnapshot.isEmpty())
        coVerify(exactly = 1) { service.generate(any(), request, provider) }
        coVerify(exactly = 1) {
            repository.saveDrawingReply(
                "A",
                question.id.toString(),
                match {
                    it.parentGroupId == question.id.toString() && it.imageUrls == listOf("result")
                },
                owner.generation,
            )
        }
        Unit
    }
}
