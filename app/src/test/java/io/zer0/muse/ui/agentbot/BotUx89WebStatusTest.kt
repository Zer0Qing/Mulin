package io.zer0.muse.ui.agentbot

import io.zer0.muse.R
import io.zer0.muse.tools.BotLiveBrowserHandBack
import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotUx89WebStatusTest {
    @Test
    fun resumeWithoutLeavingDoesNotOfferManualConfirmation() {
        assertFalse(BotActionWebsiteVisit.NOT_OPENED.onPause().onResume().canConfirm)
        assertFalse(BotActionWebsiteVisit.OPENED.onResume().canConfirm)
    }

    @Test
    fun leavingThenReturningOffersOnlyTheManualConfirmationAction() {
        val outside = BotActionWebsiteVisit.OPENED.onPause()
        assertFalse(outside.canConfirm)
        assertTrue(outside.onResume().canConfirm)
    }

    @Test
    fun committedHumanPageShowsHumanControlWithoutAnAccountReceipt() {
        val page = page(BotLiveBrowserPhase.HUMAN).copy(humanPageCommitted = true)
        assertEquals(R.string.bot_live_browser_human, page.ux89ControlLabel())
        assertEquals(R.string.ux89_web_live_no_receipt, page.ux89VerificationLabel(null))
    }

    @Test
    fun assistantPreviewAndSystemBrowserHaveDifferentControllers() {
        val preview = page(BotLiveBrowserPhase.AUTOMATIC).copy(hasPreview = true)
        val browser = page(BotLiveBrowserPhase.SYSTEM_BROWSER)
        assertEquals(R.string.ux89_web_live_control_preview, preview.ux89ControlLabel())
        assertEquals(R.string.ux89_web_live_control_external, browser.ux89ControlLabel())
        assertEquals(R.string.ux89_web_live_no_receipt, preview.ux89VerificationLabel(null))
        assertEquals(R.string.ux89_web_live_no_receipt, browser.ux89VerificationLabel(null))
    }

    @Test
    fun recheckingAndUnverifiedReturnStayDistinct() {
        val checking = page(BotLiveBrowserPhase.RECHECKING)
        val blocked = page(BotLiveBrowserPhase.PAUSED)
        val olderReceipt = BotLiveBrowserHandBack.AccountVerified(pageGeneration = 40)
        assertEquals(R.string.bot_live_browser_paused, checking.ux89ControlLabel())
        assertEquals(R.string.bot_live_browser_rechecking, checking.ux89VerificationLabel(olderReceipt))
        assertEquals(R.string.ux89_web_live_no_receipt, blocked.ux89VerificationLabel(olderReceipt))
    }

    @Test
    fun receiptAppliesOnlyToTheAutomaticPageGenerationItVerified() {
        val verifiedPage = page(BotLiveBrowserPhase.AUTOMATIC).copy(hasPreview = true)
        val receipt = BotLiveBrowserHandBack.AccountVerified(verifiedPage.pageGeneration)
        val nextPage = verifiedPage.copy(pageGeneration = 42)
        val paused = verifiedPage.copy(phase = BotLiveBrowserPhase.PAUSED)
        assertEquals(R.string.ux89_web_live_account_verified, verifiedPage.ux89VerificationLabel(receipt))
        assertEquals(R.string.ux89_web_live_no_receipt, verifiedPage.copy(hasPreview = false).ux89VerificationLabel(receipt))
        assertEquals(R.string.ux89_web_live_no_receipt, nextPage.ux89VerificationLabel(receipt))
        assertEquals(R.string.ux89_web_live_no_receipt, paused.ux89VerificationLabel(receipt))
    }

    private fun page(phase: BotLiveBrowserPhase) = BotLiveBrowserState(phase, pageGeneration = 41, host = "fixture.test")
}
