package io.zer0.muse.tools

import android.content.Context
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPermissionStoreRevokeTest {

    @Test
    fun `revoking one tool keeps other tools and sessions intact`() {
        val store = SessionPermissionStore(mockk<Context>(relaxed = true))
        store.allowToolForSession("session-a", "tool-a")
        store.allowToolForSession("session-a", "tool-b")
        store.allowToolForSession("session-b", "tool-a")

        assertTrue(store.revokeToolForSession("session-a", "tool-a"))
        assertFalse(store.isAllowedThisSession("session-a", "tool-a"))
        assertTrue(store.isAllowedThisSession("session-a", "tool-b"))
        assertTrue(store.isAllowedThisSession("session-b", "tool-a"))
        assertFalse(store.revokeToolForSession("session-a", "tool-a"))
    }
}
