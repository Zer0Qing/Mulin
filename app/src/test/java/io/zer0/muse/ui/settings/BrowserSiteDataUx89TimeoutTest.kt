package io.zer0.muse.ui.settings

import io.zer0.muse.tools.clearBrowserSiteData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserSiteDataUx89TimeoutTest {
    @Test
    fun completedCallbacksWithEmptyDataConfirmTheClear() = runTest {
        assertTrue(clearBrowserSiteData({ it() }, { it(true) }, { true }))
    }

    @Test
    fun missingStorageCallbackTimesOutAndLateCallbackCannotConfirmIt() = runTest {
        lateinit var storageCallback: (Boolean) -> Unit
        val clearing = async {
            clearBrowserSiteData({ it() }, { storageCallback = it }, { true })
        }
        runCurrent()
        assertFalse(clearing.isCompleted)
        advanceTimeBy(10_000L)
        runCurrent()
        assertFalse(clearing.await())
        storageCallback(true)
        assertFalse(clearing.await())
    }
}
