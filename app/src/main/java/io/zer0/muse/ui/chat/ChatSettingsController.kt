package io.zer0.muse.ui.chat

import android.content.Context
import io.zer0.muse.data.provider.ProviderModelFetcher
import io.zer0.muse.ui.settings.messageRes
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.image.ImageGenParams
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.web.WebSearchMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * v1.x: 从 ChatViewModel 抽离的聊天级设置 Controller。
 *
 * 职责:侧栏开合、绘图模式、绘图参数、上游模型拉取、工具模型、一次性 toast 清空。
 * (provider/模型"切换"方法 setActiveProvider/setSelectedModel 依赖会话级 override map,
 * 后续随 override map 一并迁入。)
 */
@Suppress("TooManyFunctions")
class ChatSettingsController(
    private val accessor: ChatStateAccessor,
    private val settings: SettingsRepository,
    private val appContext: Context,
    private val selectionStore: SessionModelSelectionStore,
) {

    private val webSearchWriteMutex = Mutex()

    /** 切换侧栏开合。 */
    fun toggleDrawer(open: Boolean) {
        accessor.update { it.copy(isDrawerOpen = open) }
    }

    /** P5-G: 切换绘图模式。开启后输入栏 placeholder 变化,send 走 ImageService。 */
    fun toggleDrawMode() {
        if (accessor.snapshot.isStreaming) return
        val newMode = !accessor.snapshot.isDrawMode
        accessor.update {
            it.copy(
                isDrawMode = newMode,
                // 退出绘图模式时清空临时参考图
                imageGenParams = if (!newMode) {
                    it.imageGenParams.copy(referenceImageUri = null)
                } else {
                    it.imageGenParams
                },
            )
        }
    }

    /** v0.34: 更新当前绘图参数(可临时覆盖设置默认值)。 */
    fun updateImageGenParams(params: ImageGenParams) {
        accessor.update { it.copy(imageGenParams = params) }
    }

    /** 切换激活 Provider;写入会话级 override、清空旧模型、必要时触发 /models 拉取。 */
    fun setActiveProvider(providerId: String) {
        if (accessor.snapshot.isStreaming) return
        val st = accessor.snapshot
        val sessionId = (if (st.isAgentMode) st.agentSessionId else st.currentSessionId) ?: return
        accessor.coroutineScope.launch {
            val defaultModelId = accessor.snapshot.providers.firstOrNull { it.id == providerId }
                ?.models?.firstOrNull()?.id
            selectionStore.setProviderOverride(sessionId, providerId)
            selectionStore.setModelOverride(sessionId, if (defaultModelId.isNullOrBlank()) null else defaultModelId)
            settings.saveSessionModelPair(sessionId, providerId, defaultModelId)
            accessor.update { it.copy(activeProviderId = providerId, selectedModelId = defaultModelId) }
        }
    }

    /** 选择当前 Provider 的具体模型;传 null 清空,回退 Provider 首模型。 */
    fun setSelectedModel(modelId: String?, providerId: String? = accessor.snapshot.activeProviderId) {
        if (accessor.snapshot.isStreaming) return
        val st = accessor.snapshot
        val sessionId = (if (st.isAgentMode) st.agentSessionId else st.currentSessionId) ?: return
        accessor.coroutineScope.launch {
            val prev = accessor.snapshot
            val resolvedModelId = modelId ?: accessor.snapshot.providers
                .firstOrNull { it.id == providerId }
                ?.models?.firstOrNull()?.id
            selectionStore.setModelOverride(sessionId, if (resolvedModelId.isNullOrBlank()) null else resolvedModelId)
            selectionStore.setProviderOverride(sessionId, if (providerId.isNullOrBlank()) null else providerId)
            settings.saveSessionModelPair(sessionId, providerId, resolvedModelId)
            accessor.update {
                it.copy(
                    activeProviderId = providerId,
                    selectedModelId = resolvedModelId,
                    toast = if (resolvedModelId != null &&
                        (resolvedModelId != prev.selectedModelId || providerId != prev.activeProviderId)
                    ) {
                        appContext.getString(R.string.err_chat_model_switched_toast)
                    } else {
                        it.toast
                    },
                )
            }
        }
    }

    /**
     * v1.22: 手动/自动拉取指定 Provider 的上游模型列表。
     * 拉取成功后更新 ProviderConfig.models 并持久化,失败写入 fetchModelsError。
     */
    fun refreshModels(providerId: String) {
        if (accessor.snapshot.isFetchingModels) return
        val provider = accessor.snapshot.providers.firstOrNull { it.id == providerId } ?: return
        accessor.coroutineScope.launch {
            accessor.update { it.copy(isFetchingModels = true, fetchModelsError = null) }
            try {
                when (val result = ProviderModelFetcher.fetch(provider, forceFresh = true)) {
                    is ProviderModelFetcher.Outcome.Success -> settings.mergeDiscoveredModels(provider, result.models)
                    is ProviderModelFetcher.Outcome.Failure ->
                        accessor.update { it.copy(fetchModelsError = appContext.getString(result.reason.messageRes())) }
                }
            } finally {
                accessor.update { it.copy(isFetchingModels = false) }
            }
        }
    }

    /** v1.60-A: 设置工具模型(null 清除,沿用主对话模型)。 */
    fun setToolModel(modelId: String?) {
        accessor.coroutineScope.launch {
            settings.saveToolModel(modelId)
        }
    }

    /** v0.39: 切换深度思考开关(仅运行时状态,不持久化,下次进入会话恢复助手默认)。 */
    fun toggleDeepThinking() {
        accessor.update { it.copy(deepThinkingEnabled = !it.deepThinkingEnabled) }
    }

    /** v0.51: 清空一次性 toast(Toast 弹出后由 UI 立即调用,避免重组时重复弹)。 */
    fun clearToast() {
        accessor.update { it.copy(toast = null) }
    }

    fun toggleWebSearch() = setWebSearchEnabled(!accessor.snapshot.webSearchEnabled)

    fun setWebSearchEnabled(enabled: Boolean) {
        accessor.coroutineScope.launch {
            webSearchWriteMutex.withLock {
                val config = accessor.snapshot.webSearchConfig
                if (enabled == (config.enabled && config.mode != WebSearchMode.OFF)) return@withLock
                val mode = when {
                    !enabled -> WebSearchMode.OFF
                    config.mode == WebSearchMode.OFF -> WebSearchMode.AUTO
                    else -> config.mode
                }
                val updated = config.copy(enabled = enabled, mode = mode)
                val saved = resultOf { settings.saveWebSearchConfig(updated) }
                    .onError { _, error -> Logger.w("ChatSettings", "Could not save the web search setting", error) }
                if (saved.isSuccess) {
                    accessor.update { it.copy(webSearchEnabled = enabled, webSearchConfig = updated) }
                } else {
                    accessor.update { it.copy(toast = appContext.getString(R.string.common_save_failed)) }
                }
            }
        }
    }


}
