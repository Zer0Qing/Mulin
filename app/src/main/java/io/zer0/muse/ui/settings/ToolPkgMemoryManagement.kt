package io.zer0.muse.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ToolPkgMemoryManagement(pluginId: String) {
    val manager = ToolPkgHost.current()?.manager ?: return
    val scope = rememberCoroutineScope()
    var confirm by remember(pluginId) { mutableStateOf(false) }
    val clear = stringResource(R.string.toolpkg_memory_clear)
    val failure = stringResource(R.string.plugin_change_failed)
    MuseTextAction(text = clear, onClick = { confirm = true })
    if (confirm) {
        MuseDialog(
            onDismissRequest = { confirm = false },
            title = clear,
            content = { Text(stringResource(R.string.toolpkg_memory_clear_message)) },
            confirmText = stringResource(R.string.common_delete),
            dismissText = stringResource(R.string.common_cancel),
            destructive = true,
            onConfirm = {
                confirm = false
                scope.launch {
                    try {
                        manager.clearToolPkgMemory(pluginId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Logger.w("ToolPkgMemory", "Could not delete plugin memories", error)
                        MuseToast.show(failure)
                    }
                }
            },
        )
    }
}
