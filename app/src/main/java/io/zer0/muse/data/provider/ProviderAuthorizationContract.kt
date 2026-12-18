package io.zer0.muse.data.provider

import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.auth.TokenBundle

/** 该供应商配置当前使用的授权来源。 */
internal enum class ProviderAuthSource { OAUTH, API_KEY, KEYLESS, NONE }

/** 已保存凭据的有效期状态。 */
internal enum class ProviderCredentialValidity { VALID, EXPIRED, UNKNOWN, MISSING }

/**
 * 供应商页展示的连接配置回执：区分保存位置（当前设备）、授权来源、有效期与生效范围，
 * 不把"已保存草稿"说成"已经请求成功"。
 */
internal data class ProviderAuthorizationSummary(
    val deviceLabel: String,
    val source: ProviderAuthSource,
    val expiresAtMillis: Long?,
    val validity: ProviderCredentialValidity,
    val scope: String,
    val effectiveScopeOnThisDevice: Boolean,
)

/** 根据已保存的供应商配置与本地 OAuth 凭据生成展示摘要。 */
internal fun summarizeProviderAuthorization(
    config: ProviderConfig,
    token: TokenBundle?,
    now: Long,
    deviceLabel: String,
): ProviderAuthorizationSummary {
    val oauthConfigured = config.oauthConfig != null
    val oauthPresent = config.oauthBinding != null || (oauthConfigured && config.apiKey.isNotBlank())
    val source = when {
        oauthPresent -> ProviderAuthSource.OAUTH
        config.allowMissingApiKey && config.apiKey.isBlank() && config.oauthBinding == null -> ProviderAuthSource.KEYLESS
        config.hasProviderCredentials() -> ProviderAuthSource.API_KEY
        oauthConfigured -> ProviderAuthSource.OAUTH
        else -> ProviderAuthSource.NONE
    }
    val expiresAt = token?.expiresAt?.takeIf { it > 0L }
    val validity = when {
        source == ProviderAuthSource.NONE -> ProviderCredentialValidity.MISSING
        source == ProviderAuthSource.OAUTH || expiresAt != null -> when {
            expiresAt == null -> ProviderCredentialValidity.UNKNOWN
            expiresAt <= now -> ProviderCredentialValidity.EXPIRED
            else -> ProviderCredentialValidity.VALID
        }
        else -> ProviderCredentialValidity.VALID
    }
    val scope = token?.scope?.takeIf(String::isNotBlank)
        ?: config.oauthConfig?.scope?.takeIf(String::isNotBlank).orEmpty()
    return ProviderAuthorizationSummary(
        deviceLabel = deviceLabel,
        source = source,
        expiresAtMillis = expiresAt,
        validity = validity,
        scope = scope,
        effectiveScopeOnThisDevice = true,
    )
}

internal enum class OAuthAttemptDecision { APPLY, DISCARD_LATE }

/** 一次配置保存尝试的结果回执。 */
internal data class ProviderSaveReceipt(
    val appliedToStoredConfig: Boolean,
    val keepsPreviousConfig: Boolean,
    val effectiveProviderId: String,
    val failureReason: String?,
)

/**
 * 保存失败时保留原有可用配置：只有真正写入存储才算生效；
 * 失败后生效配置仍是上一次已保存的配置，编辑器里的草稿与暂存凭据不当作生效。
 */
internal fun decideProviderSaveOutcome(
    attempted: ProviderConfig,
    previous: ProviderConfig?,
    saved: Boolean,
    failureReason: String? = null,
): ProviderSaveReceipt = if (saved) {
    ProviderSaveReceipt(
        appliedToStoredConfig = true,
        keepsPreviousConfig = false,
        effectiveProviderId = attempted.id,
        failureReason = null,
    )
} else {
    ProviderSaveReceipt(
        appliedToStoredConfig = false,
        keepsPreviousConfig = previous != null,
        effectiveProviderId = previous?.id ?: attempted.id,
        failureReason = failureReason?.takeIf(String::isNotBlank),
    )
}

/**
 * 授权回调迟到 / 切换账号 / 撤销后再试的闸门：
 * 只有尝试号仍是当前尝试且授权代际(fingerprint/撤销/换目标都会递增)未变时才允许写回新配置。
 */
internal fun decideOAuthAttempt(
    attemptId: String,
    activeAttemptId: String?,
    attemptEpoch: Int,
    currentEpoch: Int,
): OAuthAttemptDecision = if (
    attemptId.isNotBlank() && attemptId == activeAttemptId && attemptEpoch == currentEpoch
) {
    OAuthAttemptDecision.APPLY
} else {
    OAuthAttemptDecision.DISCARD_LATE
}
