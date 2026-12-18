package io.zer0.muse.ui.knowledge

import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.room.withTransaction
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.knowledge.KnowledgeBaseDao
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.retrieval.resolveReadAccess
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.navigation.rememberSendQuickNote
import io.zer0.muse.ui.quicknotes.QuickNoteChatText
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.combine
import org.koin.compose.koinInject

internal data class Ui106KnowledgeDraftRoute(
    val controller: NavHostController,
    val entry: NavBackStackEntry,
    val viewModel: ChatViewModel,
)

internal val LocalUi106KnowledgeDraftRoute = staticCompositionLocalOf<Ui106KnowledgeDraftRoute?> { null }

@Composable
internal fun rememberKnowledgeAskExcerptAction(
    doc: KnowledgeDocEntity,
    body: String,
    bodyOffset: Int,
    isSourceCurrent: () -> Boolean,
    sourceVersion: String,
    assistantLookupAllowed: Boolean,
): MuseFloatingActionItem? {
    val route = LocalUi106KnowledgeDraftRoute.current ?: return null
    val state by route.viewModel.state.collectAsStateWithLifecycle()
    val assistant = state.currentAssistant ?: return null
    val assistants: AssistantRepository = koinInject()
    val dao: KnowledgeDocDao = koinInject()
    val libraries: KnowledgeBaseDao = koinInject()
    val rag: RagService = koinInject()
    val database: MuseDb = koinInject()
    val allAssistants by assistants.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val liveAssistant = allAssistants.firstOrNull { it.id == assistant.id && it.enabled }
    val resources = LocalResources.current

    suspend fun canRead(recipient: AssistantEntity): Boolean {
        if (!isSourceCurrent() || recipient.id != assistant.id || !recipient.enabled) return false
        val generation = ProcessWriteGate.generation
        val readable = database.withTransaction {
            if (readKnowledgeReaderSource(database, doc.id)?.version != sourceVersion) return@withTransaction false
            val current = dao.getLibraryDocument(doc.id) ?: return@withTransaction false
            val currentRecipient = assistants.getById(recipient.id) ?: return@withTransaction false
            // Read the current binding and source together so one revision authorizes the text on screen.
            if (!currentRecipient.enabled || current != doc || libraries.getById(current.kbId) == null) {
                return@withTransaction false
            }
            rag.resolveReadAccess(currentRecipient, assistants).allows(current)
        }
        return readable && isSourceCurrent() && !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation
    }

    val allowed by key(doc, liveAssistant, sourceVersion, assistantLookupAllowed) {
        produceState<Boolean?>(null) {
            if (!assistantLookupAllowed) return@produceState
            val recipient = liveAssistant ?: return@produceState
            val accessChanges = database.invalidationTracker.createFlow("knowledge_folders", "knowledge_docs", "knowledge_bases")
            combine(accessChanges, ProcessWriteGate.restoreChanges) { _, _ -> Unit }.collect {
                value = resultOf { canRead(recipient) }
                    .onError { _, error -> Logger.w("KnowledgeReader", "Could not check passage access", error) }
                    .getOrNull() == true
            }
        }
    }
    val handoff = route.controller.rememberSendQuickNote(route.entry, route.viewModel, draftGuard = ::canRead)
    val assistantName = liveAssistant?.name?.takeIf(String::isNotBlank)
    var showPicker by remember(doc, liveAssistant, sourceVersion) { mutableStateOf(false) }

    val canAsk = assistantLookupAllowed && allowed == true && assistantName != null
    if (!canAsk && showPicker) {
        LaunchedEffect(Unit) { showPicker = false }
    }
    if (showPicker && canAsk && assistantName != null) {
        var selection by remember(body) { mutableStateOf(TextFieldValue(body)) }
        val selectedText = selection.text.substring(selection.selection.min, selection.selection.max).trim()
        MuseDialog(
            title = stringResource(R.string.ui106_handoff_select_excerpt),
            onDismissRequest = { showPicker = false },
            confirmText = stringResource(R.string.ui106_handoff_open_draft),
            confirmEnabled = selectedText.isNotEmpty() && !handoff.opening && !state.isSwitchingSession,
            confirmModifier = Modifier.testTag("ui106_handoff_open_draft"),
            onConfirm = {
                val source = KnowledgeDocumentSelection.passageLabel(
                    doc, bodyOffset + selection.selection.min, bodyOffset + selection.selection.max, sourceVersion,
                )
                val question = resources.getString(R.string.ui106_handoff_excerpt_question)
                showPicker = false
                handoff.open(QuickNoteChatText(source, question, canSendTextAlone = false), null)
            },
            content = {
                Column {
                    Text(
                        stringResource(R.string.ui106_handoff_excerpt_recipient, assistantName),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = MuseSpacing.sm),
                    )
                    BasicTextField(
                        value = selection,
                        onValueChange = { selection = selection.copy(selection = it.selection) },
                        readOnly = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        modifier = Modifier.fillMaxWidth().heightIn(max = MusePaddings.dialogContentMaxHeight)
                            .testTag("ui106_handoff_selectable_body"),
                    )
                }
            },
        )
    }
    val label = when {
        !assistantLookupAllowed -> R.string.ui110_reader_ask_lookup_off
        allowed == false -> R.string.ui110_reader_ask_no_access
        else -> R.string.ui106_handoff_select_excerpt
    }
    return MuseFloatingActionItem(
        key = "askExcerpt",
        icon = MuseIcons.messages,
        label = stringResource(label),
        enabled = canAsk && !handoff.opening && !state.isSwitchingSession,
        onClick = { showPicker = true },
    )
}
