package io.zer0.ai.core

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

@Serializable
data class ProviderOAuthBinding(val credentialId: String, val targetFingerprint: String)

fun parseProviderAddress(value: String): HttpUrl? = value.trim().toHttpUrlOrNull()?.takeIf {
    it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
}

fun ProviderConfig.isDispatchedProvider(): Boolean =
    FreeModelConfig.isFreeProvider(id, baseUrl, apiKey, hiddenFromSettings)

fun ProviderConfig.hasProviderCredentials(modelId: String? = null): Boolean {
    if (parseProviderAddress(resolvedBaseUrl()) == null) return false
    if (oauthConfig != null) {
        val binding = oauthBinding
        return if (binding == null) apiKey.isNotBlank() else binding.targetFingerprint == oauthTargetFingerprint()
    }
    val gemini = resolvedSpecific() as? ProviderSpecificConfig.Gemini
    if (gemini?.useVertexAI == true) {
        if (!gemini.useServiceAccount) return apiKey.isNotBlank()
        return gemini.projectId.isNotBlank() && gemini.location.isNotBlank() &&
            gemini.serviceAccountEmail.isNotBlank() && gemini.privateKey.isNotBlank()
    }
    if (isDispatchedProvider()) {
        return if (modelId == null) FreeModelConfig.isFallbackKeyAvailable()
        else FreeModelConfig.resolveApiKey(id, baseUrl, modelId, apiKey, hiddenFromSettings) != null
    }
    return apiKey.isNotBlank() || allowMissingApiKey
}

fun ProviderConfig.credentialDestinationEquals(other: ProviderConfig): Boolean {
    val current = parseProviderAddress(resolvedBaseUrl()) ?: return false
    val previous = parseProviderAddress(other.resolvedBaseUrl()) ?: return false
    val vertex = (resolvedSpecific() as? ProviderSpecificConfig.Gemini)?.takeIf { it.useVertexAI }
    val oldVertex = (other.resolvedSpecific() as? ProviderSpecificConfig.Gemini)?.takeIf { it.useVertexAI }
    return current.scheme == previous.scheme && current.host == previous.host && current.port == previous.port &&
        type == other.type && vertex?.projectId == oldVertex?.projectId && vertex?.location == oldVertex?.location &&
        (vertex == null) == (oldVertex == null)
}

fun ProviderConfig.oauthTargetFingerprint(): String? {
    val oauth = oauthConfig ?: return null
    val target = parseProviderAddress(resolvedBaseUrl()) ?: return null
    val settings = resolvedSpecific()
    val path = when (settings) {
        is ProviderSpecificConfig.OpenAI -> if (settings.useResponseApi) settings.responsesPath else settings.chatCompletionsPath
        is ProviderSpecificConfig.Anthropic -> settings.messagesPath
        is ProviderSpecificConfig.Gemini -> settings.generatePath
        is ProviderSpecificConfig.Custom -> settings.chatCompletionsPath
    }
    val identity = listOf(target.toString().trimEnd('/'), type.name, path, oauth.clientId, oauth.tokenUrl)
    return MessageDigest.getInstance("SHA-256").digest(identity.joinToString("\u0000").encodeToByteArray())
        .joinToString("") { "%02x".format(it) }
}
