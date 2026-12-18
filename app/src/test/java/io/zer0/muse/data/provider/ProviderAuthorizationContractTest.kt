package io.zer0.muse.data.provider

import io.zer0.ai.core.OAuthConfig
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderOAuthBinding
import io.zer0.ai.core.ProviderType
import io.zer0.muse.auth.TokenBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderAuthorizationContractTest {
    private val oauth = OAuthConfig(
        authorizeUrl = "https://auth.example.test/authorize",
        tokenUrl = "https://auth.example.test/token",
        clientId = "client",
        scope = "chat",
    )

    @Test
    fun `oauth binding reports source expiry and scope on this device`() {
        val now = 10_000L
        val config = ProviderConfig(
            id = "p1",
            displayName = "P1",
            type = ProviderType.OPENAI,
            baseUrl = "https://api.example.test/v1",
            oauthConfig = oauth,
            oauthBinding = ProviderOAuthBinding("cred-1", "fp"),
        )
        val summary = summarizeProviderAuthorization(
            config = config,
            token = TokenBundle(accessToken = "a", expiresAt = now + 5_000L, scope = "chat.read"),
            now = now,
            deviceLabel = "本机",
        )
        assertEquals(ProviderAuthSource.OAUTH, summary.source)
        assertEquals(ProviderCredentialValidity.VALID, summary.validity)
        assertEquals(now + 5_000L, summary.expiresAtMillis)
        assertEquals("chat.read", summary.scope)
        assertEquals("本机", summary.deviceLabel)
        assertEquals(true, summary.effectiveScopeOnThisDevice)
    }

    @Test
    fun `expired token and missing token are distinguished`() {
        val now = 10_000L
        val config = ProviderConfig(
            id = "p1",
            displayName = "P1",
            type = ProviderType.OPENAI,
            baseUrl = "https://api.example.test/v1",
            oauthConfig = oauth,
            oauthBinding = ProviderOAuthBinding("cred-1", "fp"),
        )
        val expired = summarizeProviderAuthorization(config, TokenBundle("a", expiresAt = now - 1L), now, "dev")
        assertEquals(ProviderCredentialValidity.EXPIRED, expired.validity)
        val unknown = summarizeProviderAuthorization(config, null, now, "dev")
        assertEquals(ProviderCredentialValidity.UNKNOWN, unknown.validity)
        assertEquals("chat", unknown.scope)
    }

    @Test
    fun `api key and keyless and missing credentials are separate sources`() {
        val apiKeyConfig = ProviderConfig(
            id = "p1",
            displayName = "P1",
            type = ProviderType.OPENAI,
            baseUrl = "https://api.example.test/v1",
            apiKey = "secret",
        )
        assertEquals(ProviderAuthSource.API_KEY, summarizeProviderAuthorization(apiKeyConfig, null, 1L, "dev").source)

        val keyless = apiKeyConfig.copy(apiKey = "", allowMissingApiKey = true)
        assertEquals(ProviderAuthSource.KEYLESS, summarizeProviderAuthorization(keyless, null, 1L, "dev").source)

        val none = apiKeyConfig.copy(apiKey = "")
        val summary = summarizeProviderAuthorization(none, null, 1L, "dev")
        assertEquals(ProviderAuthSource.NONE, summary.source)
        assertEquals(ProviderCredentialValidity.MISSING, summary.validity)
    }

    @Test
    fun `failed save keeps the previously stored configuration effective`() {
        val stored = ProviderConfig(
            id = "p1",
            displayName = "P1",
            type = ProviderType.OPENAI,
            baseUrl = "https://api.example.test/v1",
            apiKey = "old-key",
        )
        val edited = stored.copy(baseUrl = "https://api2.example.test/v1", apiKey = "new-key")

        val failed = decideProviderSaveOutcome(edited, previous = stored, saved = false, failureReason = "write failed")
        assertFalse(failed.appliedToStoredConfig)
        assertTrue(failed.keepsPreviousConfig)
        assertEquals("p1", failed.effectiveProviderId)
        assertEquals("write failed", failed.failureReason)

        val applied = decideProviderSaveOutcome(edited, previous = stored, saved = true)
        assertTrue(applied.appliedToStoredConfig)
        assertFalse(applied.keepsPreviousConfig)
        assertNull(applied.failureReason)

        val firstSaveFailed = decideProviderSaveOutcome(edited, previous = null, saved = false)
        assertFalse(firstSaveFailed.appliedToStoredConfig)
        assertFalse(firstSaveFailed.keepsPreviousConfig)
    }

    @Test
    fun `late oauth callback is discarded after revoke account switch or newer attempt`() {
        assertEquals(
            OAuthAttemptDecision.APPLY,
            decideOAuthAttempt("attempt-2", activeAttemptId = "attempt-2", attemptEpoch = 3, currentEpoch = 3),
        )
        // 回调迟到：当前尝试已被清空（撤销/离页）
        assertEquals(
            OAuthAttemptDecision.DISCARD_LATE,
            decideOAuthAttempt("attempt-1", activeAttemptId = null, attemptEpoch = 1, currentEpoch = 1),
        )
        // 切账号：已切到更新的尝试
        assertEquals(
            OAuthAttemptDecision.DISCARD_LATE,
            decideOAuthAttempt("attempt-1", activeAttemptId = "attempt-2", attemptEpoch = 1, currentEpoch = 1),
        )
        // 撤销后再试：代际已递增，旧尝试结果不能覆盖新配置
        assertEquals(
            OAuthAttemptDecision.DISCARD_LATE,
            decideOAuthAttempt("attempt-1", activeAttemptId = "attempt-1", attemptEpoch = 1, currentEpoch = 2),
        )
        assertEquals(
            OAuthAttemptDecision.DISCARD_LATE,
            decideOAuthAttempt("", activeAttemptId = "", attemptEpoch = 0, currentEpoch = 0),
        )
    }
}
