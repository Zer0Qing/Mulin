package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeSearchRow
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private sealed interface KnowledgePickerResults {
    data object Loading : KnowledgePickerResults
    data object Failed : KnowledgePickerResults
    data class Ready(val documents: List<KnowledgeSearchRow>) : KnowledgePickerResults
}

@Composable
internal fun GroupChatKnowledgePicker(
    chatId: String,
    onSelect: suspend (String) -> Boolean,
    onOpenLibrary: () -> Unit,
    onDismiss: () -> Unit,
    dao: KnowledgeDocDao = koinInject(),
) {
    var query by rememberSaveable(chatId) { mutableStateOf("") }
    var retry by rememberSaveable(chatId) { mutableStateOf(0) }
    var adding by remember(chatId) { mutableStateOf(false) }
    var rejected by rememberSaveable(chatId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val results by produceState<KnowledgePickerResults>(KnowledgePickerResults.Loading, dao, query, retry) {
        value = KnowledgePickerResults.Loading
        if (query.isNotBlank()) delay(180)
        try {
            dao.searchVisibleDocuments(query.trim()).collect { value = KnowledgePickerResults.Ready(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("GroupChatKnowledge", "Could not list documents for the group", error)
            value = KnowledgePickerResults.Failed
        }
    }
    MuseDialog(
        title = stringResource(R.string.chat_knowledge_dialog_title),
        dismissText = stringResource(R.string.common_close),
        onDismissRequest = onDismiss,
        onDismiss = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                MuseTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        rejected = false
                    },
                    placeholder = { Text(stringResource(R.string.knowledge_search_placeholder)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                if (rejected) {
                    Text(stringResource(R.string.groupchat_knowledge_reference_failed), color = MaterialTheme.colorScheme.error)
                }
                when (val current = results) {
                    KnowledgePickerResults.Loading -> MuseSpinner(size = MuseIconSizes.iconMedium)
                    KnowledgePickerResults.Failed -> {
                        Text(stringResource(R.string.common_load_failed))
                        MuseCapsuleButton(stringResource(R.string.common_retry), onClick = { retry += 1 })
                    }
                    is KnowledgePickerResults.Ready -> {
                        if (current.documents.isEmpty()) {
                            Text(stringResource(if (query.isBlank()) R.string.knowledge_empty_title else R.string.groupchat_knowledge_no_matches))
                            if (query.isBlank()) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.groupchat_open_knowledge),
                                    variant = IosCapsuleButtonVariant.Text,
                                    onClick = onOpenLibrary,
                                )
                            }
                        }
                        current.documents.forEach { document ->
                            MuseListItem(
                                headlineContent = { Text(document.title) },
                                supportingContent = {
                                    Text(document.excerpt, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                },
                                onClick = {
                                    if (!adding) {
                                        adding = true
                                        rejected = false
                                        scope.launch {
                                            try {
                                                if (onSelect(document.id)) onDismiss() else rejected = true
                                            } finally {
                                                adding = false
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}
