package io.zer0.muse.ui.knowledge

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.cover.CoverLibraryRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.storage.KnowledgeCoverTarget
import io.zer0.muse.knowledge.storage.KnowledgeDocumentMetadataEditor
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.screen.Ui106ReaderCoverManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun KnowledgeCoverPickerScreen(target: KnowledgeCoverTarget, onBack: () -> Unit) {
    val database: MuseDb = koinInject()
    val covers: CoverLibraryRepository = koinInject()
    val editor = remember(database) { KnowledgeDocumentMetadataEditor(database, database.knowledgeDocDao()) }
    val localizedResources = LocalResources.current
    Ui106ReaderCoverManager(onBack = onBack, currentFileName = target.previousFileName, onPick = { item ->
        val exists = withContext(Dispatchers.IO) { covers.getCoverFile(item) != null }
        if (!exists) {
            R.string.knowledge_cover_image_missing
        } else {
            when (val result = resultOf { editor.applyCover(target, item.fileName) }) {
                is Result.Success -> result.data.errorMessage().also { error ->
                    if (error == null) {
                        MuseToast.show(localizedResources.getString(R.string.cover_applied))
                        onBack()
                    }
                }
                is Result.Error -> {
                    Logger.w("KnowledgeCover", "Could not apply a selected cover", result.throwable)
                    R.string.common_save_failed
                }
            }
        }
    })
}
