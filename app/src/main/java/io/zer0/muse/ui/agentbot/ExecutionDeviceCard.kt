package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import io.zer0.muse.R
import io.zer0.muse.computenode.ComputeNodeSnapshot
import io.zer0.muse.computenode.ConnectionFailureStep
import io.zer0.muse.computenode.ExecutionDeviceView
import io.zer0.muse.computenode.ExecutionLocationMapper
import io.zer0.muse.computenode.ExecutionReadiness
import io.zer0.muse.computenode.ExecutionTargetSelection
import io.zer0.muse.computenode.NodeHealth
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme

/** 改动只影响新任务，历史执行位置由各自的回执提供。 */
@Composable
fun ExecutionDeviceCard(
    selected: ExecutionTargetSelection,
    nodes: List<RemoteComputeNodeEntity>,
    snapshots: Map<String, ComputeNodeSnapshot>,
    onSelect: (ExecutionTargetSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val catalog = remember(nodes, snapshots) {
        ExecutionLocationMapper.catalog(nodes, snapshots)
    }
    val selectedExplicit = when (selected) {
        ExecutionTargetSelection.Auto -> null
        is ExecutionTargetSelection.Explicit -> selected.place
    }
    val selectedView = remember(selectedExplicit, catalog) {
        selectedExplicit?.let { ExecutionLocationMapper.resolve(it, catalog) }
    }
    val optionViews = remember(catalog, selectedView) {
        val view = selectedView
        if (view == null || catalog.any { it.place == view.place }) catalog else catalog + view
    }
    val optionLabels = ArrayList<Pair<String, String>>(optionViews.size + 1)
    optionLabels.add(ExecutionTargetSelection.Auto.stableKey to stringResource(R.string.hana_location_auto))
    for (view in optionViews) {
        optionLabels.add(view.place.stableKey to deviceOptionLabel(view))
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        MuseDropdown(
            value = selected.stableKey,
            onValueChange = { key ->
                if (key == ExecutionTargetSelection.Auto.stableKey) {
                    onSelect(ExecutionTargetSelection.Auto)
                } else {
                    optionViews.firstOrNull { it.place.stableKey == key }?.let {
                        onSelect(ExecutionTargetSelection.Explicit(it.place))
                    }
                }
            },
            label = stringResource(R.string.hana_location_select_label),
            options = optionLabels,
            useSelectionSemantics = true,
        )
        Text(
            text = stringResource(R.string.hana_location_scope_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.execution_environment_pin_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val environmentHealth = remember(selectedExplicit, snapshots) {
            (selectedExplicit as? ExecutionPlace.PairedComputer)?.let { snapshots[it.nodeId]?.health }
        }
        val environmentLine: String? = when (selectedView?.place) {
            ExecutionPlace.Phone -> stringResource(R.string.execution_environment_phone_runtime)
            is ExecutionPlace.PairedComputer -> if (environmentHealth == null) {
                null
            } else {
                stringResource(
                    R.string.execution_environment_computer_runtime,
                    environmentHealth.nodeVersion.trim().ifBlank { "?" },
                    environmentHealth.pythonVersion.trim().ifBlank { "?" },
                )
            }
            null -> null
        }
        if (environmentLine != null) {
            Text(
                text = environmentLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (selectedView != null && environmentHealth != null && environmentHealth.packs.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.execution_environment_packs,
                    environmentHealth.packs.joinToString(" · "),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val selectedSnapshot = (selectedExplicit as? ExecutionPlace.PairedComputer)?.let { snapshots[it.nodeId] }
        val hint = if (selectedView == null) null else selectionHint(selectedView, selectedSnapshot)
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun deviceOptionLabel(view: ExecutionDeviceView): String {
    val name = deviceName(view)
    val identified = if (view.duplicateName && view.place is ExecutionPlace.PairedComputer) {
        val identity = stringResource(R.string.hana_location_short_id, view.shortId)
        stringResource(R.string.hana_location_option_identity, name, identity)
    } else {
        name
    }
    return stringResource(
        R.string.hana_location_option_status,
        identified,
        readinessLabel(view.readiness),
    )
}

@Composable
private fun deviceName(view: ExecutionDeviceView): String = when {
    view.place == ExecutionPlace.Phone -> stringResource(R.string.hana_location_this_phone)
    view.displayName.isNotBlank() -> view.displayName
    else -> stringResource(R.string.hana_location_unknown_computer)
}

@Composable
internal fun readinessLabel(readiness: ExecutionReadiness): String = when (readiness) {
    ExecutionReadiness.READY -> stringResource(R.string.hana_location_status_online)
    ExecutionReadiness.OFFLINE -> stringResource(R.string.hana_location_status_offline)
    ExecutionReadiness.AUTHORIZATION_REQUIRED -> stringResource(R.string.hana_location_status_authorization)
    ExecutionReadiness.UNKNOWN -> stringResource(R.string.hana_location_status_unknown)
    ExecutionReadiness.BROWSER_ONLY -> stringResource(R.string.hana_location_status_browser_only)
    ExecutionReadiness.MISSING -> stringResource(R.string.hana_location_status_missing)
}

@Composable
private fun selectionHint(view: ExecutionDeviceView, snapshot: ComputeNodeSnapshot?): String? {
    val stepHint = failureStepHint(snapshot?.failureStep ?: ConnectionFailureStep.NONE)
    if (view.readiness != ExecutionReadiness.READY && stepHint != null) return stepHint
    return when (view.readiness) {
        ExecutionReadiness.READY -> null
        ExecutionReadiness.OFFLINE -> stringResource(R.string.hana_location_offline_hint)
        ExecutionReadiness.AUTHORIZATION_REQUIRED -> stringResource(R.string.hana_location_authorization_hint)
        ExecutionReadiness.UNKNOWN -> stringResource(R.string.hana_location_unknown_hint)
        ExecutionReadiness.BROWSER_ONLY -> stringResource(R.string.hana_location_browser_only_hint)
        ExecutionReadiness.MISSING -> stringResource(R.string.hana_location_missing_hint)
    }
}

/** 失败步骤直接对应「等电脑上线 / 在电脑开启 / 更新旧端 / 重新授权 / 主机不一致」。 */
@Composable
internal fun failureStepHint(step: ConnectionFailureStep): String? = when (step) {
    ConnectionFailureStep.NONE -> null
    ConnectionFailureStep.WAIT_COMPUTER_ONLINE -> stringResource(R.string.audit14_step_wait_online)
    ConnectionFailureStep.ENABLE_ON_COMPUTER -> stringResource(R.string.audit14_step_enable)
    ConnectionFailureStep.UPDATE_OLD_NODE -> stringResource(R.string.audit14_step_update)
    ConnectionFailureStep.REAUTHORIZE_ON_COMPUTER -> stringResource(R.string.audit14_step_reauth)
    ConnectionFailureStep.HOST_MISMATCH -> stringResource(R.string.audit14_step_host)
    ConnectionFailureStep.UNKNOWN -> stringResource(R.string.audit14_step_unknown)
}

@Preview(showBackground = true, widthDp = 320, fontScale = 1.25f)
@Composable
private fun ExecutionDeviceCardCompactPreview() {
    val previewName = stringResource(R.string.chat_preview_studio_device_name)
    val nodes = listOf(
        RemoteComputeNodeEntity(
            nodeId = "preview-offline",
            name = previewName,
            host = "studio.example.test",
            status = ComputeNodeStatus.OFFLINE.wireValue,
            encryptedNodeToken = "preview-only",
        ),
        RemoteComputeNodeEntity(
            nodeId = "preview-online",
            name = previewName,
            host = "studio-alt.example.test",
            status = ComputeNodeStatus.ONLINE.wireValue,
            encryptedNodeToken = "preview-only",
        ),
    )
    val snapshots = mapOf(
        "preview-offline" to ComputeNodeSnapshot(
            nodeId = "preview-offline",
            status = ComputeNodeStatus.OFFLINE,
        ),
        "preview-online" to ComputeNodeSnapshot(
            nodeId = "preview-online",
            status = ComputeNodeStatus.ONLINE,
            health = NodeHealth(packs = listOf("core")),
        ),
    )
    MuseTheme {
        ExecutionDeviceCard(
            selected = ExecutionTargetSelection.Explicit(
                ExecutionPlace.PairedComputer("preview-offline"),
            ),
            nodes = nodes,
            snapshots = snapshots,
            onSelect = {},
        )
    }
}
