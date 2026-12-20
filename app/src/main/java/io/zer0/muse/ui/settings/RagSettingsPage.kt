package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.rag.installLocalEmbedding
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSecretTextField
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.statusColors
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

/**
 * RAG 知识库检索配置页。
 *
 * 合并为 6 张语义卡片：
 *  1. 知识库与检索开关（自动注入、会话附件检索、多知识库管理）
 *  2. Embedding 后端与连通性测试（云端 / 本地 ONNX、生效状态、模型与验证）
 *  3. 文档解析器（本地 / 云端 / MinerU 及对应端点配置）
 *  4. 检索与重排参数（topK、相似度阈值、MMR、混合检索、Rerank、Token 预算）
 *  5. 分块参数（分块大小、重叠、Markdown 感知、按 Token 分块）
 *  6. 说明
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod")
fun RagSettingsPage(onBack: () -> Unit, onManageKbs: () -> Unit = {}) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val settings: SettingsRepository = koinInject()
    val embeddingService: io.zer0.muse.rag.EmbeddingService = koinInject()
    val snapshot by remember(settings) {
        settings.ragSettingsFlow.map { RagSettingsRead(it) }
    }.collectAsStateWithLifecycle(initialValue = null)
    val savedConfig = snapshot?.config
    val config = savedConfig ?: RagConfig(enabled = false, sessionAttachmentEnabled = false)
    val activeProviderId by settings.activeProviderIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList<ProviderConfig>())
    val activeBackend by embeddingService.activeBackend.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    fun submit(edit: (RagConfig) -> RagConfig) {
        settings.submitRagEdit({ MuseToast.show(localizedResources.getString(R.string.rag_save_failed)) }, edit)
    }

    val modelDraft = rememberRagDraft(config.cloudModel) { value -> submit { it.copy(cloudModel = value) } }
    val cloudModelTemp = modelDraft.value ?: config.cloudModel
    val testConfig = config.copy(cloudModel = cloudModelTemp)
    val testState = rememberEmbeddingTestState(testConfig, providers, activeProviderId)

    val onnxPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        val resolver = context.contentResolver
                        installLocalEmbedding(
                            java.io.File(context.filesDir, "muse_onnx"),
                            uris.map { uri ->
                                val column = android.provider.OpenableColumns.DISPLAY_NAME
                                val name = resolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                                    if (cursor.moveToFirst()) cursor.getString(0) else null
                                } ?: uri.lastPathSegment.orEmpty()
                                name to { checkNotNull(resolver.openInputStream(uri)) }
                            },
                        )
                    }
                    io.zer0.common.resultOf {
                        settings.updateRagConfig { it.copy(localModelPath = saved.path, localModelDigest = saved.digest) }
                    }.onSuccess {
                        MuseToast.show(localizedResources.getString(R.string.settings_rag_onnx_picked))
                    }.onError { _, _ ->
                        MuseToast.show(localizedResources.getString(R.string.rag_save_failed))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w("RagSettingsPage", "Model import failed (${error.javaClass.simpleName})")
                    MuseToast.show(localizedResources.getString(R.string.knowledge_model_pair_failed))
                }
            }
        }
    }

    LaunchedEffect(
        config.embeddingSource,
        config.cloudProviderId,
        config.cloudModel,
        config.localModelPath,
        config.localModelDigest,
        activeProviderId,
        providers,
    ) {
        resolveActiveBackendQuietly(embeddingService, config)
    }

    // 临时状态：避免拖动滑杆或打字时频繁写 DataStore
    var topKTemp by remember(config.topK) { mutableStateOf(config.topK) }
    var thresholdTemp by remember(config.threshold) { mutableStateOf(config.threshold) }
    var chunkSizeTemp by remember(config.chunkSize) { mutableStateOf(config.chunkSize) }
    var chunkOverlapTemp by remember(config.chunkOverlap, config.chunkSize) { mutableStateOf(config.chunkOverlap) }
    val overlapLimit = ragOverlapLimit(chunkSizeTemp)
    val displayedOverlap = chunkOverlapTemp.coerceIn(0, overlapLimit)
    var mmrLambdaTemp by remember(config.mmrLambda) { mutableStateOf(config.mmrLambda) }
    var tokenBudgetTemp by remember(config.tokenBudget) { mutableStateOf(config.tokenBudget) }
    var hybridBm25WeightTemp by remember(config.hybridBm25Weight) { mutableStateOf(config.hybridBm25Weight) }
    var hybridVectorWeightTemp by remember(config.hybridVectorWeight) { mutableStateOf(config.hybridVectorWeight) }

    val target = LocalSettingsSearchFocus.current
    var modelOpen by rememberSaveable { mutableStateOf(target == SettingsSearchFocus.RetrievalModel) }
    var advancedOpen by rememberSaveable {
        mutableStateOf(target == SettingsSearchFocus.Chunking || target == SettingsSearchFocus.Similarity)
    }
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_rag_page_title),
        onBack = onBack,
    ) {
        if (snapshot == null) {
            item(key = "rag_config_loading") { io.zer0.muse.ui.common.state.MuseLoadingState() }
            return@SettingsSubPageScaffold
        }
        if (savedConfig == null) {
            if (target != null) {
                item(key = target.cardKey ?: "rag_unavailable") {
                    val label = when (target) {
                        SettingsSearchFocus.Chunking -> R.string.settings_rag_chunk_size
                        SettingsSearchFocus.Similarity -> R.string.settings_rag_similarity_threshold
                        else -> R.string.settings_screen_entry_rag_model
                    }
                    Column(
                        modifier = Modifier.settingsSearchTarget(target, requestKeyboardFocus = false)
                            .padding(MusePaddings.cardInner),
                    ) {
                        Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.knowledge_config_damaged), color = MaterialTheme.colorScheme.error)
                    }
                }
                return@SettingsSubPageScaffold
            }
            item(key = "rag_config_error") {
                Text(
                    stringResource(R.string.knowledge_config_damaged),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(MusePaddings.cardInner),
                )
            }
        }
        // ── 1. 总开关与知识库管理 ──
        item(key = "rag_general_group") {
            CardGroup(title = { Text(stringResource(R.string.settings_rag_injection_section)) }) {
                switchItem(
                    key = "rag_auto_inject",
                    title = stringResource(R.string.settings_rag_auto_inject),
                    checked = config.enabled,
                    onCheckedChange = { v ->
                        submit { it.copy(enabled = v) }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.sparkle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                switchItem(
                    key = "rag_session_attachment",
                    title = stringResource(R.string.settings_experiments_session_attachment_rag),
                    checked = config.sessionAttachmentEnabled,
                    onCheckedChange = { v ->
                        submit { it.copy(sessionAttachmentEnabled = v) }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.file,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                navigationItem(
                    key = "rag_manage_kbs",
                    title = stringResource(R.string.settings_rag_manage_kbs),
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = onManageKbs,
                )
            }
        }

        // ── 2. Embedding 来源、生效后端与模型配置 ──
        item(key = "rag_embedding_group") {
            val activeSummary = resolveActiveBackendSummary(
                state = activeBackend,
                localName = stringResource(R.string.settings_rag_backend_local),
                onnxName = stringResource(R.string.settings_rag_backend_onnx),
                cloudName = stringResource(R.string.settings_rag_cloud_api),
                degradedFallback = stringResource(R.string.settings_rag_backend_fallback),
            )
            val baseUrlNotSetText = stringResource(R.string.settings_rag_baseurl_not_set)
            CardGroup(title = { Text(stringResource(R.string.ui106_study_retrieval_method)) }) {
                selectionOptionItem(
                    key = "rag_source_local",
                    icon = MuseIcons.cloudOff,
                    title = stringResource(R.string.settings_rag_local_keyword),
                    selected = config.embeddingSource == RagConfig.EmbeddingSource.LOCAL_KEYWORD,
                    onClick = {
                        scope.launch {
                            settings.updateRagConfig { it.copy(embeddingSource = RagConfig.EmbeddingSource.LOCAL_KEYWORD) }
                        }
                    },
                )

                if (config.localModelPath.isNotBlank() || config.embeddingSource == RagConfig.EmbeddingSource.LOCAL) {
                    selectionOptionItem(
                        key = "rag_source_onnx",
                        icon = MuseIcons.brain,
                        title = stringResource(R.string.ui106_study_retrieval_local),
                        selected = config.embeddingSource == RagConfig.EmbeddingSource.LOCAL,
                        onClick = {
                            scope.launch { settings.updateRagConfig { it.copy(embeddingSource = RagConfig.EmbeddingSource.LOCAL) } }
                        },
                    )
                }

                selectionOptionItem(
                    key = "rag_source_cloud",
                    icon = MuseIcons.cloud,
                    title = stringResource(R.string.ui106_study_retrieval_cloud),
                    selected = config.embeddingSource == RagConfig.EmbeddingSource.CLOUD,
                    onClick = {
                        scope.launch {
                            settings.updateRagConfig { it.copy(embeddingSource = RagConfig.EmbeddingSource.CLOUD) }
                        }
                    },
                )

                if (activeSummary != null) {
                    content(key = "rag_active_backend") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_rag_active_backend_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = activeSummary.primary,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val warning = activeSummary.warning
                            if (warning != null) {
                                Text(
                                    text = warning,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }

                ui106StudyDisclosure(
                    key = "rag_models_disclosure",
                    title = stringResource(R.string.ui106_study_model_configuration),
                    expanded = modelOpen,
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.RetrievalModel),
                    onChange = { modelOpen = it },
                )
                if (modelOpen) {
                    if (config.embeddingSource != RagConfig.EmbeddingSource.CLOUD) {
                        content(key = "rag_onnx_picker") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(MusePaddings.cardInner),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_rag_onnx_model_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = if (config.localModelPath.isBlank()) {
                                        stringResource(R.string.settings_rag_onnx_model_empty)
                                    } else {
                                        config.localModelPath
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    modifier = Modifier.padding(top = MuseSpacing.xs),
                                )
                                Spacer(Modifier.height(MuseSpacing.sm))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                                    MuseCapsuleButton(
                                        text = stringResource(R.string.settings_rag_onnx_pick),
                                        onClick = { onnxPicker.launchSafely(arrayOf("*/*"), context) },
                                        variant = IosCapsuleButtonVariant.Secondary,
                                        fillWidth = false,
                                    )
                                    if (config.localModelPath.isNotBlank()) {
                                        MuseCapsuleButton(
                                            text = stringResource(R.string.settings_rag_onnx_clear),
                                            onClick = {
                                                scope.launch {
                                                    // 清路径必须同时清指纹：残留指纹会让「模型已换」判定漏报。
                                                    settings.updateRagConfig {
                                                        val source = if (it.embeddingSource == RagConfig.EmbeddingSource.LOCAL) {
                                                            RagConfig.EmbeddingSource.LOCAL_KEYWORD
                                                        } else {
                                                            it.embeddingSource
                                                        }
                                                        it.copy(embeddingSource = source, localModelPath = "", localModelDigest = "")
                                                    }
                                                }
                                            },
                                            variant = IosCapsuleButtonVariant.Secondary,
                                            fillWidth = false,
                                        )
                                    }
                                }
                                Text(
                                    text = stringResource(R.string.settings_rag_onnx_hint),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.padding(top = MuseSpacing.xs),
                                )
                            }
                        }
                    } else {
                        if (providers.isEmpty()) {
                            content(key = "rag_no_provider") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(MusePaddings.cardInner),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                                ) {
                                    Icon(
                                        imageVector = MuseIcons.flask,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_rag_no_provider_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary,
                                    )
                                }
                            }
                        } else {
                            providers.forEach { provider ->
                                selectionOptionItem(
                                    key = "rag_provider_${provider.id}",
                                    icon = MuseIcons.cloud,
                                    title = provider.displayName.ifBlank { provider.id },
                                    subtitle = provider.baseUrl.ifBlank { baseUrlNotSetText },
                                    selected = config.cloudProviderId == provider.id,
                                    onClick = {
                                        scope.launch {
                                            settings.updateRagConfig { current ->
                                                current.copy(cloudProviderId = if (current.cloudProviderId == provider.id) "" else provider.id)
                                            }
                                        }
                                    },
                                )
                            }
                            if (config.cloudProviderId.isNotBlank()) {
                                content(key = "rag_deselect_hint") {
                                    Text(
                                        text = stringResource(R.string.settings_rag_deselect_hint),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(MusePaddings.cardInnerSpaced),
                                    )
                                }
                            }
                        }

                        content(key = "rag_cloud_model") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(MusePaddings.cardInner),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_rag_model_name_hint),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                MuseTextField(
                                    value = cloudModelTemp,
                                    onValueChange = { modelDraft.value = it },
                                    placeholder = {
                                        Text(
                                            when {
                                                providers.isEmpty() -> "text-embedding-3-small"
                                                config.cloudProviderId.isNotBlank() -> {
                                                    val p = providers.find { it.id == config.cloudProviderId }
                                                    if (p?.displayName?.contains("openai", true) == true) {
                                                        "text-embedding-3-small"
                                                    } else {
                                                        "embedding-2"
                                                    }
                                                }
                                                else -> "text-embedding-3-small"
                                            },
                                        )
                                    },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = MuseSpacing.sm),
                                )
                                Text(
                                    text = stringResource(R.string.settings_rag_common_models),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = MuseSpacing.sm),
                                )
                                Text(
                                    text = stringResource(R.string.settings_rag_embedding_provider_hint),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.padding(top = MuseSpacing.xs),
                                )
                            }
                        }
                    }
                    if (config.embeddingSource != RagConfig.EmbeddingSource.LOCAL_KEYWORD) {
                        testState.result?.let { result ->
                            content(key = "rag_test_result") {
                                Text(
                                    text = result.message,
                                    modifier = Modifier.padding(MusePaddings.cardInner),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (result.ok) MaterialTheme.statusColors.success else MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        actionItem(
                            key = "rag_embedding_test",
                            title = stringResource(R.string.settings_rag_embedding_test),
                            loading = testState.running,
                            enabled = !testState.running,
                            onClick = {
                                testState.running = true
                                testState.result = null
                                scope.launch {
                                    try {
                                        val start = android.os.SystemClock.elapsedRealtime()
                                        val dimension = withContext(Dispatchers.IO) {
                                            embeddingService.testConfiguredBackend(testConfig)
                                        }
                                        val elapsed = android.os.SystemClock.elapsedRealtime() - start
                                        testState.result = if (dimension == null) {
                                            TestResult(false, localizedResources.getString(R.string.settings_rag_backend_fallback))
                                        } else {
                                            TestResult(true, localizedResources.getString(R.string.settings_rag_embedding_test_ok, dimension, elapsed))
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        Logger.w("RagSettingsPage", "Embedding test failed (${error.javaClass.simpleName})")
                                        testState.result = TestResult(false, localizedResources.getString(R.string.knowledge_embedding_unavailable))
                                    } finally {
                                        testState.running = false
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }

        // ── 3. 文档解析器 ──
        item(key = "rag_parser_group") {
            CardGroup(title = { Text(stringResource(R.string.settings_rag_parser_section)) }) {
                selectionOptionItem(
                    key = "rag_parser_local",
                    icon = MuseIcons.deviceMobile,
                    title = stringResource(R.string.settings_rag_parser_local),
                    selected = config.documentParserType == RagConfig.ParserType.LOCAL,
                    onClick = {
                        scope.launch {
                            settings.updateRagConfig { it.copy(documentParserType = RagConfig.ParserType.LOCAL) }
                        }
                    },
                )
                selectionOptionItem(
                    key = "rag_parser_cloud",
                    icon = MuseIcons.cloud,
                    title = stringResource(R.string.settings_rag_parser_cloud),
                    selected = config.documentParserType == RagConfig.ParserType.CLOUD,
                    onClick = {
                        scope.launch {
                            settings.updateRagConfig { it.copy(documentParserType = RagConfig.ParserType.CLOUD) }
                        }
                    },
                )
                selectionOptionItem(
                    key = "rag_parser_mineru",
                    icon = MuseIcons.fileText,
                    title = stringResource(R.string.settings_rag_parser_mineru),
                    selected = config.documentParserType == RagConfig.ParserType.MINERU,
                    onClick = {
                        scope.launch {
                            settings.updateRagConfig { it.copy(documentParserType = RagConfig.ParserType.MINERU) }
                        }
                    },
                )
                if (config.documentParserType == RagConfig.ParserType.CLOUD) {
                    content(key = "rag_cloud_parser_endpoint") {
                        EndpointInputRow(
                            title = stringResource(R.string.settings_rag_cloud_parser_endpoint),
                            value = config.cloudParserEndpoint,
                            onValueChange = { v ->
                                submit { it.copy(cloudParserEndpoint = v) }
                            },
                        )
                    }
                }
                if (config.documentParserType == RagConfig.ParserType.MINERU) {
                    content(key = "rag_mineru_endpoint") {
                        EndpointInputRow(
                            title = stringResource(R.string.settings_rag_mineru_endpoint),
                            value = config.mineruEndpoint,
                            onValueChange = { v ->
                                submit { it.copy(mineruEndpoint = v) }
                            },
                        )
                    }
                    content(key = "rag_mineru_token") {
                        EndpointInputRow(
                            title = stringResource(R.string.settings_rag_mineru_token),
                            value = config.mineruToken,
                            placeholder = "sk-...",
                            secret = true,
                            onValueChange = { v ->
                                submit { it.copy(mineruToken = v) }
                            },
                        )
                    }
                }
            }
        }

        item(key = "rag_answers_group") {
            CardGroup(title = { Text(stringResource(R.string.knowledge_citation_answer)) }) {
                content(key = "rag_top_k") {
                    SettingsSliderRow(
                        icon = MuseIcons.stack,
                        title = stringResource(R.string.settings_rag_top_k),
                        value = topKTemp.toFloat(),
                        valueRange = 1f..10f,
                        steps = 8,
                        valueText = "$topKTemp",
                        onValueChange = { v -> topKTemp = v.roundToInt() },
                        onValueChangeFinished = {
                            if (topKTemp != config.topK) {
                                scope.launch { settings.updateRagConfig { it.copy(topK = topKTemp) } }
                            }
                        },
                    )
                }
                switchItem(
                    key = "rag_hybrid",
                    title = stringResource(R.string.settings_rag_hybrid),
                    checked = config.hybridEnabled,
                    onCheckedChange = { v ->
                        scope.launch { settings.updateRagConfig { it.copy(hybridEnabled = v) } }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.swapHorizontal,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
            }
        }

        item(key = "rag_advanced_disclosure") {
            CardGroup {
                ui106StudyDisclosure(
                    key = "rag_advanced",
                    title = stringResource(R.string.settings_common_advanced),
                    expanded = advancedOpen,
                    onChange = { advancedOpen = it },
                )
            }
        }
        if (advancedOpen) {
            // ── 4. 检索与重排参数 ──
            item(key = "rag_retrieval_group") {
                CardGroup(title = { Text(stringResource(R.string.settings_rag_search_params_section)) }) {
                    content(key = "rag_threshold") {
                        SettingsSliderRow(
                            icon = MuseIcons.gauge,
                            title = stringResource(R.string.settings_rag_similarity_threshold),
                            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Similarity),
                            value = thresholdTemp,
                            valueRange = 0f..1f,
                            steps = 19,
                            valueText = "%.2f".format(thresholdTemp),
                            onValueChange = { v -> thresholdTemp = v },
                            onValueChangeFinished = {
                                if (thresholdTemp != config.threshold) {
                                    scope.launch { settings.updateRagConfig { it.copy(threshold = thresholdTemp) } }
                                }
                            },
                        )
                    }
                    content(key = "rag_mmr") {
                        SettingsSliderRow(
                            icon = MuseIcons.affiliate,
                            title = stringResource(R.string.settings_rag_mmr_lambda),
                            value = mmrLambdaTemp,
                            valueRange = 0f..1f,
                            steps = 19,
                            valueText = "%.2f".format(mmrLambdaTemp),
                            onValueChange = { v -> mmrLambdaTemp = v },
                            onValueChangeFinished = {
                                if (mmrLambdaTemp != config.mmrLambda) {
                                    scope.launch { settings.updateRagConfig { it.copy(mmrLambda = mmrLambdaTemp) } }
                                }
                            },
                        )
                    }
                    content(key = "rag_hybrid_bm25") {
                        SettingsSliderRow(
                            icon = MuseIcons.typography,
                            title = stringResource(R.string.settings_rag_hybrid_bm25_weight),
                            value = hybridBm25WeightTemp,
                            valueRange = 0f..2f,
                            steps = 19,
                            valueText = "%.2f".format(hybridBm25WeightTemp),
                            onValueChange = { v -> hybridBm25WeightTemp = v },
                            onValueChangeFinished = {
                                if (hybridBm25WeightTemp != config.hybridBm25Weight) {
                                    scope.launch {
                                        settings.updateRagConfig { it.copy(hybridBm25Weight = hybridBm25WeightTemp) }
                                    }
                                }
                            },
                        )
                    }
                    content(key = "rag_hybrid_vector") {
                        SettingsSliderRow(
                            icon = MuseIcons.atom,
                            title = stringResource(R.string.settings_rag_hybrid_vector_weight),
                            value = hybridVectorWeightTemp,
                            valueRange = 0f..2f,
                            steps = 19,
                            valueText = "%.2f".format(hybridVectorWeightTemp),
                            onValueChange = { v -> hybridVectorWeightTemp = v },
                            onValueChangeFinished = {
                                if (hybridVectorWeightTemp != config.hybridVectorWeight) {
                                    scope.launch {
                                        settings.updateRagConfig { it.copy(hybridVectorWeight = hybridVectorWeightTemp) }
                                    }
                                }
                            },
                        )
                    }
                    switchItem(
                        key = "rag_rerank",
                        title = stringResource(R.string.settings_rag_rerank),
                        checked = config.rerankEnabled,
                        onCheckedChange = { v ->
                            scope.launch { settings.updateRagConfig { it.copy(rerankEnabled = v) } }
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.sort,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                    )
                    content(key = "rag_token_budget") {
                        SettingsSliderRow(
                            icon = MuseIcons.wallet,
                            title = stringResource(R.string.settings_rag_token_budget),
                            value = tokenBudgetTemp.toFloat(),
                            valueRange = 0f..8000f,
                            steps = 79,
                            valueText = if (tokenBudgetTemp == 0) "∞" else "$tokenBudgetTemp",
                            onValueChange = { v -> tokenBudgetTemp = v.roundToInt() },
                            onValueChangeFinished = {
                                if (tokenBudgetTemp != config.tokenBudget) {
                                    scope.launch { settings.updateRagConfig { it.copy(tokenBudget = tokenBudgetTemp) } }
                                }
                            },
                        )
                    }
                }
            }

            // ── 5. 分块参数 ──
            item(key = "rag_chunk_group") {
                CardGroup(title = { Text(stringResource(R.string.settings_rag_chunk_params_section)) }) {
                    content(key = "rag_chunk_size") {
                        SettingsSliderRow(
                            icon = MuseIcons.layoutColumns,
                            title = stringResource(R.string.settings_rag_chunk_size),
                            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Chunking),
                            value = chunkSizeTemp.toFloat(),
                            valueRange = 100f..2000f,
                            steps = 18,
                            valueText = "$chunkSizeTemp",
                            onValueChange = { v -> chunkSizeTemp = v.roundToInt() },
                            onValueChangeFinished = {
                                val size = chunkSizeTemp
                                if (size != config.chunkSize) {
                                    scope.launch {
                                        settings.updateRagConfig { current ->
                                            current.copy(chunkSize = size, chunkOverlap = current.chunkOverlap.coerceAtMost(size - 1))
                                        }
                                    }
                                }
                            },
                        )
                    }
                    content(key = "rag_chunk_overlap") {
                        SettingsSliderRow(
                            icon = MuseIcons.layoutColumns,
                            title = stringResource(R.string.settings_rag_chunk_overlap),
                            value = displayedOverlap.toFloat(),
                            valueRange = 0f..overlapLimit.toFloat(),
                            steps = 19,
                            valueText = "$displayedOverlap",
                            onValueChange = { v -> chunkOverlapTemp = v.roundToInt().coerceIn(0, overlapLimit) },
                            onValueChangeFinished = {
                                val requested = chunkOverlapTemp.coerceIn(0, overlapLimit)
                                if (requested != config.chunkOverlap) {
                                    scope.launch {
                                        settings.updateRagConfig {
                                            it.copy(chunkOverlap = requested.coerceAtMost(ragOverlapLimit(it.chunkSize)))
                                        }
                                    }
                                }
                            },
                        )
                    }
                    switchItem(
                        key = "rag_markdown_aware",
                        title = stringResource(R.string.settings_rag_markdown_aware),
                        checked = config.markdownAware,
                        onCheckedChange = { v ->
                            scope.launch { settings.updateRagConfig { it.copy(markdownAware = v) } }
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.layoutColumns,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                    )
                    switchItem(
                        key = "rag_chunk_by_token",
                        title = stringResource(R.string.settings_rag_chunk_by_token),
                        checked = config.chunkByToken,
                        onCheckedChange = { v ->
                            scope.launch { settings.updateRagConfig { it.copy(chunkByToken = v) } }
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.layoutColumns,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                    )
                }
            }

            // ── 6. 说明 ──
            item(key = "rag_notes_group") {
                CardGroup(title = { Text(stringResource(R.string.settings_rag_notes_section)) }) {
                    content(key = "rag_notes") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_rag_note1),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.settings_rag_note2),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.settings_rag_note3),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class RagSettingsRead(val config: RagConfig?)

private fun CardGroupScope.ui106StudyDisclosure(
    key: String,
    title: String,
    expanded: Boolean,
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit,
) {
    item(
        key = key,
        headlineContent = { Text(title) },
        onClick = { onChange(!expanded) },
        modifier = modifier.semantics {
            if (expanded) {
                collapse {
                    onChange(false)
                    true
                }
            } else {
                expand {
                    onChange(true)
                    true
                }
            }
        },
        trailingContent = {
            Icon(
                if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        },
    )
}

private fun CardGroupScope.selectionOptionItem(
    key: String,
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val cleanSubtitle = subtitle?.takeIf { it.isNotBlank() }
    item(
        key = key,
        onClick = onClick,
        modifier = Modifier.semantics { this.selected = selected },
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        },
        headlineContent = { Text(title) },
        supportingContent = cleanSubtitle?.let { { Text(it) } },
        trailingContent = if (selected) {
            {
                Icon(
                    imageVector = MuseIcons.check,
                    contentDescription = null,
                    tint = MaterialTheme.accentColors.accent,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
        } else {
            null
        },
    )
}

/**
 * 主动解析一次当前实际生效的 embedding 后端，让状态卡不必等第一次检索。
 */
@Suppress("TooGenericExceptionCaught")
private suspend fun resolveActiveBackendQuietly(embeddingService: io.zer0.muse.rag.EmbeddingService, config: RagConfig) {
    try {
        embeddingService.getProvider(config)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(
            "RagSettingsPage",
            "解析 embedding 后端失败(source=${config.embeddingSource}): ${e.message ?: e::class.java.simpleName}",
        )
    }
}

@Composable
internal fun rememberEmbeddingTestState(config: RagConfig, providers: List<ProviderConfig>, activeProviderId: String?) = remember(
    config.embeddingSource,
    config.cloudProviderId,
    config.cloudModel,
    config.localModelPath,
    config.localModelDigest,
    providers,
    activeProviderId,
) { EmbeddingTestState() }

internal class EmbeddingTestState {
    var running by mutableStateOf(false)
    var result by mutableStateOf<TestResult?>(null)
}

@Composable
internal fun rememberRagDraft(saved: String, save: (String) -> Unit): androidx.compose.runtime.MutableState<String?> {
    val draft = remember { mutableStateOf<String?>(null) }
    val latestSave by androidx.compose.runtime.rememberUpdatedState(save)
    val submitted = remember { mutableStateOf<String?>(null) }
    fun flush() {
        val value = draft.value ?: return
        if (value != submitted.value) {
            latestSave(value)
            submitted.value = value
        }
    }
    LaunchedEffect(draft.value, saved) {
        if (draft.value == saved && (submitted.value == null || submitted.value == saved)) {
            draft.value = null
            submitted.value = null
        } else {
            delay(300)
            flush()
        }
    }
    DisposableEffect(Unit) { onDispose { flush() } }
    return draft
}

@Composable
private fun EndpointInputRow(
    title: String,
    value: String,
    placeholder: String = "https://example.com/api/parse",
    secret: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    val draft = rememberRagDraft(value, onValueChange)
    val temp = draft.value ?: value
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
    ) {
        if (secret) {
            MuseSecretTextField(
                value = temp,
                onValueChange = { draft.value = it },
                label = title,
                placeholder = placeholder,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            MuseTextField(
                value = temp,
                onValueChange = { draft.value = it },
                label = { Text(title) },
                placeholder = { Text(placeholder) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Embedding 测试结果（成功/失败 + 可读消息）。 */
internal data class TestResult(val ok: Boolean, val message: String)

internal fun ragOverlapLimit(chunkSize: Int): Int = (chunkSize.coerceAtLeast(1) - 1).coerceAtMost(200)
