package io.zer0.muse.ui.screen

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRetryScopeTest {
    @Test fun onlyCurrentIdleFailedSourceRetries() {
        assertTrue(retryCurrentSearch(1, null, false, "offline", false))
        assertFalse(retryCurrentSearch(1, "old", false, null, false))
        assertFalse(retryCurrentSearch(1, null, false, "offline", true))
        assertTrue(retryCurrentSearch(0, "offline", false, null, true))
        assertFalse(retryCurrentSearch(0, null, false, "old", false))
        assertFalse(retryCurrentSearch(2, "old", false, "offline", false))
    }
}
