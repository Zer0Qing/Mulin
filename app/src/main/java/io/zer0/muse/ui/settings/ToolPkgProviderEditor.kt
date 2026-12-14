package io.zer0.muse.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.plugin.ToolPkgProviderFailure
import io.zer0.muse.data.plugin.ToolPkgProviderIssue
import io.zer0.muse.data.plugin.ToolPkgProviderService
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun ToolPkgProviderPicker(onBack: () -> Unit, onPick: (ToolPkgProviderService.Registration) -> Unit) {
    BackHandler(onBack = onBack)
    val service: ToolPkgProviderService = koinInject()
    var registrations by remember { mutableStateOf<List<ToolPkgProviderService.Registration>?>(null) }
    var discoveryError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(service) {
        try {
            registrations = service.discover()
        } catch (problem: ToolPkgProviderFailure) {
            discoveryError = problem.message
        }
    }
    SettingsSubPageScaffold(stringResource(R.string.toolpkg_provider_settings), onBack = onBack) {
        val options = registrations
        when {
            discoveryError != null -> item { Text(discoveryError.orEmpty(), color = MaterialTheme.colorScheme.error) }
            options == null -> item { MuseSpinner() }
            options.isEmpty() -> item { Text(stringResource(R.string.toolpkg_provider_empty)) }
            else -> items(options, key = { it.routeId }) { registration ->
                MuseActionSheetRow(stringResource(R.string.toolpkg_provider_entry, registration.displayName, registration.packageName)) {
                    onPick(registration)
                }
            }
        }
    }
}

@Composable
internal fun ToolPkgProviderEditor(
    initial: ProviderConfig,
    isNew: Boolean,
    beginDefaultSelection: Boolean,
    settings: SettingsRepository,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val service: ToolPkgProviderService = koinInject()
    val scope = rememberCoroutineScope()
    val localizedResources by rememberUpdatedState(LocalResources.current)
    var saved by remember(initial) { mutableStateOf(initial.takeUnless { isNew }) }
    val current = saved
    val reference = requireNotNull(initial.toolPkg)
    var registration by remember(initial) { mutableStateOf<ToolPkgProviderService.Registration?>(null) }
    var endpoint by remember(initial) { mutableStateOf(reference.endpoint) }
    var key by remember(initial) { mutableStateOf("") }
    var shareTools by remember(initial) { mutableStateOf(reference.shareTools) }
    var authorized by remember(initial) { mutableStateOf(false) }
    var chooseModel by remember(initial, beginDefaultSelection) { mutableStateOf(beginDefaultSelection) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(initial) {
        authorized = current?.let { service.isAuthorized(it) } == true
        try {
            registration = service.discover().singleOrNull { it.routeId == initial.id }
        } catch (problem: ToolPkgProviderFailure) {
            failed = true
            feedback = problem.message
        }
    }
    fun run(action: suspend () -> Unit) {
        busy = true
        feedback = null
        failed = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: ToolPkgProviderFailure) {
                failed = true
                feedback = problem.message
            } catch (_: Exception) {
                failed = true
                feedback = localizedResources.getString(R.string.common_save_failed)
            } finally {
                busy = false
            }
        }
    }
    val savedReference = current?.toolPkg
    val ready = current != null && savedReference != null && authorized && endpoint == savedReference.endpoint &&
        key.isEmpty() && shareTools == savedReference.shareTools
    if (chooseModel && ready) {
        ProviderModelChoiceSheet(
            models = current.models,
            providerName = current.displayName,
            title = stringResource(R.string.provider_edit_default_model),
            actionLabel = stringResource(R.string.common_save),
            secondaryLabel = stringResource(R.string.common_cancel),
            onConfirm = { model ->
                run {
                    if (!service.isAuthorized(current)) throw service.failure(ToolPkgProviderIssue.CONSENT)
                    settings.confirmSavedProviderDefault(current, model.id)
                    chooseModel = false
                    feedback = localizedResources.getString(R.string.toolpkg_provider_default_saved)
                }
            },
            onDismiss = { chooseModel = false },
            saving = busy,
            error = feedback.takeIf { failed },
        )
    }
    SettingsSubPageScaffold(initial.displayName, onBack = onBack) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                Text(
                    stringResource(
                        R.string.toolpkg_provider_identity,
                        reference.packageId,
                        reference.registrationId,
                        reference.publisherFingerprint,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(stringResource(R.string.toolpkg_provider_share_notice), style = MaterialTheme.typography.bodyMedium)
                MuseTextField(
                    endpoint,
                    { endpoint = it.take(2048) },
                    Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text(stringResource(R.string.toolpkg_endpoint)) },
                    placeholder = { Text("https://") },
                )
                MuseTextField(
                    key,
                    { key = it.take(8192) },
                    Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_asr_api_key)) },
                    visualTransformation = PasswordVisualTransformation(),
                )
                val shareLabel = stringResource(R.string.toolpkg_provider_share_tools)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = shareLabel,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MuseSwitch(
                        checked = shareTools,
                        onCheckedChange = if (busy) null else { value -> shareTools = value },
                        contentDescription = shareLabel,
                    )
                }
                val picked = registration
                MuseCapsuleButton(stringResource(R.string.toolpkg_provider_authorize), {
                    if (picked != null) {
                        run {
                            saved = service.authorize(picked, current, endpoint.trim(), key.trim(), shareTools)
                            endpoint = requireNotNull(saved?.toolPkg).endpoint
                            key = ""
                            authorized = true
                            feedback = localizedResources.getString(R.string.toolpkg_provider_authorized)
                        }
                    }
                }, enabled = !busy && !ready && picked != null && endpoint.isNotBlank())
                if (!authorized && current != null && feedback == null) {
                    Text(stringResource(R.string.toolpkg_provider_consent_required), style = MaterialTheme.typography.bodySmall)
                }
                if (current != null) {
                    MuseCapsuleButton(stringResource(R.string.toolpkg_provider_revoke), {
                        run {
                            service.revoke(current)
                            authorized = false
                            key = ""
                            feedback = localizedResources.getString(R.string.toolpkg_provider_revoked)
                        }
                    }, enabled = !busy, variant = IosCapsuleButtonVariant.Text)
                }
                if (ready) {
                    MuseCapsuleButton(stringResource(R.string.toolpkg_models), {
                        run { saved = service.refreshModels(current) }
                    }, enabled = !busy, variant = IosCapsuleButtonVariant.Secondary)
                    MuseCapsuleButton(stringResource(R.string.toolpkg_provider_test_connection), {
                        run {
                            service.test(current)
                            feedback = localizedResources.getString(R.string.toolpkg_provider_connected)
                        }
                    }, enabled = !busy, variant = IosCapsuleButtonVariant.Secondary)
                    MuseCapsuleButton(
                        stringResource(R.string.provider_edit_default_model),
                        {
                            feedback = null
                            chooseModel = true
                        },
                        enabled = !busy && current.models.isNotEmpty(),
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                }
                feedback?.let { Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                if (busy) MuseSpinner()
            }
        }
        items(current?.models.orEmpty(), key = { it.id }) { model ->
            Text(model.name, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
