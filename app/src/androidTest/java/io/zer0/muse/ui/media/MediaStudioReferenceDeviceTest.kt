package io.zer0.muse.ui.media

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.ImageGenConfig
import io.zer0.muse.data.VideoGenConfig
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.StudioImageRequest
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MediaStudioReferenceDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun switchingModelsKeepsTheReferenceUntilTheUserRemovesItAndSubmitsOnlyVisibleOptions() {
        val context = compose.activity
        val image = File.createTempFile("studio-reference-test-", ".png", context.cacheDir)
        val picker = ReferencePicker()
        val submitted = CopyOnWriteArrayList<StudioImageRequest>()
        val finishFirst = CompletableDeferred<Unit>()
        val providerId = "studio-reference-fixture"
        val provider = ProviderConfig(
            id = providerId,
            displayName = "Reference fixture",
            type = ProviderType.OPENAI,
            apiKey = "fixture",
            models = listOf("gpt-image-1.5", "dall-e-3").map { Model(it, providerId = providerId, outputModalities = setOf("image")) },
        )
        try {
            val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
            try {
                image.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val picked = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", image)
            val state = StateRestorationTester(compose)
            state.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MuseTheme {
                        MediaStudioImageTab(
                            providers = listOf(provider),
                            defaults = ImageGenConfig(
                                providerId = providerId,
                                modelId = "gpt-image-1.5",
                                quality = "medium",
                                n = 3,
                                size = "1536x1024",
                                responseFormat = "b64_json",
                            ),
                            activeProviderId = providerId,
                            activeTasks = emptyList(),
                            prefillRequest = null,
                            onConsumePrefill = {},
                            onOpenMediaSettings = {},
                            onSubmit = {
                                submitted.add(it)
                                if (submitted.size == 1) finishFirst.await()
                                "fixture-task"
                            },
                            onCancelTask = { false },
                            scope = rememberCoroutineScope(),
                        )
                    }
                }
            }
            compose.onNode(hasSetTextAction()).performTextReplacement("Reference import fixture")
            tap(context.getString(R.string.media_studio_reference_pick))
            compose.waitUntil(10_000) { picker.request.get() != null }
            compose.runOnIdle { picker.deliver(picked) }
            val remove = hasContentDescription(context.getString(R.string.media_studio_reference_clear))
            compose.waitUntil(10_000) { compose.onAllNodes(remove).fetchSemanticsNodes().isNotEmpty() }
            state.emulateSavedInstanceStateRestore()
            compose.onNode(remove).performScrollTo().assertIsDisplayed()

            val submit = context.getString(R.string.media_studio_submit_image)
            tap("dall-e-3")
            compose.onNodeWithText(context.getString(R.string.media_studio_reference_choose_supported_model))
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(submit).performScrollTo().assertIsNotEnabled()
            assertTrue(submitted.isEmpty())

            tap("gpt-image-1.5")
            tap(submit)
            compose.waitForIdle()
            assertTrue(submitted.isEmpty())
            compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
            assertTrue(submitted.isEmpty())
            tap(submit)
            compose.onNodeWithText(context.getString(R.string.ui107_media_submit_generation)).performClick()
            compose.waitUntil(10_000) { submitted.size == 1 }
            compose.onNodeWithText(submit).assertIsNotEnabled()
            val first = submitted.first()
            assertEquals("gpt-image-1.5", first.modelId)
            assertEquals("1536x1024", first.size)
            assertEquals("medium", first.quality)
            assertEquals("", first.style)
            assertEquals(3, first.n)
            assertEquals("b64_json", first.responseFormat)
            val reference = Uri.parse(requireNotNull(submitted.last().referenceImageUri))
            assertEquals("file", reference.scheme)
            val staged = File(requireNotNull(reference.path))
            assertTrue(staged.isFile && staged.parentFile?.name == "media-reference-drafts")
            try {
                finishFirst.complete(Unit)
                tap("dall-e-3")
                compose.onNode(remove).performScrollTo().performClick()
                tap(submit)
                compose.onNodeWithText(context.getString(R.string.ui107_media_submit_generation)).performClick()
                compose.waitUntil(10_000) { submitted.size == 2 }
                val second = submitted.last()
                assertEquals("dall-e-3", second.modelId)
                assertEquals("1024x1024", second.size)
                assertEquals("standard", second.quality)
                assertEquals("vivid", second.style)
                assertEquals(1, second.n)
                assertNull(second.referenceImageUri)
            } finally {
                staged.delete()
            }
        } finally {
            finishFirst.complete(Unit)
            image.delete()
        }
    }

    @Test
    fun anUnavailableVideoProviderRequiresSelectionAndAdapterOptionsMatchTheRequest() {
        val context = compose.activity
        val submitted = CopyOnWriteArrayList<StudioVideoRequest>()
        val genericId = "generic-video-fixture"
        val agnesId = "agnes-fixture"
        val generic = ProviderConfig(
            id = genericId,
            displayName = "Generic fixture",
            type = ProviderType.OPENAI,
            apiKey = "fixture",
            models = listOf(Model("video-fixture", providerId = genericId, supportsVideo = true)),
        )
        val agnes = generic.copy(
            id = agnesId,
            displayName = "Agnes fixture",
            specId = "agnes",
            models = generic.models.map { it.copy(providerId = agnesId) },
        )
        compose.setContent {
            MuseTheme {
                MediaStudioVideoTab(
                    providers = listOf(generic, agnes),
                    defaults = VideoGenConfig(providerId = "removed-provider", duration = 7, resolution = "1440p"),
                    activeTasks = emptyList(), prefillRefUri = null, onConsumePrefillRef = {}, onOpenMediaSettings = {},
                    onSubmit = {
                        submitted.add(it)
                        "fixture-video-task"
                    }, onCancelTask = { false },
                    scope = rememberCoroutineScope(),
                )
            }
        }
        val submit = context.getString(R.string.media_studio_submit_video)
        compose.onNode(hasSetTextAction()).performTextReplacement("Video form fixture")
        compose.onNodeWithText(context.getString(R.string.media_creation_reselect_provider)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(submit).performScrollTo().assertIsNotEnabled()

        tap(generic.displayName)
        tap(context.getString(R.string.media_studio_show_parameters))
        val savedDuration = context.getString(R.string.media_studio_video_seconds, 7)
        compose.onNode(hasText(savedDuration) and isSelected()).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("1440p") and isSelected()).performScrollTo().assertIsDisplayed()
        tap(submit)
        compose.onNodeWithText(context.getString(R.string.ui107_media_submit_generation)).performClick()
        compose.waitUntil(10_000) { submitted.size == 1 }
        assertEquals(generic.id, submitted[0].providerId)
        assertEquals(7, submitted[0].duration)
        assertEquals("1440p", submitted[0].resolution)

        tap(agnes.displayName)
        compose.onNodeWithText(context.getString(R.string.video_gen_resolution)).assertDoesNotExist()
        tap(context.getString(R.string.media_studio_video_seconds, 10))
        tap("9:16")
        tap(submit)
        compose.onNodeWithText(context.getString(R.string.ui107_media_submit_generation)).performClick()
        compose.waitUntil(10_000) { submitted.size == 2 }
        assertEquals(agnes.id, submitted[1].providerId)
        assertEquals(10, submitted[1].duration)
        assertEquals("", submitted[1].resolution)
        assertEquals("9:16", submitted[1].aspectRatio)
    }

    @Test
    fun startingVideoFromAnImageUsesAnOwnedReferenceCopy() {
        val context = compose.activity
        val source = File.createTempFile("studio-video-source-", ".png", context.cacheDir)
        val submitted = AtomicReference<StudioVideoRequest>()
        val providerId = "studio-video-reference-fixture"
        val model = Model("video-fixture", providerId = providerId, supportsVideo = true, outputModalities = setOf("video"))
        val provider = ProviderConfig(
            id = providerId,
            displayName = "Video reference fixture",
            type = ProviderType.OPENAI,
            apiKey = "fixture",
            models = listOf(model),
        )
        try {
            val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
            try {
                source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            var prefill by mutableStateOf<String?>(Uri.fromFile(source).toString())
            compose.setContent {
                MuseTheme {
                    MediaStudioVideoTab(
                        providers = listOf(provider),
                        defaults = VideoGenConfig(providerId = providerId, modelId = model.id),
                        activeTasks = emptyList(),
                        prefillRefUri = prefill,
                        onConsumePrefillRef = { prefill = null },
                        onOpenMediaSettings = {},
                        onSubmit = {
                            submitted.set(it)
                            "fixture-video-task"
                        },
                        onCancelTask = { false },
                        scope = rememberCoroutineScope(),
                    )
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasSetTextAction()).performTextReplacement("Video reference fixture")
            val remove = hasContentDescription(context.getString(R.string.media_studio_reference_clear))
            compose.waitUntil(10_000) { compose.onAllNodes(remove).fetchSemanticsNodes().isNotEmpty() }
            check(source.delete())
            tap(context.getString(R.string.media_studio_submit_video))
            compose.onNodeWithText(context.getString(R.string.ui107_media_submit_generation)).performClick()
            compose.waitUntil(10_000) { submitted.get() != null }
            val path = Uri.parse(requireNotNull(submitted.get().referenceImageUri)).path
            val staged = File(requireNotNull(path))
            assertTrue(staged.isFile && staged != source && staged.parentFile?.name == "media-reference-drafts")
            val storage = GlobalContext.get().get<MediaAssetStorage>()
            val cached = runBlocking {
                storage.persistReferenceImage(requireNotNull(submitted.get().referenceImageUri), UUID.randomUUID().toString())
            }
            try {
                val taskReference = File(requireNotNull(cached))
                assertTrue(taskReference.isFile && taskReference != staged)
                assertTrue(taskReference.readBytes().contentEquals(staged.readBytes()))
            } finally {
                if (cached != null) File(cached).delete()
                staged.delete()
            }
        } finally {
            if (source.exists()) source.delete()
        }
    }

    private fun tap(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private class ReferencePicker : ActivityResultRegistryOwner {
        val request = AtomicReference<Int>()

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                check(contract is ActivityResultContracts.GetContent)
                request.set(requestCode)
            }
        }

        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(requireNotNull(request.getAndSet(null)), uri))
        }
    }
}
