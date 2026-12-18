package io.zer0.muse.quicktask

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ArchivedOriginal(
    val file: QuickTaskInboxFile,
    val materials: List<QuickTaskInboxMaterial>,
)

internal fun archiveOriginals(materials: List<QuickTaskInboxMaterial>): List<ArchivedOriginal> =
    materials.flatMap { material -> material.files.map { file -> file to material } }
        .groupBy { (file, _) -> file.hash }
        .values.map { entries ->
            ArchivedOriginal(entries.first().first, entries.map { it.second })
        }

@Composable
internal fun MaterialOriginalArchiveAction(
    materials: List<QuickTaskInboxMaterial>,
    enabled: Boolean,
    store: QuickTaskStore? = null,
    onOpen: (QuickTaskInboxMaterial) -> Unit,
) {
    val originals = remember(materials) { archiveOriginals(materials) }
    if (originals.isEmpty()) return
    var visible by rememberSaveable { mutableStateOf(false) }
    // 现在存在哪：本机收件箱还留着的副本；来源由来源行单独说明。
    val localCopies by produceState<Map<String, Boolean>>(initialValue = emptyMap<String, Boolean>(), materials, store) {
        value = if (store == null) emptyMap() else withContext(Dispatchers.IO) {
            originals.associate { row ->
                row.file.hash to row.materials.any { source -> store.hasOriginalCopy(source.id, row.file) }
            }
        }
    }
    TaskTextButton(R.string.material_archive_title, enabled) { visible = true }
    if (visible) {
        MuseSelectionSheet(
            title = stringResource(R.string.material_archive_title),
            onDismissRequest = { visible = false },
            scrollContent = false,
        ) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                items(originals, key = { it.file.hash }) { row ->
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        Text(row.file.title, style = MaterialTheme.typography.titleSmall)
                        val present = localCopies[row.file.hash]
                        Text(
                            when (present) {
                                true -> stringResource(
                                    R.string.material_archive_source_entry,
                                    stringResource(R.string.quick_task_inbox_title),
                                    stringResource(R.string.agent_hub_squad_local_compute),
                                )
                                false -> stringResource(R.string.workspace_history_original_unavailable)
                                null -> stringResource(R.string.quick_task_inbox_title)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        row.materials.forEach { source ->
                            val label = source.text.lineSequence().firstOrNull { it.isNotBlank() }?.take(80) ?: source.label
                            val time = remember(source.receivedAt) {
                                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(source.receivedAt))
                            }
                            val imported = source.packageSources.map { it.take(8) }
                            val provenance = when {
                                imported.isNotEmpty() -> stringResource(
                                    R.string.material_archive_signed_source,
                                    imported.joinToString(", "),
                                )
                                source.chatSessionId != null -> stringResource(R.string.material_archive_chat_source)
                                else -> stringResource(R.string.material_archive_inbox_source)
                            }
                            MuseSurface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = MuseShapes.medium,
                                onClick = {
                                    visible = false
                                    onOpen(source)
                                },
                            ) {
                                Column(Modifier.fillMaxWidth().padding(MuseSpacing.sm)) {
                                    Text(label, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        stringResource(R.string.material_archive_source_entry, provenance, time),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                        MuseDivider(startIndent = io.zer0.muse.ui.theme.MuseElevation.none)
                    }
                }
            }
        }
    }
}
