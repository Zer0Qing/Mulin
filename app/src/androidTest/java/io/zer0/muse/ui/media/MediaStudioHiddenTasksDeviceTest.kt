package io.zer0.muse.ui.media

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.video.VideoTaskReference
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenDao
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MediaStudioHiddenTasksDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun hidingPreservesProviderLookupAndRestoringTheTaskReturnsItsRetryAction() {
        val koin = GlobalContext.get()
        val dao = koin.get<MediaGenDao>()
        val manager = koin.get<MediaGenerationManager>()
        val storage = koin.get<MediaAssetStorage>()
        val id = UUID.randomUUID().toString()
        val provider = "fixture-$id"
        val number = "provider-$id"
        val reference = VideoTaskReference(number, provider, "fixture", "https://example.invalid", null)
        val request = StudioVideoRequest("Hidden video fixture", provider, "fixture-model", remoteTask = reference)
        val time = System.currentTimeMillis()
        val task = MediaGenTaskEntity(
            id = id, kind = MediaGenTaskEntity.KIND_VIDEO, status = MediaGenTaskEntity.STATUS_FAILED,
            prompt = request.prompt, providerId = provider, modelId = request.modelId, createdAt = time, updatedAt = time,
            errorMessage = "Fixture poll failed",
            paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), request),
        )
        try {
            runBlocking { dao.upsertTask(task) }
            compose.setContent {
                val currentTasks = remember { manager.observeTasks().map { all -> all.filter { it.id == id } } }
                val tasks by currentTasks.collectAsStateWithLifecycle(initialValue = emptyList())
                MuseTheme {
                    MediaStudioGalleryTab(
                        tasks = tasks, assets = emptyList(), storage = storage, manager = manager,
                        scope = rememberCoroutineScope(), onGoCreateImage = {}, onGoCreateVideo = {},
                        onReuseImageParams = {}, onUseImageForVideo = {},
                    )
                }
            }
            val retry = label(R.string.media_studio_task_query_video)
            val restore = label(R.string.media_studio_task_restore)
            waitForText(retry)
            compose.onNodeWithContentDescription(label(R.string.media_studio_task_hide)).performClick()
            compose.waitUntil(10_000) { runBlocking { dao.getTaskById(id)?.hiddenFromRecent } == true }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(retry)).fetchSemanticsNodes().isEmpty() }

            compose.onNode(hasSetTextAction()).performTextReplacement(number)
            waitForText(restore)
            waitForText(compose.activity.getString(R.string.media_video_remote_task, number))
            compose.onNodeWithText(retry).assertDoesNotExist()
            compose.onNode(hasSetTextAction()).performTextReplacement("")

            val hiddenFilter = label(R.string.media_studio_filter_hidden_tasks)
            waitForText(hiddenFilter)
            compose.onNodeWithText(hiddenFilter).performClick()
            waitForText(task.prompt)
            compose.onNodeWithText(restore).performClick()
            compose.waitUntil(10_000) { runBlocking { dao.getTaskById(id)?.hiddenFromRecent } == false }
            waitForText(label(R.string.media_studio_hidden_tasks_empty))
            compose.onNodeWithText(label(R.string.media_studio_filter_all)).performClick()
            waitForText(retry)
            val restored = runBlocking { requireNotNull(dao.getTaskById(id)) }
            assertEquals(task, restored.copy(updatedAt = task.updatedAt))
        } finally {
            runBlocking { dao.deleteTask(id) }
        }
    }

    @Test
    fun mediaFiltersKeepTaskCardsAndEmptyStatesInSyncWithoutLimitingExactLookup() {
        val koin = GlobalContext.get()
        val dao = koin.get<MediaGenDao>()
        val manager = koin.get<MediaGenerationManager>()
        val storage = koin.get<MediaAssetStorage>()
        val now = System.currentTimeMillis()
        val image = MediaGenTaskEntity(
            id = UUID.randomUUID().toString(),
            kind = MediaGenTaskEntity.KIND_IMAGE,
            status = MediaGenTaskEntity.STATUS_CANCELLED,
            prompt = "Stopped image fixture",
            providerId = "fixture",
            modelId = "image-fixture",
            createdAt = now,
            updatedAt = now,
        )
        val video = image.copy(
            id = UUID.randomUUID().toString(),
            kind = MediaGenTaskEntity.KIND_VIDEO,
            status = MediaGenTaskEntity.STATUS_RUNNING,
            prompt = "Active video fixture",
            modelId = "video-fixture",
        )
        try {
            runBlocking { dao.upsertTask(image) }
            compose.setContent {
                MuseTheme {
                    MediaStudioGalleryTab(
                        tasks = listOf(image, video), assets = emptyList(), storage = storage, manager = manager,
                        scope = rememberCoroutineScope(), onGoCreateImage = {}, onGoCreateVideo = {},
                        onReuseImageParams = {}, onUseImageForVideo = {},
                    )
                }
            }

            compose.onNodeWithText(label(R.string.media_studio_filter_images)).performClick()
            waitForText(image.prompt)
            compose.onNodeWithText(label(R.string.media_studio_task_stopped)).assertExists()
            compose.onNodeWithText(label(R.string.media_studio_task_retry)).assertExists()
            compose.onNodeWithText(video.prompt).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.media_studio_gallery_empty_title)).assertDoesNotExist()

            compose.onNodeWithText(label(R.string.media_studio_filter_videos)).performClick()
            waitForText(video.prompt)
            compose.onNodeWithText(label(R.string.media_studio_task_cancel)).assertExists()
            compose.onNodeWithText(image.prompt).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.media_studio_gallery_empty_videos)).assertDoesNotExist()

            compose.onNodeWithText(label(R.string.media_studio_filter_favorites)).performClick()
            waitForText(label(R.string.media_studio_gallery_empty_favorites))
            compose.onNodeWithText(video.prompt).assertDoesNotExist()
            compose.onNodeWithText(image.prompt).assertDoesNotExist()

            compose.onNode(hasSetTextAction()).performTextReplacement(image.id)
            waitForText(label(R.string.media_studio_task_retry))
            compose.onNodeWithText(label(R.string.media_studio_gallery_empty_favorites)).assertDoesNotExist()
        } finally {
            runBlocking { dao.deleteTask(image.id) }
        }
    }

    private fun label(resource: Int): String = compose.activity.getString(resource)

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }
}
