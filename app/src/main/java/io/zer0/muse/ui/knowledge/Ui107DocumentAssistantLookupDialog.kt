package io.zer0.muse.ui.knowledge

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup
import io.zer0.muse.knowledge.retrieval.saveAssistantLookup
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import kotlinx.coroutines.launch

@Composable
internal fun Ui107DocumentAssistantLookupDialog(
    database: MuseDb,
    document: KnowledgeDocEntity,
    onSaved: (KnowledgeDocEntity) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val generation = remember(document.id) { ProcessWriteGate.generation }
    val initial = document.allowsAssistantLookup()
    var checked by remember(document) { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    MuseDialog(
        title = document.title,
        onDismissRequest = { if (!saving) onClose() },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = { if (!saving) onClose() },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && checked != initial,
        content = {
            SettingsSwitchRow(
                title = stringResource(R.string.ui107_allow_assistant_lookup),
                subtitle = stringResource(R.string.ui107_allow_assistant_lookup_detail),
                checked = checked,
                onCheckedChange = { checked = it },
                enabled = !saving,
            )
        },
        onConfirm = {
            saving = true
            scope.launch {
                try {
                    val saved = resultOf { saveAssistantLookup(database, document, checked, generation) }
                        .onError { _, error -> Logger.w("KnowledgeAccess", "Could not update the document access setting", error) }
                        .getOrNull()
                    if (saved != null) {
                        onSaved(saved)
                        onClose()
                    } else {
                        MuseToast.show(context.getString(R.string.common_save_failed))
                    }
                } finally {
                    saving = false
                }
            }
        },
    )
}
