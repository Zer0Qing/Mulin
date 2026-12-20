package io.zer0.muse.live

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.ai.core.isToolPkgProvider
import io.zer0.ai.core.parseProviderAddress
import okhttp3.HttpUrl
import okhttp3.Request

internal class LiveModel(val provider: ProviderConfig, val model: Model) {
    val id = "${provider.id.length}:${provider.id}${model.id}"
    val label = "${provider.displayName} · ${model.name.ifBlank { model.id }}"
}

private fun Model.supportsCall(): Boolean {
    if (!supportsStreaming || catalogUnavailable || id.isBlank() || id.any(Char::isISOControl)) return false
    val family = id.substringAfterLast('/').lowercase()
    if (listOf("transcrib", "whisper", "tts", "embedding", "asr").any { it in family }) return false
    return "realtime" in family || ("audio" in inputModalities && "audio" in outputModalities)
}

private fun ProviderConfig.realtimeBase(): HttpUrl? {
    if (type != ProviderType.OPENAI && type != ProviderType.OPENAI_RESPONSES) return null
    val address = parseProviderAddress(resolvedBaseUrl())?.takeIf { it.isHttps } ?: return null
    // A ChatGPT subscription authenticates Responses, not a Realtime WebSocket.
    if (address.host == "chatgpt.com" || address.host.endsWith(".chatgpt.com")) return null
    return address
}

internal fun ProviderConfig.callModels(): List<Model> {
    if (!enabled || hiddenFromSettings || catalogDisabled || isToolPkgProvider || realtimeBase() == null) return emptyList()
    if (models.isEmpty() && LiveProtocol.isOfficialEndpoint(resolvedBaseUrl()) && LIVE_MODEL !in hiddenModelIds) {
        return listOf(Model(id = LIVE_MODEL, providerId = id))
    }
    return models.filter { it.providerId == id && it.id !in hiddenModelIds && it.supportsCall() }.distinctBy { it.id }
}

internal fun ProviderConfig.liveModels(): List<LiveModel> =
    callModels().filter { hasProviderCredentials(it.id) && (apiKey.isNotBlank() || oauthBinding != null) }
        .map { LiveModel(this, it) }

internal fun ProviderConfig.liveRequest(modelId: String): Request? {
    if (apiKey.isBlank() || apiKey.trim().any { it !in '!'..'~' } || !hasProviderCredentials(modelId)) return null
    if (callModels().none { it.id == modelId }) return null
    val base = realtimeBase() ?: return null
    val path = base.encodedPath.trimEnd('/').ifEmpty { "/v1" }
    val endpoint = base.newBuilder()
        .encodedPath(if (path.endsWith("/realtime")) path else "$path/realtime")
        .addQueryParameter("model", modelId)
        .build()
    val request = Request.Builder().url(endpoint).header("Authorization", "Bearer ${apiKey.trim()}")
    val headers = (resolvedSpecific() as? ProviderSpecificConfig.OpenAI)?.customHeaders.orEmpty()
    for ((name, value) in headers) {
        if (name.lowercase() !in setOf("openai-organization", "openai-project", "openai-beta")) continue
        if (value.any { it !in ' '..'~' }) return null
        request.header(name, value)
    }
    return request.build()
}
