package io.zer0.muse.data

import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

internal fun ProviderConfig.withoutDeviceAuthorization(): ProviderConfig {
    val reference = toolPkg
    return when {
        reference != null -> copy(apiKey = "", oauthBinding = null, toolPkg = reference.copy(consentId = ""))
        oauthConfig == null -> copy(oauthBinding = null)
        else -> copy(apiKey = "", oauthBinding = null)
    }
}

internal suspend fun ProviderConfig.encryptProviderSecrets(): ProviderConfig = protectProviderSecrets(true)
internal suspend fun ProviderConfig.decryptProviderSecrets(strict: Boolean = false): ProviderConfig = protectProviderSecrets(false, strict)

private const val ENCRYPTED_JSON = "provider_json:"

private suspend fun ProviderConfig.protectProviderSecrets(encrypt: Boolean, strict: Boolean = false): ProviderConfig {
    suspend fun protect(value: String): String = when {
        encrypt -> SecureKeyStore.encrypt(value)
        strict -> checkNotNull(SecureKeyStore.decryptOrNull(value))
        else -> SecureKeyStore.decrypt(value)
    }

    suspend fun protectHeaders(headers: Map<String, String>): Map<String, String> = headers.mapValues { (_, value) -> protect(value) }

    suspend fun protectBody(body: Map<String, JsonElement>): Map<String, JsonElement> = body.mapValues { (_, value) ->
        val wrapped = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.startsWith(ENCRYPTED_JSON) }
        if (encrypt) {
            if (wrapped == null) JsonPrimitive(ENCRYPTED_JSON + protect(value.toString())) else value
        } else if (wrapped == null) {
            value
        } else {
            val decoded = protect(wrapped.removePrefix(ENCRYPTED_JSON))
            if (decoded.isBlank()) kotlinx.serialization.json.JsonNull else AppJson.parseToJsonElement(decoded)
        }
    }

    val protectedOptions = when (val options = specific) {
        is ProviderSpecificConfig.OpenAI -> options.copy(
            customHeaders = protectHeaders(options.customHeaders),
            customBody = protectBody(options.customBody),
        )
        is ProviderSpecificConfig.Custom -> options.copy(
            customHeaders = protectHeaders(options.customHeaders),
            customBody = protectBody(options.customBody),
            requestTemplate = protect(options.requestTemplate),
        )
        is ProviderSpecificConfig.Gemini -> options.copy(privateKey = protect(options.privateKey))
        is ProviderSpecificConfig.Anthropic, null -> options
    }
    return copy(
        apiKey = protect(apiKey),
        specific = protectedOptions,
        oauthConfig = oauthConfig?.let { config -> config.copy(clientSecret = config.clientSecret?.let { protect(it) }) },
    )
}
