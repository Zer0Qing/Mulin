package io.zer0.muse.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.muse.auth.OAuthManager
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.provider.ProviderProbeResult
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal class ProviderEditorSelectionState : ViewModel() {
    var config by mutableStateOf<ProviderConfig?>(null)
    var isNew by mutableStateOf(false)
    var fromPreset by mutableStateOf(false)
}

internal class ProviderEditorDraftState : ViewModel() {
    private var current: ProviderEditorDraft? = null
    val scope get() = viewModelScope

    fun forConfig(config: ProviderConfig, isNew: Boolean): ProviderEditorDraft {
        val existing = current
        if (existing != null && existing.id == config.id) return existing
        existing?.setup?.sync(null)
        return ProviderEditorDraft(config, isNew).also { current = it }
    }

    fun clear() {
        current?.setup?.sync(null)
        current = null
    }

    override fun onCleared() {
        val abandoned = current?.stagedOAuthId
        current = null
        if (abandoned != null) {
            CoroutineScope(Dispatchers.IO + SupervisorJob() + GlobalCoroutineExceptionHandler).launch {
                OAuthManager.revokeStoredToken(abandoned)
            }
        }
    }
}

internal class ProviderEditorDraft(config: ProviderConfig, isNew: Boolean) {
    val id: String = config.id
    val setup = ProviderSetupState()
    var error by mutableStateOf<String?>(null)
    var baseUrl by mutableStateOf(config.baseUrl.ifBlank { if (isNew) "" else config.resolvedBaseUrl() })
    var apiKey by mutableStateOf(config.apiKey)
    var oauthBinding by mutableStateOf(config.oauthBinding)
    var stagedOAuthId by mutableStateOf<String?>(null)
    var hiddenModelIds by mutableStateOf(config.hiddenModelIds)
    var requestPolicy by mutableStateOf(config.requestPolicy.normalized())
    val models = mutableStateListOf<Model>().apply { addAll(config.models) }
    private val gemini = config.resolvedSpecific() as? ProviderSpecificConfig.Gemini
    private val openAI = config.resolvedSpecific() as? ProviderSpecificConfig.OpenAI
    private val custom = config.resolvedSpecific() as? ProviderSpecificConfig.Custom
    var serviceAccountEmail by mutableStateOf(gemini?.serviceAccountEmail.orEmpty())
    var privateKey by mutableStateOf(gemini?.privateKey.orEmpty())
    var openAIHeaders by mutableStateOf(formatCustomHeaders(openAI?.customHeaders.orEmpty()))
    var customHeaders by mutableStateOf(formatCustomHeaders(custom?.customHeaders.orEmpty()))
    var openAIBody by mutableStateOf(formatCustomBody(openAI?.customBody.orEmpty()))
    var customBody by mutableStateOf(formatCustomBody(custom?.customBody.orEmpty()))
}

internal enum class ProviderSetupPicker { TEST, DEFAULT }

internal enum class ProviderSetupAction { DISCOVER, TEST, REFRESH }

internal class ProviderSetupState {
    var saved by mutableStateOf<ProviderConfig?>(null)
    var saving by mutableStateOf(false)
    var exit by mutableStateOf(false)
    var picker by mutableStateOf<ProviderSetupPicker?>(null)
    var action by mutableStateOf<ProviderSetupAction?>(null)
    var result by mutableStateOf<ProviderProbeResult.ReplyCheck?>(null)
    var catalogFailure by mutableStateOf<ProviderProbeFailure?>(null)
    var refreshSavedCatalog by mutableStateOf(false)
    var discovered by mutableStateOf<List<Model>>(emptyList())
    var target by mutableStateOf<Model?>(null)
    var modelStatuses by mutableStateOf<Map<String, ModelTestStatus>>(emptyMap())
    val testingModels = mutableSetOf<String>()

    private var config: ProviderConfig? = null
    var revision = 0L
        private set

    fun sync(updated: ProviderConfig?, preserveFeedback: Boolean = false) {
        if (config == updated) return
        config = updated
        revision++
        if (preserveFeedback) return
        picker = null
        result = null
        catalogFailure = null
        refreshSavedCatalog = false
        discovered = emptyList()
        target = null
        modelStatuses = emptyMap()
    }

    fun isCurrent(expected: ProviderConfig, version: Long): Boolean = config == expected && revision == version
}
