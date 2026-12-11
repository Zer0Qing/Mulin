package io.zer0.muse.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable

@Immutable
internal class ComposerHostOptions(
    val onOpenTools: (() -> Unit)? = null,
    val toolsEnabled: Boolean = true,
    val inputEnabled: Boolean = true,
    val sendEnabled: Boolean = true,
    val hasAttachments: Boolean = false,
    val sendProgressLabel: String? = null,
    val stopProgressLabel: String? = null,
    val caretAtEndTick: Int = 0,
    val anchoredContent: (@Composable () -> Unit)? = null,
    val expandedLeadingAction: (@Composable (expanded: Boolean) -> Unit)? = null,
)
