package io.zer0.muse.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.session.RetainedFavorite
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date

@Composable
internal fun RetainedFavoritesAction(viewModel: ChatViewModel, dateFormat: SimpleDateFormat) {
    val revision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    var showing by remember(revision) { mutableStateOf(false) }
    MuseTactileButton(
        icon = MuseIcons.history,
        contentDescription = stringResource(R.string.favorite_retained),
        onClick = { showing = true },
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (showing && !ProcessWriteGate.restoring) {
        RetainedFavoritesDialog(viewModel, dateFormat) { showing = false }
    }
}

@Composable
private fun RetainedFavoritesDialog(viewModel: ChatViewModel, dateFormat: SimpleDateFormat, close: () -> Unit) {
    val generation = remember { ProcessWriteGate.generation }
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf<RetainedFavorite?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    val itemsFlow = remember(viewModel) {
        viewModel.retainedFavorites().catch { error ->
            Logger.w("Favorites", "Could not load retained messages", error)
            loadFailed = true
        }
    }
    val originals by itemsFlow.collectAsStateWithLifecycle(initialValue = null)
    fun change(item: RetainedFavorite, delete: Boolean) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                failed = !viewModel.changeRetainedFavorite(item, generation, delete)
                target = null
            } finally {
                saving = false
            }
        }
    }
    MuseDialog(
        title = stringResource(R.string.favorite_retained),
        onDismissRequest = { if (!saving) close() },
        dismissText = stringResource(R.string.common_close),
        onDismiss = { if (!saving) close() },
        scrollContent = false,
        content = {
            val rows = originals
            if (failed) Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
            when {
                loadFailed -> Text(stringResource(R.string.common_load_failed))
                rows == null -> MuseSpinner()
                rows.isEmpty() -> Text(stringResource(R.string.favorite_retained_empty))
                else -> LazyColumn {
                    items(rows, key = { it.id }) { item ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(dateFormat.format(Date(item.createdAt)), style = MaterialTheme.typography.labelMedium)
                            Text(
                                InternalMarkupSanitizer.displayContent(item.preview)
                                    .ifBlank { stringResource(R.string.ux91_daily_view_image) },
                                maxLines = 3,
                            )
                            Row {
                                MuseTextAction(stringResource(R.string.chat_favorite_add), { change(item, false) }, !saving)
                                MuseTextAction(
                                    stringResource(R.string.recently_deleted_permanent_delete),
                                    { target = item },
                                    enabled = !saving && !item.hasDependents,
                                    destructive = true,
                                )
                            }
                        }
                    }
                }
            }
        },
    )
    target?.takeIf { item ->
        originals?.any { it.id == item.id && it.sessionId == item.sessionId && !it.hasDependents } == true
    }?.let { item ->
        MuseDialog(
            title = stringResource(R.string.recently_deleted_permanent_delete_confirm),
            content = { Text(InternalMarkupSanitizer.displayContent(item.preview)) },
            onDismissRequest = { if (!saving) target = null },
            confirmEnabled = !saving,
            confirmText = stringResource(R.string.recently_deleted_permanent_delete),
            destructive = true,
            onConfirm = { change(item, true) },
        )
    }
}
