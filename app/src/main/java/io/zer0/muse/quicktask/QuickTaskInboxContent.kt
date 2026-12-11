package io.zer0.muse.quicktask

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

internal val QuickTaskAction.existingReceiptResource: Int
    get() = when (this) {
        QuickTaskAction.CALENDAR -> R.string.quick_task_inbox_calendar
        QuickTaskAction.TODO -> R.string.quick_task_inbox_todo
        QuickTaskAction.CHECKLIST -> R.string.quick_task_inbox_checklist
    }

@Composable
internal fun QuickTaskInboxContent(
    materials: List<QuickTaskInboxMaterial>,
    busy: Boolean,
    onOpen: (QuickTaskInboxMaterial) -> Unit,
    onRemove: (QuickTaskInboxMaterial) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    if (materials.isEmpty()) {
        MuseEmptyState(
            icon = MuseIcons.inbox,
            title = stringResource(R.string.quick_task_inbox_no_materials),
            subtitle = stringResource(R.string.quick_task_inbox_empty),
        )
        return
    }
    val visible = remember(materials, query) { materials.filter { it.matches(query) } }
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        MuseSearchField(
            query = query,
            onQueryChange = { query = it.take(120) },
            placeholder = stringResource(R.string.quick_task_inbox_search),
        )

        if (visible.isEmpty()) {
            MuseEmptyState(
                icon = MuseIcons.search,
                title = stringResource(R.string.quick_task_inbox_no_results),
            )
        } else {
            CardGroup {
                visible.forEach { material ->
                    val leadingIcon = when {
                        material.audio != null -> MuseIcons.clock
                        material.files.isNotEmpty() || material.fromFile -> MuseIcons.fileText
                        else -> MuseIcons.inbox
                    }
                    val snippet = remember(material.id, material.text, material.receivedAt) {
                        val timeText = DateUtils.getRelativeTimeSpanString(
                            material.receivedAt,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                            DateUtils.FORMAT_ABBREV_RELATIVE,
                        ).toString()
                        val preview = material.text
                            .lineSequence()
                            .map(String::trim)
                            .filter(String::isNotBlank)
                            .drop(if (material.files.isEmpty()) 1 else 0)
                            .firstOrNull()
                            .orEmpty()
                            .take(60)
                        if (preview.isNotBlank()) "$timeText · $preview" else timeText
                    }
                    item(
                        key = material.id,
                        onClick = if (busy) null else ({ onOpen(material) }),
                        leadingContent = {
                            Icon(
                                imageVector = leadingIcon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                        headlineContent = {
                            Text(
                                text = material.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = {
                            Text(
                                text = snippet,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MuseTactileButton(
                                    icon = MuseIcons.trash,
                                    contentDescription = stringResource(R.string.quick_task_inbox_remove),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    enabled = !busy,
                                    onClick = { removeId = material.id },
                                )
                                Icon(
                                    imageVector = MuseIcons.chevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    val candidate = materials.firstOrNull { it.id == removeId }
    if (candidate != null) {
        MuseDialog(
            onDismissRequest = { removeId = null },
            title = stringResource(R.string.quick_task_inbox_remove),
            content = { Text(stringResource(R.string.quick_task_inbox_remove_detail)) },
            confirmText = stringResource(R.string.quick_task_remove),
            confirmEnabled = !busy,
            onConfirm = {
                removeId = null
                onRemove(candidate)
            },
            destructive = true,
        )
    }
}
