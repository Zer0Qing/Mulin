package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.ai.core.RagCitation
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.knowledge.integration.EvidenceSourceResolution
import io.zer0.muse.knowledge.integration.EvidenceSourceState
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.knowledge.KnowledgeCitationExcerpt
import io.zer0.muse.ui.knowledge.Ui106StudyEvidence
import io.zer0.muse.ui.knowledge.citationPositionLabel
import io.zer0.muse.ui.navigation.LocalOpenKnowledgeCitation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Ui106StudyChatCitationSheet(citation: RagCitation, onDismiss: () -> Unit) {
    val rag = koinInject<RagService>()
    val navigate = LocalOpenKnowledgeCitation.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var resolution by remember { mutableStateOf<EvidenceSourceResolution?>(null) }
    LaunchedEffect(citation, retry) {
        loading = true
        resultOf { rag.resolveCitationSource(citation) }
            .onSuccess { resolution = it }
            .onError { _, error -> Logger.w("KnowledgeCitation", "Could not resolve citation", error) }
        loading = false
    }
    val source = resolution
    val openSource = navigate?.takeIf { source != null && source.canOpenDocument && source.sourceText != null }
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        returnToBottom = true,
        headerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    source?.docTitle ?: citation.docTitle,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.common_close),
                )
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
            when {
                loading -> MuseSpinner(size = MuseIconSizes.iconMedium)
                source == null -> MuseErrorStateBox(
                    stringResource(R.string.common_load_failed),
                    onRetry = { retry++ },
                )
                else -> {
                    val status = when (source.state) {
                        EvidenceSourceState.AVAILABLE -> R.string.knowledge_citation_verified
                        EvidenceSourceState.SNAPSHOT_ONLY -> R.string.chat_citation_source_snapshot_only
                        EvidenceSourceState.DOC_DELETED -> R.string.chat_citation_source_deleted
                        EvidenceSourceState.FILE_MOVED -> R.string.chat_citation_source_moved
                        EvidenceSourceState.LEGACY_CITATION -> R.string.knowledge_citation_unverified
                        EvidenceSourceState.ERROR -> R.string.chat_citation_source_error
                    }
                    val position = citationPositionLabel(source.locator)
                    Text(
                        listOfNotNull(position, stringResource(status)).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val snapshot = source?.snapshotText?.takeIf(String::isNotBlank) ?: citation.snippet
            val text = source?.sourceText ?: snapshot
            if (text.isNotBlank()) {
                Ui106StudyEvidence { KnowledgeCitationExcerpt(text, if (source?.sourceText != null) snapshot else "") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (openSource != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.knowledge_open_cited_document),
                        onClick = {
                            onDismiss()
                            openSource(citation)
                        },
                        fillWidth = false,
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        labelMaxLines = 2,
                    )
                }
                if (citation.snippet.isNotBlank()) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.chat_citation_copy_snippet),
                        onClick = { scope.launch { copyChatText(context, citation.snippet) } },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        labelMaxLines = 2,
                    )
                }
            }
        }
    }
}
