package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import io.zer0.muse.R
import io.zer0.muse.tools.BotLiveBrowserHandBack
import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserState

internal enum class BotActionWebsiteVisit {
    NOT_OPENED, OPENED, OUTSIDE_APP, RETURNED;

    val canConfirm: Boolean get() = this == RETURNED

    fun onPause(): BotActionWebsiteVisit = if (this == OPENED) OUTSIDE_APP else this

    fun onResume(): BotActionWebsiteVisit = if (this == OUTSIDE_APP) RETURNED else this
}

@StringRes
internal fun BotLiveBrowserState.ux89ControlLabel(): Int = when (phase) {
    BotLiveBrowserPhase.AUTOMATIC -> if (hasPreview) {
        R.string.ux89_web_live_control_preview
    } else {
        R.string.ux89_web_live_control_assistant
    }
    BotLiveBrowserPhase.DRAINING -> R.string.bot_live_browser_draining
    BotLiveBrowserPhase.NEEDS_HUMAN -> R.string.bot_live_browser_waiting
    BotLiveBrowserPhase.HUMAN -> R.string.bot_live_browser_human
    BotLiveBrowserPhase.RECHECKING, BotLiveBrowserPhase.PAUSED -> R.string.bot_live_browser_paused
    BotLiveBrowserPhase.SYSTEM_BROWSER -> R.string.ux89_web_live_control_external
    BotLiveBrowserPhase.CLOSED -> R.string.bot_live_browser_closed
}

@StringRes
internal fun BotLiveBrowserState.ux89VerificationLabel(verifiedReturn: BotLiveBrowserHandBack.AccountVerified?): Int = when {
    phase == BotLiveBrowserPhase.RECHECKING -> R.string.bot_live_browser_rechecking
    phase == BotLiveBrowserPhase.AUTOMATIC && hasPreview && verifiedReturn?.pageGeneration == pageGeneration ->
        R.string.ux89_web_live_account_verified
    else -> R.string.ux89_web_live_no_receipt
}
