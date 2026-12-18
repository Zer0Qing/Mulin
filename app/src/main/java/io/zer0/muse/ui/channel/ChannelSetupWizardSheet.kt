package io.zer0.muse.ui.channel

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelConnectionState
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelManager
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.ChannelPolicy
import io.zer0.muse.channel.ChannelRuntimeRegistry
import io.zer0.muse.channel.ChannelRuntimeStatus
import io.zer0.muse.channel.QqEnvironment
import io.zer0.muse.channel.WeClawClient
import io.zer0.muse.channel.buildCredentials
import io.zer0.muse.channel.weClawApiOrigin
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.LocalMuseSheetDismiss
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.qrcode.QrCodeGenerator
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.ui.theme.statusColors
import io.zer0.muse.ui.theme.titleSmallStrong
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private const val MAX_QR_REFRESH_COUNT = 3

private data class WizardDiagnosticsState(
    val runtime: ChannelRuntimeStatus?,
    val bindingOk: Boolean?,
    val accountVerified: Boolean,
    val bindingFailure: String,
    val receivedMessage: Boolean,
)

private data class WizardCredentialsState(
    val platform: ChannelPlatform,
    val assistantName: String,
    val name: String,
    val appId: String,
    val secret: String,
    val showSecret: Boolean,
    val showGuide: Boolean,
    val showAdvanced: Boolean,
    val canProceed: Boolean,
)

private data class WizardCredentialsActions(
    val onNameChange: (String) -> Unit,
    val onAppIdChange: (String) -> Unit,
    val onSecretChange: (String) -> Unit,
    val onToggleSecret: () -> Unit,
    val onToggleGuide: () -> Unit,
    val onToggleAdvanced: () -> Unit,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
)

private data class WizardCredentialValues(
    val appId: String,
    val secret: String,
    val showSecret: Boolean,
)

private data class WizardStepState(
    val currentStep: Int,
    val selectedPlatform: ChannelPlatform?,
    val credentials: WizardCredentialsState,
    val diagnostics: WizardDiagnosticsState,
)

private data class WizardStepActions(
    val onPickPlatform: (ChannelPlatform) -> Unit,
    val credentials: WizardCredentialsActions,
    val onBound: (WeClawClient.QrStatus) -> Unit,
    val advancedContent: @Composable () -> Unit,
    val onBack: () -> Unit,
    val onFinish: () -> Unit,
    val onOpenConversations: (() -> Unit)?,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChannelSetupWizardSheet(
    initialPlatform: ChannelPlatform? = null,
    assistantId: String,
    assistantName: String,
    onDismiss: () -> Unit,
    onCompleted: (ChannelPlatform) -> Unit,
    onRestartReceiver: (ChannelPlatform) -> Unit,
    manager: ChannelManager = koinInject(),
    onOpenConversations: ((String) -> Unit)? = null,
) {
    val localizedResources = LocalResources.current
    val applicationResources = LocalContext.current.applicationContext.resources
    val scope = rememberCoroutineScope()
    val inbox by ChannelInbox.messages.collectAsStateWithLifecycle()
    val statuses by ChannelRuntimeRegistry.statuses.collectAsStateWithLifecycle()

    var step by remember { mutableIntStateOf(if (initialPlatform == null) 1 else 2) }
    var platform by remember { mutableStateOf(initialPlatform ?: ChannelPlatform.WECLAW) }
    var selectedPlatform by remember { mutableStateOf(initialPlatform) }
    val draftId = remember { java.util.UUID.randomUUID().toString() }
    val wizardStartedAt = remember { System.currentTimeMillis() }

    var name by remember { mutableStateOf("") }
    var appId by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var webhookEnabled by remember { mutableStateOf(false) }
    var webhookToken by remember { mutableStateOf("") }
    var encryptedWebhook by remember { mutableStateOf(false) }
    var webhookEncryptKey by remember { mutableStateOf("") }
    var targetType by remember { mutableStateOf("group") }
    var robotCode by remember { mutableStateOf("") }
    var corpId by remember { mutableStateOf("") }
    var apiBaseUrl by remember { mutableStateOf("") }
    var region by remember { mutableStateOf("cn") }
    var qqSandbox by remember { mutableStateOf(false) }

    var showSecret by remember { mutableStateOf(false) }
    var showWebhookToken by remember { mutableStateOf(false) }
    var showGuide by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }

    var savedChannel by remember { mutableStateOf<ChannelConfig?>(null) }
    var bindingOk by remember { mutableStateOf<Boolean?>(null) }
    var accountVerified by remember { mutableStateOf(false) }
    var bindingFailure by remember { mutableStateOf("") }
    val canProceedStep2 = platform.buildCredentials(
        appId = appId,
        secret = secret,
        robotCode = robotCode,
        apiBaseUrl = apiBaseUrl,
        region = region,
    ).isComplete() && (
        !webhookEnabled || (
            webhookToken.isNotBlank() &&
                (!encryptedWebhook || webhookEncryptKey.isNotBlank())
            )
        )

    suspend fun connect(targetPlatform: ChannelPlatform, bound: WeClawClient.QrStatus? = null) {
        if (savedChannel != null || step != 2 || targetPlatform != platform) return
        step = 3
        bindingOk = null
        accountVerified = bound != null
        bindingFailure = ""

        val cfg = ChannelConfig(
            id = draftId,
            assistantId = assistantId,
            platform = targetPlatform,
            name = name.trim().ifBlank { localizedResources.getString(channelPlatformNameRes(targetPlatform)) },
            enabled = true,
            appId = appId.trim(),
            appSecret = secret.trim(),
            webhookEnabled = webhookEnabled && (targetPlatform == ChannelPlatform.FEISHU || targetPlatform == ChannelPlatform.QQ),
            webhookVerificationToken = webhookToken.trim(),
            feishuWebhookEncryptKey = if (targetPlatform == ChannelPlatform.FEISHU && webhookEnabled && encryptedWebhook) {
                webhookEncryptKey.trim()
            } else {
                ""
            },
            targetId = bound?.userId.orEmpty().trim(),
            policyMode = if (bound?.userId.isNullOrBlank()) ChannelPolicy.MODE_OPEN else ChannelPolicy.MODE_ALLOWLIST,
            policyTargets = listOfNotNull(bound?.userId?.trim()?.takeIf(String::isNotEmpty)),
            targetType = targetType,
            robotCode = robotCode.trim(),
            corpId = corpId.trim(),
            apiBaseUrl = bound?.baseUrl?.takeIf(String::isNotBlank) ?: apiBaseUrl.trim(),
            region = region,
            qqEnvironment = if (qqSandbox) QqEnvironment.SANDBOX else QqEnvironment.PRODUCTION,

        )
        val result = manager.connectNew(cfg)
        bindingOk = result.ok
        if (result.ok) {
            accountVerified = true
            savedChannel = manager.channels.value.firstOrNull { it.id == cfg.id }
            onRestartReceiver(targetPlatform)
        } else {
            bindingFailure = result.errorDetail.takeUnless {
                it.isBlank() || it == applicationResources.getString(R.string.channel_binding_rejected) ||
                    it == localizedResources.getString(R.string.channel_binding_rejected)
            } ?: localizedResources.getString(R.string.ux89_channel_binding_unconfirmed)
        }
    }

    val receivedMessage = remember(inbox, savedChannel) {
        savedChannel?.ux89LatestInboundAt(inbox, since = wizardStartedAt) != null
    }

    val checkingBinding = step == 3 && bindingOk == null
    MuseBottomSheet(
        onDismissRequest = { if (!checkingBinding) onDismiss() },
        maxHeightFraction = 0.94f,
        securePolicy = SecureFlagPolicy.SecureOn,
        canDismiss = { !checkingBinding },
        headerContent = {
            val dismiss = LocalMuseSheetDismiss.current ?: onDismiss
            ChannelWizardHeader(step = step, assistantName = assistantName, closingEnabled = !checkingBinding, onDismiss = dismiss)
        },
    ) {
        WizardStepContent(
            state = WizardStepState(
                currentStep = step,
                selectedPlatform = selectedPlatform,
                credentials = WizardCredentialsState(
                    platform = platform,
                    assistantName = assistantName,
                    name = name,
                    appId = appId,
                    secret = secret,
                    showSecret = showSecret,
                    showGuide = showGuide,
                    showAdvanced = showAdvanced,
                    canProceed = canProceedStep2,
                ),
                diagnostics = WizardDiagnosticsState(
                    runtime = savedChannel?.let { it.ux89CurrentRuntime(statuses[it.id]) },
                    bindingOk = bindingOk,
                    accountVerified = accountVerified,
                    bindingFailure = bindingFailure,
                    receivedMessage = receivedMessage,
                ),
            ),
            actions = WizardStepActions(
                onPickPlatform = { chosen ->
                    if (platform != chosen) {
                        platform = chosen
                        name = ""
                        appId = ""
                        secret = ""
                        webhookEnabled = false
                        webhookToken = ""
                        encryptedWebhook = false
                        webhookEncryptKey = ""
                        targetType = "group"
                        robotCode = ""
                        corpId = ""
                        apiBaseUrl = ""
                        region = "cn"
                        qqSandbox = false
                        showGuide = false
                        showAdvanced = false
                    }
                    showSecret = false
                    showWebhookToken = false
                    selectedPlatform = platform
                    step = 2
                },
                credentials = WizardCredentialsActions(
                    onNameChange = { name = it },
                    onAppIdChange = { appId = it },
                    onSecretChange = { secret = it },
                    onToggleSecret = { showSecret = !showSecret },
                    onToggleGuide = { showGuide = !showGuide },
                    onToggleAdvanced = { showAdvanced = !showAdvanced },
                    onPrevious = { step = 1 },
                    onNext = {
                        val selected = platform
                        scope.launch { connect(selected) }
                    },
                ),
                onBound = bound@{ status ->
                    if (step != 2 || platform != ChannelPlatform.WECLAW) return@bound
                    secret = status.botToken
                    appId = status.botId
                    scope.launch {
                        connect(ChannelPlatform.WECLAW, status)
                    }
                },
                advancedContent = {
                    ChannelPlatformAdvancedFields(
                        platform = platform,
                        region = region,
                        onRegionChange = { region = it },
                        qqSandbox = qqSandbox,
                        onQqSandboxChange = { qqSandbox = it },
                        corpId = corpId,
                        onCorpIdChange = { corpId = it },
                        robotCode = robotCode,
                        onRobotCodeChange = { robotCode = it },
                        apiBaseUrl = apiBaseUrl,
                        onApiBaseUrlChange = { apiBaseUrl = it },
                        targetType = targetType,
                        onTargetTypeChange = { targetType = it },
                        webhookEnabled = webhookEnabled,
                        onWebhookEnabledChange = { webhookEnabled = it },
                        webhookTokenInput = webhookToken,
                        onWebhookTokenChange = { webhookToken = it },
                        storedWebhookToken = "",
                        showWebhookToken = showWebhookToken,
                        onToggleWebhookTokenVisible = { showWebhookToken = !showWebhookToken },
                        encryptedWebhook = encryptedWebhook,
                        onEncryptedWebhookChange = { encryptedWebhook = it },
                        webhookEncryptKey = webhookEncryptKey,
                        onWebhookEncryptKeyChange = { webhookEncryptKey = it },
                        storedEncryptKey = "",
                    )
                },
                onBack = { step = 2 },
                onFinish = { onCompleted(platform) },
                onOpenConversations = if (onOpenConversations != null) {
                    savedChannel?.let { channel ->
                        {
                            onCompleted(platform)
                            onOpenConversations(channel.id)
                        }
                    }
                } else {
                    null
                },
            ),
        )
    }
}

@Composable
private fun WizardStepContent(state: WizardStepState, actions: WizardStepActions) {
    AnimatedContent(targetState = state.currentStep, label = "channel_wizard_step") { currentStep ->
        when (currentStep) {
            1 -> WizardPlatformList(
                selected = state.selectedPlatform,
                onPick = actions.onPickPlatform,
            )
            2 -> WizardCredentialsStep(
                state = state.credentials,
                actions = actions.credentials,
                onBound = actions.onBound,
                advancedContent = actions.advancedContent,
            )
            else -> WizardDiagnosticsStep(
                state = state.diagnostics,
                onBack = actions.onBack,
                onFinish = actions.onFinish,
                onOpenConversations = actions.onOpenConversations,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WizardCredentialsStep(
    state: WizardCredentialsState,
    actions: WizardCredentialsActions,
    onBound: (WeClawClient.QrStatus) -> Unit,
    advancedContent: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            PlatformBrandBadge(platform = state.platform, badgeSize = MuseAvatarSize.inline)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(channelPlatformNameRes(state.platform)),
                    style = MaterialTheme.typography.titleSmallStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        MuseTextField(
            value = state.name,
            onValueChange = actions.onNameChange,
            label = { Text(stringResource(R.string.common_name)) },
            placeholder = { Text(stringResource(channelPlatformNameRes(state.platform))) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        if (state.platform == ChannelPlatform.WECLAW) {
            Ux89ChannelReplyPlan(
                assistantName = state.assistantName,
                scope = state.platform.ux89NewReplyScope(),
                scopeNoteRes = R.string.ux89_channel_qr_reply_scope,
            )
        }
        WizardPlatformCredentials(
            platform = state.platform,
            values = WizardCredentialValues(
                appId = state.appId,
                secret = state.secret,
                showSecret = state.showSecret,
            ),
            onAppIdChange = actions.onAppIdChange,
            onSecretChange = actions.onSecretChange,
            onBound = onBound,
            onToggleSecret = actions.onToggleSecret,
        )
        WizardGuideAccordion(
            platform = state.platform,
            expanded = state.showGuide,
            onToggle = actions.onToggleGuide,
        )
        if (state.platform in setOf(ChannelPlatform.FEISHU, ChannelPlatform.QQ, ChannelPlatform.DINGTALK)) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = actions.onToggleAdvanced),
                shape = MuseShapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = MuseAlpha.mutedSurface),
            ) {
                Row(
                    modifier = Modifier.padding(MusePaddings.cardInner),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    Text(
                        text = stringResource(R.string.channel_wizard_advanced_toggle),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (state.showAdvanced) MuseIcons.chevronUp else MuseIcons.chevronDown,
                        contentDescription = null,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                }
            }
            if (state.showAdvanced) {
                advancedContent()
            }
        }
        if (state.platform != ChannelPlatform.WECLAW) {
            Ux89ChannelReplyPlan(
                assistantName = state.assistantName,
                scope = state.platform.ux89NewReplyScope(),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            MuseCapsuleButton(
                text = stringResource(R.string.channel_wizard_prev),
                onClick = actions.onPrevious,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
            )
            if (state.platform != ChannelPlatform.WECLAW) {
                MuseCapsuleButton(
                    text = stringResource(R.string.channel_wizard_next),
                    onClick = actions.onNext,
                    enabled = state.canProceed,
                    variant = IosCapsuleButtonVariant.Primary,
                    fillWidth = false,
                )
            }
        }
    }
}

@Composable
private fun ChannelWizardHeader(step: Int, assistantName: String, closingEnabled: Boolean, onDismiss: () -> Unit) {
    val stepLabel = stringResource(
        when (step) {
            1 -> R.string.channel_wizard_step1_title
            2 -> R.string.channel_wizard_step2_title
            else -> R.string.channel_wizard_step3_title
        },
    )
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.channel_wizard_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Ui106ChannelsHeading(stringResource(R.string.ui106_channels_wizard_step, step, stepLabel))
                Text(
                    text = assistantName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MuseTactileButton(
                icon = MuseIcons.x,
                contentDescription = stringResource(R.string.common_close),
                enabled = closingEnabled,
                onClick = onDismiss,
            )
        }
        MuseProgressBar(progress = step / 3f)
        MuseDivider(
            startIndent = 0.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WizardDiagnosticsStep(
    state: WizardDiagnosticsState,
    onBack: () -> Unit,
    onFinish: () -> Unit,
    onOpenConversations: (() -> Unit)?,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
    ) {
        WizardDiagnosticsChecks(state)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            if (state.bindingOk == false) {
                MuseCapsuleButton(
                    text = stringResource(R.string.channel_wizard_prev),
                    onClick = onBack,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
            if (state.bindingOk == true) {
                Ui106ChannelsAction(text = stringResource(R.string.channel_wizard_finish), onClick = onFinish)
                if (onOpenConversations != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.channel_card_open_chats),
                        onClick = onOpenConversations,
                        fillWidth = false,
                        labelMaxLines = 3,
                    )
                }
            }
        }
    }
}

@Composable
private fun WizardDiagnosticsChecks(state: WizardDiagnosticsState) {
    WizardCheckRow(
        title = stringResource(R.string.channel_wizard_check_auth),
        detail = stringResource(
            when {
                state.accountVerified -> R.string.ux89_channel_account_verified
                state.bindingOk == null -> R.string.channel_wizard_check_auth_running
                else -> R.string.ux89_channel_identity_unknown
            },
        ),
        state = when {
            state.accountVerified -> WizardCheckState.DONE
            state.bindingOk == null -> WizardCheckState.RUNNING
            else -> WizardCheckState.WAITING
        },
    )
    if (state.bindingOk == false) {
        Text(
            text = state.bindingFailure,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (state.bindingOk != true) return
    val listener = state.runtime?.state
    WizardCheckRow(
        title = stringResource(R.string.ux89_channel_listener),
        detail = stringResource(ux89ChannelListenerMessage(listener)),
        state = when (listener) {
            ChannelConnectionState.CONNECTED -> WizardCheckState.DONE
            ChannelConnectionState.AUTH_ERROR, ChannelConnectionState.ERROR -> WizardCheckState.ERROR
            ChannelConnectionState.CONNECTING, ChannelConnectionState.RECONNECTING -> WizardCheckState.RUNNING
            ChannelConnectionState.IDLE, ChannelConnectionState.STOPPED, null -> WizardCheckState.WAITING
        },
    )
    WizardCheckRow(
        title = stringResource(R.string.channel_wizard_first_message),
        detail = stringResource(
            if (state.receivedMessage) R.string.channel_wizard_first_message_received else R.string.ux89_channel_no_inbound,
        ),
        state = if (state.receivedMessage) WizardCheckState.DONE else WizardCheckState.WAITING,
    )
    if (!state.receivedMessage && listener == ChannelConnectionState.CONNECTED) {
        Text(
            text = stringResource(R.string.channel_wizard_first_message_optional),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WizardPlatformCredentials(
    platform: ChannelPlatform,
    values: WizardCredentialValues,
    onAppIdChange: (String) -> Unit,
    onSecretChange: (String) -> Unit,
    onBound: (WeClawClient.QrStatus) -> Unit,
    onToggleSecret: () -> Unit,
) {
    when (platform) {
        ChannelPlatform.WECLAW -> {
            WeClawQrBindContent(onBound = onBound)
            Text(
                text = stringResource(R.string.channel_wizard_qr_auto_saved),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ChannelPlatform.TELEGRAM -> {
            ChannelSecretField(
                value = values.secret,
                onValueChange = onSecretChange,
                label = stringResource(R.string.channel_field_telegram_token),
                storedSecret = "",
                visible = values.showSecret,
                onToggleVisible = onToggleSecret,
            )
        }
        ChannelPlatform.FEISHU, ChannelPlatform.QQ -> {
            MuseTextField(
                value = values.appId,
                onValueChange = onAppIdChange,
                label = { Text(stringResource(R.string.channel_field_app_id)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            ChannelSecretField(
                value = values.secret,
                onValueChange = onSecretChange,
                label = stringResource(R.string.channel_field_app_secret),
                storedSecret = "",
                visible = values.showSecret,
                onToggleVisible = onToggleSecret,
            )
        }
        ChannelPlatform.DINGTALK -> {
            MuseTextField(
                value = values.appId,
                onValueChange = onAppIdChange,
                label = { Text(stringResource(R.string.channel_field_client_id)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            ChannelSecretField(
                value = values.secret,
                onValueChange = onSecretChange,
                label = stringResource(R.string.channel_field_client_secret),
                storedSecret = "",
                visible = values.showSecret,
                onToggleVisible = onToggleSecret,
            )
        }
    }
}

@Composable
internal fun WizardPlatformList(selected: ChannelPlatform?, onPick: (ChannelPlatform) -> Unit) {
    val platforms = listOf(
        ChannelPlatform.FEISHU,
        ChannelPlatform.QQ,
        ChannelPlatform.WECLAW,
        ChannelPlatform.TELEGRAM,
        ChannelPlatform.DINGTALK,
    )
    CardGroup {
        content {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                platforms.forEach { platform ->
                    MuseChoiceRow(
                        title = stringResource(channelPlatformNameRes(platform)),
                        supportingText = stringResource(channelPlatformDescRes(platform)),
                        selected = selected == platform,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onPick(platform) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WizardGuideAccordion(platform: ChannelPlatform, expanded: Boolean, onToggle: () -> Unit) {
    val context = LocalContext.current
    val stepsRes = when (platform) {
        ChannelPlatform.WECLAW -> R.array.channel_tutorial_weclaw_steps
        ChannelPlatform.TELEGRAM -> R.array.channel_tutorial_telegram_steps
        ChannelPlatform.FEISHU -> R.array.channel_tutorial_feishu_steps
        ChannelPlatform.DINGTALK -> R.array.channel_tutorial_dingtalk_steps
        ChannelPlatform.QQ -> R.array.channel_tutorial_qq_steps
    }
    val steps = stringArrayResource(stepsRes)
    val portalUrl = channelPlatformPortalUrl(platform)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = MuseAlpha.mutedSurface),
    ) {
        Column(modifier = Modifier.padding(MusePaddings.cardInner)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Icon(
                    imageVector = MuseIcons.book,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
                Text(
                    text = stringResource(R.string.channel_wizard_guide_toggle),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier.padding(top = MusePaddings.contentGap),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
                ) {
                    steps.forEachIndexed { index, text ->
                        Text(
                            text = "${index + 1}. $text",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (platform == ChannelPlatform.FEISHU) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            CopyableTokenChip(value = "im:message")
                            CopyableTokenChip(value = "im.message.receive_v1")
                        }
                    }
                    if (portalUrl.isNotBlank()) {
                        val openPortalFailed = stringResource(R.string.channel_portal_failed)
                        MuseCapsuleButton(
                            text = stringResource(R.string.channel_wizard_open_portal),
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(portalUrl))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }.onFailure { error ->
                                    Logger.w("ChannelWizard", "Cannot open platform (${error.javaClass.simpleName})")
                                    MuseToast.show(openPortalFailed)
                                }
                            },
                            leadingIcon = MuseIcons.externalLink,
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                            size = MuseButtonSize.Compact,
                        )
                    }
                }
            }
        }
    }
}

private enum class WizardCheckState { RUNNING, WAITING, READY, DONE, ERROR }

@Composable
private fun WizardCheckRow(title: String, detail: String, state: WizardCheckState) {
    val colors = MaterialTheme.statusColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Box(
            modifier = Modifier.size(MuseAvatarSize.inline),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                WizardCheckState.RUNNING -> MuseSpinner(size = MuseIconSizes.iconSmall, color = colors.info)
                WizardCheckState.DONE -> Icon(
                    imageVector = MuseIcons.circleCheck,
                    contentDescription = null,
                    tint = colors.success,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
                WizardCheckState.READY -> Icon(
                    imageVector = MuseIcons.circleCheck,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
                WizardCheckState.ERROR -> Icon(
                    imageVector = MuseIcons.alertCircle,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
                WizardCheckState.WAITING -> Icon(
                    imageVector = MuseIcons.circle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMediumStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = if (state == WizardCheckState.ERROR) colors.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 升级版微信二维码绑定卡片：支持纯白高对比框、保存到相册（单台手机长按识别）及系统分享。 */
@Composable
internal fun WeClawQrBindContent(onBound: (WeClawClient.QrStatus) -> Unit) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("loading") }
    val pinSubmissions = remember { Channel<String>(Channel.CONFLATED) }
    var pin by remember { mutableStateOf("") }
    var pollEpoch by remember { mutableIntStateOf(0) }
    var pollFailures by remember { mutableIntStateOf(0) }
    var refreshCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(pollEpoch) {
        status = "loading"
        bitmap = null
        refreshCount = 0
        pollFailures = 0
        var pollOrigin = WeClawClient.DEFAULT_BASE_URL
        var pendingPin: String? = null
        var qr = WeClawClient.getQrCode().getOrElse {
            status = "error"
            return@LaunchedEffect
        }
        bitmap = QrCodeGenerator.generateQrBitmap(qr.imgContent, 600)
        if (bitmap == null) {
            status = "error"
            return@LaunchedEffect
        }
        status = "wait"
        while (isActive) {
            val st = WeClawClient.getQrStatus(qr.qrcode, pollOrigin, pendingPin).getOrNull()
            pendingPin = null
            if (st == null) {
                pollFailures++
                if (pollFailures >= 3) status = "unstable"
                delay(1_500)
                continue
            }
            pollFailures = 0
            when (st.status.lowercase()) {
                "confirmed" -> {
                    val region = weClawApiOrigin(st.baseUrl.ifBlank { pollOrigin })
                    if (region == null || st.botToken.isBlank() || st.botId.isBlank()) {
                        status = "error"
                        return@LaunchedEffect
                    }
                    onBound(st.copy(baseUrl = region))
                    return@LaunchedEffect
                }
                "scaned_but_redirect" -> {
                    val redirected = weClawApiOrigin("https://" + st.redirectHost)
                    if (redirected == null) {
                        status = "error"
                        return@LaunchedEffect
                    }
                    pollOrigin = redirected
                    status = "scaned"
                }
                "need_verifycode" -> {
                    pin = ""
                    status = "pin"
                    pendingPin = pinSubmissions.receive()
                    pin = ""
                    status = "scaned"
                    continue
                }
                "binded_redirect" -> {
                    status = "already_bound"
                    return@LaunchedEffect
                }
                "expired", "verify_code_blocked" -> {
                    if (refreshCount >= MAX_QR_REFRESH_COUNT) {
                        status = "expired"
                        return@LaunchedEffect
                    }
                    refreshCount++
                    val fresh = WeClawClient.getQrCode().getOrNull()
                    if (fresh == null) {
                        status = "expired"
                        return@LaunchedEffect
                    }
                    qr = fresh
                    pollOrigin = WeClawClient.DEFAULT_BASE_URL
                    bitmap = QrCodeGenerator.generateQrBitmap(fresh.imgContent, 600)
                    status = "refreshed"
                }
                "scaned", "scanned" -> status = "scaned"
                "wait" -> if (status == "unstable") status = "wait"
                else -> Unit
            }
            delay(1_000)
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        when {
            status == "pin" -> {
                MuseTextField(
                    value = pin,
                    onValueChange = { pin = it.filter { digit -> digit in '0'..'9' }.take(16) },
                    label = { Text(stringResource(R.string.channel_weclaw_pin)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.channel_weclaw_submit_pin),
                    onClick = { pinSubmissions.trySend(pin) },
                    enabled = pin.isNotEmpty(),
                    fillWidth = false,
                )
            }
            status == "error" || status == "already_bound" || status == "expired" -> {
                Text(
                    text = stringResource(
                        when (status) {
                            "already_bound" -> R.string.channel_account_already_connected
                            "expired" -> R.string.channel_weclaw_status_expired
                            else -> R.string.channel_binding_rejected
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.statusColors.error,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.channel_weclaw_refresh_qr),
                    onClick = { pollEpoch++ },
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                )
            }
            bitmap != null -> {
                val qrBmp = bitmap
                Surface(
                    shape = MuseShapes.large,
                    color = Color.White,
                    border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    if (qrBmp != null) {
                        Image(
                            bitmap = qrBmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.channel_wizard_qr_cd),
                            modifier = Modifier
                                .fillMaxWidth(0.68f)
                                .aspectRatio(1f)
                                .padding(MusePaddings.contentGap),
                        )
                    }
                }
                Text(
                    text = when (status) {
                        "scaned" -> stringResource(R.string.channel_weclaw_status_scaned)
                        "expired" -> stringResource(R.string.channel_weclaw_status_expired)
                        "unstable" -> stringResource(R.string.channel_weclaw_status_unstable)
                        "refreshed" -> stringResource(R.string.channel_weclaw_status_refreshed)
                        else -> stringResource(R.string.channel_weclaw_bind_hint)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.channel_wizard_qr_save),
                        leadingIcon = MuseIcons.download,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                        onClick = {
                            val bmp = bitmap ?: return@MuseCapsuleButton
                            scope.launch {
                                val res = saveBitmapToGallery(context, bmp)
                                if (res.isSuccess) {
                                    MuseToast.show(localizedResources.getString(R.string.channel_wizard_qr_saved))
                                } else {
                                    MuseToast.show(
                                        localizedResources.getString(
                                            R.string.channel_wizard_qr_save_failed,
                                            res.exceptionOrNull()?.message.orEmpty(),
                                        ),
                                    )
                                }
                            }
                        },
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.channel_wizard_qr_share),
                        leadingIcon = MuseIcons.share,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                        onClick = {
                            val bmp = bitmap ?: return@MuseCapsuleButton
                            scope.launch {
                                shareQrBitmap(context, bmp)
                            }
                        },
                    )
                }
            }
            else -> {
                MuseSpinner(size = MuseIconSizes.iconMedium)
                Text(
                    text = stringResource(R.string.channel_weclaw_bind_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private suspend fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "muse_weclaw_qr_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Muse")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert returned null")
        resolver.openOutputStream(uri)?.use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG encode failed" }
        } ?: error("OutputStream unavailable")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        Unit
    }
}

private suspend fun shareQrBitmap(context: Context, bitmap: Bitmap) {
    val uriResult = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "shared_qr").apply { mkdirs() }
            val file = File(dir, "weclaw_bind_qr.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }
    }
    uriResult.onSuccess { uri ->
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, context.getString(R.string.channel_wizard_qr_share_title))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(chooser) }
            .onFailure { e -> Logger.w("ChannelWizard", "分享二维码失败: ${e.message}") }
    }.onFailure { e ->
        MuseToast.show(context.getString(R.string.channel_wizard_qr_save_failed, e.message.orEmpty()))
    }
}
