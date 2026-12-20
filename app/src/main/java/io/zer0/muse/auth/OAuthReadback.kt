package io.zer0.muse.auth

/** A decrypted local record does not prove remote access. */
internal enum class OAuthReadback(val description: String) {
    UNAVAILABLE("本机凭据库不可用"),
    CHANGED("授权已变更"),
    MISSING("未读取到本机授权"),
    EXPIRED("本机授权已过期"),
    UNKNOWN_EXPIRY("本机授权可读取，有效期未知"),
    PRESENT("本机授权可读取，服务状态待核实"),
}

internal fun oauthReadback(bundle: TokenBundle?, current: Boolean, now: Long): OAuthReadback = when {
    !current -> OAuthReadback.CHANGED
    bundle == null || bundle.accessToken.isBlank() -> OAuthReadback.MISSING
    bundle.expiresAt == 0L -> OAuthReadback.UNKNOWN_EXPIRY
    bundle.expiresAt <= now -> OAuthReadback.EXPIRED
    else -> OAuthReadback.PRESENT
}

/** Under the store lock. A failed preferences commit can still change the in-process value. */
internal fun confirmOAuthWrite(
    expected: TokenBundle,
    commit: () -> Boolean,
    reopen: () -> TokenBundle?,
    rollback: () -> Boolean,
): Boolean {
    var accepted = false
    try {
        accepted = commit() && reopen() == expected
        return accepted
    } finally {
        if (!accepted) check(rollback()) { "OAuth rollback failed" }
    }
}
