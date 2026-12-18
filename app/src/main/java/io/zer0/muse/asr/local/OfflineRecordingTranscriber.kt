package io.zer0.muse.asr.local

import android.content.Context
import android.net.Uri
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.File

@Serializable
internal data class RecordingTranscriptLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speaker: String? = null,
    val speakerGroup: Int? = null,
)

@Serializable
internal data class RecordingTranscript(val lines: List<RecordingTranscriptLine>) {
    fun withSpeaker(index: Int, name: String): RecordingTranscript {
        require(index in lines.indices)
        val label = name.trim().takeIf(String::isNotBlank)
        require(label == null || label.length <= SPEAKER_LABEL_LIMIT)
        return copy(
            lines = lines.mapIndexed { position, line ->
                if (position == index) line.copy(speaker = label, speakerGroup = null) else line
            },
        )
    }

    companion object {
        const val SPEAKER_LABEL_LIMIT = 40
    }
}

internal sealed interface RecordingTranscriptionEvent {
    data class Progress(val processedMs: Long, val durationMs: Long?) : RecordingTranscriptionEvent
    data class Finished(val transcript: RecordingTranscript, val speakerAnalysisFailed: Boolean) : RecordingTranscriptionEvent
}

internal object OfflineRecordingTranscriber {
    private val recorderInference = Mutex()
    private const val MODEL_RATE = 16_000

    fun transcribe(context: Context, uri: Uri, distinguishSpeakers: Boolean = false): Flow<RecordingTranscriptionEvent> = flow {
        recorderInference.withLock {
            check(LocalModelStore.isReady(context)) { "Offline speech model is unavailable" }
            val model = LocalModelStore.modelDir(context)
            val vocabulary = LocalModelStore.loadTokens(context)
            val lines = mutableListOf<RecordingTranscriptLine>()
            var speakerAnalysisFailed = false
            val speakerModel = if (distinguishSpeakers) {
                attemptSpeakerAnalysis({ speakerAnalysisFailed = true }) {
                    RecordingSpeakerResource.open(context)
                }
            } else {
                null
            }
            speakerModel.use { speaker ->
                RecordingAudioDecoder().read(
                    context = context,
                    uri = uri,
                    onSegment = { segment ->
                        currentCoroutineContext().ensureActive()
                        val audio = segment.resample(MODEL_RATE)
                        val ids = SenseVoiceEngine.recognize(
                            audio,
                            MODEL_RATE,
                            withItn = true,
                            modelDir = model,
                            useAutomaticLanguage = true,
                        )
                        currentCoroutineContext().ensureActive()
                        val text = SenseVoiceTokens.decode(ids.toList(), vocabulary).trim()
                        if (text.isNotBlank()) {
                            val group = if (speaker == null || speakerAnalysisFailed) {
                                null
                            } else {
                                attemptSpeakerAnalysis({ speakerAnalysisFailed = true }) { speaker.group(audio) }
                            }
                            lines += RecordingTranscriptLine(
                                segment.startUs / 1000, (segment.endUs + 999) / 1000, text, speakerGroup = group,
                            )
                        }
                    },
                    onProgress = { position, duration -> emit(RecordingTranscriptionEvent.Progress(position, duration)) },
                )
            }
            emit(RecordingTranscriptionEvent.Finished(RecordingTranscript(lines), speakerAnalysisFailed))
        }
    }.flowOn(Dispatchers.Default)

    private suspend fun <T> attemptSpeakerAnalysis(onFailure: () -> Unit, analyze: suspend () -> T): T? = try {
        analyze()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Logger.w("RecordingSpeaker", "Offline speaker analysis failed (${failure.javaClass.simpleName})")
        onFailure()
        null
    }
}

internal class RecordingTranscriptStore(context: Context) {
    sealed interface Entry {
        data object Missing : Entry
        data class Saved(val transcript: RecordingTranscript) : Entry
        data object Damaged : Entry
    }

    private val directory = File(context.applicationContext.filesDir, "audio_transcripts")

    suspend fun read(identity: String): Entry = withContext(Dispatchers.IO) {
        modifications.withLock { readTarget(target(identity)) }
    }

    suspend fun replace(identity: String, expected: Entry, replacement: RecordingTranscript?, generation: Long): Boolean =
        withContext(Dispatchers.IO) {
            modifications.withLock {
                val file = target(identity)
                if (readTarget(file) != expected) return@withLock false
                val content = replacement?.let { AppJson.encodeToString(RecordingTranscript.serializer(), it).encodeToByteArray() }
                check(content == null || content.size <= MAX_BYTES) { "Audio transcript exceeds local storage limit" }
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                currentCoroutineContext().ensureActive()
                if (content != null) {
                    AtomicFileStore.writeBytes(file, content)
                } else if (file.exists()) {
                    check(file.delete()) { "Could not remove saved audio transcript" }
                }
                true
            }
        }

    private fun readTarget(file: File): Entry {
        if (!file.exists()) return Entry.Missing
        check(file.isFile) { "Audio transcript path is not a file" }
        if (file.length() > MAX_BYTES) return Entry.Damaged
        val content = file.readText()
        return try {
            Entry.Saved(AppJson.decodeFromString(RecordingTranscript.serializer(), content))
        } catch (error: SerializationException) {
            Logger.w("RecordingTranscript", "Could not decode saved transcript (${error.javaClass.simpleName})")
            Entry.Damaged
        }
    }

    private fun target(identity: String): File {
        require(safeIdentity.matches(identity))
        return File(directory, "$identity.json")
    }

    private companion object {
        val modifications = Mutex()
        val safeIdentity = Regex("^[a-f0-9]{64}$")
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}
