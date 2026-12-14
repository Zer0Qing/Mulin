package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserSiteDataUx89Test {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun clearToast() = MuseToast.clear()

    @Test
    fun cancelLeavesSiteDataUntouched() {
        var requests = 0
        show {
            requests++
            true
        }
        compose.onNodeWithText(text(R.string.ux89_web_clear_browser_confirm)).assertExists()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        compose.onNodeWithText(text(R.string.ux89_web_clear_browser_confirm)).assertDoesNotExist()
        assertEquals(0, requests)
        assertNull(MuseToast.message.value)
    }

    @Test
    fun unconfirmedClearKeepsRetryAndSuccessClosesTheDialog() {
        val firstResult = CompletableDeferred<Boolean>()
        var requests = 0
        show {
            requests++
            if (requests == 1) firstResult.await() else true
        }
        compose.onNodeWithText(text(R.string.ux89_web_clear_browser_action)).performClick()
        compose.onNodeWithText(text(R.string.ux89_web_clear_browser_active)).assertExists()
        compose.onNodeWithText(text(R.string.ux89_web_clear_browser_action)).assertIsNotEnabled()
        firstResult.complete(false)
        compose.onNodeWithText(text(R.string.ux89_web_clear_browser_unconfirmed)).assertExists()
        assertNull(MuseToast.message.value)
        compose.onNodeWithText(text(R.string.ux89_web_clear_browser_retry)).performClick()
        compose.onNodeWithText(text(R.string.ux89_web_clear_browser_confirm)).assertDoesNotExist()
        assertEquals(2, requests)
        assertEquals(text(R.string.ux89_web_clear_browser_done), MuseToast.message.value?.text)
    }

    private fun text(id: Int): String = context.getString(id)

    private fun show(clearSiteData: suspend () -> Boolean) {
        val visible = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (visible.value) BrowserSiteDataDialog(clearSiteData) { visible.value = false }
            }
        }
    }
}
