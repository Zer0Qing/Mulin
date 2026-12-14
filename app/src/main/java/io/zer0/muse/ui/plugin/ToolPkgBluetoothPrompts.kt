package io.zer0.muse.ui.plugin

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.zer0.muse.R
import io.zer0.muse.data.plugin.ToolPkgBluetoothSource
import io.zer0.muse.data.plugin.ToolPkgBluetoothSource.Choice
import io.zer0.muse.data.plugin.ToolPkgBluetoothSource.PromptKind
import io.zer0.muse.data.plugin.safeBluetoothLabel
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.surface.MuseListItem
import kotlinx.coroutines.launch

@Composable
internal fun ToolPkgBluetoothPrompts(activity: ComponentActivity, source: ToolPkgBluetoothSource) {
    DisposableEffect(activity, source) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> source.setForeground(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> source.setForeground(false)
                Lifecycle.Event.ON_DESTROY -> source.close()
                Lifecycle.Event.ON_CREATE, Lifecycle.Event.ON_START, Lifecycle.Event.ON_ANY -> Unit
            }
        }
        activity.lifecycle.addObserver(observer)
        source.setForeground(activity.lifecycle.currentState == Lifecycle.State.RESUMED)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            source.close()
        }
    }
    val prompt by source.prompts.collectAsState()
    val task = prompt ?: return
    key(task) {
        val scope = rememberCoroutineScope()
        val dismiss = {
            task.response.complete(Choice.Dismissed)
            Unit
        }
        if (task.kind == PromptKind.CHOOSE) {
            MuseSelectionSheet(
                title = stringResource(R.string.toolpkg_bluetooth_choose),
                subtitle = stringResource(
                    R.string.toolpkg_bluetooth_choose_for,
                    source.label,
                ), // essential: Identifies the package requesting access.
                onDismissRequest = dismiss,
            ) {
                if (task.devices.isEmpty()) Text(stringResource(R.string.toolpkg_bluetooth_empty))
                task.devices.forEachIndexed { index, device ->
                    val name = device.name?.let(::safeBluetoothLabel)?.takeIf(String::isNotBlank)
                    MuseListItem(
                        onClick = {
                            scope.launch {
                                if (source.canConfirm(task)) {
                                    task.response.complete(Choice.Device(index))
                                } else {
                                    task.response.complete(Choice.Dismissed)
                                }
                            }
                        },
                        headlineContent = {
                            Text(name ?: device.key, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = name?.let {
                            {
                                Text(
                                    device.key,
                                )
                            }
                        }, // essential: Distinguishes devices with the same display name.
                    )
                }
            }
        } else {
            ToolPkgBluetoothSystemPrompt(source, task, dismiss)
        }
    }
}

@Composable
private fun ToolPkgBluetoothSystemPrompt(source: ToolPkgBluetoothSource, task: ToolPkgBluetoothSource.Prompt, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var launched by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        task.response.complete(if (granted) Choice.Confirmed else Choice.Dismissed)
    }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        task.response.complete(if (result.resultCode == Activity.RESULT_OK) Choice.Confirmed else Choice.Dismissed)
    }
    if (launched) return
    val askingPermission = task.kind == PromptKind.PERMISSION
    MuseDialog(
        title = stringResource(if (askingPermission) R.string.toolpkg_bluetooth_permission else R.string.toolpkg_bluetooth_enable),
        content = {
            Text(
                stringResource(
                    if (askingPermission) R.string.toolpkg_bluetooth_permission_for else R.string.toolpkg_bluetooth_enable_for,
                    source.label,
                ),
            )
        },
        onDismissRequest = dismiss,
        confirmText = stringResource(R.string.toolpkg_bluetooth_continue),
        onConfirm = {
            if (!launched) {
                launched = true
                scope.launch {
                    if (!source.canConfirm(task)) {
                        task.response.complete(Choice.Dismissed)
                    } else {
                        try {
                            if (askingPermission) {
                                permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            } else {
                                enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                            }
                        } catch (failure: ActivityNotFoundException) {
                            task.response.complete(Choice.Unavailable)
                        } catch (failure: SecurityException) {
                            task.response.complete(Choice.Unavailable)
                        }
                    }
                }
            }
        },
    )
}
