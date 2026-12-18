package io.zer0.muse.ui.worldbook

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.worldbook.WorldBookEntryEntity
import io.zer0.muse.worldbook.WorldBookImportPreview
import io.zer0.muse.worldbook.WorldBookRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.IOException

internal sealed interface WorldBookListState {
    data object Loading : WorldBookListState
    data object Failed : WorldBookListState
    data class Loaded(val entries: List<WorldBookEntryEntity>) : WorldBookListState
}

internal data class WorldBookFileState(
    val busy: Boolean = false,
    val preview: WorldBookImportPreview? = null,
    val message: String? = null,
    val importFailed: Boolean = false,
)

class WorldBookViewModel(
    private val repository: WorldBookRepository,
    private val context: Context,
) : ViewModel() {
    val recentKeywordHits = repository.recentKeywordHits
    private val reload = MutableStateFlow(0)
    private val rulePreview = WorldBookRulePreview(repository)

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val entries = reload.flatMapLatest {
        repository.observeAll()
            .map<List<WorldBookEntryEntity>, WorldBookListState> { WorldBookListState.Loaded(it) }
            .onStart { emit(WorldBookListState.Loading) }
            .catch { error ->
                Logger.w(TAG, "Could not load world book entries", error)
                emit(WorldBookListState.Failed)
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WorldBookListState.Loading)

    private val _files = MutableStateFlow(WorldBookFileState())
    internal val files = _files.asStateFlow()

    internal fun retryLoad() {
        reload.value++
    }

    internal suspend fun previewRules(
        entries: List<WorldBookEntryEntity>,
        assistantId: String?,
        question: String,
    ): List<WorldBookPreviewRow> = withContext(Dispatchers.Default) {
        rulePreview.evaluate(entries, assistantId, question)
    }

    internal suspend fun save(original: WorldBookEntryEntity?, entry: WorldBookEntryEntity) = repository.saveIfCurrent(original, entry)

    internal suspend fun delete(original: WorldBookEntryEntity) = repository.deleteIfCurrent(original)

    internal fun readImport(uri: Uri) {
        transfer(R.string.worldbook_import_read_failed) {
            val preview = withContext(Dispatchers.IO) {
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No input stream for world book")
                val content = input.source().buffer().use { source ->
                    if (source.request(MAX_IMPORT_BYTES + 1)) throw IOException("World book exceeds the import size limit")
                    source.readUtf8()
                }
                repository.previewSillyTavernJson(content)
            }
            if (preview.entries.isEmpty()) {
                val message = if (preview.skipped > 0) {
                    context.getString(R.string.worldbook_import_skipped_all, preview.skipped)
                } else {
                    context.getString(R.string.worldbook_import_empty)
                }
                WorldBookFileState(message = message)
            } else {
                WorldBookFileState(preview = preview)
            }
        }
    }

    internal fun confirmImport() {
        val preview = _files.value.preview ?: return
        transfer(R.string.worldbook_import_write_failed, preview) {
            val count = repository.importPreview(preview)
            WorldBookFileState(message = context.getString(R.string.worldbook_import_success, count))
        }
    }

    internal fun dismissImport() {
        if (!_files.value.busy) _files.value = WorldBookFileState()
    }

    internal fun writeExport(uri: Uri) {
        transfer(R.string.worldbook_export_write_failed) {
            withContext(Dispatchers.IO) {
                val json = repository.exportSillyTavernJson()
                val output = context.contentResolver.openOutputStream(uri, "w")
                    ?: throw IOException("No output stream for world book")
                output.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
            }
            WorldBookFileState(message = context.getString(R.string.worldbook_export_saved))
        }
    }

    internal fun clearFileMessage() {
        _files.value = _files.value.copy(message = null)
    }

    private fun transfer(failure: Int, preview: WorldBookImportPreview? = null, perform: suspend () -> WorldBookFileState) {
        if (_files.value.busy) return
        _files.value = WorldBookFileState(busy = true, preview = preview)
        viewModelScope.launch {
            _files.value = resultOf { perform() }
                .onError { _, cause -> Logger.w(TAG, "World book file operation failed", cause) }
                .getOrNull() ?: WorldBookFileState(
                preview = preview,
                message = context.getString(failure).takeIf { preview == null },
                importFailed = preview != null,
            )
        }
    }

    companion object {
        private const val TAG = "WorldBookViewModel"
        private const val MAX_IMPORT_BYTES = 16L * 1024 * 1024
    }
}
