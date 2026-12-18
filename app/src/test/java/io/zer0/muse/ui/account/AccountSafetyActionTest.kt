package io.zer0.muse.ui.account

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSafetyActionTest {
    @Test
    fun clearCacheLogoutAndDeleteStaySeparate() {
        assertFalse(AccountSafetyPolicy.clearCacheLogsOut())
        assertFalse(AccountSafetyPolicy.logoutClearsLocalData())
        assertFalse(AccountSafetyPolicy.deleteAccountExecutesLocally())
        assertFalse(AccountSafetyPolicy.destructive(AccountSafetyAction.ClearCache))
        assertTrue(AccountSafetyPolicy.destructive(AccountSafetyAction.Logout))
        assertTrue(AccountSafetyPolicy.destructive(AccountSafetyAction.DeleteAccount))
        val titles = AccountSafetyAction.entries.map { it.titleRes }.toSet()
        val messages = AccountSafetyAction.entries.map { it.messageRes }.toSet()
        assertTrue(titles.size == AccountSafetyAction.entries.size)
        assertTrue(messages.size == AccountSafetyAction.entries.size)
    }
}
