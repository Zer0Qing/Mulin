package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantExtensionKind
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.theme.MuseIconSizes

internal fun CardGroupScope.Ui106AssistantExtensionRow(
    assistant: AssistantEntity,
    kind: AssistantExtensionKind,
    repository: AssistantRepository,
    onClick: () -> Unit,
) {
    val count = repository.extensionIds(assistant, kind).size
    val icon = when (kind) {
        AssistantExtensionKind.QUICK_MESSAGE -> MuseIcons.chat
        AssistantExtensionKind.LOREBOOK -> MuseIcons.bookOpen
        AssistantExtensionKind.MODE_INJECTION -> MuseIcons.fileText
        AssistantExtensionKind.SKILL -> MuseIcons.sparkle
        AssistantExtensionKind.MCP_SERVER -> MuseIcons.link
        AssistantExtensionKind.KNOWLEDGE_BASE -> MuseIcons.bookOpen
    }
    item(
        key = kind,
        onClick = onClick,
        leadingContent = { Icon(icon, null, Modifier.size(MuseIconSizes.iconMedium)) },
        headlineContent = { Text(stringResource(kind.titleRes)) },
        supportingContent = {
            Text(
                if (assistant.hasUnavailableKnowledgeSelection(kind, count)) {
                    stringResource(R.string.knowledge_selection_unavailable)
                } else {
                    extensionCountLabel(count, kind.defaultRes)
                },
            )
        },
        trailingContent = { ChevronRight() },
    )
}

@Composable
internal fun Ui106AssistantKnowledgeScope(assistant: AssistantEntity, repository: AssistantRepository) {
    val kind = AssistantExtensionKind.KNOWLEDGE_BASE
    val ids = repository.extensionIds(assistant, kind)
    if (ids.isEmpty()) {
        Text(
            stringResource(
                if (assistant.hasUnavailableKnowledgeSelection(kind, 0)) {
                    R.string.knowledge_selection_unavailable
                } else {
                    R.string.assistant_extension_default_knowledge
                },
            ),
        )
        return
    }
    val source = knowledgeScopeOptions()
    val result by source.collectAsStateWithLifecycle(initialValue = null)
    val names = result?.getOrNull()?.associate { it.id to it.name }
    val summary = when {
        names == null && result?.isFailure == true -> stringResource(R.string.common_load_failed)
        names == null -> extensionCountLabel(ids.size, null)
        else -> ids.map { names[it] ?: stringResource(R.string.assistant_extension_unavailable) }.joinToString(" · ")
    }
    Text(summary, maxLines = 3, overflow = TextOverflow.Ellipsis)
}
