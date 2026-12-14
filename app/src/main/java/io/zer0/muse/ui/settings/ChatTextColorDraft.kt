package io.zer0.muse.ui.settings

import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.ui.theme.BubbleRole

internal data class ChatTextColorDraft(
    val mode: ChatTextColorMode = ChatTextColorMode.THEME,
    val argb: Int? = null,
    val input: String? = null,
) {
    val canConfirm: Boolean
        get() = mode != ChatTextColorMode.CUSTOM || input?.let { parseHslCode(it) != null } != false

    fun selectMode(selected: ChatTextColorMode): ChatTextColorDraft = if (selected == mode) this else copy(mode = selected, input = null)

    fun colorForSave(fallbackArgb: Int): Int? = argb ?: fallbackArgb.takeIf { mode == ChatTextColorMode.CUSTOM }
}

internal fun ChatPreferences.textColorDraft(role: BubbleRole): ChatTextColorDraft = when (role) {
    BubbleRole.USER -> ChatTextColorDraft(userTextColorMode, userTextColorArgb)
    BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> ChatTextColorDraft(assistantTextColorMode, assistantTextColorArgb)
    BubbleRole.SYSTEM, BubbleRole.TOOL -> error("Only conversational messages have a text color setting")
}

internal fun ChatPreferences.withTextColor(role: BubbleRole, mode: ChatTextColorMode, argb: Int?): ChatPreferences = when (role) {
    BubbleRole.USER -> copy(userTextColorMode = mode, userTextColorArgb = argb)
    BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> copy(assistantTextColorMode = mode, assistantTextColorArgb = argb)
    BubbleRole.SYSTEM, BubbleRole.TOOL -> this
}
