package io.zer0.muse.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.Ui107DailyActionSources
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.todo.SessionTodoRepository
import io.zer0.muse.data.ui107DailyActionId
import io.zer0.muse.data.updateUi107DailyTodo
import io.zer0.muse.tools.TodoTool
import io.zer0.muse.ui.chat.sessionTodoState
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun Ui107DailyActionTodos(
    entry: DailyBriefingRecord,
    conversations: BriefingConversations,
    onDismiss: () -> Unit,
    onOpenSource: () -> Unit,
) {
    val session = entry.source?.sessionId ?: return
    val repository: SessionTodoRepository = koinInject()
    val database: MuseDb = koinInject()
    val settings: SettingsRepository = koinInject()
    val sources = remember(settings, conversations) { Ui107DailyActionSources(settings, conversations) }
    val live = rememberBriefingContent(entry, conversations, includeImage = false)
    val scope = rememberCoroutineScope()
    val generation by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    var working by remember(entry.ui107DailyActionId(), generation) { mutableStateOf(false) }
    var failed by remember(entry.ui107DailyActionId(), generation) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    MuseSelectionSheet(
        title = stringResource(R.string.ux91_planui_session_todo),
        onDismissRequest = onDismiss,
        canDismiss = { !working },
        footerContent = if (live is BriefingConversations.Content.Available) {
            {
                MuseCapsuleButton(
                    text = stringResource(R.string.user_inbox_open_original),
                    onClick = onOpenSource,
                    enabled = !working,
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Medium,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                    labelMaxLines = 2,
                )
            }
        } else {
            null
        },
    ) {
        when (live) {
            null -> Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.lg),
                contentAlignment = Alignment.Center,
            ) {
                MuseSpinner()
            }
            BriefingConversations.Content.Unavailable -> Text(
                stringResource(R.string.ux91_daily_source_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            is BriefingConversations.Content.Available -> {
                val snapshot by remember(repository, session) { repository.observe(session) }
                    .collectAsStateWithLifecycle(initialValue = null, minActiveState = Lifecycle.State.RESUMED)
                val current = snapshot
                when {
                    current == null -> Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        MuseSpinner()
                    }
                    current.todos.isEmpty() -> Text(
                        stringResource(R.string.ui106_daily_no_session_todos),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    else -> {
                        Text(
                            stringResource(
                                R.string.ui107_dailyact_todo_progress,
                                current.todos.count { it.status == "completed" },
                                current.todos.size,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        MuseSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MuseShapes.semiLarge,
                            color = colors.surfaceContainerLow,
                            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                current.todos.forEachIndexed { index, item ->
                                    if (index > 0) MuseDivider(startIndent = MuseSpacing.md)
                                    Ui107DailyTodoRow(item, enabled = !working) { completed ->
                                        val currentGeneration = ProcessWriteGate.generation
                                        working = true
                                        failed = false
                                        scope.launch {
                                            try {
                                                failed = !updateUi107DailyTodo(
                                                    database, repository, sources, entry,
                                                    currentGeneration, current, index, completed,
                                                )
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (error: Exception) {
                                                Logger.w("DailyAction", "Could not update the session todo", error)
                                                failed = true
                                            } finally {
                                                working = false
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (failed) {
                    Text(
                        stringResource(R.string.ui107_dailyact_todo_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
    }
}

@Composable
private fun Ui107DailyTodoRow(item: TodoTool.TodoItem, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val completed = item.status == "completed"
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.medium)
            .toggleable(value = completed, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseCheckbox(checked = completed, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(
                item.content,
                style = MaterialTheme.typography.bodyMedium,
                color = if (completed) colors.onSurfaceVariant else colors.onSurface,
            )
            Text(
                stringResource(sessionTodoState(item.status).labelRes),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
