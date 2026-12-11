package io.zer0.muse.workspace

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

private val Context.workspaceAudioDataStore by preferencesDataStore("workspace_audio")
private val playbackWrites = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)
private val pendingPositions = MutableStateFlow<Map<String, AudioCheckpoint>>(emptyMap())

private class AudioCheckpoint(val timeMs: Long, val durationMs: Long, val completed: Boolean, val generation: Long) {
    fun applyTo(previous: WorkspaceAudioReading): WorkspaceAudioReading =
        previous.savePosition(timeMs, durationMs, completed)
}

@Serializable
internal data class AudioChapter(val timeMs: Long, val title: String)

@Serializable
internal data class WorkspaceAudioReading(
    val positionMs: Long = 0,
    val chapters: List<AudioChapter> = emptyList(),
) {
    fun startAt(durationMs: Long, explicitTimeMs: Long? = null): Long =
        (explicitTimeMs ?: positionMs).takeIf { it in 0 until durationMs } ?: 0

    fun savePosition(timeMs: Long, durationMs: Long, completed: Boolean): WorkspaceAudioReading =
        copy(positionMs = if (completed) 0L else timeMs.coerceIn(0L, (durationMs - 1).coerceAtLeast(0L)))

    fun changeChapter(timeMs: Long, newTitle: String?): WorkspaceAudioReading {
        require(timeMs >= 0L)
        val rest = chapters.filterNot { it.timeMs == timeMs }
        if (newTitle == null) return copy(chapters = rest)
        val title = newTitle.trim()
        require(title.isNotBlank() && title.length <= CHAPTER_TITLE_LIMIT && rest.size < CHAPTER_LIMIT)
        return copy(chapters = (rest + AudioChapter(timeMs, title)).sortedBy(AudioChapter::timeMs))
    }

    companion object {
        const val CHAPTER_LIMIT = 60
        const val CHAPTER_TITLE_LIMIT = 80
    }
}

internal class WorkspaceAudioStore(context: Context) {
    enum class ChapterChange { SAVED, CHANGED, LIMIT_REACHED }

    private val data = context.applicationContext.workspaceAudioDataStore

    fun observe(identity: String): Flow<WorkspaceAudioReading> =
        combine(data.data, pendingPositions) { prefs, pending ->
            val saved = decode(prefs[stringPreferencesKey(identity)])
            val checkpoint = pending[identity]
            if (checkpoint != null && checkpoint.generation == ProcessWriteGate.generation && !ProcessWriteGate.restoring) {
                checkpoint.applyTo(saved)
            } else saved
        }

    // Checkpoints also run when the preview leaves composition and its coroutine scope is cancelled.
    fun checkpoint(identity: String, timeMs: Long, durationMs: Long, completed: Boolean, generation: Long) {
        val checkpoint = AudioCheckpoint(timeMs, durationMs, completed, generation)
        pendingPositions.update { it + (identity to checkpoint) }
        playbackWrites.launch {
            try {
                resultOf {
                    update(identity, generation, checkpoint::applyTo)
                }.onError { _, error -> Logger.w("WorkspaceAudio", "Could not save audio position", error) }
            } finally {
                pendingPositions.update { if (it[identity] === checkpoint) it - identity else it }
            }
        }
    }

    suspend fun changeChapter(
        identity: String,
        timeMs: Long,
        expectedTitle: String?,
        newTitle: String?,
        generation: Long,
    ): ChapterChange {
        var result = ChapterChange.CHANGED
        update(identity, generation) { current ->
            if (current.chapters.firstOrNull { it.timeMs == timeMs }?.title != expectedTitle) {
                return@update current
            }
            if (expectedTitle == null && newTitle != null && current.chapters.size >= WorkspaceAudioReading.CHAPTER_LIMIT) {
                result = ChapterChange.LIMIT_REACHED
                return@update current
            }
            result = ChapterChange.SAVED
            current.changeChapter(timeMs, newTitle)
        }
        return result
    }

    private suspend fun update(identity: String, generation: Long, edit: (WorkspaceAudioReading) -> WorkspaceAudioReading) {
        val key = stringPreferencesKey(identity)
        data.edit { prefs ->
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val current = decode(prefs[key])
            val next = edit(current)
            if (next == current) return@edit
            prefs[key] = AppJson.encodeToString(WorkspaceAudioReading.serializer(), next)
        }
    }

    private fun decode(value: String?): WorkspaceAudioReading = if (value == null) WorkspaceAudioReading() else {
        runCatching { AppJson.decodeFromString(WorkspaceAudioReading.serializer(), value) }
            .onFailure { Logger.w("WorkspaceAudio", "Could not read audio position and chapters", it) }
            .getOrElse { WorkspaceAudioReading() }
    }
}
