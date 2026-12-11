package io.zer0.muse.ui.chat

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons

internal enum class ComposerTool(@StringRes val label: Int, val icon: ImageVector) {
    MODEL(R.string.model_switch_title, MuseIcons.memoryChip),
    FULLSCREEN(R.string.chat_input_action_fullscreen, MuseIcons.maximize),
    ATTACHMENT(R.string.chat_tool_attachment, MuseIcons.paperclip),
    KNOWLEDGE(R.string.chat_tool_knowledge, MuseIcons.book),
    PROMPT_TEMPLATES(R.string.chat_prompt_templates_title, MuseIcons.fileText),
    SKILLS(R.string.chat_tool_skills, MuseIcons.bolt);

    @Composable
    fun entry(
        title: String = stringResource(label),
        enabled: Boolean = true,
        onClick: () -> Unit,
    ): ToolEntry = ToolEntry(
        icon = icon,
        title = title,
        titleRes = label,
        enabled = enabled,
        onClick = onClick,
    )
}
