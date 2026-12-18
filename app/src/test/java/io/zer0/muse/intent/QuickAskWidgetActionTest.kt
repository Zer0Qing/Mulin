package io.zer0.muse.intent

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QuickAskWidgetActionTest {

    private fun intent(action: String, assistantId: String? = null): Intent = Intent().apply {
        putExtra(ShareIntentHandler.EXTRA_WIDGET_ACTION, action)
        if (assistantId != null) putExtra(ShareIntentHandler.EXTRA_WIDGET_ASSISTANT_ID, assistantId)
    }

    @Test
    fun `quick ask widget action opens a new session with the selected assistant`() {
        val result = ShareIntentHandler.parseWidgetAction(
            intent(ShareIntentHandler.WIDGET_ACTION_QUICK_ASK, "assistant-9"),
        )
        assertEquals(
            ShareIntentHandler.ShareResult.NewSession(assistantId = "assistant-9", quickAsk = true),
            result,
        )
        val session = result as ShareIntentHandler.ShareResult.NewSession
        assertTrue(session.quickAsk)
    }

    @Test
    fun `quick ask widget action without assistant falls back to default`() {
        val result = ShareIntentHandler.parseWidgetAction(
            intent(ShareIntentHandler.WIDGET_ACTION_QUICK_ASK, "   "),
        )
        assertEquals(ShareIntentHandler.ShareResult.NewSession(assistantId = null, quickAsk = true), result)
    }

    @Test
    fun `plain new session stays non quick ask`() {
        val result = ShareIntentHandler.parseWidgetAction(intent(ShareIntentHandler.WIDGET_ACTION_NEW_SESSION))
        assertEquals(false, (result as ShareIntentHandler.ShareResult.NewSession).quickAsk)
    }
}
