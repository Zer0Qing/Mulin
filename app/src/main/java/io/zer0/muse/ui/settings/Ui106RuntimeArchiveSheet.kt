package io.zer0.muse.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeManager
import io.zer0.muse.runtime.RuntimeVersion
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.runtime.runtimeArchiveCapabilityLabel
import io.zer0.muse.ui.theme.MuseIconSizes
import kotlinx.coroutines.CancellationException

@Composable
internal fun Ui106RuntimeArchiveSheet(
    manager: RuntimeManager,
    onDismiss: () -> Unit,
    onSelect: (RuntimeVersion) -> Unit,
) {
    val context = LocalContext.current
    var versions by remember(manager) { mutableStateOf<List<RuntimeVersion>?>(null) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(manager, retry) {
        versions = null
        versions = try {
            manager.versions(offline = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("RuntimeSettings", "Could not read the local runtime catalog", failure)
            emptyList()
        }
    }

    MuseSelectionSheet(title = stringResource(R.string.runtime_action_local_install), onDismissRequest = onDismiss) {
        val available = versions
        when {
            available == null -> {
                Text(stringResource(R.string.runtime_versions_loading))
                MuseIndeterminateProgressBar()
            }
            available.isEmpty() -> CardGroup {
                item(headlineContent = { Text(stringResource(R.string.runtime_version_list_empty)) })
                item(onClick = { retry++ }, headlineContent = { Text(stringResource(R.string.common_retry)) })
            }
            else -> CardGroup {
                available.forEach { version ->
                    item(
                        key = version.revision,
                        onClick = { onSelect(version) },
                        headlineContent = { Text(version.label.ifBlank { version.revision }) },
                        supportingContent = {
                            val size = stringResource(
                                R.string.runtime_version_download_size,
                                Formatter.formatFileSize(context, version.archive.sizeBytes),
                            )
                            val capabilities = stringResource(runtimeArchiveCapabilityLabel(version))
                            Text("${version.revision} · $size · $capabilities")
                        },
                        trailingContent = {
                            Icon(MuseIcons.chevronRight, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                        },
                    )
                }
            }
        }
    }
}
