package io.zer0.muse.ui.settings

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.asr.local.RecordingSpeakerResource
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecordingSpeakerResourceDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun bothEntrypointsResumeAndSettingsReportsACleanupFailureBeforeRetry() {
        val fixture = Files.createTempDirectory(context.cacheDir.toPath(), "recording-speaker-").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = fixture
        }
        try {
            val directory = File(fixture, "recording-speakers").apply { mkdirs() }
            val name = "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
            val model = File(directory, name)
            RandomAccessFile(model, "rw").use { it.setLength(RecordingSpeakerResource.BYTES) }
            val part = File(directory, "$name.part").apply { writeText("partial model") }
            val metadata = File(directory, "$name.part.meta").apply { mkdir() }
            val obstruction = File(metadata, "occupied").apply { writeText("fixture") }
            val inSettings = mutableStateOf(false)

            compose.setContent {
                MuseTheme {
                    CompositionLocalProvider(LocalContext provides isolated) {
                        RecordingSpeakerResourceCard(allowRemoval = inSettings.value)
                    }
                }
            }
            compose.waitUntil(10_000L) { RecordingSpeakerResource.status.value.partialBytes == part.length() }
            assertFalse(RecordingSpeakerResource.status.value.ready)
            node(R.string.asr_local_download_resume).assertExists()
            node(R.string.recording_speaker_clear_download).assertDoesNotExist()

            compose.runOnIdle { inSettings.value = true }
            node(R.string.asr_local_download_resume).assertExists()
            node(R.string.recording_speaker_clear_download).performClick()
            node(R.string.common_cancel).performClick()
            assertTrue(part.isFile)
            node(R.string.recording_speaker_clear_download).performClick()
            node(R.string.common_delete).performClick()
            compose.waitUntil(10_000L) {
                RecordingSpeakerResource.status.value.operation == RecordingSpeakerResource.Operation.RemoveFailed
            }
            node(R.string.recording_speaker_remove_failed).assertExists()
            assertTrue(model.isFile && part.isFile)

            assertTrue(obstruction.delete() && metadata.delete())
            node(R.string.recording_speaker_clear_download).performClick()
            node(R.string.common_delete).performClick()
            compose.waitUntil(10_000L) {
                val status = RecordingSpeakerResource.status.value
                status.operation == RecordingSpeakerResource.Operation.Idle && !status.hasFiles
            }
            node(R.string.recording_speaker_remove_failed).assertDoesNotExist()
            node(R.string.recording_speaker_clear_download).assertDoesNotExist()
            assertFalse(model.exists() || part.exists())
        } finally {
            fixture.deleteRecursively()
        }
    }

    private fun node(resource: Int) = compose.onNodeWithText(context.getString(resource))
}
