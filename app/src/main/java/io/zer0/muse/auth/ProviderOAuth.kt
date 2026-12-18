package io.zer0.muse.auth

import android.app.Activity
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderOAuthBinding
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.oauthTargetFingerprint
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val providerAuthorization = Mutex()

internal suspend fun authorizeProvider(config: ProviderConfig, activity: Activity?, credentialId: String): ProviderOAuthBinding =
    providerAuthorization.withLock {
        val oauth = requireNotNull(config.oauthConfig)
        val fingerprint = requireNotNull(config.oauthTargetFingerprint())
        var completed = false
        try {
            if (oauth.deviceCodeUrl.isNullOrBlank()) {
                OAuthManager.launchAuthorizationCodeFlow(requireNotNull(activity), oauth, credentialId).getOrThrow()
            } else {
                OAuthManager.launchDeviceFlow(oauth, credentialId).getOrThrow()
            }
            check(OAuthManager.getStoredToken(credentialId) != null) { "The authorization could not be saved." }
            completed = true
            ProviderOAuthBinding(credentialId, fingerprint)
        } finally {
            if (!completed) withContext(NonCancellable) { OAuthManager.revokeStoredToken(credentialId) }
            OAuthManager.resetState()
        }
    }

internal suspend fun prepareProviderOAuth(config: ProviderConfig): ProviderConfig {
    val binding = config.oauthBinding ?: return config
    val oauth = requireNotNull(config.oauthConfig)
    check(binding.targetFingerprint == config.oauthTargetFingerprint()) {
        "The service address changed. Sign in again."
    }
    val key = OAuthManager.refreshTokenIfNeeded(binding.credentialId, oauth).getOrThrow()
    val options = config.resolvedSpecific()
    val withAccount = if (options is ProviderSpecificConfig.OpenAI && options.responsesPath.endsWith("/codex/responses")) {
        val token = OAuthManager.getStoredToken(binding.credentialId)
        val account = parseChatGptAccountId(token?.idToken) ?: parseChatGptAccountId(key)
        check(!account.isNullOrBlank()) { "Sign in again to authorize this account." }
        options.copy(customHeaders = options.customHeaders + mapOf("ChatGPT-Account-ID" to account, "originator" to "muse"))
    } else {
        options
    }
    return config.copy(apiKey = key, specific = withAccount)
}
