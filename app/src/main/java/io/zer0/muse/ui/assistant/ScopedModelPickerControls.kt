package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.model.ChatModelApplyResult
import io.zer0.muse.ui.model.ChatModelScope
import io.zer0.muse.ui.model.ModelPickerHistory
import io.zer0.muse.ui.model.ModelPickerHistoryStore
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

internal data class ChatModelScopeActions(
    val assistantName: String?,
    val scopes: List<ChatModelScope>,
    val onApply: suspend (ChatModelScope, ModelReference) -> ChatModelApplyResult,
    val onOpenLocalModels: (() -> Unit)?,
    val onOpenProviders: (() -> Unit)?,
    val onInherit: (suspend () -> ChatModelApplyResult)? = null,
    val nextTurnReceipt: ((ChatModelScope, ProviderConfig, Model) -> String?)? = null,
)

internal enum class ModelPickerCollection(val title: Int) {
    FREQUENT(R.string.ui106_models_frequent),
    FAVORITES(R.string.ui107_models_favorites),
    RECENT(R.string.ui107_models_recent),
    ALL(R.string.common_all),
}

@Composable
internal fun chatModelScopeLabel(scope: ChatModelScope, assistantName: String?): String = when (scope) {
    ChatModelScope.SESSION -> stringResource(R.string.ui107_models_session)
    ChatModelScope.ASSISTANT -> stringResource(R.string.ui107_models_assistant_default, assistantName.orEmpty())
    ChatModelScope.GLOBAL -> stringResource(R.string.model_switch_global_default)
    ChatModelScope.AGENT_FOREGROUND -> stringResource(R.string.agent_hub_route_foreground)
}

internal class ScopedModelPickerState(
    private val apply: (ChatModelScope, ModelReference, String, String?) -> Unit,
    val inherit: (() -> Unit)?,
    val setFavorite: ((ModelReference, Boolean) -> Unit)?,
    val history: ModelPickerHistory?,
    val error: Int?,
    val busy: Boolean,
) {
    fun applyModel(scope: ChatModelScope, reference: ModelReference, label: String, nextTurn: String?) =
        apply(scope, reference, label, nextTurn)
}

@Composable
internal fun rememberScopedModelPicker(
    actions: ChatModelScopeActions,
    onDismiss: () -> Unit,
    onVisionRequired: () -> Unit,
): ScopedModelPickerState {
    val context = LocalContext.current
    val resources = LocalResources.current
    val store = remember(context.applicationContext) { ModelPickerHistoryStore(context) }
    val coroutineScope = rememberCoroutineScope()
    var error by remember { mutableStateOf<Int?>(null) }
    var historyError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val historyFlow = remember(store) {
        store.history.catch { cause ->
            Logger.w("ModelPicker", "Could not read saved models", cause)
            historyError = true
        }
    }
    val history by historyFlow.collectAsStateWithLifecycle(initialValue = null)
    val setFavorite: ((ModelReference, Boolean) -> Unit)? = history?.let {
        { reference, favorite ->
            if (!busy) {
                busy = true
                error = null
                coroutineScope.launch {
                    try {
                        resultOf { store.setFavorite(reference, favorite) }.onError { _, cause ->
                            Logger.w("ModelPicker", "Could not save favorite", cause)
                            error = R.string.common_save_failed
                        }
                    } finally {
                        busy = false
                    }
                }
            }
        }
    }
    fun submit(
        reference: ModelReference?,
        label: String?,
        nextTurn: String?,
        save: suspend () -> ChatModelApplyResult,
    ) {
        if (busy) return
        busy = true
        error = null
        coroutineScope.launch {
            try {
                when (save()) {
                    ChatModelApplyResult.SAVED -> {
                        if (reference != null && label != null) {
                            val recorded = resultOf { store.recordApplied(reference) }
                                .onError { _, cause -> Logger.w("ModelPicker", "Could not update recent models", cause) }
                            val applied = listOfNotNull(resources.getString(R.string.ui107_models_applied, label), nextTurn)
                                .joinToString("\n")
                            val feedback = if (recorded.isSuccess) applied else {
                                "$applied\n" + resources.getString(R.string.ui107_models_history_unavailable)
                            }
                            MuseToast.show(feedback)
                        }
                        onDismiss()
                    }
                    ChatModelApplyResult.STALE -> error = R.string.ui107_models_chat_changed
                    ChatModelApplyResult.UNAVAILABLE -> error = R.string.ui107_models_unavailable
                    ChatModelApplyResult.DRAFT_REQUIRES_VISION -> onVisionRequired()
                    ChatModelApplyResult.FAILED -> error = R.string.common_save_failed
                }
            } finally {
                busy = false
            }
        }
    }
    return ScopedModelPickerState(
        apply = { scope, reference, label, nextTurn ->
            submit(reference, label, nextTurn) { actions.onApply(scope, reference) }
        },
        inherit = actions.onInherit?.let { save -> { submit(null, null, null, save) } },
        setFavorite = setFavorite,
        history = history,
        error = error ?: R.string.ui107_models_history_unavailable.takeIf { historyError },
        busy = busy,
    )
}

@Composable
internal fun ScopedModelPickerControls(
    scopes: List<ChatModelScope>,
    scope: ChatModelScope,
    actions: ChatModelScopeActions,
    tab: ModelPickerCollection,
    error: Int?,
    busy: Boolean,
    onScope: (ChatModelScope) -> Unit,
    onTab: (ModelPickerCollection) -> Unit,
) {
    if (scopes.size > 1) {
        val labels = scopes.map { chatModelScopeLabel(it, actions.assistantName) }
        MusePropertyOptions(
            title = stringResource(R.string.ui107_models_scope),
            options = labels,
            selectedIndex = scopes.indexOf(scope),
            onSelect = { if (!busy) onScope(scopes[it]) },
        )
    }
    val collectionLabel = stringResource(R.string.ui107_models_collections)
    MusePageTabs(
        tabs = ModelPickerCollection.entries.map { stringResource(it.title) },
        selectedIndex = tab.ordinal,
        onSelect = { onTab(ModelPickerCollection.entries[it]) },
        modifier = Modifier.semantics { contentDescription = collectionLabel },
        enabled = !busy,
        backgroundColor = MaterialTheme.colorScheme.surface,
    )
    if (error != null) {
        Text(
            stringResource(error),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScopedModelPickerFooter(actions: ChatModelScopeActions, busy: Boolean, onDismiss: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        actions.onOpenProviders?.let { open ->
            TextButton(enabled = !busy, onClick = {
                onDismiss()
                open()
            }) {
                Text(stringResource(R.string.onboarding_model_provider_title))
            }
        }
        actions.onOpenLocalModels?.let { open ->
            TextButton(enabled = !busy, onClick = {
                onDismiss()
                open()
            }) {
                Text(stringResource(R.string.ui107_models_local_models))
            }
        }
    }
}

@Composable
internal fun ConfirmScopedModel(
    scope: ChatModelScope,
    scopeLabel: String,
    modelName: String,
    providerName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val effect = when (scope) {
        ChatModelScope.SESSION -> return
        ChatModelScope.ASSISTANT -> R.string.ui107_models_confirm_assistant
        ChatModelScope.GLOBAL -> R.string.ui107_models_confirm_global
        ChatModelScope.AGENT_FOREGROUND -> R.string.model_scope_confirm_agent_foreground
    }
    MuseDialog(
        title = stringResource(R.string.ui107_models_confirm_title, scopeLabel),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.common_confirm),
        onConfirm = onConfirm,
        content = {
            Column(Modifier.fillMaxWidth()) {
                Text(modelName, style = MaterialTheme.typography.titleMedium)
                Text(providerName, style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(effect),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = MuseSpacing.sm),
                )
            }
        },
    )
}
