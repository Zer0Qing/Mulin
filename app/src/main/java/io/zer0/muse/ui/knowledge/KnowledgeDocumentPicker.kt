package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.retrieval.resolveReadAccess
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.navigation.LocalOpenKnowledgeLibrary
import io.zer0.muse.ui.theme.MusePaddings
import org.koin.compose.koinInject

@Composable
internal fun KnowledgeDocumentPicker(
    assistant: AssistantEntity?,
    knowledgeDocs: List<KnowledgeDocEntity>,
    onPick: (KnowledgeDocEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    val libraries = koinInject<io.zer0.muse.data.knowledge.KnowledgeBaseDao>()
    val libraryRows by libraries.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val assistantRepository = koinInject<io.zer0.muse.data.assistant.AssistantRepository>()
    val rag = koinInject<io.zer0.muse.rag.RagService>()
    val access by androidx.compose.runtime.produceState<io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess?>(
        null, assistant, knowledgeDocs,
    ) {
        value = rag.resolveReadAccess(assistant, assistantRepository)
    }
    val openKnowledgeLibrary = LocalOpenKnowledgeLibrary.current
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_knowledge_dialog_title),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                val visibleDocs = knowledgeDocs.filter { access?.allows(it) == true }
                if (visibleDocs.isEmpty()) {
                    Text(
                        text = stringResource(
                            if (knowledgeDocs.isNotEmpty()) R.string.knowledge_picker_no_access
                            else R.string.chat_knowledge_empty,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = MusePaddings.largeGap),
                    )
                } else {
                    visibleDocs.forEach { doc ->
                        MuseListItem(
                            headlineContent = { Text(doc.title, style = MaterialTheme.typography.bodyLarge) },
                            supportingContent = {
                                Text(
                                    listOf(
                                        libraryRows.firstOrNull { it.id == doc.kbId }?.name ?: doc.kbId,
                                        KnowledgeFolderBrowser.folderPath(doc),
                                    ).filter(String::isNotBlank).joinToString(" / "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            onClick = { onPick(doc) },
                        )
                    }
                }
            }
        },
        confirmText = stringResource(R.string.knowledge_picker_manage),
        onConfirm = openKnowledgeLibrary?.let { open ->
            { onDismiss(); open() }
        },
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
    )
}
