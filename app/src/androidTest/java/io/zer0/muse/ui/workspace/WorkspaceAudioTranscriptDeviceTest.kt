package io.zer0.muse.ui.workspace

import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.asr.local.RecordingTranscript
import io.zer0.muse.asr.local.RecordingTranscriptLine
import io.zer0.muse.asr.local.RecordingTranscriptStore
import io.zer0.muse.asr.local.RecordingTranscriptStore.Entry
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.workspace.WorkspaceAudioSource
import io.zer0.muse.workspace.WorkspaceAudioStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceAudioTranscriptDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = RecordingTranscriptStore(context)

    @Test
    fun savedSpeakerLabelAndTimestampPlayFromTheOriginalRecording() {
        val audio = File.createTempFile("transcript-playback-", ".wav", context.cacheDir)
        val source = source(audio)
        val saved = transcriptFile(source)
        try {
            writeWorkspaceAudioTestWave(audio)
            val original = RecordingTranscript(listOf(RecordingTranscriptLine(3_500L, 5_000L, "Follow up tomorrow", speakerGroup = 1)))
            runBlocking {
                assertTrue(store.replace(source.identity, Entry.Missing, original, ProcessWriteGate.generation))
            }
            compose.setContent {
                MuseTheme {
                    WorkspaceAudioPreview("Recording.wav", source, onDismiss = {}, onSaveCopy = null)
                }
            }
            waitForText(context.getString(R.string.recording_transcript_title))
            node(R.string.recording_transcript_title).performClick()
            waitForText("Follow up tomorrow")
            compose.onNodeWithContentDescription(context.getString(R.string.recording_transcript_speaker)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("Alex")
            node(R.string.common_save).performClick()
            val saveLabel = context.getString(R.string.common_save)
            compose.waitUntil(10_000L) { compose.onAllNodesWithText(saveLabel).fetchSemanticsNodes().isEmpty() }
            waitForText("Alex")
            assertEquals(Entry.Saved(original.withSpeaker(0, "Alex")), runBlocking { store.read(source.identity) })

            val timeLabel = context.getString(R.string.recording_transcript_play_from, DateUtils.formatElapsedTime(3L))
            waitForText(timeLabel)
            compose.onNodeWithText(timeLabel).performClick()
            val pauseLabel = context.getString(R.string.workspace_audio_preview_pause)
            compose.waitUntil(10_000L) { compose.onAllNodesWithContentDescription(pauseLabel).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Follow up tomorrow").assertDoesNotExist()
            val reading = runBlocking {
                withTimeout(5_000L) { WorkspaceAudioStore(context).observe(source.identity).first { it.positionMs >= 3_500L } }
            }
            assertTrue(reading.positionMs in 3_500L..5_000L)
        } finally {
            saved.delete()
            audio.delete()
        }
    }

    @Test
    fun readRetryAndDamageRecoveryNeverDeleteAConcurrentlyRepairedTranscript() {
        val audio = File.createTempFile("transcript-recovery-", ".wav", context.cacheDir)
        val source = source(audio)
        val saved = transcriptFile(source)
        val generation = ProcessWriteGate.generation
        try {
            assertTrue(saved.mkdirs())
            compose.setContent {
                MuseTheme {
                    WorkspaceAudioTranscriptDialog(source, generation, onPlayFrom = null, onDismiss = {})
                }
            }
            waitForText(context.getString(R.string.recording_transcript_read_failed))
            node(R.string.recording_transcript_start).assertDoesNotExist()
            assertTrue(saved.delete())
            saved.writeText("{incomplete")
            node(R.string.common_retry).performClick()
            val damagedLabel = context.getString(R.string.recording_transcript_damaged)
            waitForText(damagedLabel)
            node(R.string.recording_transcript_remove).performClick()
            node(R.string.common_cancel).performClick()
            assertTrue(saved.isFile)

            node(R.string.recording_transcript_remove).performClick()
            val repaired = RecordingTranscript(listOf(RecordingTranscriptLine(0L, 1_000L, "Recovered text")))
            runBlocking {
                assertTrue(store.replace(source.identity, Entry.Damaged, repaired, generation))
            }
            node(R.string.common_delete).performClick()
            waitForText("Recovered text")
            node(R.string.recording_transcript_changed).assertExists()
            assertEquals(Entry.Saved(repaired), runBlocking { store.read(source.identity) })

            saved.writeText("{incomplete")
            node(R.string.recording_transcript_remove).performClick()
            node(R.string.common_delete).performClick()
            waitForText(damagedLabel)
            node(R.string.recording_transcript_remove).performClick()
            node(R.string.common_delete).performClick()
            compose.waitUntil(10_000L) { compose.onAllNodesWithText(damagedLabel).fetchSemanticsNodes().isEmpty() }
            assertTrue(audio.isFile)
            assertEquals(Entry.Missing, runBlocking { store.read(source.identity) })
        } finally {
            saved.delete()
            audio.delete()
        }
    }

    private fun source(audio: File): WorkspaceAudioSource {
        val uri = Uri.fromFile(audio)
        return WorkspaceAudioSource(audio.name, null, uri, Hashing.sha256Hex(uri.toString()))
    }

    private fun transcriptFile(source: WorkspaceAudioSource): File =
        File(File(context.filesDir, "audio_transcripts"), "${source.identity}.json")

    private fun node(resource: Int) = compose.onNodeWithText(context.getString(resource))

    private fun waitForText(text: String) {
        compose.waitUntil(10_000L) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}

internal fun writeWorkspaceAudioTestWave(file: File) {
    val sampleRate = 16_000
    val dataSize = sampleRate * 20 * Short.SIZE_BYTES
    val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put("RIFF".encodeToByteArray()).putInt(36 + dataSize)
    buffer.put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1)
    buffer.putInt(sampleRate).putInt(sampleRate * Short.SIZE_BYTES).putShort(2).putShort(16)
    buffer.put("data".encodeToByteArray()).putInt(dataSize)
    file.writeBytes(buffer.array())
}
