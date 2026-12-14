package io.zer0.muse.ui.terminal

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeId
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeStore
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.workspace.WorkspaceLocation
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

private enum class WorkspaceOutput(val label: Int) {
    DIRECTORY(R.string.ui107_system_terminal_files),
    SPACE(R.string.ui107_system_terminal_space),
    ENVIRONMENT(R.string.ui107_system_terminal_env),
}

private sealed interface WorkspaceReading {
    data class Directory(val names: List<String>, val truncated: Boolean) : WorkspaceReading
    data class Space(val bytes: Long) : WorkspaceReading
    data class Environment(val state: RuntimeState) : WorkspaceReading
}

@Composable
internal fun TerminalWorkspaceOutput(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var selection by remember { mutableStateOf(WorkspaceOutput.DIRECTORY) }
    var attempts by remember { mutableIntStateOf(0) }
    var reading by remember(selection, attempts) { mutableStateOf<Result<WorkspaceReading>?>(null) }
    LaunchedEffect(selection, attempts) {
        reading = try {
            Result.success(runInterruptible(Dispatchers.IO) { readWorkspace(context, selection) })
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("TerminalWorkspaceOutput", "Could not read the workspace status")
            Result.failure(failure)
        }
    }
    MuseSelectionSheet(title = stringResource(R.string.ui107_system_terminal_output), onDismissRequest = onDismiss) {
        MusePropertyOptions(
            title = stringResource(R.string.ui107_system_terminal_output_type),
            options = WorkspaceOutput.entries.map { stringResource(it.label) },
            selectedIndex = selection.ordinal,
            onSelect = { selection = WorkspaceOutput.entries[it] },
        )
        val current = reading
        val value = current?.getOrNull()
        CardGroup {
            item(headlineContent = {
                SelectionContainer {
                    val text = when (value) {
                        is WorkspaceReading.Directory -> when {
                            value.names.isEmpty() -> stringResource(R.string.ui107_system_terminal_empty)
                            value.truncated -> value.names.joinToString("\n") + "\n" +
                                stringResource(R.string.ui107_system_terminal_truncated, value.names.size)
                            else -> value.names.joinToString("\n")
                        }
                        is WorkspaceReading.Space -> stringResource(
                            R.string.ui107_system_terminal_bytes, Formatter.formatFileSize(context, value.bytes),
                        )
                        is WorkspaceReading.Environment -> when (val state = value.state) {
                            RuntimeState.NotInstalled -> stringResource(R.string.ui107_system_runtime_missing)
                            is RuntimeState.Broken -> stringResource(R.string.onboarding_runtime_needs_repair)
                            is RuntimeState.Ready -> stringResource(
                                R.string.ui107_system_terminal_runtime,
                                state.revision,
                                stringResource(if (state.hasPython) R.string.runtime_local_python else R.string.runtime_local_node),
                            )
                        }
                        null -> stringResource(if (current == null) R.string.debug_loading else R.string.ui107_system_terminal_failed)
                    }
                    Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            })
            actionItem(
                title = stringResource(R.string.settings_diagnostics_refresh),
                enabled = current != null,
                onClick = { attempts++ },
            )
        }
    }
}

private fun readWorkspace(context: Context, selection: WorkspaceOutput): WorkspaceReading {
    if (selection == WorkspaceOutput.ENVIRONMENT) {
        return WorkspaceReading.Environment(RuntimeStore(context).state(RuntimeId.UBUNTU_NODE))
    }
    val root = WorkspaceLocation.resolve(context).toPath()
    check(!Files.isSymbolicLink(root))
    return when (selection) {
        WorkspaceOutput.DIRECTORY -> Files.list(root).use { entries ->
            val names = entries.limit(201).map { path ->
                path.fileName.toString().map { if (it.isISOControl()) '�' else it }.joinToString("") +
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) "/" else ""
            }.iterator().asSequence().toList()
            WorkspaceReading.Directory(names.take(200).sorted(), names.size > 200)
        }
        WorkspaceOutput.SPACE -> Files.walk(root).use { paths ->
            val bytes = paths.mapToLong {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS)) {
                    Files.readAttributes(it, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).size()
                } else {
                    0L
                }
            }.sum()
            WorkspaceReading.Space(bytes)
        }
        WorkspaceOutput.ENVIRONMENT -> error("Runtime state is read before resolving the workspace")
    }
}
