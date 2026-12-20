package io.zer0.muse.auth

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthReadbackTest {
    private val sample = TokenBundle("TEST-" + UUID.randomUUID(), expiresAt = 50L)

    @Test
    fun failedCommitEmptyOrWrongReopenMustRollBack() {
        var restored = 0
        fun attempt(saved: Boolean, reopened: TokenBundle?) = confirmOAuthWrite(
            sample, { saved }, { reopened }, { restored++; true },
        )
        assertFalse(attempt(false, sample))
        assertFalse(attempt(true, null))
        assertFalse(attempt(true, sample.copy(scope = "other")))
        assertTrue(attempt(true, sample.copy()))
        assertEquals(3, restored)
    }

    @Test
    fun expiredRevokedOrRetargetedNeverAppearCurrent() {
        assertEquals(OAuthReadback.EXPIRED, oauthReadback(sample, true, 50L))
        assertEquals(OAuthReadback.MISSING, oauthReadback(null, true, 10L))
        assertEquals(OAuthReadback.CHANGED, oauthReadback(sample, false, 10L))
        assertEquals(OAuthReadback.UNKNOWN_EXPIRY, oauthReadback(sample.copy(expiresAt = 0L), true, 10L))
        assertEquals(OAuthReadback.PRESENT, oauthReadback(sample, true, 10L))
        OAuthReadback.entries.forEach { assertFalse(it.description.contains(sample.accessToken)) }
    }
}
