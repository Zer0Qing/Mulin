package io.zer0.muse.ui.settings

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.asr.local.LocalModelDownloader
import io.zer0.muse.asr.local.LocalModelDownloader.DownloadState
import io.zer0.muse.asr.local.LocalModelStore
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class LocalAsrModelDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun downloadPauseAndReadinessOfferTheCorrectActions() {
        val total = LocalModelDownloader.TOTAL_BYTES
        var files by mutableStateOf(LocalModelStore.Snapshot(LocalModelStore.ModelStatus.INCOMPLETE, total / 2, total / 2))
        var state by mutableStateOf<DownloadState>(DownloadState.Downloading(total / 2))
        var usingLocal by mutableStateOf(false)
        var error by mutableStateOf<Int?>(null)
        var pauseCount = 0
        var resumeCount = 0
        var useCount = 0
        compose.setContent {
            MuseTheme {
                LocalAsrDownloadContent(files, state, usingLocal, true, false, error, { resumeCount++ }, { pauseCount++ }, {}, { useCount++ })
            }
        }
        node(R.string.asr_local_download_downloading).assertExists()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.5f, 0f..1f)))
            .assertExists()
        node(R.string.local_text_pause_download).performClick()
        compose.runOnIdle {
            assertEquals(1, pauseCount)
            state = DownloadState.Pausing
        }
        node(R.string.local_text_pausing).assertExists()
        node(R.string.asr_local_download_resume).assertDoesNotExist()
        compose.runOnIdle { state = DownloadState.Paused }
        node(R.string.asr_local_download_resume).performClick()
        node(R.string.asr_local_download_delete).assertExists()
        compose.runOnIdle {
            assertEquals(1, resumeCount)
            state = DownloadState.Verifying(total)
        }
        node(R.string.asr_local_download_verifying).assertExists()
        node(R.string.asr_local_download_use).assertDoesNotExist()

        compose.runOnIdle {
            files = LocalModelStore.Snapshot(LocalModelStore.ModelStatus.READY, total, 0)
            state = DownloadState.Done
        }
        node(R.string.asr_local_download_use).performClick()
        compose.runOnIdle {
            assertEquals(1, useCount)
            usingLocal = true
            error = R.string.asr_local_download_delete_failed
        }
        node(R.string.asr_local_download_using).assertExists()
        node(R.string.asr_local_download_delete_failed).assertExists()
        node(R.string.asr_local_download_use).assertDoesNotExist()
    }

    @Test
    fun partialAndEmptyFilesAreNotReadyAndCleanupFailureRetainsCompleteFiles() {
        val fixture = Files.createTempDirectory(context.cacheDir.toPath(), "local-asr-fixture-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getFilesDir(): File = fixture
        }
        try {
            val directory = LocalModelStore.modelDir(isolated).apply { mkdirs() }
            val part = File(directory, "${LocalModelStore.MODEL_FILE}.part").apply { writeText("abc") }
            val partial = LocalModelStore.snapshot(isolated)
            assertEquals(LocalModelStore.ModelStatus.INCOMPLETE, partial.status)
            assertEquals(3L, partial.bytes)
            assertEquals(LocalModelDownloader.TOTAL_BYTES - 3, partial.remaining)
            val model = LocalModelStore.modelFile(isolated).apply { createNewFile() }
            val tokens = LocalModelStore.tokensFile(isolated).apply { writeText("fixture") }
            assertFalse(LocalModelStore.isReady(isolated))
            assertEquals(LocalModelStore.ModelStatus.INCOMPLETE, LocalModelStore.status(isolated))

            model.writeText("fixture")
            assertTrue(part.delete())
            val obstruction = File(directory, part.name).apply { mkdir() }
            val child = File(obstruction, "busy").apply { writeText("fixture") }
            assertFalse(LocalModelStore.delete(isolated))
            assertTrue(model.isFile && tokens.isFile)
            assertEquals("fixture", model.readText())
            assertEquals("fixture", tokens.readText())
            assertFalse(LocalModelStore.verifyFiles(isolated))
            assertEquals(LocalModelStore.ModelStatus.INCOMPLETE, LocalModelStore.snapshot(isolated).status)
            assertTrue(child.delete() && obstruction.delete())
            assertTrue(LocalModelStore.delete(isolated))
            assertEquals(LocalModelStore.ModelStatus.NOT_DOWNLOADED, LocalModelStore.status(isolated))
        } finally {
            fixture.deleteRecursively()
        }
    }

    private fun node(resource: Int) = compose.onNodeWithText(context.getString(resource))
}
