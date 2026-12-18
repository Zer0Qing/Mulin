package io.zer0.muse.automation.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.plugin.ToolPkgTasker
import io.zer0.muse.ui.common.CurrentActivityTracker
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.actionItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CardGroupScope.TaskerTestItem(settings: SettingsRepository) {
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    actionItem(
        key = "tasker_connection_test",
        title = stringResource(if (testing) R.string.toolpkg_tasker_testing else R.string.toolpkg_tasker_test),
        loading = testing,
        onClick = {
            if (!testing) {
                testing = true
                scope.launch {
                    try {
                        val activity = checkNotNull(CurrentActivityTracker.current()) {
                            localizedResources.getString(R.string.toolpkg_tasker_unavailable)
                        }
                        ToolPkgTasker(context.applicationContext, settings).testConnection(activity)
                        MuseToast.show(localizedResources.getString(R.string.toolpkg_tasker_received))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: IllegalStateException) {
                        MuseToast.show(failure.message ?: localizedResources.getString(R.string.toolpkg_tasker_unavailable))
                    } catch (failure: Exception) {
                        Logger.w("ToolPkgTasker", "Connection test could not send a Tasker event", failure)
                        MuseToast.show(localizedResources.getString(R.string.toolpkg_tasker_unavailable))
                    } finally {
                        testing = false
                    }
                }
            }
        },
    )
}
