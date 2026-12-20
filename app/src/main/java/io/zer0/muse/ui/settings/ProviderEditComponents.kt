@file:Suppress(
    "FunctionNaming",
    "LongMethod",
    "LongParameterList",
    "CyclomaticComplexMethod",
    "TooManyFunctions",
    "ReturnCount",
    "MaxLineLength",
    "ComplexCondition",
)

package io.zer0.muse.ui.settings

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.ai.core.OAuthConfig
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderRequestPolicy
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.parseProviderAddress
import io.zer0.muse.R
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseListItemSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.flow.first

internal fun ProviderProbeFailure.messageRes(): Int = when (this) {
    ProviderProbeFailure.AUTH -> R.string.onboarding_connect_error_unauthorized
    ProviderProbeFailure.PERMISSION -> R.string.onboarding_connect_error_forbidden
    ProviderProbeFailure.QUOTA -> R.string.settings_provider_probe_quota
    ProviderProbeFailure.RATE_LIMIT -> R.string.onboarding_connect_error_rate_limit
    ProviderProbeFailure.MODEL -> R.string.settings_provider_probe_model
    ProviderProbeFailure.ENDPOINT -> R.string.onboarding_connect_error_not_found
    ProviderProbeFailure.TIMEOUT -> R.string.onboarding_connect_error_timeout
    ProviderProbeFailure.NETWORK -> R.string.settings_provider_test_error_unknown_host
    ProviderProbeFailure.SERVER -> R.string.error_api_server_error
    ProviderProbeFailure.EMPTY_MODELS -> R.string.settings_provider_no_models_returned
    ProviderProbeFailure.NO_VISIBLE_REPLY -> R.string.provider_edit_no_visible_reply
    ProviderProbeFailure.OTHER -> R.string.settings_provider_probe_failed
}

@Composable
internal fun AddModelDialog(onDismiss: () -> Unit, onConfirm: (String) -> Int?) {
    var error by remember { mutableStateOf<Int?>(null) }
    var modelId by remember { mutableStateOf("") }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_provider_add_new_model),
        content = {
            MuseTextField(
                value = modelId,
                onValueChange = {
                    modelId = it
                    error = null
                },
                isError = error != null,
                supportingText = error?.let { message -> { Text(stringResource(message)) } },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.settings_provider_model_id)) },
                singleLine = true,
            )
        },
        confirmText = stringResource(R.string.settings_common_add),
        confirmEnabled = modelId.isNotBlank(),
        onConfirm = { error = onConfirm(modelId.trim()) },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConfigTab(
    listState: LazyListState,
    displayName: String,
    onDisplayNameChange: (String) -> Unit,
    type: ProviderType,
    onTypeChange: (ProviderType) -> Unit,
    isCustomSpecific: Boolean,
    baseUrl: String,
    onBaseUrlChange: (String) -> Unit,
    allowMissingApiKey: Boolean,
    onAllowMissingApiKeyChange: (Boolean) -> Unit,
    showApiKey: Boolean,
    apiKey: String,
    onApiKeyChange: (String) -> Unit,
    apiKeyVisible: Boolean,
    onApiKeyVisibleChange: (Boolean) -> Unit,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    balanceApiPath: String,
    onBalanceApiPathChange: (String) -> Unit,
    balanceResultPath: String,
    onBalanceResultPathChange: (String) -> Unit,
    showAdvanced: Boolean,
    advancedErrors: ProviderAdvancedFields?,
    onShowAdvancedChange: (Boolean) -> Unit,
    requestPolicy: ProviderRequestPolicy?,
    onRequestPolicyChange: (ProviderRequestPolicy) -> Unit,
    useVertexAi: Boolean,
    onUseVertexAiChange: (Boolean) -> Unit,
    useServiceAccount: Boolean,
    onUseServiceAccountChange: (Boolean) -> Unit,
    serviceAccountEmail: String,
    onServiceAccountEmailChange: (String) -> Unit,
    privateKey: String,
    onPrivateKeyChange: (String) -> Unit,
    privateKeyVisible: Boolean,
    onPrivateKeyVisibleChange: (Boolean) -> Unit,
    vertexLocation: String,
    onVertexLocationChange: (String) -> Unit,
    vertexProjectId: String,
    onVertexProjectIdChange: (String) -> Unit,
    openAIChatCompletionsPath: String,
    onOpenAIChatCompletionsPathChange: (String) -> Unit,
    openAIUseResponseApi: Boolean,
    onOpenAIUseResponseApiChange: (Boolean) -> Unit,
    openAIIncludeHistoryReasoning: Boolean,
    onOpenAIIncludeHistoryReasoningChange: (Boolean) -> Unit,
    openAIEmbeddingsPath: String,
    onOpenAIEmbeddingsPathChange: (String) -> Unit,
    openAIImagesPath: String,
    onOpenAIImagesPathChange: (String) -> Unit,
    openAIStripModelPrefix: String,
    onOpenAIStripModelPrefixChange: (String) -> Unit,
    openAICustomHeadersText: String,
    onOpenAICustomHeadersTextChange: (String) -> Unit,
    openAICustomBodyText: String,
    onOpenAICustomBodyTextChange: (String) -> Unit,
    anthropicPromptCaching: Boolean,
    onAnthropicPromptCachingChange: (Boolean) -> Unit,
    anthropicPromptCacheTtl: String,
    onAnthropicPromptCacheTtlChange: (String) -> Unit,
    anthropicMessagesPath: String,
    onAnthropicMessagesPathChange: (String) -> Unit,
    anthropicModelsPath: String,
    onAnthropicModelsPathChange: (String) -> Unit,
    customChatCompletionsPath: String,
    onCustomChatCompletionsPathChange: (String) -> Unit,
    customHeadersText: String,
    onCustomHeadersTextChange: (String) -> Unit,
    customBodyText: String,
    onCustomBodyTextChange: (String) -> Unit,
    fetchError: String?,
    onFetchErrorDismiss: () -> Unit,
    onFetchRetry: (() -> Unit)? = null,
    setupFirst: Boolean,
    setupContent: @Composable () -> Unit,
    isQueryingBalance: Boolean,
    balanceResult: String?,
    onQueryBalance: () -> Unit,
    onImportServiceAccountJson: () -> Unit,
    oauthConfig: OAuthConfig? = null,
    onOAuthLogin: () -> Unit = {},
    isOAuthLoading: Boolean = false,
    hasStoredOAuthToken: Boolean = false,
    onRevokeOAuth: () -> Unit = {},
    requestLimitPerMinuteText: String = "",
    onRequestLimitPerMinuteTextChange: (String) -> Unit = {},
    maxConcurrentRequestsText: String = "",
    onMaxConcurrentRequestsTextChange: (String) -> Unit = {},
    canActivate: Boolean = false,
    onActivate: () -> Unit = {},
    canDelete: Boolean = false,
    onDeleteRequest: () -> Unit = {},
    coreValidationRequest: Int = 0,
    advancedValidationRequest: Int = 0,
    authorizationSummary: io.zer0.muse.data.provider.ProviderAuthorizationSummary? = null,
) {
    val balanceFailed = stringResource(R.string.provider_balance_failed)
    val queryFailedPrefix = stringResource(R.string.settings_provider_prefix_query_failed)
    val configureFirstPrefix = stringResource(R.string.settings_provider_prefix_configure)
    val pathNotFoundPrefix = stringResource(R.string.settings_provider_prefix_path_not_found)
    val unableToResolvePrefix = stringResource(R.string.settings_provider_prefix_unable_to_resolve)
    val queryTimeoutPrefix = stringResource(R.string.settings_provider_prefix_query_timeout)
    val stateEnabledText = stringResource(R.string.common_state_enabled)
    val stateDisabledText = stringResource(R.string.common_state_disabled)

    val hasVertex = type == ProviderType.GEMINI
    val leadingErrorCount = if (fetchError == null) 0 else 1
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(coreValidationRequest) {
        if (coreValidationRequest > 0) listState.scrollToItem(0)
    }
    val firstError = when {
        type == ProviderType.ANTHROPIC && providerCacheTtl(anthropicPromptCacheTtl) == null -> AdvancedField.TTL
        advancedErrors == null -> null
        advancedErrors.requestsPerMinute == null -> AdvancedField.RATE
        advancedErrors.concurrentRequests == null -> AdvancedField.CONCURRENCY
        advancedErrors.invalidHeaderLine != null -> AdvancedField.HEADERS
        advancedErrors.invalidBody -> AdvancedField.BODY
        else -> null
    }
    val requester = remember { BringIntoViewRequester() }
    var placed by remember(firstError, showAdvanced) { mutableStateOf(false) }
    var consumed by rememberSaveable { mutableIntStateOf(0) }
    var dragged by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState, advancedValidationRequest) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) dragged = advancedValidationRequest
        }
    }
    LaunchedEffect(advancedValidationRequest, firstError, dragged, showAdvanced) {
        if (!showAdvanced || firstError == null || consumed == advancedValidationRequest || dragged == advancedValidationRequest) {
            return@LaunchedEffect
        }
        if (listState.isScrollInProgress) return@LaunchedEffect
        if (listState.layoutInfo.visibleItemsInfo.none { it.key == "provider_advanced_card" }) {
            listState.scrollToItem(leadingErrorCount + if (hasVertex) 4 else 3)
        }
        snapshotFlow { placed || listState.isScrollInProgress }.first { it }
        if (placed && !listState.isScrollInProgress && dragged != advancedValidationRequest) {
            requester.bringIntoView()
            consumed = advancedValidationRequest
        }
    }
    fun errorTarget(field: AdvancedField): Modifier = if (field == firstError) {
        Modifier.bringIntoViewRequester(requester)
            .onGloballyPositioned { placed = it.isAttached && it.size.height > 0 }
            .semantics { liveRegion = LiveRegionMode.Polite }
    } else {
        Modifier
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MusePaddings.pageMargin,
            end = MusePaddings.pageMargin,
            top = MuseSpacing.sm,
            bottom = MuseSpacing.xxxl,
        ),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.cardGap),
    ) {
        if (fetchError != null) {
            item(key = "provider_fetch_error") {
                MuseErrorStateBox(
                    message = fetchError,
                    onRetry = onFetchRetry,
                    onDismiss = onFetchErrorDismiss,
                )
            }
        }

        if (setupFirst) {
            item(key = "saved_provider_test") {
                CardGroup { content { setupContent() } }
            }
        }
        item(key = "provider_core_card") {
            CardGroup(title = { Text(stringResource(R.string.ui106_provider_connection_details)) }) {
                content(key = "core_fields") {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        SettingField(
                            label = stringResource(R.string.settings_provider_display_name),
                            value = displayName,
                            onValueChange = onDisplayNameChange,
                            error = if (coreValidationRequest > 0 && displayName.isBlank()) {
                                stringResource(R.string.ui106_provider_name_required)
                            } else {
                                null
                            },
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.smTight)) {
                            Text(
                                text = stringResource(R.string.settings_provider_type),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth().selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                ProviderType.entries.forEach { t ->
                                    MuseChip(
                                        chipRole = MuseChipRole.RadioButton,
                                        selected = type == t,
                                        enabled = oauthConfig == null,
                                        onClick = { onTypeChange(t) },
                                        label = providerDisplayTypeName(t),
                                        modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                                    )
                                }
                            }
                        }
                        SettingField(
                            label = stringResource(R.string.settings_provider_base_url),
                            value = baseUrl,
                            onValueChange = onBaseUrlChange,
                            enabled = oauthConfig == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            error = if (coreValidationRequest > 0 && parseProviderAddress(baseUrl) == null) {
                                stringResource(R.string.ui106_provider_address_invalid)
                            } else {
                                null
                            },
                            placeholder = when (type) {
                                ProviderType.OPENAI -> ProviderConfig.DEFAULT_OPENAI_BASE_URL
                                ProviderType.ANTHROPIC -> ProviderConfig.DEFAULT_ANTHROPIC_BASE_URL
                                ProviderType.GEMINI -> ProviderConfig.DEFAULT_GEMINI_BASE_URL
                                ProviderType.OPENAI_RESPONSES -> ProviderConfig.DEFAULT_OPENAI_RESPONSES_BASE_URL
                            },
                        )
                        if (oauthConfig == null && !(type == ProviderType.GEMINI && useVertexAi && useServiceAccount)) {
                            ProviderSwitchRow(
                                label = stringResource(R.string.provider_edit_keyless),
                                checked = allowMissingApiKey,
                                onCheckedChange = onAllowMissingApiKeyChange,
                                stateEnabledText = stateEnabledText,
                                stateDisabledText = stateDisabledText,
                            )
                        }
                        if (showApiKey && !allowMissingApiKey && !(type == ProviderType.GEMINI && useVertexAi && useServiceAccount)) {
                            ApiKeyPoolField(
                                apiKey = apiKey,
                                onApiKeyChange = onApiKeyChange,
                                apiKeyVisible = apiKeyVisible,
                                onApiKeyVisibleChange = onApiKeyVisibleChange,
                            )
                        }

                        if (oauthConfig != null) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.oauth_login),
                                    onClick = onOAuthLogin,
                                    enabled = !isOAuthLoading,
                                    loading = isOAuthLoading,
                                    leadingIcon = MuseIcons.lock,
                                    variant = IosCapsuleButtonVariant.Secondary,
                                    size = MuseButtonSize.Compact,
                                    fillWidth = false,
                                    labelMaxLines = 3,
                                )
                                if (hasStoredOAuthToken) {
                                    MuseCapsuleButton(
                                        text = stringResource(R.string.oauth_revoke),
                                        onClick = onRevokeOAuth,
                                        enabled = !isOAuthLoading,
                                        destructive = true,
                                        size = MuseButtonSize.Compact,
                                        fillWidth = false,
                                        labelMaxLines = 3,
                                    )
                                }
                            }
                            if (isOAuthLoading) {
                                Text(
                                    text = stringResource(R.string.oauth_polling),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }
                        authorizationSummary?.let { summary ->
                            AuthorizationSummaryLines(summary)
                        }
                    }
                }
            }
        }

        if (!setupFirst) {
            item(key = "test_connection_action") {
                CardGroup { content { setupContent() } }
            }
        }

        item(key = "provider_status_card") {
            CardGroup {
                content(key = "enabled_row") {
                    ProviderSwitchRow(
                        label = stringResource(R.string.settings_provider_enable_this),
                        checked = enabled,
                        onCheckedChange = onEnabledChange,
                        stateEnabledText = stateEnabledText,
                        stateDisabledText = stateDisabledText,
                        modifier = Modifier.padding(MusePaddings.cardInner),
                    )
                }
                if (canActivate) {
                    item(
                        key = "activate_row",
                        onClick = onActivate,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = MuseListItemSizes.compactMinHeight)
                                .padding(MusePaddings.cardInner),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.settings141_scope_choose_default),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }

        if (hasVertex) {
            item(key = "provider_vertex_card") {
                CardGroup {
                    content(key = "vertex_fields") {
                        Column(
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                        ) {
                            ProviderSwitchRow(
                                label = stringResource(R.string.settings_provider_enable_vertex),
                                checked = useVertexAi,
                                onCheckedChange = onUseVertexAiChange,
                                stateEnabledText = stateEnabledText,
                                stateDisabledText = stateDisabledText,
                            )
                            if (useVertexAi) {
                                SettingField(
                                    label = stringResource(R.string.settings_provider_location),
                                    value = vertexLocation,
                                    onValueChange = onVertexLocationChange,
                                    placeholder = "us-central1",
                                )
                                SettingField(
                                    label = stringResource(R.string.settings_provider_project_id),
                                    value = vertexProjectId,
                                    onValueChange = onVertexProjectIdChange,
                                )
                                ProviderSwitchRow(
                                    label = stringResource(R.string.settings_provider_use_service_account),
                                    checked = useServiceAccount,
                                    onCheckedChange = onUseServiceAccountChange,
                                    stateEnabledText = stateEnabledText,
                                    stateDisabledText = stateDisabledText,
                                )
                                if (useServiceAccount) {
                                    MuseCapsuleButton(
                                        text = stringResource(R.string.settings_provider_import_from_json),
                                        onClick = onImportServiceAccountJson,
                                        leadingIcon = MuseIcons.upload,
                                        variant = IosCapsuleButtonVariant.Secondary,
                                        size = MuseButtonSize.Compact,
                                        fillWidth = false,
                                    )
                                    SettingField(
                                        label = stringResource(R.string.settings_provider_service_account_email),
                                        value = serviceAccountEmail,
                                        onValueChange = onServiceAccountEmailChange,
                                    )
                                    MuseTextField(
                                        value = privateKey,
                                        onValueChange = onPrivateKeyChange,
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text(stringResource(R.string.settings_provider_private_key)) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        minLines = 3,
                                        maxLines = 8,
                                        visualTransformation = if (privateKeyVisible) {
                                            VisualTransformation.None
                                        } else {
                                            PasswordVisualTransformation()
                                        },
                                        trailingIcon = {
                                            MuseTactileButton(
                                                icon = if (privateKeyVisible) MuseIcons.eyeOff else MuseIcons.eye,
                                                onClick = { onPrivateKeyVisibleChange(!privateKeyVisible) },
                                                contentDescription = stringResource(
                                                    if (privateKeyVisible) {
                                                        R.string.settings_common_hide
                                                    } else {
                                                        R.string.settings_common_show
                                                    },
                                                ),
                                                compact = true,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "provider_advanced_card") {
            CardGroup {
                val expandLabel = stringResource(
                    if (showAdvanced) R.string.settings_common_collapse else R.string.common_expand,
                )
                item(
                    key = "advanced_toggle",
                    modifier = Modifier.semantics { stateDescription = expandLabel },
                    onClick = {
                        if (showAdvanced) {
                            keyboard?.hide()
                            focus.clearFocus()
                        }
                        onShowAdvancedChange(!showAdvanced)
                    },
                    leadingContent = {
                        Icon(MuseIcons.sliders, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                    },
                    trailingContent = {
                        Icon(
                            imageVector = if (showAdvanced) MuseIcons.chevronUp else MuseIcons.chevronDown,
                            contentDescription = null,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    },
                    headlineContent = { Ui106ProviderSectionTitle(stringResource(R.string.settings_common_advanced)) },
                )
                if (showAdvanced) {
                    if (requestPolicy != null) providerRequestPolicyItems(requestPolicy, onRequestPolicyChange)
                    content(key = "advanced_fields") {
                        Column(
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                        ) {
                            SettingField(
                                label = stringResource(R.string.settings_provider_rate_limit_rpm),
                                value = requestLimitPerMinuteText,
                                modifier = errorTarget(AdvancedField.RATE),
                                onValueChange = onRequestLimitPerMinuteTextChange,
                                placeholder = stringResource(R.string.settings_provider_rate_limit_rpm_hint),
                                error = if (advancedErrors != null && advancedErrors.requestsPerMinute == null) {
                                    stringResource(R.string.provider_invalid_number)
                                } else {
                                    null
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                            SettingField(
                                label = stringResource(R.string.settings_provider_max_concurrent),
                                value = maxConcurrentRequestsText,
                                modifier = errorTarget(AdvancedField.CONCURRENCY),
                                onValueChange = onMaxConcurrentRequestsTextChange,
                                placeholder = stringResource(R.string.settings_provider_max_concurrent_hint),
                                error = if (advancedErrors != null && advancedErrors.concurrentRequests == null) {
                                    stringResource(R.string.provider_invalid_number)
                                } else {
                                    null
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                            MuseDivider(
                                startIndent = Dp.Hairline,
                                thickness = MuseBorderWidth.hairline,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            Ui106ProviderSectionTitle(stringResource(R.string.ui106_provider_balance_section))
                            SettingField(
                                label = stringResource(R.string.settings_provider_balance_api_path),
                                value = balanceApiPath,
                                onValueChange = onBalanceApiPathChange,
                                placeholder = "/dashboard/billing/usage",
                            )
                            SettingField(
                                label = stringResource(R.string.settings_provider_balance_result_path),
                                value = balanceResultPath,
                                onValueChange = onBalanceResultPathChange,
                                placeholder = "\$.data.total_usage",
                            )
                            val balanceEnabled = !isQueryingBalance && balanceApiPath.isNotBlank() && balanceResultPath.isNotBlank() && baseUrl.isNotBlank()
                            MuseCapsuleButton(
                                text = stringResource(R.string.settings_provider_query_balance),
                                onClick = onQueryBalance,
                                enabled = balanceEnabled,
                                loading = isQueryingBalance,
                                leadingIcon = MuseIcons.wallet,
                                variant = IosCapsuleButtonVariant.Secondary,
                                size = MuseButtonSize.Compact,
                                fillWidth = false,
                            )
                            balanceResult?.let { result ->
                                val isError = result == balanceFailed || result.startsWith(queryFailedPrefix) ||
                                    result.startsWith(configureFirstPrefix) ||
                                    result.startsWith(pathNotFoundPrefix) ||
                                    result.startsWith(unableToResolvePrefix) ||
                                    result.startsWith(queryTimeoutPrefix)
                                Text(
                                    text = result,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isError) {
                                        MaterialTheme.statusColors.error
                                    } else {
                                        MaterialTheme.statusColors.success
                                    },
                                )
                            }

                            when (type) {
                                ProviderType.OPENAI, ProviderType.OPENAI_RESPONSES -> {
                                    MuseDivider(
                                        startIndent = Dp.Hairline,
                                        thickness = MuseBorderWidth.hairline,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider),
                                    )
                                    if (isCustomSpecific) {
                                        Text(
                                            text = stringResource(R.string.settings_provider_custom_specific),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        SettingField(
                                            label = stringResource(R.string.settings_provider_chat_completions_path),
                                            value = customChatCompletionsPath,
                                            onValueChange = onCustomChatCompletionsPathChange,
                                            placeholder = "/chat/completions",
                                        )
                                        Ui106ProviderSecretField(
                                            value = customHeadersText,
                                            modifier = errorTarget(AdvancedField.HEADERS),
                                            onValueChange = onCustomHeadersTextChange,
                                            label = stringResource(R.string.settings_provider_custom_headers),
                                            error = advancedErrors?.invalidHeaderLine?.let {
                                                stringResource(R.string.provider_invalid_header_line, it)
                                            },
                                        )
                                        Ui106ProviderSecretField(
                                            value = customBodyText,
                                            modifier = errorTarget(AdvancedField.BODY),
                                            onValueChange = onCustomBodyTextChange,
                                            label = stringResource(R.string.settings_provider_custom_body),
                                            error = if (advancedErrors?.invalidBody == true) {
                                                stringResource(R.string.provider_invalid_body)
                                            } else {
                                                null
                                            },
                                        )
                                    } else {
                                        Text(
                                            text = stringResource(R.string.settings_provider_openai_specific),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        SettingField(
                                            label = stringResource(R.string.settings_provider_chat_completions_path),
                                            value = openAIChatCompletionsPath,
                                            onValueChange = onOpenAIChatCompletionsPathChange,
                                            placeholder = "/chat/completions",
                                        )
                                        ProviderSwitchRow(
                                            enabled = oauthConfig == null,
                                            label = stringResource(R.string.settings_provider_use_responses_api),
                                            checked = openAIUseResponseApi,
                                            onCheckedChange = onOpenAIUseResponseApiChange,
                                            stateEnabledText = stateEnabledText,
                                            stateDisabledText = stateDisabledText,
                                        )
                                        ProviderSwitchRow(
                                            label = stringResource(R.string.settings_provider_include_history_reasoning),
                                            checked = openAIIncludeHistoryReasoning,
                                            onCheckedChange = onOpenAIIncludeHistoryReasoningChange,
                                            stateEnabledText = stateEnabledText,
                                            stateDisabledText = stateDisabledText,
                                        )
                                        SettingField(
                                            label = stringResource(R.string.settings_provider_embeddings_path),
                                            value = openAIEmbeddingsPath,
                                            onValueChange = onOpenAIEmbeddingsPathChange,
                                            placeholder = "/embeddings",
                                        )
                                        SettingField(
                                            label = stringResource(R.string.settings_provider_images_path),
                                            value = openAIImagesPath,
                                            onValueChange = onOpenAIImagesPathChange,
                                            placeholder = "/images/generations",
                                        )
                                        SettingField(
                                            label = stringResource(R.string.settings_provider_strip_model_prefix),
                                            value = openAIStripModelPrefix,
                                            onValueChange = onOpenAIStripModelPrefixChange,
                                            placeholder = stringResource(R.string.settings_provider_strip_model_prefix_placeholder),
                                        )
                                        Ui106ProviderSecretField(
                                            value = openAICustomHeadersText,
                                            modifier = errorTarget(AdvancedField.HEADERS),
                                            onValueChange = onOpenAICustomHeadersTextChange,
                                            label = stringResource(R.string.settings_provider_custom_headers),
                                            error = advancedErrors?.invalidHeaderLine?.let {
                                                stringResource(R.string.provider_invalid_header_line, it)
                                            },
                                        )
                                        Ui106ProviderSecretField(
                                            value = openAICustomBodyText,
                                            modifier = errorTarget(AdvancedField.BODY),
                                            onValueChange = onOpenAICustomBodyTextChange,
                                            label = stringResource(R.string.settings_provider_custom_body),
                                            error = if (advancedErrors?.invalidBody == true) {
                                                stringResource(R.string.provider_invalid_body)
                                            } else {
                                                null
                                            },
                                        )
                                    }
                                }
                                ProviderType.ANTHROPIC -> {
                                    MuseDivider(
                                        startIndent = Dp.Hairline,
                                        thickness = MuseBorderWidth.hairline,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider),
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_provider_anthropic_specific),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    ProviderSwitchRow(
                                        label = stringResource(R.string.settings_provider_enable_prompt_caching),
                                        checked = anthropicPromptCaching,
                                        onCheckedChange = onAnthropicPromptCachingChange,
                                        stateEnabledText = stateEnabledText,
                                        stateDisabledText = stateDisabledText,
                                    )
                                    SettingField(
                                        label = stringResource(R.string.settings_provider_prompt_cache_ttl),
                                        value = anthropicPromptCacheTtl,
                                        modifier = errorTarget(AdvancedField.TTL),
                                        onValueChange = onAnthropicPromptCacheTtlChange,
                                        error = if (providerCacheTtl(anthropicPromptCacheTtl) == null) {
                                            stringResource(R.string.provider_cache_duration_invalid)
                                        } else {
                                            null
                                        },
                                        placeholder = "5m",
                                    )
                                    SettingField(
                                        label = stringResource(R.string.settings_provider_messages_path),
                                        value = anthropicMessagesPath,
                                        onValueChange = onAnthropicMessagesPathChange,
                                        placeholder = "/messages",
                                    )
                                    SettingField(
                                        label = stringResource(R.string.settings_provider_models_path),
                                        value = anthropicModelsPath,
                                        onValueChange = onAnthropicModelsPathChange,
                                        placeholder = "/models",
                                    )
                                }
                                ProviderType.GEMINI -> Unit
                            }
                        }
                    }
                }
            }
        }

        // 卡片 5：破坏性操作独立沉底，避免误触
        if (canDelete) {
            item(key = "provider_delete_card") {
                CardGroup {
                    item(
                        key = "delete_row",
                        onClick = onDeleteRequest,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_provider_delete_title),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.cardInner),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    stateEnabledText: String,
    stateDisabledText: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { stateDescription = if (checked) stateEnabledText else stateDisabledText },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        MuseSwitch(
            checked = checked,
            onCheckedChange = null,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/**
 * API Key 输入组件（兼容单 Key 精简展示与多 Key 轮换池）。
 *
 * 单 Key 场景下保持单行密码输入框；当检测到逗号/换行分隔的多个 Key 时，
 * 自动展开为多行并展示逐条移除入口与数量提示，保持与 KeyRoulette 格式兼容。
 */
@Composable
internal fun ApiKeyPoolField(
    apiKey: String,
    onApiKeyChange: (String) -> Unit,
    apiKeyVisible: Boolean,
    onApiKeyVisibleChange: (Boolean) -> Unit,
    activeKey: String? = null,
) {
    val keys = remember(apiKey) { parseApiKeys(apiKey) }
    val isMultiKey = keys.size > 1 || apiKey.contains('\n') || apiKey.contains(',')

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        MuseTextField(
            value = apiKey,
            onValueChange = onApiKeyChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.settings_screen_entry_api_key)) },
            placeholder = {
                Text(
                    text = stringResource(R.string.settings_provider_api_key_pool_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            singleLine = !isMultiKey,
            minLines = if (isMultiKey) 2 else 1,
            maxLines = if (isMultiKey) 5 else 1,
            visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                MuseTactileButton(
                    icon = if (apiKeyVisible) MuseIcons.eyeOff else MuseIcons.eye,
                    onClick = { onApiKeyVisibleChange(!apiKeyVisible) },
                    contentDescription = stringResource(
                        if (apiKeyVisible) R.string.settings_common_hide else R.string.settings_common_show,
                    ),
                    compact = true,
                )
            },
        )

        if (isMultiKey) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val indicator = activeKey
                    ?.takeIf { it.isNotBlank() }
                    ?.let { stringResource(R.string.settings_provider_active_key, if (apiKeyVisible) it else maskApiKey(it)) }
                    ?: stringResource(R.string.settings_provider_keys_count, keys.size)
                Text(
                    text = indicator,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (keys.isNotEmpty()) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings_provider_clear_keys),
                        onClick = { onApiKeyChange("") },
                        variant = IosCapsuleButtonVariant.Text,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                    )
                }
            }

            keys.forEachIndexed { index, key ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = if (apiKeyVisible) key else stringResource(R.string.ui106_provider_key_number, index + 1),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    MuseTactileButton(
                        icon = MuseIcons.x,
                        onClick = {
                            val remaining = keys.filterIndexed { i, _ -> i != index }
                            onApiKeyChange(remaining.joinToString(","))
                        },
                        contentDescription = stringResource(R.string.ui106_provider_remove_key_number, index + 1),
                        tint = MaterialTheme.colorScheme.error,
                        compact = true,
                    )
                }
            }
        }
    }
}

internal fun parseApiKeys(keysString: String): List<String> {
    return keysString.split(",", "\n", "\r\n")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

private fun maskApiKey(key: String): String {
    return if (key.length <= 6) {
        "*".repeat(key.length)
    } else {
        key.take(3) + "***" + key.takeLast(3)
    }
}

@Composable
private fun AuthorizationSummaryLines(summary: io.zer0.muse.data.provider.ProviderAuthorizationSummary) {
    val sourceLabel = when (summary.source) {
        io.zer0.muse.data.provider.ProviderAuthSource.OAUTH -> stringResource(R.string.audit11_auth_source_oauth)
        io.zer0.muse.data.provider.ProviderAuthSource.API_KEY -> stringResource(R.string.audit11_auth_source_api_key)
        io.zer0.muse.data.provider.ProviderAuthSource.KEYLESS -> stringResource(R.string.audit11_auth_source_keyless)
        io.zer0.muse.data.provider.ProviderAuthSource.NONE -> stringResource(R.string.audit11_auth_source_none)
    }
    val expiryLabel = when (summary.validity) {
        io.zer0.muse.data.provider.ProviderCredentialValidity.EXPIRED -> stringResource(R.string.audit11_auth_expiry_expired)
        io.zer0.muse.data.provider.ProviderCredentialValidity.UNKNOWN -> stringResource(R.string.audit11_auth_expiry_unknown)
        io.zer0.muse.data.provider.ProviderCredentialValidity.MISSING -> stringResource(R.string.audit11_auth_source_none)
        io.zer0.muse.data.provider.ProviderCredentialValidity.VALID -> summary.expiresAtMillis?.let { at ->
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
                .format(java.util.Date(at))
        } ?: stringResource(R.string.audit11_auth_expiry_unknown)
    }
    val scopeLabel = summary.scope.ifBlank { stringResource(R.string.audit11_auth_scope_default) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        Text(
            stringResource(R.string.audit11_auth_device, summary.deviceLabel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.audit11_auth_source, sourceLabel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.audit11_auth_expiry, expiryLabel),
            style = MaterialTheme.typography.bodySmall,
            color = if (summary.validity == io.zer0.muse.data.provider.ProviderCredentialValidity.EXPIRED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Text(
            stringResource(R.string.audit11_auth_scope, scopeLabel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.audit11_auth_effective_scope),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private enum class AdvancedField { RATE, CONCURRENCY, HEADERS, BODY, TTL }
