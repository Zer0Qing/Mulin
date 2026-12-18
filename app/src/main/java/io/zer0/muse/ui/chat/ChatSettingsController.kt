package io.zer0.muse.ui.chat

import android.content.Context
import io.zer0.ai.core.ModelReference
import io.zer0.ai.image.ImageGenParams
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.provider.ProviderModelFetcher
import io.zer0.muse.ui.settings.messageRes
import io.zer0.muse.web.WebSearchMode
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

    private val modelWriteMutex = Mutex()

    fun setActiveProvider(providerId: String) {
        saveModelSelection(null, providerId, notify = false)
    }

    fun setSelectedModel(modelId: String?, providerId: String? = accessor.snapshot.activeProviderId) {
        saveModelSelection(modelId, providerId, notify = true)
    }

    internal suspend fun saveExactSessionModel(
        sessionId: String,
        model: ModelReference,
        canSave: suspend () -> Boolean,
    ): Boolean = modelWriteMutex.withLock {
        if (!canSave()) return@withLock false
        settings.saveSessionModelPair(sessionId, model.providerId, model.modelId)
        selectionStore.setProviderOverride(sessionId, model.providerId)
        selectionStore.setModelOverride(sessionId, model.modelId)
        accessor.update { current ->
            if (current.isSwitchingSession || effectiveChatSessionId(current) != sessionId) current
            else current.copy(activeProviderId = model.providerId, selectedModelId = model.modelId)
        }
        true
    }

    private fun saveModelSelection(modelId: String?, providerId: String?, notify: Boolean) {
        val previous = accessor.snapshot
        if (previous.isStreaming || previous.isSwitchingSession) return
        val sessionId = effectiveChatSessionId(previous) ?: return
        val provider = providerId?.let { id -> previous.providers.firstOrNull { it.id == id && it.enabled } ?: return }
        val choices = provider?.models.orEmpty().filter { !it.catalogUnavailable && it.id !in provider?.hiddenModelIds.orEmpty() }
        if (modelId != null && choices.none { it.id == modelId }) return
        val resolved = modelId ?: choices.firstOrNull()?.id
        val changed = resolved != previous.selectedModelId || providerId != previous.activeProviderId
        accessor.coroutineScope.launch {
            modelWriteMutex.withLock {
                val saved = resultOf { settings.saveSessionModelPair(sessionId, providerId, resolved) }
                    .onError { _, error -> Logger.w("ChatVM", "Could not save model selection", error) }
                if (saved.isSuccess) {
                    selectionStore.setProviderOverride(sessionId, providerId?.takeIf(String::isNotBlank))
                    selectionStore.setModelOverride(sessionId, resolved?.takeIf(String::isNotBlank))
                }
                accessor.update { current ->
                    if (current.isSwitchingSession || effectiveChatSessionId(current) != sessionId) return@update current
                    if (!saved.isSuccess) return@update current.copy(toast = appContext.getString(R.string.common_save_failed))
                    current.copy(
                        activeProviderId = providerId,
                        selectedModelId = resolved,
                        toast = if (notify && changed && resolved != null) {
                            val oldProvider = previous.providers.firstOrNull { it.id == previous.activeProviderId }
                            val oldModel = oldProvider?.models?.firstOrNull { it.id == previous.selectedModelId }
                            val oldLabel = oldModel?.name?.ifBlank { oldModel.id } ?: previous.selectedModelId.orEmpty()
                            val newLabel = choices.firstOrNull { it.id == resolved }?.let { it.name.ifBlank { it.id } } ?: resolved
                            appContext.getString(R.string.audit11_model_saved_pending_toast, newLabel, oldLabel)
                        } else {
                            current.toast
                        },
                    )
                }
            }
        }
    }

    /**
     * v1.22: 手动/自动拉取指定 Provider 的上游模型列表。
     * 拉取成功后更新 ProviderConfig.models 并持久化,失败写入 fetchModelsError。
     */
    fun refreshModels(providerId: String) {
        if (accessor.snapshot.isFetchingModels) return
        val provider = accessor.snapshot.providers.firstOrNull { it.id == providerId && it.enabled } ?: return
        accessor.coroutineScope.launch {
            accessor.update { it.copy(isFetchingModels = true, fetchModelsError = null) }
            try {
                when (val result = ProviderModelFetcher.fetch(provider, forceFresh = true)) {
                    is ProviderModelFetcher.Outcome.Success -> {
                        if (resultOf { settings.mergeDiscoveredModels(provider, result.models) }.getOrNull() == null) {
                            accessor.update { it.copy(fetchModelsError = appContext.getString(R.string.common_save_failed)) }
                        }
                    }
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
                var updated = config.copy(enabled = enabled, mode = mode)
                val saved = resultOf {
                    settings.updateWebSearchConfig { current ->
                        val selected = current.mode.takeUnless { it == WebSearchMode.OFF } ?: WebSearchMode.AUTO
                        current.copy(enabled = enabled, mode = if (enabled) selected else WebSearchMode.OFF)
                            .also { updated = it }
                    }
                }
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
