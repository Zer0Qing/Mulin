package io.zer0.muse.ui.settings

import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.common.FileSizeFormatter
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class SelectedDocument(val name: String?, val size: Long?)

@Composable
internal fun Ui106ImportFileReview(uri: Uri, configOnly: Boolean, onDismiss: () -> Unit, onImport: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val document by produceState<SelectedDocument?>(null, uri) {
        value = resultOf {
            withContext(Dispatchers.IO) {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }
                            ?.let { cursor.getString(it) }
                        val size = cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }
                            ?.let { cursor.getLong(it) }?.takeIf { it >= 0L }
                        SelectedDocument(name, size)
                    }
            }
        }.onError { _, _ ->
            Logger.w("DataImportPage", "Could not read selected document metadata")
        }.getOrNull()
    }

    MuseDialog(
        title = stringResource(R.string.ui106_safety_import_review),
        onDismissRequest = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                document?.name?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                document?.size?.let { Text(FileSizeFormatter.format(it), style = MaterialTheme.typography.bodyMedium) }
                Text(
                    stringResource(
                        if (configOnly) R.string.ui106_safety_import_config else R.string.ui106_safety_import_archive,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmText = stringResource(R.string.ui106_safety_import_file),
        onConfirm = onImport,
        onDismiss = onDismiss,
    )
}
