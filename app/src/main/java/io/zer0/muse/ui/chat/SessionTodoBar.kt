package io.zer0.muse.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.tools.TodoTool
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.taskcard.ProgressCardHeader
import io.zer0.muse.ui.taskcard.ProgressCardSummary
import io.zer0.muse.ui.taskcard.ProgressHeaderIndicator
import io.zer0.muse.ui.taskcard.ProgressStateIcon
import io.zer0.muse.ui.taskcard.ProgressStepState
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
fun SessionTodoBar(sessionId: String, modifier: Modifier = Modifier, showSettled: Boolean = true) {
    if (sessionId.isBlank()) return
    key(sessionId) {
        val todoList by remember(sessionId) { TodoTool.observeTodos(sessionId) }
            .collectAsStateWithLifecycle(initialValue = TodoTool.TodoList())
        SessionTodoContent(todoList.todos, modifier, showSettled = showSettled)
    }
}

internal fun sessionTodoState(status: String): ProgressStepState = when (status) {
    "completed" -> ProgressStepState.DONE
    "in_progress" -> ProgressStepState.RUNNING
    "pending" -> ProgressStepState.PENDING
    else -> ProgressStepState.UNKNOWN
}

internal fun sessionTodoSummary(todos: List<TodoTool.TodoItem>): ProgressCardSummary {
    val states = todos.map { sessionTodoState(it.status) }
    val runningIndex = states.indexOf(ProgressStepState.RUNNING)
    val currentIndex = if (runningIndex >= 0) runningIndex else states.indexOf(ProgressStepState.PENDING)
    val current = todos.getOrNull(currentIndex)
    val currentTitle = if (runningIndex >= 0) current?.let { it.activeForm.ifBlank { it.content } } else current?.content
    return ProgressCardSummary(
        states = states,
        settled = states.isNotEmpty() && states.all { it == ProgressStepState.DONE },
        currentIndex = currentIndex,
        currentTitle = currentTitle,
    )
}

@Composable
private fun SessionTodoContent(
    todos: List<TodoTool.TodoItem>,
    modifier: Modifier = Modifier,
    showSettled: Boolean = true,
) {
    if (todos.isEmpty()) return

    var showSheet by rememberSaveable { mutableStateOf(false) }
    val summary = remember(todos) { sessionTodoSummary(todos) }
    val signature = remember(todos) { todos.joinToString("|") { "${it.content}:${it.status}" } }
    var dismissedSignature by rememberSaveable { mutableStateOf<String?>(null) }
    if (summary.settled && (!showSettled || dismissedSignature == signature)) return
    val title = stringResource(R.string.ux91_planui_session_todo)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xxs),
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ProgressCardHeader(
                title = title,
                summary = summary,
                actionLabel = stringResource(R.string.common_expand),
                indicator = ProgressHeaderIndicator.SHEET,
                onClick = { showSheet = true },
                modifier = Modifier.weight(1f),
            )
            if (summary.settled) {
                IconButton(onClick = { dismissedSignature = signature }) {
                    Icon(
                        imageVector = MuseIcons.x,
                        contentDescription = stringResource(R.string.common_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showSheet) {
        MuseBottomSheet(
            onDismissRequest = { showSheet = false },
            scrollContent = false,
            headerContent = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = MuseSpacing.sm),
                )
            },
        ) {
            LazyColumn(contentPadding = PaddingValues(bottom = MuseSpacing.sm)) {
                items(todos) { item ->
                    val state = sessionTodoState(item.status)
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = MuseIconSizes.touchTarget)
                            .padding(vertical = MuseSpacing.xs),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        ProgressStateIcon(state)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.content, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = stringResource(state.labelRes),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
