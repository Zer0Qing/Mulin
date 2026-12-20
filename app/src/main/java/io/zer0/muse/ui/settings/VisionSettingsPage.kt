package io.zer0.muse.ui.settings

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.ai.registry.ModelRegistry
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.vision.VisionBridge
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import io.zer0.muse.accessibility.R as AccessibilityR

/**
 * 视觉辅助设置页 — 让纯文本模型通过视觉模型"看到"图片。
 *
 * 配置项:
 *  - 启用/禁用视觉辅助
 *  - 选择用于视觉分析的模型(仅显示支持视觉输入的模型)
 *
 * v1.0.1: 中转站支持改造
 *  - P0: 过滤前调用 [ModelRegistry.enhanceModel] 增强模型能力识别,解决中转站拉取的模型列表
 *    不带 supportsVision/inputModalities 字段导致 UI 看不到视觉模型的问题
 *  - P1: 新增"显示全部模型"开关(中转站高级模式),让用户可手动选择未被识别的视觉模型
 */
@Composable
fun VisionSettingsPage(onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val visionBridge: VisionBridge = koinInject()
    val modelRouter: AgentModelRouter = koinInject()
    val routes by modelRouter.snapshot.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val enabled by settings.visionEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val visionSelection by settings.visionSelectionFlow.collectAsStateWithLifecycle(initialValue = null to null)
    val (visionProviderId, visionModelId) = visionSelection
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var showAllModels by rememberSaveable { mutableStateOf(false) }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    val sampleIndex by rememberSaveable { mutableStateOf(visionProbeSamples.indices.random()) }
    val sample = visionProbeSamples[sampleIndex]
    val toggle = rememberListAction()

    val mainProviderId by settings.activeProviderIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val mainModelId by settings.selectedModelIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val probeScope = key(enabled, visionModelId, visionProviderId, providers, routes, mainProviderId, mainModelId) {
        rememberCoroutineScope()
    }
    var probeState by remember(probeScope) {
        mutableStateOf<Ui106VisionProbeState>(Ui106VisionProbeState.Idle)
    }

    var lastProbeForDevice by remember(probeScope) { mutableStateOf(false) }

    val imageRoute = AgentModelRouter.inspect(
        AgentModelRouter.Role.VISION,
        AgentModelRouter.visionBinding(AgentModelRouter.Binding(), visionProviderId, visionModelId),
        providers,
    ) as? AgentModelRouter.Route.Selected
    val deviceRoute = AgentModelRouter.inspect(
        AgentModelRouter.Role.VISION,
        AgentModelRouter.deviceVisionBinding(routes, providers, mainProviderId, mainModelId),
        providers,
    ) as? AgentModelRouter.Route.Selected

    fun runProbe(deviceControl: Boolean) {
        if (probeState is Ui106VisionProbeState.Running) return
        lastProbeForDevice = deviceControl
        val target = if (deviceControl) deviceRoute else imageRoute
        if (target == null || (!deviceControl && !enabled)) {
            probeState = Ui106VisionProbeState.Failed(context.getString(R.string.agent_route_vision_unavailable))
            return
        }
        probeState = Ui106VisionProbeState.Running(deviceControl)
        val submittedSample = sample
        probeScope.launch {
            val result = resultOf {
                visionBridge.askWithImage(
                    prompt = "What is the dominant color in this image? Reply with only RED, GREEN, or BLUE.",
                    imageBase64 = submittedSample.second,
                    deviceControl = deviceControl,
                )
            }
            probeState = when (result) {
                is Result.Success -> if (matchesVisionProbeColor(result.data, submittedSample.first)) {
                    Ui106VisionProbeState.Success
                } else {
                    Ui106VisionProbeState.Failed(context.getString(R.string.agent_route_probe_wrong_color))
                }
                is Result.Error -> Ui106VisionProbeState.Failed(localizedResources.getString(R.string.settings_provider_probe_failed))
            }
        }
    }

    val selection = rememberListAction()
    val allModelItems = remember(providers) {
        providers.filter { it.enabled }.flatMap { provider ->
            provider.models.filter { provider.hasProviderCredentials(it.id) }.map { model ->
                VisionModelItem(
                    modelId = model.id,
                    modelName = model.name,
                    providerId = provider.id,
                    providerName = provider.displayName,
                    supportsVision = ModelRegistry.enhanceModel(model).supportsVisionInput(),
                )
            }
        }
    }
    val chosen = allModelItems.firstOrNull { it.modelId == visionModelId && it.providerId == visionProviderId }
    val canShowMore = allModelItems.any { !it.supportsVision }
    val visionModels = allModelItems.filter { showAllModels || it.supportsVision }
    val isRunning = probeState is Ui106VisionProbeState.Running

    SettingsSubPageScaffold(
        title = stringResource(R.string.ui106_searchmodel_vision_title),
        onBack = onBack,
    ) {
        item(key = "vision_enable_group") {
            CardGroup {
                switchItem(
                    key = "vision_enabled",
                    title = stringResource(R.string.settings141_scope_vision_enabled),
                    checked = enabled,
                    enabled = !toggle.pending,
                    icon = MuseIcons.eye,
                    onCheckedChange = { value ->
                        toggle.submit(onSuccess = {}) { resultOf { settings.saveVisionEnabled(value) }.isSuccess }
                    },
                )
                if (toggle.pending || toggle.failed) {
                    content(key = "vision_toggle_feedback") {
                        Column(Modifier.padding(MusePaddings.cardInner)) {
                            ListActionFeedback(toggle, R.string.common_save_failed)
                        }
                    }
                }
                if (enabled) {
                    val modelSummary = chosen?.let { "${it.modelName} · ${it.providerName}" }
                        ?: stringResource(
                            if (visionModelId.isNullOrBlank()) R.string.settings_speech_follow_unset
                            else R.string.ui106_searchmodel_vision_unavailable,
                        )
                    navigationItem(
                        key = "vision_models_group",
                        title = stringResource(R.string.settings_vision_model_section),
                        subtitle = modelSummary,
                        onClick = { pickerOpen = true },
                    )
                }
            }
        }
        item(key = "vision_description") {
            val visionPurpose = stringResource(R.string.settings_vision_description)
            val screenDisclosure = stringResource(AccessibilityR.string.device_automation_cloud_vision_disclosure)
            Ui106SearchModelFootnote("$visionPurpose\n\n$screenDisclosure")
        }

        if (enabled) {
            item(key = "vision_probe_group") {
                CardGroup(title = { Text(stringResource(R.string.ui106_searchmodel_vision_test)) }) {
                    content(key = "vision_test_preview") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val bitmap = remember(sample) {
                                val bytes = Base64.decode(sample.second, Base64.DEFAULT)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                            }
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = null,
                                    modifier = Modifier.size(MuseIconSizes.iconEmpty).clip(MuseShapes.small),
                                )
                            } else {
                                Icon(MuseIcons.eye, contentDescription = null)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                Text(stringResource(R.string.ui106_searchmodel_vision_sample), style = MaterialTheme.typography.titleSmall)
                                Ui106SearchModelNote(
                                    if (imageRoute == null) stringResource(R.string.agent_route_vision_unavailable)
                                    else stringResource(
                                        R.string.ui107_searchmodel_vision_target,
                                        imageRoute.provider.displayName,
                                        imageRoute.model.name,
                                    ),
                                )
                            }
                        }
                    }
                    actionItem(
                        key = "vision_probe_run",
                        title = stringResource(R.string.settings_vision_probe_button),
                        loading = (probeState as? Ui106VisionProbeState.Running)?.deviceControl == false,
                        enabled = !isRunning && imageRoute != null,
                        onClick = { runProbe(deviceControl = false) },
                    )
                    if (!lastProbeForDevice && probeState != Ui106VisionProbeState.Idle) {
                        content(key = "vision_model_probe_status") {
                            Ui106VisionProbeStatus(probeState)
                        }
                    }
                }
            }
        }

        item(key = "vision_advanced_group") {
            CardGroup {
                navigationItem(
                    key = "vision_advanced",
                    title = stringResource(R.string.settings_common_advanced),
                    expanded = advancedOpen,
                    onClick = { advancedOpen = !advancedOpen },
                )
                if (advancedOpen) {
                    content(key = "vision_device_target") {
                        Ui106SearchModelNote(
                            if (deviceRoute == null) stringResource(R.string.agent_route_vision_unavailable)
                            else stringResource(
                                R.string.ui107_searchmodel_vision_target,
                                deviceRoute.provider.displayName,
                                deviceRoute.model.name,
                            ),
                            Modifier.padding(MusePaddings.cardInner),
                        )
                    }
                    actionItem(
                        key = "vision_probe_device_route",
                        title = stringResource(R.string.agent_route_probe_device),
                        loading = (probeState as? Ui106VisionProbeState.Running)?.deviceControl == true,
                        enabled = !isRunning && deviceRoute != null,
                        onClick = { runProbe(deviceControl = true) },
                    )
                    if (lastProbeForDevice && probeState != Ui106VisionProbeState.Idle) {
                        content(key = "vision_device_probe_status") { Ui106VisionProbeStatus(probeState) }
                    }
                }
            }
        }
    }

    if (enabled && pickerOpen) {
        MuseSelectionSheet(
            title = stringResource(R.string.settings_vision_model_section),
            onDismissRequest = { pickerOpen = false },
            scrollContent = false,
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                if (selection.pending || selection.failed) {
                    item(key = "save_feedback") { ListActionFeedback(selection, R.string.common_save_failed) }
                }
                if (visionModels.isEmpty()) {
                    item(key = "no_models") { Ui106SearchModelNote(stringResource(R.string.settings141_scope_vision_missing)) }
                }
                if (canShowMore) {
                    item(key = "vision_show_all") {
                        CardGroup {
                            switchItem(
                                key = "vision_show_all",
                                title = stringResource(R.string.settings_vision_show_all_models),
                                checked = showAllModels,
                                onCheckedChange = { showAllModels = it },
                            )
                        }
                    }
                }
                items(visionModels, key = { "model_${it.providerId}_${it.modelId}" }) { model ->
                    MuseChoiceRow(
                        title = model.modelName,
                        supportingText = if (model.supportsVision) {
                            model.providerName
                        } else {
                            "${model.providerName} · ${stringResource(R.string.settings_vision_manual_selected)}"
                        },
                        modifier = Modifier.fillMaxWidth(),
                        selected = model == chosen,
                        enabled = !selection.pending,
                        onClick = {
                            selection.submit(onSuccess = { pickerOpen = false }) {
                                resultOf { settings.saveVisionModel(model.providerId, model.modelId) }.isSuccess
                            }
                        },
                    )
                }
            }
        }
    }
}

/** 视觉模型选项数据类。 */
private data class VisionModelItem(
    val modelId: String,
    val modelName: String,
    val providerId: String,
    val providerName: String,
    /** v1.0.1 (P0): 是否被 enhanceModel 识别为视觉模型(用于决定是否标记"手动选择") */
    val supportsVision: Boolean = false,
)

// Solid color samples let the connection check verify the image was actually used.
private val visionProbeSamples = listOf(
    "red" to "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAIAAABt+uBvAAAAj0lEQVR42u3QMQ0AAAgDsGngwb87ZOCAk6tJFTRTzSEKBAkSJEiQIEGCECRIkCBBggQJQpAgQYIECRIkCEGCBAkSJEiQIEEIEiRIkCBBggQhSJAgQYIECRKEIEGCBAkSJEiQIAQJEiRIkCBBghAkSJAgQYIECUKQIEGCBAkSJEgQggQJEiRIkCBBCBIk6M8CfZ5mO+a8BgsAAAAASUVORK5CYII=",
    "green" to "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAIAAABt+uBvAAAAjklEQVR42u3QMQ0AAAgDsCnADsrxhwNOriZV0NQ0hygQJEiQIEGCBAlCkCBBggQJEiQIQYIECRIkSJAgBAkSJEiQIEGCBCFIkCBBggQJEoQgQYIECRIkSBCCBAkSJEiQIEGCECRIkCBBggQJQpAgQYIECRIkCEGCBAkSJEiQIEEIEiRIkCBBggQhSJCgPwvN/yoOQKYzUAAAAABJRU5ErkJggg==",
    "blue" to "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAIAAABt+uBvAAAAj0lEQVR42u3QMQ0AAAgDsBnBEf4tYAMHnFxNqqCpHg5RIEiQIEGCBAkShCBBggQJEiRIEIIECRIkSJAgQQgSJEiQIEGCBAlCkCBBggQJEiQIQYIECRIkSJAgBAkSJEiQIEGCBCFIkCBBggQJEoQgQYIECRIkSBCCBAkSJEiQIEGCECRIkCBBggQJQpAgQX8WEOpCwpN7RSIAAAAASUVORK5CYII=",
)

internal fun matchesVisionProbeColor(answer: String, expected: String): Boolean =
    answer.trim().trim('`', '*', '_', '.', '!', '"', '\'').trim().equals(expected, ignoreCase = true)
