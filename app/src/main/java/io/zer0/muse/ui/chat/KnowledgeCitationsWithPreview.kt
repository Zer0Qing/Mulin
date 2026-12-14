package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.ai.core.RagCitation
import io.zer0.common.Hashing
import io.zer0.muse.R
import io.zer0.muse.knowledge.integration.knowledgeCitationIndexes
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

internal fun explicitKnowledgeCitationIndexes(answer: String): Set<Int> = knowledgeCitationIndexes(answer)

internal fun replyKnowledgeCitations(citations: List<RagCitation>, answer: String, messageId: String): List<RagCitation> {
    val markers = knowledgeCitationIndexes(answer)
    val answerHash = Hashing.sha256Hex(answer)
    return citations.filter {
        val proof = it.replyProof
        proof != null && proof.messageId == messageId && proof.answerHash == answerHash && it.index in markers
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KnowledgeCitationsWithPreview(citations: List<RagCitation>, answer: String, messageId: String) {
    val verified = remember(citations, answer, messageId) {
        replyKnowledgeCitations(citations, answer, messageId).distinctBy { it.index }
    }
    if (verified.isEmpty()) return
    var selected by remember(verified) { mutableStateOf<RagCitation?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        verified.forEach { citation ->
            MuseCapsuleButton(
                text = stringResource(R.string.ui106_study_citation_label, citation.index, citation.docTitle),
                onClick = { selected = citation },
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
        }
    }
    selected?.let { citation ->
        key(citation) {
            Ui106StudyChatCitationSheet(citation, onDismiss = { selected = null })
        }
    }
}
