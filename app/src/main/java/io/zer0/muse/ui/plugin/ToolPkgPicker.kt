package io.zer0.muse.ui.plugin

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.muse.data.plugin.ToolPkgHost
import kotlinx.coroutines.CancellationException

@Composable
internal fun ToolPkgPicker(host: ToolPkgHost, owner: String, identity: String, source: String) {
    val request by host.picker.requests.collectAsState()
    val task = request?.takeIf { it.owner == owner && it.identity == identity && it.source == source } ?: return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(task.key) {
        val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            task.result.complete(listOfNotNull(uri))
        }
        val many = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            task.result.complete(uris)
        }
        DisposableEffect(task) {
            onDispose { task.result.complete(emptyList()) }
        }
        LaunchedEffect(task) {
            try {
                task.validate()
                if (!task.result.isActive) return@LaunchedEffect
                requireToolPkgForeground(context, lifecycle)
                val types = task.types.toTypedArray()
                if (task.multiple) many.launch(types) else one.launch(types)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                task.result.completeExceptionally(error)
            }
        }
    }
}
