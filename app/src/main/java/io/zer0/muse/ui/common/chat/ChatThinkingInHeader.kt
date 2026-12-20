package io.zer0.muse.ui.common.chat

import androidx.compose.runtime.staticCompositionLocalOf

/** Ordinary conversations announce live thinking once, above the transcript. */
internal val LocalChatThinkingInHeader = staticCompositionLocalOf { false }
