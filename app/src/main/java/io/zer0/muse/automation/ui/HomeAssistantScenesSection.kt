package io.zer0.muse.automation.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.automation.home.HomeAssistantScenes
import io.zer0.muse.automation.home.HomeSceneApproval
import io.zer0.muse.automation.home.HomeSceneConnection
import io.zer0.muse.automation.home.HomeSceneDelivery
import io.zer0.muse.automation.home.HomeSceneException
import io.zer0.muse.automation.home.HomeSceneProblem
import io.zer0.muse.automation.home.HomeSceneSnapshot
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

@Composable
internal fun HomeAssistantScenesSection() {
    val connector = remember { GlobalContext.getOrNull()?.getOrNull<HomeAssistantScenes>() } ?: return
    var open by remember { mutableStateOf(false) }
    CardGroup(title = { Text(stringResource(R.string.home_scene_title)) }) {
        navigationItem(title = stringResource(R.string.home_scene_service), onClick = { open = true })
    }
    if (open) HomeAssistantScenesDialog(connector) { open = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeAssistantScenesDialog(connector: HomeAssistantScenes, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var connection by remember { mutableStateOf<HomeSceneConnection?>(null) }
    var snapshot by remember { mutableStateOf<HomeSceneSnapshot?>(null) }
    var editing by remember { mutableStateOf(false) }
    var approval by remember { mutableStateOf<HomeSceneApproval?>(null) }
    var disconnect by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<HomeSceneProblem?>(null) }

    fun run(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        issue = null
        scope.launch {
            try {
                resultOf { operation() }.onError { _, failure ->
                    Logger.w("HomeAssistantScenes", "Scene operation failed (${failure?.javaClass?.simpleName})")
                    issue = (failure as? HomeSceneException)?.problem ?: HomeSceneProblem.STORAGE
                }
            } finally {
                busy = false
            }
        }
    }

    suspend fun readScenes() {
        snapshot = null
        val loaded = connector.list()
        connection = loaded.connection
        snapshot = loaded
    }

    LaunchedEffect(connector) {
        run {
            connection = connector.connection()
            if (connection != null) readScenes()
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.navigationBarsPadding()) {
                MuseTopBar(title = stringResource(R.string.home_scene_title), onBack = onClose)
                val current = connection
                val rows = snapshot
                val receipt = current?.receipt
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(MuseSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    item {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            if (current == null && issue != HomeSceneProblem.STORAGE) {
                                MuseTextAction(
                                    text = stringResource(R.string.home_scene_connect),
                                    enabled = !busy,
                                    onClick = { editing = true },
                                )
                            } else {
                                if (current != null) {
                                    MuseTextAction(
                                        text = stringResource(R.string.home_scene_refresh),
                                        enabled = !busy,
                                        onClick = { run { readScenes() } },
                                    )
                                    MuseTextAction(
                                        text = stringResource(R.string.common_edit),
                                        enabled = !busy,
                                        onClick = { editing = true },
                                    )
                                }
                                MuseTextAction(
                                    text = stringResource(R.string.home_scene_disconnect),
                                    enabled = !busy,
                                    onClick = { disconnect = true },
                                )
                            }
                        }
                    }
                    if (current?.allowActivation == false) {
                        item {
                            Text(stringResource(R.string.home_scene_read_only), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (receipt != null && receipt.delivery != HomeSceneDelivery.RESOLVED) {
                        item {
                            Text(
                                stringResource(receipt.delivery.messageResource(), receipt.title),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (receipt.needsReview && current != null) {
                                MuseTextAction(
                                    text = stringResource(R.string.home_scene_acknowledge),
                                    enabled = !busy,
                                    onClick = {
                                        run {
                                            connection = connector.acknowledge(current.revision, receipt.approvalId)
                                            readScenes()
                                        }
                                    },
                                )
                            }
                        }
                    }
                    if (busy) item { Text(stringResource(R.string.home_scene_working)) }
                    issue?.let { problem ->
                        item { Text(stringResource(problem.messageResource()), color = MaterialTheme.colorScheme.error) }
                    }
                    if (rows != null && rows.scenes.isEmpty()) item { Text(stringResource(R.string.home_scene_empty)) }
                    if (rows != null && current != null) {
                        items(rows.scenes, key = { it.id }) { scene ->
                            val actionable = !busy && current.allowActivation && scene.available && receipt?.needsReview != true
                            MuseListItem(
                                headlineContent = { Text(scene.title) },
                                supportingContent = {
                                    Text(if (scene.available) scene.id else stringResource(R.string.home_scene_unavailable))
                                },
                                onClick = if (actionable) {
                                    { run { approval = connector.offer(rows, scene) } }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    val current = connection
    if (editing) {
        HomeConnectionEditor(
            previous = current,
            busy = busy,
            issue = issue,
            onDismiss = { if (!busy) editing = false },
            onSave = { address, token, allowed ->
                run {
                    connection = connector.save(current?.revision, address, token, allowed)
                    snapshot = null
                    editing = false
                    readScenes()
                }
            },
        )
    }
    approval?.let { pending ->
        MuseDialog(
            title = pending.scene.title,
            content = { Text(stringResource(R.string.home_scene_activate_message)) },
            confirmText = stringResource(R.string.home_scene_activate),
            onDismissRequest = { approval = null },
            onConfirm = {
                approval = null
                run {
                    try {
                        connector.activate(pending)
                    } finally {
                        connection = connector.connection()
                    }
                }
            },
        )
    }
    if (disconnect) {
        MuseDialog(
            title = stringResource(R.string.home_scene_disconnect),
            content = { Text(stringResource(R.string.home_scene_disconnect_message)) },
            confirmText = stringResource(R.string.home_scene_disconnect),
            onDismissRequest = { disconnect = false },
            onConfirm = {
                disconnect = false
                run {
                    connector.disconnect(current?.revision)
                    connection = null
                    snapshot = null
                }
            },
        )
    }
}

@Composable
private fun HomeConnectionEditor(
    previous: HomeSceneConnection?,
    busy: Boolean,
    issue: HomeSceneProblem?,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean) -> Unit,
) {
    var address by remember(previous?.revision) { mutableStateOf(previous?.address.orEmpty()) }
    var token by remember(previous?.revision) { mutableStateOf("") }
    var activation by remember(previous?.revision) { mutableStateOf(previous?.allowActivation ?: false) }
    val same = previous?.address?.trimEnd('/') == address.trim().trimEnd('/')
    MuseDialog(
        title = stringResource(R.string.home_scene_connect),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !busy && address.isNotBlank() && (same || token.isNotBlank()),
        onConfirm = { onSave(address, token, activation) },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    address,
                    { address = it.take(2_048) },
                    enabled = !busy,
                    singleLine = true,
                    label = { Text(stringResource(R.string.home_scene_address)) },
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                if (address.trimStart().startsWith("http://", ignoreCase = true)) {
                    Text(stringResource(R.string.home_scene_http), style = MaterialTheme.typography.bodySmall)
                }
                MuseTextField(
                    token, { token = it.take(4_096) }, enabled = !busy,
                    singleLine = true, label = { Text(stringResource(R.string.home_scene_token)) },
                    supportingText = {
                        Text(stringResource(if (same) R.string.home_scene_token_saved else R.string.home_scene_token_help))
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.home_scene_allow_activation),
                    checked = activation,
                    onCheckedChange = { activation = it },
                    enabled = !busy,
                    contentPadding = PaddingValues(),
                )
                issue?.let { Text(stringResource(it.messageResource()), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

@StringRes
private fun HomeSceneDelivery.messageResource(): Int = when (this) {
    HomeSceneDelivery.ACCEPTED -> R.string.home_scene_accepted
    HomeSceneDelivery.DENIED -> R.string.home_scene_denied
    HomeSceneDelivery.UNKNOWN -> R.string.home_scene_unknown
    HomeSceneDelivery.IN_PROGRESS -> R.string.home_scene_in_progress
    HomeSceneDelivery.RESOLVED -> R.string.home_scene_acknowledge
}

@StringRes
private fun HomeSceneProblem.messageResource(): Int = when (this) {
    HomeSceneProblem.ADDRESS -> R.string.home_scene_invalid_address
    HomeSceneProblem.TOKEN -> R.string.home_scene_invalid_token
    HomeSceneProblem.AUTHENTICATION -> R.string.home_scene_authentication
    HomeSceneProblem.FORBIDDEN -> R.string.home_scene_forbidden
    HomeSceneProblem.CONNECTION -> R.string.home_scene_network
    HomeSceneProblem.RESPONSE -> R.string.home_scene_response
    HomeSceneProblem.CHANGED -> R.string.home_scene_changed
    HomeSceneProblem.REVIEW_PENDING -> R.string.home_scene_review_pending
    HomeSceneProblem.STORAGE -> R.string.home_scene_storage
}
