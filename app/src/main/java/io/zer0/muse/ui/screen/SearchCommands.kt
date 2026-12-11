package io.zer0.muse.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatHistoryResetDialog
import io.zer0.muse.ui.chat.ChatHistoryResetRequest
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.CommandEntry
import io.zer0.muse.ui.chat.SlashCommand
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.plugin.rememberPluginCommandHost
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val searchCommandName = Regex("[a-zA-Z][a-zA-Z0-9_-]{0,31}")

internal fun isExplicitSearchCommand(query: String): Boolean {
    val text = query.trim()
    if (!text.startsWith('/')) return false
    if (text == "/") return true
    val name = text.drop(1).takeWhile { !it.isWhitespace() }
    return searchCommandName.matches(name)
}

internal data class SearchCommandMatch(val invocation: String, val description: String)

internal data class SearchCommandState(
    val matches: List<SearchCommandMatch>,
    val feedback: String?,
    val canExecute: Boolean,
    val running: Boolean,
    val execute: () -> Unit,
)

@Composable
internal fun rememberSearchCommands(
    query: String,
    viewModel: ChatViewModel,
    shortcuts: List<CommandEntry>,
    allowChatCommands: Boolean,
): SearchCommandState {
    val invocation = query.trim()
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var feedback by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var resetRequest by remember { mutableStateOf<ChatHistoryResetRequest?>(null) }
    val plugins = rememberPluginCommandHost(setInput = { feedback = it })
    LaunchedEffect(query) {
        feedback = null
        plugins.refresh(query)
    }
    resetRequest?.let { request ->
        ChatHistoryResetDialog(
            onDismiss = { resetRequest = null },
            onConfirm = {
                resetRequest = null
                viewModel.confirmChatHistoryReset(request)
            },
        )
    }
    val matches = buildList {
        shortcuts.forEach { add(SearchCommandMatch(it.command, resources.getString(it.labelRes))) }
        if (allowChatCommands) {
            SlashCommand.entries.forEach { add(SearchCommandMatch("/${it.command}", resources.getString(it.descriptionResId))) }
        }
        plugins.suggestions.forEach { add(SearchCommandMatch("/${it.name}", it.description)) }
    }.distinctBy(SearchCommandMatch::invocation)
        .filter { it.invocation.startsWith(invocation, ignoreCase = true) }
    val canExecute = invocation.length > 1
    val execute: () -> Unit = execute@{
        if (!canExecute || running) return@execute
        feedback = null
        val shortcut = shortcuts.firstOrNull { it.command.equals(invocation, ignoreCase = true) }
        if (shortcut != null) {
            shortcut.action()
            return@execute
        }
        if (allowChatCommands && viewModel.executeSlashCommand(invocation, fromSearch = true) { resetRequest = it }) {
            return@execute
        }
        running = true
        scope.launch {
            try {
                if (!plugins.handle(invocation, owner = "search")) {
                    feedback = resources.getString(R.string.search_command_unavailable)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("SearchCommands", "Command execution failed", failure)
                feedback = resources.getString(R.string.search_command_failed)
            } finally {
                running = false
            }
        }
    }
    return SearchCommandState(matches, feedback, canExecute, running, execute)
}

@Composable
internal fun SearchCommandResults(
    state: SearchCommandState,
    onPick: (String) -> Unit,
    onExecute: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        if (state.canExecute) {
            item("execute") {
                MuseCapsuleButton(
                    text = stringResource(R.string.search_command_run),
                    onClick = onExecute,
                    enabled = !state.running,
                    fillWidth = false,
                )
            }
        }
        state.feedback?.let { feedback ->
            item("feedback") {
                SelectionContainer {
                    Text(
                        text = feedback,
                        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        items(state.matches, key = SearchCommandMatch::invocation) { result ->
            HomeDirectoryRow(
                title = result.invocation,
                supporting = result.description,
                onClick = { onPick(result.invocation) },
            )
        }
    }
}
