package io.zer0.muse.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.zer0.ai.core.RagCitation
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.knowledge.integration.knowledgeCitationIndexes
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.navigation.LocalOpenKnowledgeCitation
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal fun explicitKnowledgeCitationIndexes(answer: String): Set<Int> =
    knowledgeCitationIndexes(answer)

internal fun replyKnowledgeCitations(citations: List<RagCitation>, answer: String, messageId: String): List<RagCitation> {
    val markers = knowledgeCitationIndexes(answer)
    val answerHash = Hashing.sha256Hex(answer)
    return citations.filter {
        val proof = it.replyProof
        proof != null && proof.messageId == messageId && proof.answerHash == answerHash && it.index in markers
    }
}

@Composable
internal fun KnowledgeCitationsWithPreview(citations: List<RagCitation>, answer: String, messageId: String) {
    val verified = remember(citations, answer, messageId) {
        replyKnowledgeCitations(citations, answer, messageId)
    }
    if (verified.isEmpty()) return
    val rag = koinInject<RagService>()
    val scope = rememberCoroutineScope()
    val navigate = LocalOpenKnowledgeCitation.current
    var preview by remember(verified) { mutableStateOf<CitationPreview?>(null) }
    var selected by remember(verified) { mutableStateOf<RagCitation?>(null) }
    RagCitationChips(
        citations = verified,
        answer = answer,
        onOpen = { citation ->
            selected = citation
            scope.launch {
                resultOf { rag.resolveCitationSource(citation) }
                    .onSuccess { if (selected == citation) preview = CitationPreview(citation, it, "") }
                    .onError { _, error -> Logger.w("KnowledgeCitation", "Could not resolve citation", error) }
            }
        },
    )
    preview?.let { opened ->
        RagCitationSourceDialog(
            preview = opened,
            onDismiss = { selected = null; preview = null },
            onOpenDocument = navigate?.let { open ->
                {
                    preview = null
                    selected = null
                    open(opened.citation)
                }
            },
        )
    }
}
