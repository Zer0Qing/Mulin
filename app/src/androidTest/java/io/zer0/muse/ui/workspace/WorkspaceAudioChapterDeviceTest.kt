package io.zer0.muse.ui.workspace

import android.content.Context
import android.net.Uri
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.quicktask.QuickTaskAudioReference
import io.zer0.muse.quicktask.QuickTaskInboxMaterial
import io.zer0.muse.quicktask.QuickTaskInput
import io.zer0.muse.quicktask.QuickTaskStore
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.workspace.AudioChapter
import io.zer0.muse.workspace.WorkspaceAudioReading
import io.zer0.muse.workspace.WorkspaceAudioSource
import io.zer0.muse.workspace.WorkspaceAudioStore
import io.zer0.muse.workspace.WorkspaceAudioStore.ChapterChange
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File

@RunWith(AndroidJUnit4::class)
class WorkspaceAudioChapterDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = WorkspaceAudioStore(context)

    @Test
    fun currentChapterIsExplicitAndStaleEditsOrCancelledDeletesPreserveIt() {
        val audio = File.createTempFile("chapter-editor-", ".wav", context.cacheDir)
        val source = cachedSource(audio)
        val generation = ProcessWriteGate.generation
        try {
            val readingFlow = store.observe(source.identity)
            var playedFrom: Long? = null
            compose.setContent {
                MuseTheme {
                    val reading by readingFlow.collectAsStateWithLifecycle(initialValue = WorkspaceAudioReading())
                    WorkspaceAudioChapterDialog(
                        store,
                        source,
                        reading,
                        4_350L,
                        20_000L,
                        generation,
                        onPlayFrom = { playedFrom = it },
                        onDismiss = {},
                    )
                }
            }
            val addLabel = context.getString(R.string.workspace_audio_add_chapter, "00:04")
            val editLabel = context.getString(R.string.workspace_audio_edit_current_chapter, "00:04")
            compose.onNodeWithText(addLabel).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("Intro")
            node(R.string.common_save).performClick()
            waitForText(editLabel)
            compose.onNodeWithText(chapterRow("Intro")).performClick()
            compose.runOnIdle { assertEquals(4_000L, playedFrom) }
            compose.onNodeWithText(editLabel).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("Outdated edit")
            assertEquals(
                ChapterChange.SAVED,
                runBlocking { store.changeChapter(source.identity, 4_000L, "Intro", "Updated elsewhere", generation) },
            )
            node(R.string.common_save).performClick()
            waitForText(context.getString(R.string.workspace_audio_chapter_changed))
            assertEquals(
                listOf(AudioChapter(4_000L, "Updated elsewhere")),
                runBlocking { readingFlow.first().chapters },
            )

            compose.onNodeWithText(editLabel).performClick()
            node(R.string.workspace_audio_remove_chapter).performClick()
            node(R.string.common_cancel).performClick()
            assertEquals(1, runBlocking { readingFlow.first().chapters.size })
            node(R.string.workspace_audio_remove_chapter).performClick()
            node(R.string.common_delete).performClick()
            waitForText(addLabel)
            assertTrue(runBlocking { readingFlow.first().chapters.isEmpty() })
        } finally {
            audio.delete()
        }
    }

    @Test
    fun timestampSavedToTheInboxOpensPlayableAudioAtThatSecond() {
        val workspace = GlobalContext.get().get<WorkspaceManager>()
        val audio = File.createTempFile("muse-bookmark-", ".wav", workspace.rootDir.apply { mkdirs() })
        val inbox = QuickTaskStore(context)
        var materialId: String? = null
        try {
            writeWorkspaceAudioTestWave(audio)
            val media = checkNotNull(runBlocking { workspace.resolveMedia(audio.name) })
            val source = checkNotNull(WorkspaceAudioSource.from(media, audio.name))
            val expectedReference = QuickTaskAudioReference(source.path, source.identity, 3_000L, fromChat = false)
            val bookmark = checkNotNull(
                QuickTaskInboxMaterial.capture(
                    QuickTaskInput.Content(audio.name, fromFile = true),
                    receivedAt = 0L,
                    audio = expectedReference,
                ),
            )
            materialId = bookmark.id
            store.checkpoint(source.identity, 3_500L, 20_000L, completed = false, generation = ProcessWriteGate.generation)
            runBlocking { withTimeout(15_000L) { store.observe(source.identity).first { it.positionMs == 3_500L } } }
            compose.setContent {
                MuseTheme {
                    WorkspaceAudioPreview(audio.name, source, onDismiss = {}, onSaveCopy = null)
                }
            }
            waitForText(context.getString(R.string.quick_task_inbox_save))
            node(R.string.workspace_audio_chapters).performClick()
            waitForText(context.getString(R.string.workspace_audio_add_chapter, "00:03"))
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            node(R.string.quick_task_inbox_save).performClick()
            val label = context.getString(R.string.workspace_audio_open_time, "00:03")
            waitForText(label)
            val saved = runBlocking { inbox.library.first().materials.singleOrNull { it.id == bookmark.id } }
            assertEquals(expectedReference, saved?.audio)
            compose.onNodeWithText(label).performClick()
            waitForPlayback()
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<QuickTaskActivity>().forEach { it.finish() }
            }
            materialId?.let { runBlocking { inbox.removeMaterial(it) } }
            audio.delete()
        }
    }

    @Test
    fun anOutOfRangeBookmarkLeavesTheOriginalAudioPlayable() {
        val audio = File.createTempFile("stale-bookmark-", ".wav", context.cacheDir)
        try {
            writeWorkspaceAudioTestWave(audio)
            compose.setContent {
                MuseTheme {
                    WorkspaceAudioPreview(audio.name, cachedSource(audio), onDismiss = {}, onSaveCopy = null, startAtMs = 60_000L)
                }
            }
            waitForText(context.getString(R.string.workspace_audio_timestamp_unavailable))
            val playLabel = context.getString(R.string.workspace_audio_preview_play)
            compose.onNodeWithContentDescription(playLabel).assertIsEnabled().performClick()
            waitForPlayback()
        } finally {
            audio.delete()
        }
    }

    private fun cachedSource(audio: File): WorkspaceAudioSource {
        val uri = Uri.fromFile(audio)
        return WorkspaceAudioSource(audio.name, null, uri, Hashing.sha256Hex(uri.toString()))
    }

    private fun chapterRow(title: String) = context.getString(R.string.workspace_audio_chapter_row, "00:04", title)

    private fun node(resource: Int) = compose.onNodeWithText(context.getString(resource))

    private fun waitForText(text: String) {
        compose.waitUntil(20_000L) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForPlayback() {
        val pause = context.getString(R.string.workspace_audio_preview_pause)
        compose.waitUntil(15_000L) { compose.onAllNodesWithContentDescription(pause).fetchSemanticsNodes().isNotEmpty() }
    }
}
