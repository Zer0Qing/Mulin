@file:Suppress("FunctionNaming", "LongMethod", "LongParameterList", "CyclomaticComplexMethod", "TooManyFunctions", "ReturnCount", "TooGenericExceptionCaught", "SwallowedException", "MaxLineLength", "ComplexCondition", "UseCheckOrError")

package io.zer0.muse.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.credentialDestinationEquals
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.ai.core.isToolPkgProvider
import io.zer0.ai.core.oauthTargetFingerprint
import io.zer0.ai.core.parseProviderAddress
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.auth.OAuthManager
import io.zer0.muse.auth.TokenBundle
import io.zer0.muse.auth.authorizeProvider
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.provider.ProviderConnectionProbe
import io.zer0.muse.data.provider.OAuthAttemptDecision
import io.zer0.muse.data.provider.decideOAuthAttempt
import io.zer0.muse.data.provider.summarizeProviderAuthorization
import io.zer0.muse.data.provider.ProviderModelFetcher
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.provider.recordModelReplyProbe
import io.zer0.muse.data.provider.recordModelStreamingProbe
import io.zer0.muse.data.provider.ProviderProbeResult
import io.zer0.muse.data.provider.ProviderStreamProbeResult
import io.zer0.muse.data.provider.canCheckModelStream
import io.zer0.muse.data.provider.canCheckTextReply
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier
import io.zer0.muse.ui.theme.deviceCode
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** ProviderType 枚举的 Saver(rememberSaveable 不能直接保存枚举,用 name 序列化/反序列化)。 */
private val ProviderTypeSaver = Saver<ProviderType, String>(
    save = { it.name },
    restore = { runCatching { ProviderType.valueOf(it) }.getOrDefault(ProviderType.DEFAULT) },
)

@Composable
internal fun ProviderEditPage(
    config: ProviderConfig,
    isNew: Boolean,
    onDismiss: () -> Unit,
    settings: SettingsRepository,
    isFromPreset: Boolean = false,
    onDelete: (() -> Unit)? = null,
    isActive: Boolean = false,
    beginDefaultSelection: Boolean = false,
    returnAfterDefaultChoice: Boolean = false,
    onCompleted: () -> Unit = onDismiss,
) {
    val retained: ProviderEditorDraftState = viewModel(key = "provider-editor-draft")
    val draft = remember(retained, config.id, isNew) { retained.forConfig(config, isNew) }
    var displayName by rememberSaveable { mutableStateOf(config.displayName) }
    var type by rememberSaveable(stateSaver = ProviderTypeSaver) { mutableStateOf(config.type) }
    var baseUrl by draft::baseUrl
    var allowMissingApiKey by rememberSaveable { mutableStateOf(config.allowMissingApiKey) }
    var oauthBinding by draft::oauthBinding
    var stagedOAuthId by draft::stagedOAuthId
    val setup = draft.setup
    var visiblePicker by rememberSaveable { mutableStateOf(setup.picker) }
    LaunchedEffect(setup.picker, visiblePicker) {
        if (visiblePicker == null) visiblePicker = setup.picker
    }
    var isSaving by setup::saving
    val configListState = rememberLazyListState()
    val modelsListState = rememberLazyListState()
    var modelQuery by rememberSaveable { mutableStateOf("") }
    var offerOnEntry by rememberSaveable { mutableStateOf(beginDefaultSelection) }
    var hiddenModelIds by draft::hiddenModelIds
    // 凭据编辑期的值只活在本次编辑:进 saved state 会被部分 ROM 落盘,而这里的值
    // 本来就来自已加密存储,回填一次即可,不需要跨进程恢复。
    var apiKey by draft::apiKey
    var apiKeyVisible by remember(config.id) { mutableStateOf(false) }
    // modelsState 为 Model 列表,需自定义 Saver,且旋转后可从 config 重建,保持 remember
    val modelsState = draft.models
    var enabled by rememberSaveable { mutableStateOf(config.enabled) }
    var balanceApiPath by rememberSaveable { mutableStateOf(config.balanceApiPath) }
    var balanceResultPath by rememberSaveable { mutableStateOf(config.balanceResultPath) }
    var isQueryingBalance by remember { mutableStateOf(false) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    // P1-3: 限流参数(RPM + 最大并发)。用 String 状态绑定文本框,保存时解析为 Int(空/非法 → 0=不限)
    var requestLimitPerMinuteText by rememberSaveable { mutableStateOf(config.requestLimitPerMinute.takeIf { it > 0 }?.toString() ?: "") }
    var maxConcurrentRequestsText by rememberSaveable { mutableStateOf(config.maxConcurrentRequests.takeIf { it > 0 }?.toString() ?: "") }

    // Vertex AI 配置(仅 GEMINI 类型显示)
    val geminiSpecific = (config.resolvedSpecific() as? io.zer0.ai.core.ProviderSpecificConfig.Gemini)
        ?: io.zer0.ai.core.ProviderSpecificConfig.Gemini()
    var useVertexAi by rememberSaveable { mutableStateOf(geminiSpecific.useVertexAI) }
    var useServiceAccount by rememberSaveable { mutableStateOf(geminiSpecific.useServiceAccount) }
    var serviceAccountEmail by draft::serviceAccountEmail
    // 服务账号私钥同理:只在本次编辑期内存在。
    var privateKey by draft::privateKey
    var privateKeyVisible by remember(config.id) { mutableStateOf(false) }
    var vertexLocation by rememberSaveable { mutableStateOf(geminiSpecific.location) }
    var vertexProjectId by rememberSaveable { mutableStateOf(geminiSpecific.projectId) }

    // OpenAI / Anthropic / Custom specific 字段
    val resolvedSpecific = config.resolvedSpecific()
    var openAIChatCompletionsPath by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.OpenAI)?.chatCompletionsPath
                ?: ProviderSpecificConfig.OpenAI().chatCompletionsPath,
        )
    }
    var openAIUseResponseApi by rememberSaveable {
        mutableStateOf(
            config.type == ProviderType.OPENAI_RESPONSES ||
                (resolvedSpecific as? ProviderSpecificConfig.OpenAI)?.useResponseApi == true,
        )
    }
    var openAIIncludeHistoryReasoning by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.OpenAI)?.includeHistoryReasoning
                ?: ProviderSpecificConfig.OpenAI().includeHistoryReasoning,
        )
    }
    var openAIEmbeddingsPath by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.OpenAI)?.embeddingsPath
                ?: ProviderSpecificConfig.OpenAI().embeddingsPath,
        )
    }
    var openAIImagesPath by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.OpenAI)?.imagesPath
                ?: ProviderSpecificConfig.OpenAI().imagesPath,
        )
    }
    var openAIStripModelPrefix by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.OpenAI)?.stripModelPrefix
                ?: ProviderSpecificConfig.OpenAI().stripModelPrefix,
        )
    }
    // v2.6.2: OpenAI 型供应商也可自定义请求头（部分中转站要求 x-opencode-session 等）。
    // 旧实现仅 Custom 型可填，OpenCode Go 等预设（OpenAI 型）因此无法加头。
    var openAICustomHeadersText by draft::openAIHeaders
    var openAICustomBodyText by draft::openAIBody
    var anthropicPromptCaching by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.Anthropic)?.promptCaching
                ?: ProviderSpecificConfig.Anthropic().promptCaching,
        )
    }
    var anthropicPromptCacheTtl by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.Anthropic)?.promptCacheTtl
                ?: ProviderSpecificConfig.Anthropic().promptCacheTtl,
        )
    }
    var anthropicMessagesPath by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.Anthropic)?.messagesPath
                ?: ProviderSpecificConfig.Anthropic().messagesPath,
        )
    }
    var anthropicModelsPath by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.Anthropic)?.modelsPath
                ?: ProviderSpecificConfig.Anthropic().modelsPath,
        )
    }
    var customChatCompletionsPath by rememberSaveable {
        mutableStateOf(
            (resolvedSpecific as? ProviderSpecificConfig.Custom)?.chatCompletionsPath
                ?: ProviderSpecificConfig.Custom().chatCompletionsPath,
        )
    }
    var customHeadersText by draft::customHeaders
    var customBodyText by draft::customBody

    // 拉取上游模型状态(fetchedModels 为 List<Model>,需自定义 Saver,保持 remember)
    var isFetchingModels by remember { mutableStateOf(false) }
    var fetchError by draft::error
    var fetchedModels by remember { mutableStateOf<List<Model>>(emptyList()) }
    var showModelsPicker by remember { mutableStateOf(false) }
    var discoveredAddress by remember { mutableStateOf<String?>(null) }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val pager = rememberPagerState(initialPage = selectedTab) { 2 }
    val reducedMotion = MuseMotion.isReducedMotion()
    val tabMotion = MuseMotion.spring<Float>(MuseSpringTier.STEADY)
    LaunchedEffect(selectedTab, reducedMotion) {
        if (reducedMotion) {
            pager.scrollToPage(selectedTab)
        } else {
            pager.animateScrollToPage(selectedTab, animationSpec = tabMotion)
        }
    }

    // 添加新模型对话框
    var showAddModelDialog by rememberSaveable { mutableStateOf(false) }

    // 删除确认
    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }

    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val ioScope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        apiKeyVisible = false
        privateKeyVisible = false
    }
    LaunchedEffect(selectedTab) {
        if (selectedTab != 0) {
            apiKeyVisible = false
            privateKeyVisible = false
        }
    }
    LaunchedEffect(setup.exit, visiblePicker) {
        if (setup.exit && visiblePicker == null) {
            setup.exit = false
            retained.clear()
            onCompleted()
        }
    }
    val serviceAccountJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ioScope.launch {
            resultOf {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        // v1.114: 限制读取 10MB,防止超大文件 OOM
                        val MAX_READ_BYTES = 10L * 1024 * 1024
                        val sb = StringBuilder()
                        val buffer = CharArray(8192)
                        var total = 0L
                        BufferedReader(InputStreamReader(stream)).use { reader ->
                            while (true) {
                                val read = reader.read(buffer)
                                if (read <= 0) break
                                total += read
                                if (total > MAX_READ_BYTES) {
                                    error(context.getString(R.string.settings_provider_file_too_large, (MAX_READ_BYTES / 1024 / 1024).toInt()))
                                }
                                sb.append(buffer, 0, read)
                            }
                        }
                        val text = sb.toString()
                        parseServiceAccountJson(text)
                    }
                }
            }.onSuccess { parsed ->
                if (parsed == null) {
                    fetchError = context.getString(R.string.settings_provider_json_parse_failed)
                    return@onSuccess
                }
                fetchError = null
                serviceAccountEmail = parsed.first
                privateKey = parsed.second
                vertexProjectId = parsed.third
                MuseToast.show(context.getString(R.string.settings_provider_imported_from_json))
            }.onError { msg, t ->
                fetchError = context.getString(R.string.settings_provider_import_failed, msg)
            }
        }
    }

    val currentIsOpenAi = type == ProviderType.OPENAI || type == ProviderType.OPENAI_RESPONSES
    val currentIsCustom = resolvedSpecific is ProviderSpecificConfig.Custom
    val headersText = if (currentIsCustom) customHeadersText else openAICustomHeadersText
    val bodyText = if (currentIsCustom) customBodyText else openAICustomBodyText
    val advanced = remember(currentIsOpenAi, headersText, bodyText, requestLimitPerMinuteText, maxConcurrentRequestsText) {
        parseProviderAdvancedFields(
            headers = if (currentIsOpenAi) headersText else "",
            body = if (currentIsOpenAi) bodyText else "",
            requestsPerMinute = requestLimitPerMinuteText,
            concurrentRequests = maxConcurrentRequestsText,
        )
    }
    var showAdvancedErrors by rememberSaveable { mutableStateOf(false) }
    var coreValidationRequest by rememberSaveable { mutableIntStateOf(0) }
    var advancedValidationRequest by rememberSaveable { mutableIntStateOf(0) }

    val validTtl = type != ProviderType.ANTHROPIC || providerCacheTtl(anthropicPromptCacheTtl) != null
    fun checkAdvancedFields(): Boolean {
        if (!validTtl) {
            selectedTab = 0
            showAdvanced = true
            keyboard?.hide()
            focus.clearFocus()
            advancedValidationRequest++
            fetchError = localizedResources.getString(R.string.provider_cache_duration_invalid)
            return false
        }
        if (advanced.isValid) return true
        fetchError = null
        selectedTab = 0
        showAdvanced = true
        showAdvancedErrors = true
        keyboard?.hide()
        focus.clearFocus()
        advancedValidationRequest++
        return false
    }

    /** 检查和保存使用同一份表单配置，保留表单未公开的协议字段。 */
    fun buildCurrentConfig(): ProviderConfig {
        val parsedModels = modelsState.toList()
        val originalSpecific = config.resolvedSpecific()
        val newSpecific = when (type) {
            ProviderType.GEMINI -> (originalSpecific as? ProviderSpecificConfig.Gemini ?: ProviderSpecificConfig.Gemini()).copy(
                useVertexAI = useVertexAi,
                useServiceAccount = useServiceAccount,
                serviceAccountEmail = serviceAccountEmail.trim(),
                privateKey = privateKey.trim(),
                location = vertexLocation.trim().ifBlank { "us-central1" },
                projectId = vertexProjectId.trim(),
            )
            ProviderType.OPENAI, ProviderType.OPENAI_RESPONSES -> if (originalSpecific is ProviderSpecificConfig.Custom) {
                originalSpecific.copy(
                    chatCompletionsPath = customChatCompletionsPath.trim(),
                    customHeaders = advanced.headers,
                    customBody = advanced.body,
                )
            } else {
                (originalSpecific as? ProviderSpecificConfig.OpenAI ?: ProviderSpecificConfig.OpenAI()).copy(
                    chatCompletionsPath = openAIChatCompletionsPath.trim(),
                    useResponseApi = openAIUseResponseApi,
                    includeHistoryReasoning = openAIIncludeHistoryReasoning,
                    embeddingsPath = openAIEmbeddingsPath.trim(),
                    imagesPath = openAIImagesPath.trim(),
                    stripModelPrefix = openAIStripModelPrefix.trim(),
                    // v2.6.2: OpenAI 型供应商也支持自定义请求头/请求体（中转站强制头场景）。
                    customHeaders = advanced.headers,
                    customBody = advanced.body,
                )
            }
            ProviderType.ANTHROPIC -> (originalSpecific as? ProviderSpecificConfig.Anthropic ?: ProviderSpecificConfig.Anthropic()).copy(
                promptCaching = anthropicPromptCaching,
                promptCacheTtl = providerCacheTtl(anthropicPromptCacheTtl) ?: "5m",
                messagesPath = anthropicMessagesPath.trim(),
                modelsPath = anthropicModelsPath.trim(),
            )
        }
        val savedCategory = if (isNew && !isFromPreset) {
            io.zer0.ai.core.ProviderCategory.CUSTOM
        } else {
            config.category
        }
        return config.copy(
            // 不再把空名字静默兜成类型名（会存出一张叫 OPENAI 的卡片，用户不知道它是哪次操作）。
            // 名字为空的情况已在保存入口拦住，这里只做 trim。
            displayName = displayName.trim(),
            type = type,
            baseUrl = baseUrl.trim(),
            apiKey = if (allowMissingApiKey) "" else apiKey.trim(),
            allowMissingApiKey = allowMissingApiKey,
            oauthBinding = oauthBinding,
            hiddenModelIds = hiddenModelIds,
            allowImplicitChatSelection = !isNew && config.allowImplicitChatSelection,
            models = parsedModels,
            specific = newSpecific.takeUnless { config.specific == null && it == originalSpecific },
            enabled = enabled,
            balanceApiPath = balanceApiPath.trim(),
            balanceResultPath = balanceResultPath.trim(),
            category = savedCategory,
            // P1-3: 限流参数(0 表示不限,RateLimitDecorator 在 ProviderRegistry.create 时按需叠加)
            requestLimitPerMinute = advanced.requestsPerMinute ?: config.requestLimitPerMinute,
            maxConcurrentRequests = advanced.concurrentRequests ?: config.maxConcurrentRequests,
            requestPolicy = draft.requestPolicy,
        )
    }

    val listingConfig = buildCurrentConfig()
    var listError by remember(listingConfig) { mutableStateOf<String?>(null) }
    var balanceResult by remember(listingConfig) { mutableStateOf<String?>(null) }
    SideEffect { setup.sync(listingConfig.takeIf { advanced.isValid && validTtl }) }
    LaunchedEffect(offerOnEntry) {
        if (offerOnEntry) {
            setup.picker = ProviderSetupPicker.DEFAULT
            offerOnEntry = false
        }
    }
    val savedConfig = setup.saved
    val justAdded = isNew && savedConfig == null
    val dirtyForTest = isNew && savedConfig != listingConfig
    val defaultCandidates = listingConfig.chatCandidates()
    val fetchScope = key(listingConfig, advanced.isValid, validTtl) { rememberCoroutineScope() }
    val fetchModels: (Boolean) -> Unit = { forceFresh ->
        if (!isFetchingModels && checkAdvancedFields() && buildCurrentConfig() == listingConfig) {
            isFetchingModels = true
            fetchError = null
            listError = null
            fetchedModels = emptyList()
            discoveredAddress = null
            fetchScope.launch {
                try {
                    when (val result = ProviderModelFetcher.fetch(listingConfig, forceFresh)) {
                        is ProviderModelFetcher.Outcome.Success -> {
                            if (buildCurrentConfig() == listingConfig) {
                                fetchedModels = result.models
                                discoveredAddress = result.usedConfig.baseUrl
                                showModelsPicker = true
                            }
                        }
                        is ProviderModelFetcher.Outcome.Failure -> if (buildCurrentConfig() == listingConfig) {
                            listError = context.getString(result.reason.messageRes())
                        }
                    }
                } finally {
                    isFetchingModels = false
                }
            }
        }
    }

    val retryList: (() -> Unit)? = if (fetchError == null && listError != null) {
        { fetchModels(true) }
    } else {
        null
    }
    val probe = remember { ProviderConnectionProbe() }
    val probeConfig = listingConfig
    var streamProbeJob by remember(probeConfig) { mutableStateOf<Job?>(null) }
    var streamProbeModelId by remember(probeConfig) { mutableStateOf<String?>(null) }
    var streamProbeResults by remember(probeConfig) {
        mutableStateOf<Map<String, ProviderStreamProbeResult>>(emptyMap())
    }

    fun checkModelStream(model: Model) {
        if (streamProbeModelId == model.id) {
            streamProbeJob?.cancel()
            return
        }
        if (streamProbeModelId != null || dirtyForTest || setup.action != null ||
            isSaving || !checkAdvancedFields() || buildCurrentConfig() != probeConfig ||
            !probeConfig.canCheckModelStream(model) || !probeConfig.hasProviderCredentials(model.id) ||
            parseProviderAddress(probeConfig.resolvedBaseUrl()) == null
        ) {
            return
        }
        if (model.id in setup.testingModels) return
        setup.sync(probeConfig)
        val revision = setup.revision
        val healthRevision = ModelCallHealthStore.revision(probeConfig.id)
        streamProbeModelId = model.id
        streamProbeResults = streamProbeResults - model.id
        val job = fetchScope.launch(start = CoroutineStart.LAZY) {
            try {
                val outcome = withContext(Dispatchers.IO) { probe.checkModelStream(probeConfig, model) }
                if (setup.isCurrent(probeConfig, revision) && buildCurrentConfig() == probeConfig) {
                    streamProbeResults = streamProbeResults + (model.id to outcome)
                    if (probeConfig == (setup.saved ?: config.takeUnless { isNew })) {
                        ModelCallHealthStore.recordIfCurrent(probeConfig.id, healthRevision) {
                            recordModelStreamingProbe(ModelReference(probeConfig.id, model.id), outcome)
                        }
                    }
                }
            } finally {
                streamProbeModelId = null
                streamProbeJob = null
            }
        }
        streamProbeJob = job
        job.start()
    }

    fun runSetupAction(action: ProviderSetupAction, operation: suspend (version: Long) -> Unit) {
        if (setup.action != null || isSaving || !checkAdvancedFields() || buildCurrentConfig() != listingConfig) return
        setup.sync(listingConfig)
        val version = setup.revision
        setup.action = action
        retained.scope.launch {
            try {
                operation(version)
            } finally {
                setup.action = null
            }
        }
    }

    suspend fun refreshSavedModels(tested: ProviderConfig, version: Long) {
        setup.action = ProviderSetupAction.REFRESH
        setup.catalogFailure = null
        setup.refreshSavedCatalog = true
        if (!ProviderModelFetcher.canList(tested)) {
            setup.catalogFailure = ProviderProbeFailure.EMPTY_MODELS
            if (tested.chatCandidates().isNotEmpty()) setup.picker = ProviderSetupPicker.DEFAULT
            return
        }
        val outcome = ProviderModelFetcher.fetch(tested, forceFresh = true, exactAddress = true)
        if (!setup.isCurrent(tested, version)) return
        when (outcome) {
            is ProviderModelFetcher.Outcome.Failure -> setup.catalogFailure = outcome.reason
            is ProviderModelFetcher.Outcome.Success -> {
                val merged = resultOf { settings.mergeDiscoveredModels(tested, outcome.models, requireUnchangedConfig = true) }.getOrNull()
                if (merged != null) setup.saved = merged
                if (!setup.isCurrent(tested, version)) return
                if (merged == null) {
                    setup.catalogFailure = ProviderProbeFailure.OTHER
                } else {
                    merged.models.drop(tested.models.size).forEach { modelsState.add(it) }
                    setup.sync(merged, preserveFeedback = true)
                    if (merged.chatCandidates().isNotEmpty()) setup.picker = ProviderSetupPicker.DEFAULT
                }
            }
        }
    }

    fun sendTest(model: Model) {
        if (!probeConfig.enabled || dirtyForTest || model.id in hiddenModelIds ||
            !model.canCheckTextReply() || !probeConfig.hasProviderCredentials(model.id)
        ) {
            return
        }
        runSetupAction(ProviderSetupAction.TEST) { version ->
            setup.picker = null
            setup.result = null
            setup.target = model
            setup.catalogFailure = null
            setup.refreshSavedCatalog = false
            val revision = ModelCallHealthStore.revision(probeConfig.id)
            val startedAt = System.currentTimeMillis()
            val result = withContext(Dispatchers.IO) { probe.checkModel(probeConfig, model) }
            if (!setup.isCurrent(probeConfig, version)) return@runSetupAction
            setup.result = result
            if (probeConfig == (setup.saved ?: config.takeUnless { isNew })) {
                val latency = System.currentTimeMillis() - startedAt
                ModelCallHealthStore.recordIfCurrent(probeConfig.id, revision) {
                    when (result) {
                        is ProviderProbeResult.Replied -> ModelCallHealthStore.recordSuccess(
                            providerId = probeConfig.id,
                            modelId = model.id,
                            role = ModelCallRole.PROVIDER_TEST,
                            latencyMs = latency,
                            checkKind = "CHAT",
                        )
                        is ProviderProbeResult.Failed -> ModelCallHealthStore.recordFailure(
                            providerId = probeConfig.id,
                            modelId = model.id,
                            role = ModelCallRole.PROVIDER_TEST,
                            errorKind = result.reason.name,
                            errorText = localizedResources.getString(result.reason.messageRes()),
                            latencyMs = latency,
                            checkKind = "CHAT",
                        )
                    }
                }
            }
            if (result is ProviderProbeResult.Replied && setup.saved == probeConfig) {
                refreshSavedModels(probeConfig, version)
            }
        }
    }

    fun findTestModel() {
        if (!listingConfig.enabled || dirtyForTest || parseProviderAddress(listingConfig.resolvedBaseUrl()) == null || !checkAdvancedFields()) return
        if (defaultCandidates.isNotEmpty() || setup.discovered.isNotEmpty() || setup.target != null) {
            setup.picker = ProviderSetupPicker.TEST
            return
        }
        if (!listingConfig.enabled || !listingConfig.hasProviderCredentials()) return
        runSetupAction(ProviderSetupAction.DISCOVER) { version ->
            setup.catalogFailure = null
            setup.refreshSavedCatalog = false
            val result = ProviderModelFetcher.fetch(listingConfig, forceFresh = true, exactAddress = true)
            if (!setup.isCurrent(listingConfig, version)) return@runSetupAction
            when (result) {
                is ProviderModelFetcher.Outcome.Success -> {
                    setup.discovered = listingConfig.copy(models = result.models).chatCandidates()
                    if (setup.discovered.isEmpty()) {
                        setup.catalogFailure = ProviderProbeFailure.EMPTY_MODELS
                    } else {
                        setup.picker = ProviderSetupPicker.TEST
                    }
                }
                is ProviderModelFetcher.Outcome.Failure -> setup.catalogFailure = result.reason
            }
        }
    }

    fun testModel(model: Model) {
        if (!probeConfig.enabled || model.id in hiddenModelIds || !model.canCheckTextReply() ||
            dirtyForTest || setup.action != null || isSaving || streamProbeModelId == model.id ||
            !checkAdvancedFields() || buildCurrentConfig() != probeConfig
        ) {
            return
        }
        if (!probeConfig.hasProviderCredentials(model.id)) {
            fetchError = context.getString(R.string.settings_provider_fill_api_key_first)
            return
        }
        if (!setup.testingModels.add(model.id)) return
        setup.sync(probeConfig)
        val version = setup.revision
        setup.modelStatuses = setup.modelStatuses + (model.id to ModelTestStatus.InProgress)
        val healthRevision = ModelCallHealthStore.revision(probeConfig.id)
        retained.scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { probe.checkModel(probeConfig, model) }
                if (setup.isCurrent(probeConfig, version)) {
                    val status = when (result) {
                        is ProviderProbeResult.Replied -> ModelTestStatus.Success()
                        is ProviderProbeResult.Failed -> ModelTestStatus.Failed(localizedResources.getString(result.reason.messageRes()))
                    }
                    setup.modelStatuses = setup.modelStatuses + (model.id to status)
                    if (probeConfig == (setup.saved ?: config.takeUnless { isNew })) {
                        ModelCallHealthStore.recordIfCurrent(probeConfig.id, healthRevision) {
                            recordModelReplyProbe(ModelReference(probeConfig.id, model.id), result)
                        }
                    }
                }
            } finally {
                setup.testingModels.remove(model.id)
            }
        }
    }

    // 查询余额业务逻辑
    fun queryBalance(tempConfig: ProviderConfig) {
        if (isQueryingBalance || !checkAdvancedFields()) return
        if (tempConfig.balanceApiPath.isBlank() || tempConfig.balanceResultPath.isBlank()) {
            balanceResult = context.getString(R.string.settings_provider_configure_balance_first)
            return
        }
        isQueryingBalance = true
        balanceResult = null
        ioScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val client = io.zer0.ai.core.ProxyProvider.applyTo(OkHttpClient.Builder())
                            .followRedirects(false)
                            .connectTimeout(10, TimeUnit.SECONDS)
                            .readTimeout(10, TimeUnit.SECONDS)
                            .build()
                        val request = balanceRequest(tempConfig)
                        client.newCall(request).execute().use { response ->
                            val body = response.body.string()
                            if (!response.isSuccessful) {
                                return@use context.getString(
                                    R.string.settings_provider_balance_query_failed_http,
                                    response.code,
                                    "",
                                )
                            }
                            val value = formatBalanceValue(body, tempConfig.balanceResultPath)
                            if (value != null) {
                                context.getString(R.string.settings_provider_balance_result, value)
                            } else {
                                context.getString(
                                    R.string.settings_provider_balance_path_not_found,
                                    tempConfig.balanceResultPath,
                                    "",
                                )
                            }
                        }
                    }.getOrElse { e ->
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        when {
                            e.message?.contains("Unable to resolve", ignoreCase = true) == true ||
                                e.message?.contains("UnknownHost", ignoreCase = true) == true ->
                                context.getString(R.string.settings_provider_unable_to_resolve_server)
                            e.message?.contains("timeout", ignoreCase = true) == true ->
                                context.getString(R.string.settings_provider_query_timeout)
                            else -> context.getString(R.string.provider_balance_failed)
                        }
                    }
                }
                if (buildCurrentConfig() == tempConfig) balanceResult = result
            } finally {
                isQueryingBalance = false
            }
        }
    }

    var confirmKeyRemoval by remember { mutableStateOf(false) }
    var keyReplacement by remember(config.id) { mutableStateOf<SettingsRepository.ProviderKeyReplacement?>(null) }
    var pendingDefault by remember { mutableStateOf<String?>(null) }
    fun saveConfig(
        built: ProviderConfig,
        defaultModelId: String? = null,
        removeKeys: Boolean = false,
        replaceKey: SettingsRepository.ProviderKeyReplacement? = null,
    ) {
        if (isSaving || setup.action != null || !checkAdvancedFields()) return
        if (displayName.isBlank() || parseProviderAddress(baseUrl) == null) {
            fetchError = context.getString(R.string.settings_provider_required_fields)
            selectedTab = 0
            keyboard?.hide()
            focus.clearFocus()
            coreValidationRequest++
            return
        }
        if (!removeKeys && built.allowMissingApiKey && apiKey.isNotBlank()) {
            pendingDefault = defaultModelId
            confirmKeyRemoval = true
            return
        }
        val authorization = built.oauthBinding
        if (authorization != null && authorization.targetFingerprint != built.oauthTargetFingerprint()) {
            fetchError = context.getString(R.string.provider_edit_sign_in_again)
            selectedTab = 0
            return
        }
        // Existing providers start with an editor snapshot. setup.saved is
        // populated only when a provider was just added or refreshed here.
        val expected = setup.saved ?: config.takeUnless { isNew }
        isSaving = true
        fetchError = null
        retained.scope.launch {
            try {
                resultOf {
                    if (defaultModelId != null && expected != null && expected == built) {
                        settings.confirmSavedProviderDefault(expected, defaultModelId)
                    } else {
                        settings.saveProviderAndDefault(built, defaultModelId, expected, replaceKey)
                    }
                }.onSuccess {
                    stagedOAuthId = null
                    if (removeKeys) apiKey = ""
                    if (isNew && defaultModelId == null) {
                        setup.saved = built
                        setup.sync(built)
                    } else {
                        setup.picker = null
                        setup.exit = true
                    }
                }.onError { _, cause ->
                    keyReplacement = (cause as? SettingsRepository.UnreadableProvidersException)?.replacement
                    if (keyReplacement == null) {
                        val base = localizedResources.getString(providerWriteError(cause, R.string.provider_edit_save_failed))
                        // 保存未落盘：明确告知仍在使用原有已保存配置，草稿不算生效。
                        val receipt = io.zer0.muse.data.provider.decideProviderSaveOutcome(
                            attempted = built,
                            previous = expected,
                            saved = false,
                            failureReason = base,
                        )
                        val message = if (receipt.keepsPreviousConfig) {
                            base + " · " + localizedResources.getString(R.string.finish_l_provider_save_kept_previous)
                        } else {
                            base
                        }
                        fetchError = message
                        MuseToast.show(message)
                    }
                }
            } finally {
                isSaving = false
            }
        }
        keyboard?.hide()
        if (isNew && defaultModelId == null) {
            selectedTab = 0
            ioScope.launch { configListState.scrollToItem(0) }
        }
    }

    keyReplacement?.let { confirmation ->
        MuseDialog(
            onDismissRequest = { keyReplacement = null },
            title = stringResource(R.string.provider_replace_unreadable_title),
            content = { Text(stringResource(R.string.provider_replace_unreadable_message, displayName)) },
            confirmText = stringResource(R.string.provider_replace_unreadable_action),
            onConfirm = {
                keyReplacement = null
                saveConfig(buildCurrentConfig(), replaceKey = confirmation)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { keyReplacement = null },
            destructive = true,
        )
    }
    if (confirmKeyRemoval) {
        MuseDialog(
            onDismissRequest = { confirmKeyRemoval = false },
            title = stringResource(R.string.provider_remove_keys_title),
            content = { Text(stringResource(R.string.provider_remove_keys_message)) },
            confirmText = stringResource(R.string.common_delete),
            onConfirm = {
                confirmKeyRemoval = false
                saveConfig(buildCurrentConfig(), pendingDefault, removeKeys = true)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { confirmKeyRemoval = false },
            destructive = true,
        )
    }

    val oauthState by OAuthManager.stateFlow.collectAsStateWithLifecycle()
    var oauthAttemptId by remember { mutableStateOf<String?>(null) }
    var oauthEpoch by remember { mutableStateOf(0) }
    var oauthJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var showRevokeConfirm by remember { mutableStateOf(false) }
    var deviceCodeInfo by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showDeviceCodeDialog by remember { mutableStateOf(false) }
    val isOAuthLoading = oauthAttemptId != null
    val hasStoredOAuthToken = oauthBinding != null || (config.oauthConfig != null && apiKey.isNotBlank())
    val oauthToken by produceState<TokenBundle?>(initialValue = null, config.id, oauthBinding?.credentialId) {
        value = oauthBinding?.credentialId?.let { id ->
            runCatching { OAuthManager.getStoredToken(id) }.getOrNull()
        }
    }
    val authorizationSummary = summarizeProviderAuthorization(
        config = buildCurrentConfig(),
        token = oauthToken,
        now = System.currentTimeMillis(),
        deviceLabel = localizedResources.getString(R.string.audit11_auth_device_local),
    )
    val onRevokeOAuth: () -> Unit = { showRevokeConfirm = true }

    LaunchedEffect(oauthState, oauthAttemptId) {
        val waiting = oauthState as? OAuthManager.State.AWAITING_USER
        if (waiting != null && waiting.providerId == oauthAttemptId && waiting.userCode.isNotBlank()) {
            deviceCodeInfo = waiting.userCode to waiting.verificationUri
            showDeviceCodeDialog = true
        }
    }
    val onOAuthLogin: () -> Unit = {
        val authConfig = buildCurrentConfig()
        if (!isOAuthLoading && parseProviderAddress(baseUrl) != null) {
            val attemptId = "provider-oauth-" + java.util.UUID.randomUUID()
            val attemptEpoch = oauthEpoch
            oauthAttemptId = attemptId
            oauthJob = ioScope.launch {
                try {
                    resultOf { authorizeProvider(authConfig, context.findActivity(), attemptId) }
                        .onSuccess { bound ->
                            val decision = decideOAuthAttempt(attemptId, oauthAttemptId, attemptEpoch, oauthEpoch)
                            if (decision == OAuthAttemptDecision.APPLY && bound.targetFingerprint == authConfig.oauthTargetFingerprint()) {
                                stagedOAuthId?.let { if (it != attemptId) OAuthManager.revokeStoredToken(it) }
                                stagedOAuthId = attemptId
                                oauthBinding = bound
                                apiKey = ""
                                fetchError = null
                            } else {
                                fetchError = context.getString(R.string.audit11_auth_late_discarded)
                                ioScope.launch { OAuthManager.revokeStoredToken(attemptId) }
                            }
                        }
                        .onError { _, _ ->
                            if (oauthAttemptId == attemptId && attemptEpoch == oauthEpoch) {
                                fetchError = context.getString(R.string.provider_edit_sign_in_failed)
                            }
                        }
                } finally {
                    if (oauthAttemptId == attemptId) {
                        oauthAttemptId = null
                        showDeviceCodeDialog = false
                        deviceCodeInfo = null
                    }
                }
            }
        }
    }

    fun changeDestination(change: () -> Unit) {
        val previous = buildCurrentConfig()
        change()
        val updated = buildCurrentConfig()
        if (updated != previous) setup.sync(null)
        if (!updated.credentialDestinationEquals(previous)) {
            showModelsPicker = false
            apiKeyVisible = false
            privateKeyVisible = false
            val hadCredential = apiKey.isNotBlank() || privateKey.isNotBlank() || oauthBinding != null ||
                openAICustomHeadersText.isNotBlank() || customHeadersText.isNotBlank() ||
                openAICustomBodyText.isNotBlank() || customBodyText.isNotBlank()
            apiKey = ""
            privateKey = ""
            serviceAccountEmail = ""
            oauthBinding = null
            oauthEpoch += 1
            oauthAttemptId = null
            oauthJob?.cancel()
            openAICustomHeadersText = ""
            customHeadersText = ""
            openAICustomBodyText = ""
            customBodyText = ""
            if (hadCredential) fetchError = context.getString(R.string.provider_edit_address_credential_reset)
        }
    }

    var showQrShareDialog by rememberSaveable { mutableStateOf(false) }
    var qrIncludeKey by remember { mutableStateOf(false) }
    val savedBaseline = savedConfig ?: config.copy(allowImplicitChatSelection = !isNew && config.allowImplicitChatSelection)
    val hasUnsavedChanges = !advanced.isValid || !validTtl || listingConfig != savedBaseline
    val canDeleteProvider = onDelete != null && !isNew && !config.builtIn
    val modelsTabLabel = stringResource(R.string.provider_edit_models_count, visibleProviderModels(modelsState.toList(), hiddenModelIds).size)

    SettingsFormScaffold(
        title = displayName.ifBlank {
            if (isNew) stringResource(R.string.settings_provider_new) else config.displayName.ifBlank { config.id }
        },
        dirty = hasUnsavedChanges,
        saveEmphasized = justAdded || hasUnsavedChanges,
        onSave = { if (!isNew || hasUnsavedChanges || justAdded) saveConfig(buildCurrentConfig()) },
        saving = isSaving,
        saveEnabled = !isOAuthLoading && setup.action == null && (!isNew || hasUnsavedChanges || justAdded),
        onDismiss = {
            if (!isSaving) {
                val attempt = stagedOAuthId
                oauthEpoch += 1
                oauthAttemptId = null
                oauthJob?.cancel()
                setup.sync(null)
                ioScope.launch {
                    attempt?.let { OAuthManager.revokeStoredToken(it) }
                    retained.clear()
                    onDismiss()
                }
            }
        },
        extraActions = if (isNew) {
            null
        } else {
            {
                MuseTactileButton(
                    icon = MuseIcons.qrcode,
                    onClick = { showQrShareDialog = true },
                    contentDescription = stringResource(R.string.qr_share_btn),
                    compact = true,
                )
            }
        },
        body = {
            Column(modifier = Modifier.fillMaxSize()) {
                MuseTwoPageTabs(
                    first = stringResource(R.string.settings_provider_tab_config),
                    second = modelsTabLabel,
                    selectedIndex = selectedTab,
                    onSelect = {
                        if (selectedTab != it) {
                            keyboard?.hide()
                            focus.clearFocus()
                            selectedTab = it
                        }
                    },
                    pagePosition = (pager.currentPage + pager.currentPageOffsetFraction)
                        .takeIf { pager.isScrollInProgress && !reducedMotion },
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = MusePaddings.pageMargin, vertical = MuseSpacing.sm),
                )

                HorizontalPager(
                    state = pager,
                    modifier = Modifier.weight(1f),
                    beyondViewportPageCount = 1,
                    userScrollEnabled = false,
                ) { page ->
                    when (page) {
                        0 -> ConfigTab(
                            listState = configListState,
                            coreValidationRequest = coreValidationRequest,
                            advancedValidationRequest = advancedValidationRequest,
                            displayName = displayName,
                            onDisplayNameChange = { displayName = it },
                            type = type,
                            onTypeChange = { selected ->
                                if (config.oauthConfig == null) {
                                    changeDestination {
                                        if (selected != type && (selected == ProviderType.OPENAI_RESPONSES || selected == ProviderType.OPENAI)) {
                                            openAIUseResponseApi = selected == ProviderType.OPENAI_RESPONSES
                                        }
                                        if (selected != type) {
                                            useVertexAi = false
                                            useServiceAccount = false
                                        }
                                        type = selected
                                    }
                                }
                            },
                            isCustomSpecific = config.resolvedSpecific() is ProviderSpecificConfig.Custom,
                            baseUrl = baseUrl,
                            onBaseUrlChange = { address -> if (config.oauthConfig == null) changeDestination { baseUrl = address } },
                            allowMissingApiKey = allowMissingApiKey,
                            onAllowMissingApiKeyChange = { allow ->
                                allowMissingApiKey = allow
                                if (allow) apiKeyVisible = false
                            },
                            showApiKey = oauthBinding == null,
                            apiKey = apiKey,
                            onApiKeyChange = { apiKey = it },
                            apiKeyVisible = apiKeyVisible,
                            onApiKeyVisibleChange = { apiKeyVisible = it },
                            enabled = enabled,
                            onEnabledChange = { enabled = it },
                            balanceApiPath = balanceApiPath,
                            onBalanceApiPathChange = { balanceApiPath = it },
                            balanceResultPath = balanceResultPath,
                            onBalanceResultPathChange = { balanceResultPath = it },
                            showAdvanced = showAdvanced,
                            advancedErrors = advanced.takeIf { showAdvancedErrors },
                            onShowAdvancedChange = { showAdvanced = it },
                            requestPolicy = draft.requestPolicy.takeUnless { config.isToolPkgProvider },
                            onRequestPolicyChange = { draft.requestPolicy = it },
                            useVertexAi = useVertexAi,
                            onUseVertexAiChange = { value -> changeDestination { useVertexAi = value } },
                            useServiceAccount = useServiceAccount,
                            onUseServiceAccountChange = { useServiceAccount = it },
                            serviceAccountEmail = serviceAccountEmail,
                            onServiceAccountEmailChange = { serviceAccountEmail = it },
                            privateKey = privateKey,
                            onPrivateKeyChange = { privateKey = it },
                            privateKeyVisible = privateKeyVisible,
                            onPrivateKeyVisibleChange = { privateKeyVisible = it },
                            vertexLocation = vertexLocation,
                            onVertexLocationChange = { region -> changeDestination { vertexLocation = region } },
                            vertexProjectId = vertexProjectId,
                            onVertexProjectIdChange = { project -> changeDestination { vertexProjectId = project } },
                            openAIChatCompletionsPath = openAIChatCompletionsPath,
                            onOpenAIChatCompletionsPathChange = { openAIChatCompletionsPath = it },
                            openAIUseResponseApi = openAIUseResponseApi,
                            onOpenAIUseResponseApiChange = { useResponses ->
                                if (config.oauthConfig == null) {
                                    changeDestination {
                                        openAIUseResponseApi = useResponses
                                        if (!useResponses && type == ProviderType.OPENAI_RESPONSES) type = ProviderType.OPENAI
                                    }
                                }
                            },
                            openAIIncludeHistoryReasoning = openAIIncludeHistoryReasoning,
                            onOpenAIIncludeHistoryReasoningChange = { openAIIncludeHistoryReasoning = it },
                            openAIEmbeddingsPath = openAIEmbeddingsPath,
                            onOpenAIEmbeddingsPathChange = { openAIEmbeddingsPath = it },
                            openAIImagesPath = openAIImagesPath,
                            onOpenAIImagesPathChange = { openAIImagesPath = it },
                            openAIStripModelPrefix = openAIStripModelPrefix,
                            onOpenAIStripModelPrefixChange = { openAIStripModelPrefix = it },
                            openAICustomHeadersText = openAICustomHeadersText,
                            onOpenAICustomHeadersTextChange = { openAICustomHeadersText = it },
                            openAICustomBodyText = openAICustomBodyText,
                            onOpenAICustomBodyTextChange = { openAICustomBodyText = it },
                            anthropicPromptCaching = anthropicPromptCaching,
                            onAnthropicPromptCachingChange = { anthropicPromptCaching = it },
                            anthropicPromptCacheTtl = anthropicPromptCacheTtl,
                            onAnthropicPromptCacheTtlChange = {
                                anthropicPromptCacheTtl = it
                                if (fetchError == localizedResources.getString(R.string.provider_cache_duration_invalid)) fetchError = null
                            },
                            anthropicMessagesPath = anthropicMessagesPath,
                            onAnthropicMessagesPathChange = { anthropicMessagesPath = it },
                            anthropicModelsPath = anthropicModelsPath,
                            onAnthropicModelsPathChange = { anthropicModelsPath = it },
                            customChatCompletionsPath = customChatCompletionsPath,
                            onCustomChatCompletionsPathChange = { customChatCompletionsPath = it },
                            customHeadersText = customHeadersText,
                            onCustomHeadersTextChange = { customHeadersText = it },
                            customBodyText = customBodyText,
                            onCustomBodyTextChange = { customBodyText = it },
                            fetchError = fetchError ?: listError,
                            onFetchErrorDismiss = {
                                fetchError = null
                                listError = null
                            },
                            onFetchRetry = retryList,
                            setupFirst = savedConfig != null,
                            setupContent = {
                                ProviderSetupControls(
                                    setup = setup,
                                    needsSave = dirtyForTest,
                                    savedNew = savedConfig != null,
                                    enabled = listingConfig.enabled,
                                    missingCredentials = !listingConfig.hasProviderCredentials() && defaultCandidates.isEmpty(),
                                    needsAuthorization = config.oauthConfig != null || (type == ProviderType.GEMINI && useVertexAi && useServiceAccount),
                                    canStart = !isOAuthLoading && !isSaving &&
                                        parseProviderAddress(listingConfig.resolvedBaseUrl()) != null &&
                                        (listingConfig.hasProviderCredentials() || defaultCandidates.isNotEmpty()),
                                    hasTestTarget = defaultCandidates.isNotEmpty() || setup.discovered.isNotEmpty() || setup.target != null,
                                    canList = ProviderModelFetcher.canList(listingConfig),
                                    canChooseDefault = defaultCandidates.isNotEmpty() && !dirtyForTest,
                                    onChooseDefault = { setup.picker = ProviderSetupPicker.DEFAULT },
                                    onFindTestModel = ::findTestModel,
                                    onAddModel = { showAddModelDialog = true },
                                    onRetry = {
                                        if (setup.refreshSavedCatalog && setup.saved == listingConfig) {
                                            runSetupAction(ProviderSetupAction.REFRESH) { refreshSavedModels(listingConfig, it) }
                                        } else {
                                            findTestModel()
                                        }
                                    },
                                )
                            },
                            isQueryingBalance = isQueryingBalance,
                            balanceResult = balanceResult,
                            onQueryBalance = { queryBalance(buildCurrentConfig()) },
                            oauthConfig = config.oauthConfig,
                            onOAuthLogin = onOAuthLogin,
                            isOAuthLoading = isOAuthLoading,
                            hasStoredOAuthToken = hasStoredOAuthToken,
                            onRevokeOAuth = onRevokeOAuth,
                            requestLimitPerMinuteText = requestLimitPerMinuteText,
                            onRequestLimitPerMinuteTextChange = { requestLimitPerMinuteText = it },
                            maxConcurrentRequestsText = maxConcurrentRequestsText,
                            onMaxConcurrentRequestsTextChange = { maxConcurrentRequestsText = it },
                            onImportServiceAccountJson = {
                                runCatching {
                                    serviceAccountJsonLauncher.launch(arrayOf("application/json"))
                                }.onFailure {
                                    fetchError = localizedResources.getString(R.string.settings_provider_file_picker_failed, it.message ?: "")
                                }
                            },
                            canActivate = !isNew && !isActive && defaultCandidates.isNotEmpty(),
                            onActivate = { setup.picker = ProviderSetupPicker.DEFAULT },
                            canDelete = canDeleteProvider,
                            onDeleteRequest = { showDeleteConfirm = true },
                            authorizationSummary = authorizationSummary,
                        )

                        1 -> ModelsTab(
                            config = listingConfig,
                            listState = modelsListState,
                            searchQuery = modelQuery,
                            onSearchQueryChange = { modelQuery = it },
                            canTestModels = listingConfig.enabled && !dirtyForTest && setup.action == null &&
                                streamProbeModelId == null && !isSaving && !isOAuthLoading && validTtl,
                            modelsState = modelsState,
                            isFetching = isFetchingModels,
                            canFetch = !isFetchingModels,
                            fetchError = fetchError ?: listError,
                            onDismissFetchError = {
                                fetchError = null
                                listError = null
                            },
                            onFetchRetry = retryList,
                            onRemoveModels = { removed -> hiddenModelIds = hiddenModelIds + removed },
                            hiddenModelIds = hiddenModelIds,
                            onRestoreModels = { restored ->
                                val missing = restored.filter { id -> modelsState.none { it.id == id } }
                                missing.forEach { id -> restoreHiddenProviderModel(id, modelsState, listingConfig) }
                                hiddenModelIds = hiddenModelIds - restored
                                if (!isNew && missing.isNotEmpty()) {
                                    val targets = missing.toSet()
                                    ioScope.launch {
                                        val stored = runCatching {
                                            withContext(Dispatchers.IO) { settings.rawProvidersForLocalRecovery() }
                                        }.getOrNull()
                                        restoreHiddenModelDefinitions(
                                            modelsState,
                                            storedProviderModels(stored, config.id),
                                            targets,
                                            listingConfig.id,
                                        )
                                    }
                                }
                            },
                            onFetch = fetchModels,
                            onAddModel = { showAddModelDialog = true },
                            onTestModel = { testModel(it) },
                            modelTestStatuses = setup.modelStatuses,
                            streamProbeContent = { model ->
                                if (probeConfig.canCheckModelStream(model) && probeConfig.hasProviderCredentials(model.id)) {
                                    ProviderStreamProbeControl(
                                        running = streamProbeModelId == model.id,
                                        enabled = !dirtyForTest && setup.action == null && !isSaving &&
                                            !isOAuthLoading && validTtl && advanced.isValid && streamProbeModelId == null &&
                                            setup.modelStatuses[model.id] !is ModelTestStatus.InProgress &&
                                            parseProviderAddress(probeConfig.resolvedBaseUrl()) != null,
                                        outcome = streamProbeResults[model.id],
                                        onAction = { checkModelStream(model) },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        },
    )

    // 添加新模型对话框
    // v1.97: 添加时通过 ModelRegistry 自动推导 abilities/modalities/contextWindow
    if (showAddModelDialog) {
        AddModelDialog(
            onDismiss = { showAddModelDialog = false },
            onConfirm = { modelId ->
                val hiddenExisting = modelId in hiddenModelIds && modelsState.any { it.id == modelId }
                val visibleExisting = modelId !in hiddenModelIds && modelsState.any { it.id == modelId }
                val raw = Model(id = modelId, name = modelId, providerId = config.id, userAdded = true)
                val model = io.zer0.ai.registry.ModelRegistry.enhanceForProvider(raw, listingConfig)
                when {
                    visibleExisting -> R.string.provider_duplicate_model
                    !hiddenExisting && model.catalogUnavailable -> R.string.provider_edit_model_unavailable
                    else -> {
                        hiddenModelIds = hiddenModelIds - modelId
                        if (!hiddenExisting) modelsState.add(model)
                        modelQuery = ""
                        selectedTab = 1
                        showAddModelDialog = false
                        null
                    }
                }
            },
        )
    }

    // 删除确认对话框
    if (showDeleteConfirm && onDelete != null) {
        val deletion = io.zer0.muse.ui.chat.rememberListAction()
        MuseDialog(
            onDismissRequest = { if (!deletion.pending) showDeleteConfirm = false },
            title = stringResource(R.string.settings_provider_delete_title),
            content = {
                Column {
                    Text(providerDeletionConsequence(config.id))
                    io.zer0.muse.ui.chat.ListActionFeedback(deletion, R.string.provider_delete_failed)
                }
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !deletion.pending && !isSaving && !isOAuthLoading,
            onConfirm = {
                deletion.submit(onSuccess = {
                    showDeleteConfirm = false
                    retained.clear()
                    onDelete()
                }) {
                    resultOf {
                        settings.deleteProvider(config.id)
                        stagedOAuthId?.let { OAuthManager.revokeStoredToken(it) }
                    }.isSuccess
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { if (!deletion.pending) showDeleteConfirm = false },
            destructive = true,
        )
    }

    // v1.97: 二维码分享弹窗(分享当前编辑状态的 ProviderConfig)
    if (showQrShareDialog) {
        // 默认不含密钥:屏幕展示/截图不再等于交出 API Key,对端手填一次即可;
        // 只有在信任的设备之间才由用户显式切到含密钥档。
        val currentConfig = buildCurrentConfig()
        val publicConfig = currentConfig.forConfigurationShare()
        val qrContent = remember(currentConfig, qrIncludeKey) {
            io.zer0.muse.ui.qrcode.QrCodeGenerator.encodeProvider(
                if (qrIncludeKey && currentConfig.oauthBinding == null && currentConfig.oauthConfig == null) {
                    publicConfig.copy(
                        apiKey = currentConfig.apiKey,
                    )
                } else {
                    publicConfig
                },
            )
        }
        io.zer0.muse.ui.qrcode.QrCodeShareDialog(
            content = qrContent,
            includesSecret = qrIncludeKey,
            onIncludesSecretChange = { qrIncludeKey = it && currentConfig.oauthBinding == null && currentConfig.oauthConfig == null },
            onDismiss = {
                showQrShareDialog = false
                qrIncludeKey = false
            },
            exportConfig = { io.zer0.common.AppJson.encodeToString(ProviderConfig.serializer(), publicConfig) },
        )
    }

    // 拉取成功后弹出的模型选择 Sheet
    if (showModelsPicker) {
        val existingIds = visibleProviderModels(modelsState.toList(), hiddenModelIds).map { it.id }.toSet()
        FetchedModelsPickerSheet(
            models = fetchedModels,
            existingIds = existingIds,
            appliesAddress = discoveredAddress?.let { it.trimEnd('/') != baseUrl.trimEnd('/') } == true,
            provider = listingConfig,
            onDismiss = { showModelsPicker = false },
            onConfirm = { selectedModels ->
                selectedModels.forEach { model ->
                    if (modelsState.none { it.id == model.id }) modelsState.add(model.copy(userAdded = true))
                    hiddenModelIds = hiddenModelIds - model.id
                }
                if (selectedModels.isNotEmpty()) discoveredAddress?.let { baseUrl = it }
                showModelsPicker = false
            },
        )
    }

    fun dismissDefaultChoice() {
        setup.picker = null
        if (returnAfterDefaultChoice && setup.saved != null) setup.exit = true
    }

    when (visiblePicker) {
        ProviderSetupPicker.TEST -> ProviderModelChoiceSheet(
            models = (defaultCandidates + setup.discovered + listOfNotNull(setup.target)).distinctBy { it.id },
            providerName = listingConfig.displayName,
            title = stringResource(R.string.provider_edit_test_model),
            actionLabel = stringResource(R.string.settings_provider_test_connection_billed),
            secondaryLabel = stringResource(R.string.common_cancel),
            initialModelId = setup.target?.id,
            onConfirm = ::sendTest,
            onDismiss = { setup.picker = null },
            onDismissed = {
                if (setup.picker == ProviderSetupPicker.TEST) setup.picker = null
                visiblePicker = null
            },
            closing = setup.picker != ProviderSetupPicker.TEST,
        )
        ProviderSetupPicker.DEFAULT -> ProviderModelChoiceSheet(
            models = defaultCandidates,
            providerName = listingConfig.displayName,
            title = stringResource(R.string.provider_edit_default_model),
            actionLabel = stringResource(R.string.provider_edit_confirm_default),
            secondaryLabel = stringResource(R.string.provider_edit_choose_later),
            onConfirm = { model -> saveConfig(buildCurrentConfig(), model.id) },
            onDismiss = ::dismissDefaultChoice,
            onDismissed = {
                if (setup.picker == ProviderSetupPicker.DEFAULT && !setup.exit) dismissDefaultChoice()
                visiblePicker = null
            },
            saving = isSaving,
            closing = setup.picker != ProviderSetupPicker.DEFAULT || setup.exit,
            error = fetchError,
        )
        null -> Unit
    }

    if (showDeviceCodeDialog && deviceCodeInfo != null) {
        val (userCode, verificationUri) = deviceCodeInfo!!
        MuseDialog(
            onDismissRequest = {
                oauthJob?.cancel()
                showDeviceCodeDialog = false
                deviceCodeInfo = null
            },
            title = stringResource(R.string.oauth_login),
            content = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(
                            R.string.oauth_device_code_prompt,
                            verificationUri,
                            userCode,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.size(MusePaddings.contentGap))
                    // v2.6.0: 提供“直接打开授权页”按钮 —— 原实现只展示 URL 文本,
                    // 用户需自己开浏览器拄地址,一键登录体验断裂。
                    MuseCapsuleButton(
                        text = stringResource(R.string.oauth_device_open_page),
                        onClick = {
                            runCatching {
                                val intent = android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(verificationUri),
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            }.onFailure {
                                io.zer0.muse.ui.common.feedback.MuseToast.show(
                                    localizedResources.getString(R.string.oauth_device_open_failed),
                                )
                            }
                        },
                        leadingIcon = MuseIcons.externalLink,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.size(MusePaddings.contentGap))
                    // user_code 用大字号 + 居中显示,便于用户抄写到授权页
                    Surface(
                        shape = MuseShapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = userCode,
                            style = MaterialTheme.typography.deviceCode,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = MusePaddings.itemGap),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.oauth_open_verification_uri),
            onConfirm = {
                // 用 Intent 打开 verification_uri
                runCatching {
                    val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse(verificationUri))
                    openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(openIntent)
                }.onFailure {
                    MuseToast.show(
                        localizedResources.getString(
                            R.string.oauth_login_failed,
                            it.message ?: localizedResources.getString(R.string.oauth_reason_no_browser),
                        ),
                    )
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = {
                oauthJob?.cancel()
                showDeviceCodeDialog = false
                deviceCodeInfo = null
            },
        )
    }

    // P2-11: 撤销 OAuth 访问确认弹窗 — 删除 SecureCredentialStore 中的 token
    if (showRevokeConfirm) {
        MuseDialog(
            onDismissRequest = { showRevokeConfirm = false },
            title = stringResource(R.string.oauth_revoke),
            content = { Text(stringResource(R.string.oauth_revoke_confirm)) },
            confirmText = stringResource(R.string.oauth_revoke),
            onConfirm = {
                showRevokeConfirm = false
                oauthEpoch += 1
                oauthAttemptId = null
                oauthJob?.cancel()
                ioScope.launch {
                    resultOf {
                        stagedOAuthId?.let { OAuthManager.revokeStoredToken(it) }
                        if (!justAdded) settings.disconnectProvider(setup.saved ?: config)
                    }.onSuccess {
                        stagedOAuthId = null
                        oauthBinding = null
                        apiKey = ""
                        if (!justAdded) {
                            retained.clear()
                            onDismiss()
                        }
                    }.onError { _, _ ->
                        fetchError = context.getString(R.string.provider_edit_save_failed)
                    }
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showRevokeConfirm = false },
            destructive = true,
        )
    }
}

internal fun providerCacheTtl(value: String): String? = value.trim().ifEmpty { "5m" }.takeIf { it == "5m" || it == "1h" }

internal suspend fun balanceRequest(config: ProviderConfig): Request {
    val base = requireNotNull(parseProviderAddress(config.resolvedBaseUrl()))
    val target = requireNotNull(base.resolve(base.toString().trimEnd('/') + "/" + config.balanceApiPath.trimStart('/')))
    require(target.scheme == base.scheme && target.host == base.host && target.port == base.port)
    val ready = io.zer0.muse.auth.prepareProviderOAuth(config)
    // 余额固定取池内首个可用 Key：多次查询保持同一账号，也不触碰聊天轮换状态。
    val key = firstUsableBalanceKey(parseApiKeys(ready.apiKey))
    require(key.all { it.code in 0x21..0x7E && it != ',' })
    require(key.isNotBlank() || (ready.allowMissingApiKey && ready.oauthConfig == null))
    return Request.Builder().url(target).apply {
        if (key.isNotBlank()) header("Authorization", "Bearer $key")
    }.get().build()
}

internal fun ProviderConfig.forConfigurationShare(): ProviderConfig = io.zer0.muse.data.ProviderBackupPolicy.redact(this).copy(
    oauthConfig = null,
    hiddenFromSettings = false,
    allowImplicitChatSelection = false,
)

private fun ProviderConfig.chatCandidates(): List<Model> = models.filter { model ->
    enabled && model.id !in hiddenModelIds && model.canCheckTextReply() && hasProviderCredentials(model.id)
}
