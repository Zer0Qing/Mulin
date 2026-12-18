package io.zer0.muse.ui.media

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.video.VideoTaskReference
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenDao
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MediaStudioTaskLookupDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun tasksCanBeOpenedFromACreationOrChosenByASharedProviderNumber() {
        val context = compose.activity
        val dao = GlobalContext.get().get<MediaGenDao>()
        val manager = GlobalContext.get().get<MediaGenerationManager>()
        val storage = GlobalContext.get().get<MediaAssetStorage>()
        val id = UUID.randomUUID().toString()
        val number = "provider-$id"
        val first = videoTask("$id-one", number, "first-provider", "First task fixture")
        val second = videoTask("$id-two", number, "second-provider", "Second task fixture")
        val file = File.createTempFile("task-number-fixture-", ".mp4", context.cacheDir)
        val left = fixtureAsset(first, file, "First saved video")
        val right = fixtureAsset(second, file, "Second saved video")
        val copied = AtomicReference<AnnotatedString>()
        val clipboard = object : ClipboardManager {
            override fun getText(): AnnotatedString? = copied.get()
            override fun setText(annotatedString: AnnotatedString) {
                copied.set(annotatedString)
            }
        }
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("media/video-preview.mp4").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            runBlocking {
                dao.upsertTask(first)
                dao.upsertTask(second)
                dao.insertAssets(listOf(left, right))
            }
            compose.setContent {
                CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                    MuseTheme {
                        MediaStudioGalleryTab(
                            tasks = listOf(first, second), assets = listOf(left), storage = storage, manager = manager,
                            scope = rememberCoroutineScope(), onGoCreateImage = {}, onGoCreateVideo = {},
                            onReuseImageParams = {}, onUseImageForVideo = {},
                            providerNames = mapOf(first.providerId to "Provider A", second.providerId to "Provider B"),
                        )
                    }
                }
            }
            val viewTask = context.getString(R.string.media_studio_view_task)
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(viewTask)).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithContentDescription(viewTask).performClick()

            val localNumber = context.getString(R.string.media_studio_local_task_number, first.id)
            waitForText(localNumber)
            compose.onNodeWithContentDescription(context.getString(R.string.media_studio_copy_local_number)).performClick()
            assertEquals(first.id, copied.get().text)

            compose.onNode(hasSetTextAction()).performTextReplacement(number)
            waitForText(context.getString(R.string.media_studio_task_choose_match))
            compose.onNodeWithText(first.prompt).assertIsDisplayed()
            compose.onNodeWithText(second.prompt).assertIsDisplayed()
            compose.onNodeWithText("Provider B", substring = true).assertIsDisplayed()
            compose.onNodeWithText(left.prompt).assertDoesNotExist()

            compose.onNodeWithText(second.prompt).performClick()
            waitForText(right.prompt)
            compose.onNodeWithText(left.prompt).assertDoesNotExist()
            compose.onNodeWithContentDescription(context.getString(R.string.media_studio_copy_remote_number)).performClick()
            assertEquals(number, copied.get().text)

            compose.onNodeWithText(context.getString(R.string.media_studio_task_show_matches)).performClick()
            waitForText(first.prompt)
            compose.onNodeWithText(second.prompt).assertIsDisplayed()
        } finally {
            runBlocking {
                listOf(left, right).forEach { dao.deleteAsset(it.id, it.localPath, it.thumbnailPath, it.createdAt) }
                dao.deleteTask(first.id)
                dao.deleteTask(second.id)
            }
            file.delete()
        }
    }

    private fun videoTask(id: String, number: String, provider: String, prompt: String): MediaGenTaskEntity {
        val request = StudioVideoRequest(
            prompt,
            provider,
            "fixture-model",
            remoteTask = VideoTaskReference(number, provider, "fixture", "https://example.invalid", null),
        )
        return MediaGenTaskEntity(
            id = id, kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_SUCCEEDED,
            prompt = prompt, providerId = provider, modelId = request.modelId,
            paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request),
            createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis(),
        )
    }

    private fun fixtureAsset(task: MediaGenTaskEntity, file: File, prompt: String) = MediaGenAssetEntity(
        id = "asset-${task.id}", taskId = task.id, kind = task.kind, localPath = file.absolutePath,
        mimeType = "video/mp4", prompt = prompt, providerId = task.providerId, modelId = task.modelId,
        createdAt = task.createdAt,
    )

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }
}
