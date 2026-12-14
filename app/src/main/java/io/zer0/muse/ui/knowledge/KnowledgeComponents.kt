// 知识库(KB)与文件夹的生命周期组件 — 供合并后的 KnowledgeScreen 复用。
// 从原 KnowledgeBaseManagePage 抽出(KbRow / KbEditDialog),并新增文件夹操作。
@file:Suppress("TooManyFunctions", "FunctionNaming", "LongParameterList")

package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.settings.SettingField
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

@Composable
internal fun KnowledgeLibraryChooser(
    title: String,
    libraries: List<KnowledgeBaseEntity>,
    onSelect: (KnowledgeBaseEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseDialog(
        title = title,
        onDismissRequest = onDismiss,
        onDismiss = onDismiss,
        dismissText = stringResource(R.string.common_cancel),
        scrollContent = false,
        content = {
            if (libraries.isEmpty()) {
                Text(stringResource(R.string.knowledge_no_library_to_choose))
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    items(libraries, key = { it.id }) { library ->
                        Ui106LibraryAction(
                            label = library.name,
                            detail = library.description.takeIf(String::isNotBlank),
                            icon = MuseIcons.book,
                            onClick = { onSelect(library) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
    )
}

/**
 * v2.4.6: KB 行操作集合 — 聚合成一个参数,避免 LongParameterList。
 */
data class KbRowActions(
    val onOpen: () -> Unit,
    val onEdit: () -> Unit,
    val onDelete: () -> Unit,
    val onReindex: () -> Unit,
    val onAddDocument: () -> Unit,
)

@Composable
fun KbRow(kb: KnowledgeBaseEntity, actions: KbRowActions, indexRunning: Boolean = false) {
    Ui106LibraryListRow(kb, actions, indexRunning)
}

/** 知识库与文件夹使用相同的触摸目标。 */
@Composable
fun KbActionIcon(icon: ImageVector, contentDescription: String, tint: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(MuseIconSizes.touchTarget)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(MuseIconSizes.iconMedium))
    }
}

@Composable
internal fun KbEditDialog(
    title: String,
    initialName: String,
    initialDescription: String,
    onSave: suspend (name: String, description: String) -> Int?,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(initialName) }
    var description by rememberSaveable { mutableStateOf(initialDescription) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    val dismiss = { if (!saving) onDismiss() }
    val canSave = !saving && name.isNotBlank() &&
        (name.trim() != initialName || description.trim() != initialDescription) &&
        error != R.string.kb_manage_changed && error != R.string.kb_manage_unavailable
    MuseDialog(
        onDismissRequest = dismiss,
        title = title,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                SettingField(
                    label = stringResource(R.string.common_name),
                    value = name,
                    onValueChange = { name = it },
                    enabled = !saving,
                )
                SettingField(
                    label = stringResource(R.string.kb_manage_desc_label),
                    value = description,
                    onValueChange = { description = it },
                    enabled = !saving,
                )
                error?.let {
                    Text(stringResource(it), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmText = stringResource(if (saving) R.string.knowledge_document_saving else R.string.common_save),
        confirmEnabled = canSave,
        onConfirm = {
            if (canSave && !saving) {
                saving = true
                error = null
                scope.launch {
                    try {
                        val failure = onSave(name.trim(), description.trim())
                        if (failure == null) onDismiss() else error = failure
                    } finally {
                        saving = false
                    }
                }
            }
        },
        dismissText = if (saving) null else stringResource(R.string.common_cancel),
        onDismiss = dismiss,
    )
}
