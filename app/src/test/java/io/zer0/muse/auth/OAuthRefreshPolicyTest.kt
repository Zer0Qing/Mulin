package io.zer0.muse.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthRefreshPolicyTest {
    @Test
    fun onlyExplicitInvalidGrantForClientErrorsInvalidatesAuthorization() {
        val invalidGrant = """{"error":"invalid_grant"}"""
        assertTrue(isInvalidRefreshGrant(400, invalidGrant))
        assertTrue(isInvalidRefreshGrant(401, invalidGrant))
        assertFalse(isInvalidRefreshGrant(500, invalidGrant))
        assertFalse(isInvalidRefreshGrant(429, invalidGrant))
        assertFalse(isInvalidRefreshGrant(401, """{"error":"invalid_client"}"""))
        assertFalse(isInvalidRefreshGrant(400, "invalid_grant"))
    }
}
