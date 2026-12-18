package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.milestone.MilestoneDao
import io.zer0.muse.data.milestone.MilestoneEntity
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.text.DateFormat
import java.util.Date

internal val LocalOpenMilestoneSource = staticCompositionLocalOf<((String, String?) -> Unit)?> { null }

@Composable
internal fun MilestoneSourceSection(assistantId: String, onOpenSource: () -> Unit) {
    val dao: MilestoneDao = koinInject()
    val milestones by remember(dao) { dao.observeAll() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val visible = milestones.filter {
        it.assistantId == assistantId && it.dismissedAt == null &&
            !(it.type == "auto" && io.zer0.muse.data.milestone.CompanionshipMilestones.isCondition(it.conditionType))
    }
    if (visible.isEmpty()) return
    val openSource = LocalOpenMilestoneSource.current
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf<MilestoneEntity?>(null) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Text(stringResource(R.string.milestone_source_heading), style = MaterialTheme.typography.titleMedium)
        visible.forEach { milestone ->
            val title = milestone.title
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium)
                Text(
                    remember(milestone.createdAt) { DateFormat.getDateInstance().format(Date(milestone.createdAt)) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val sessionId = milestone.sessionId
                if (sessionId != null && openSource != null) {
                    MuseTextAction(
                        text = stringResource(
                            if (milestone.sourceMessageId == null) R.string.milestone_source_conversation else R.string.milestone_source_message,
                        ),
                        onClick = {
                            openSource(sessionId, milestone.sourceMessageId)
                            onOpenSource()
                        },
                    )
                }
                MuseTextAction(
                    text = stringResource(R.string.common_delete),
                    destructive = true,
                    onClick = { deleting = milestone },
                )
            }
        }
    }
    deleting?.let { milestone ->
        val failed = stringResource(R.string.common_save_failed)
        var saving by remember(milestone.id) { mutableStateOf(false) }
        ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete),
            itemName = milestone.title,
            onConfirm = {
                if (!saving) {
                    saving = true
                    scope.launch {
                        io.zer0.common.resultOf { dao.dismiss(milestone.id) }
                            .onSuccess { if (deleting == milestone) deleting = null }
                            .onError { _, error ->
                                io.zer0.common.Logger.w("Milestone", "Could not dismiss milestone", error)
                                io.zer0.muse.ui.common.feedback.MuseToast.show(failed)
                            }
                        saving = false
                    }
                }
            },
            onDismiss = { if (!saving) deleting = null },
        )
    }
}
