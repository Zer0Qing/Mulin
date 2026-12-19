package io.zer0.muse.ui.settings

import android.content.Context
import android.net.ConnectivityManager
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import io.zer0.muse.R
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.runtime.RuntimeInstallCardStore
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.LocalMuseSheetDismiss
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.runtime.ResourceActivityStage
import io.zer0.muse.ui.runtime.RuntimeInstallProgress
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

internal enum class OfflineModelFilter(@StringRes val label: Int) {
    ALL(R.string.common_all),
    SPEECH(R.string.resource_model_filter_speech),
    TEXT(R.string.resource_model_filter_text),
}

internal enum class OfflineResourceGroup(@StringRes val title: Int) {
    IN_PROGRESS(R.string.resource_tasks_title),
    AVAILABLE(R.string.resource_available_title),
    INSTALLED(R.string.resource_installed_title),
}

internal fun groupOfflineResources(
    options: List<DownloadOption>,
    selectedTab: Int,
    filter: OfflineModelFilter,
): Map<OfflineResourceGroup, List<DownloadOption>> = options.filter { option ->
    if (selectedTab == 0) {
        option.kind == LocalDownload.RUNTIME
    } else {
        when (filter) {
            OfflineModelFilter.ALL -> option.kind != LocalDownload.RUNTIME
            OfflineModelFilter.SPEECH -> option.kind == LocalDownload.SPEECH || option.kind == LocalDownload.SPEAKER
            OfflineModelFilter.TEXT -> option.kind == LocalDownload.TEXT
        }
    }
}.groupBy { option ->
    when {
        option.active -> OfflineResourceGroup.IN_PROGRESS
        option.currentlyInstalled -> OfflineResourceGroup.INSTALLED
        option.status == paused -> OfflineResourceGroup.IN_PROGRESS
        else -> OfflineResourceGroup.AVAILABLE
    }
}

internal data class RuntimeDirectoryDetails(
    val progress: RuntimeInstaller.Progress? = null,
    val error: String? = null,
    val previousFailure: Boolean = false,
    val onManage: (() -> Unit)? = null,
    val onOpenVersions: (() -> Unit)? = null,
)

@Composable
internal fun OfflineResourceCatalog(
    options: List<DownloadOption>,
    modifier: Modifier = Modifier,
    initialTab: Int = 0,
    initialSpeechFilter: Boolean = false,
    runtime: RuntimeDirectoryDetails = RuntimeDirectoryDetails(),
) {
    var selectedTab by rememberSaveable { mutableStateOf(if (initialSpeechFilter) 1 else initialTab) }
    var filter by rememberSaveable {
        mutableStateOf(if (initialSpeechFilter) OfflineModelFilter.SPEECH else OfflineModelFilter.ALL)
    }
    var detail by rememberSaveable { mutableStateOf<LocalDownload?>(null) }
    var modelManagement by rememberSaveable { mutableStateOf<LocalDownload?>(null) }
    val groups = groupOfflineResources(options, selectedTab, filter)
    val onOpen: (DownloadOption) -> Unit = { option ->
        when {
            option.kind == LocalDownload.RUNTIME && runtime.onManage != null && !option.active && option.currentlyInstalled ->
                runtime.onManage.invoke()
            option.management != null && option.currentlyInstalled && !option.active ->
                modelManagement = option.kind
            else -> detail = option.kind
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        MuseTwoPageTabs(
            first = stringResource(R.string.resource_environment_tab),
            second = stringResource(R.string.resource_models_tab),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
        )
        if (selectedTab == 1) {
            val filterLabel = stringResource(R.string.resource_model_filter)
            MusePageTabs(
                tabs = OfflineModelFilter.entries.map { stringResource(it.label) },
                selectedIndex = filter.ordinal,
                onSelect = { filter = OfflineModelFilter.entries[it] },
                modifier = Modifier.semantics {
                    contentDescription = filterLabel
                },
            )
        }
        OfflineResourceGroup.entries.forEach { group ->
            groups[group]?.let { entries ->
                key(group) {
                    ResourceGroup(group, entries, detail == null && modelManagement == null, onOpen)
                }
            }
        }
    }

    options.firstOrNull { it.kind == detail }?.let { option ->
        key(option.kind) {
            ResourceDetail(
                option = option,
                runtime = runtime,
                onDismiss = { detail = null },
                onManage = {
                    detail = null
                    modelManagement = option.kind
                },
            )
        }
    }
    options.firstOrNull { it.kind == modelManagement }?.management?.invoke { modelManagement = null }
}

@Composable
private fun ResourceGroup(
    group: OfflineResourceGroup,
    entries: List<DownloadOption>,
    announce: Boolean,
    onOpen: (DownloadOption) -> Unit,
) {
    BoxWithConstraints {
        val actionWidth = maxOf(MusePaddings.touchTarget, maxWidth * MuseSettingsSizes.summaryMaxWidthFraction)
        CardGroup(title = { Text(stringResource(group.title)) }) {
            entries.forEach { option ->
                val pause = option.pause?.takeIf { option.active && option.kind != LocalDownload.RUNTIME }
                val action = when {
                    option.status == unsupported && !option.active && !option.currentlyInstalled -> null
                    pause != null -> R.string.onboarding_local_pause
                    option.active || option.currentlyInstalled -> R.string.resource_action_manage
                    else -> option.status.action ?: R.string.resource_action_manage
                }
                item(
                    key = option.kind,
                    headlineContent = {
                        val onShowProgress: (() -> Unit)? = if (pause != null) ({ onOpen(option) }) else null
                        ResourceRowContent(option, announce, onShowProgress)
                    },
                    trailingContent = action?.let { actionRes ->
                        {
                            ResourceRowAction(
                                option = option,
                                action = actionRes,
                                maxWidth = actionWidth,
                                onClick = pause ?: { onOpen(option) },
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ResourceRowAction(option: DownloadOption, @StringRes action: Int, maxWidth: Dp, onClick: () -> Unit) {
    val label = stringResource(action)
    val accessibleLabel = stringResource(R.string.resource_row_action, label, option.name())
    val focusColor = MaterialTheme.colorScheme.primary
    var focused by remember { mutableStateOf(false) }
    MuseCapsuleButton(
        text = label,
        onClick = onClick,
        modifier = Modifier
            .sizeIn(minWidth = MusePaddings.touchTarget, minHeight = MusePaddings.touchTarget, maxWidth = maxWidth)
            .onFocusChanged { focused = it.isFocused }
            .then(if (focused) Modifier.border(MuseBorderWidth.thin, focusColor, MuseShapes.pill) else Modifier)
            .semantics { contentDescription = accessibleLabel },
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
        labelMaxLines = Int.MAX_VALUE,
    )
}

@Composable
private fun ResourceRowContent(option: DownloadOption, announce: Boolean, onShowProgress: (() -> Unit)?) {
    val bodyModifier = if (onShowProgress == null) {
        Modifier
    } else {
        val shape = MuseShapes.small
        val focusColor = MaterialTheme.colorScheme.primary
        var focused by remember { mutableStateOf(false) }
        Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = MusePaddings.touchTarget)
            .onFocusChanged { focused = it.isFocused }
            .then(if (focused) Modifier.border(MuseBorderWidth.thin, focusColor, shape) else Modifier)
            .clip(shape)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.ux91_traceui_details),
                onClick = onShowProgress,
            )
    }
    Column(bodyModifier) {
        Text(option.name())
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
            ProvideTextStyle(MaterialTheme.typography.bodySmall) {
                ResourceRowStatus(option, announce)
            }
        }
    }
}

@Composable
private fun ResourceRowStatus(option: DownloadOption, announce: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
        option.purpose?.let { Text(stringResource(it)) }
        val feedback = rememberSettingsFeedback(option.status.label)
        val announcement = if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
        Text(
            option.summary(),
            modifier = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary).then(announcement),
        )
        option.status.fraction?.let { fraction ->
            SettingsDownloadProgress(fraction)
            val locale = LocalConfiguration.current.primaryLocale()
            val percent = remember(locale) { NumberFormat.getPercentInstance(locale) }
            Text(percent.format(fraction))
        }
        if (option.kind != LocalDownload.RUNTIME && option.status.speedBytesPerSecond > 0L) {
            Text(option.sourceSpeed())
        }
    }
}

@Composable
private fun DownloadOption.sourceSpeed(): String = stringResource(
    R.string.resource_source_speed,
    status.sourceIndex + 1,
    Formatter.formatShortFileSize(LocalContext.current, status.speedBytesPerSecond),
)

@Composable
private fun ResourceDetail(option: DownloadOption, runtime: RuntimeDirectoryDetails, onDismiss: () -> Unit, onManage: () -> Unit) {
    val context = LocalContext.current
    var offline by rememberSaveable { mutableStateOf(false) }
    MuseSelectionSheet(
        title = option.name(),
        onDismissRequest = onDismiss,
    ) {
        val dismiss = LocalMuseSheetDismiss.current ?: onDismiss
        ResourceDetailStatus(option, runtime, offline)
        ResourceDetailActions(
            option = option,
            onStart = {
                offline = option.needsNetwork && !hasDownloadNetwork(context)
                if (!offline) option.start()
            },
            onDismiss = dismiss,
            onManage = onManage,
        )
        if (option.kind == LocalDownload.RUNTIME && !option.active) {
            RuntimeDetailActions(runtime, onDismiss)
        }
    }
}

@Composable
private fun ResourceDetailStatus(option: DownloadOption, runtime: RuntimeDirectoryDetails, offline: Boolean) {
    val context = LocalContext.current
    if (option.active) {
        ResourceDetailProgress(option, runtime.progress)
    } else {
        Text(option.summary())
        if (!option.currentlyInstalled && option.bytes != null && option.needsNetwork && isMetered(context)) {
            Text(
                stringResource(R.string.onboarding_local_confirm_size, Formatter.formatShortFileSize(context, option.bytes)),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (offline) {
        Text(stringResource(R.string.local_text_network_unavailable), color = MaterialTheme.colorScheme.error)
    }
    if (option.kind == LocalDownload.SPEECH) SenseVoiceAttribution()
    if (option.kind == LocalDownload.RUNTIME && (runtime.error != null || runtime.previousFailure) && !option.active) {
        Text(
            stringResource(runtimeFailureReason(runtime.error)),
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun ResourceDetailProgress(option: DownloadOption, runtimeProgress: RuntimeInstaller.Progress?) {
    if (option.kind == LocalDownload.RUNTIME) {
        RuntimeInstallProgress(runtimeProgress, showRoute = true)
    } else {
        ResourceActivityStage(option.status.label)
        SettingsDownloadProgress(option.status.fraction)
        if (option.status.speedBytesPerSecond > 0L) Text(option.sourceSpeed())
    }
}

@Composable
private fun ResourceDetailActions(option: DownloadOption, onStart: () -> Unit, onDismiss: () -> Unit, onManage: () -> Unit) {
    option.pause?.let { pause ->
        val action = if (option.kind == LocalDownload.RUNTIME) R.string.runtime_action_cancel else R.string.onboarding_local_pause
        MuseCapsuleButton(
            text = stringResource(action),
            onClick = pause,
            variant = IosCapsuleButtonVariant.Secondary,
        )
    }
    if (!option.active) {
        option.status.action?.let { action ->
            MuseCapsuleButton(text = stringResource(action), onClick = onStart)
        }
        MuseCapsuleButton(
            text = stringResource(R.string.common_cancel),
            onClick = onDismiss,
            variant = IosCapsuleButtonVariant.Text,
        )
        if (option.management != null && (option.hasPartial || option.currentlyInstalled)) {
            MuseCapsuleButton(
                text = stringResource(R.string.resource_action_manage),
                variant = IosCapsuleButtonVariant.Text,
                onClick = onManage,
            )
        }
    }
}

@Composable
private fun RuntimeDetailActions(runtime: RuntimeDirectoryDetails, onDismiss: () -> Unit) {
    runtime.onOpenVersions?.let { open ->
        MuseCapsuleButton(
            text = stringResource(R.string.runtime_version_picker_title),
            variant = IosCapsuleButtonVariant.Secondary,
            onClick = {
                onDismiss()
                open()
            },
        )
    }
    runtime.onManage?.let { manage ->
        MuseCapsuleButton(
            text = stringResource(R.string.resource_action_manage),
            variant = IosCapsuleButtonVariant.Text,
            onClick = {
                onDismiss()
                manage()
            },
        )
    }
}

@Composable
internal fun SenseVoiceAttribution() {
    Text(
        stringResource(R.string.resource_sensevoice_attribution),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun isMetered(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true

private fun runtimeFailureReason(reason: String?): Int = when (
    RuntimeInstallCardStore.errorKindOf(reason)
) {
    "self_check_failed" -> R.string.resource_failure_initialization
    "checksum_failed" -> R.string.resource_failure_integrity
    "no_space" -> R.string.resource_failure_space
    "download_failed" -> R.string.resource_failure_network
    else -> R.string.resource_download_failed
}

@Composable
private fun DownloadOption.summary(): String {
    val context = LocalContext.current
    val statusText = status.spaceNeeded?.let {
        stringResource(status.label, Formatter.formatShortFileSize(context, it))
    } ?: stringResource(status.label)
    val formattedSize = bytes?.let { Formatter.formatShortFileSize(context, it) }
    return listOfNotNull(formattedSize, statusText).joinToString(" · ")
}

@Composable
private fun DownloadOption.name(): String = if (kind == LocalDownload.TEXT) {
    stringResource(kind.title, LocalTextModelStore.DISPLAY_NAME)
} else {
    stringResource(kind.title)
}
