package io.zer0.muse.schedule

import android.content.Context
import io.zer0.muse.R
import io.zer0.muse.data.BriefingArticle
import io.zer0.muse.data.BriefingComparison
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingLocalEvidence
import io.zer0.muse.data.BriefingPractice
import io.zer0.muse.data.toBriefingExcerpt

private val observationPair = Regex(
    """(?iu)(?:想选|预期|expected|target)[：:=\s]+(\p{L}?\d{1,8})[\s，,;；、]*(?:实际(?:选中)?|实测|actual|observed)[：:=\s]+(\p{L}?\d{1,8})""",
)

internal fun briefingObservationPairs(text: String): List<List<String>> =
    observationPair.findAll(text).map { listOf(it.groupValues[1], it.groupValues[2]) }
        .distinct().take(4).toList()

internal fun BriefingConversations.Material.localArticle(context: Context): BriefingArticle? {
    if (topicId == null) return null
    if (text.toBriefingExcerpt() == null) return null
    if (local == null && briefingObservationPairs(text).size < 2) return null
    val reason = when (local) {
        is BriefingLocalEvidence.Knowledge -> R.string.ui107_daily_knowledge_reason
        is BriefingLocalEvidence.Memory -> R.string.ui107_daily_memory_reason
        null -> R.string.ui107_daily_observation_reason
    }
    return BriefingArticle(
        title = searchTerms.firstOrNull()?.take(80) ?: context.getString(R.string.ui107_daily_conversation),
        lead = context.getString(reason),
        suggestion = context.getString(
            if (local == null) R.string.ui107_daily_compare_suggestion else R.string.ui107_daily_evidence_suggestion,
        ),
        localEvidence = local,
        liveStructure = true,
    ).takeIf { it.isValidFor(source) }
}

internal fun BriefingArticle.withLiveStructure(
    context: Context,
    original: String,
    disclosedEvidence: io.zer0.muse.data.BriefingLocalEvidenceContent?,
): BriefingArticle {
    if (!liveStructure) return this
    val lead = original.toBriefingExcerpt() ?: return this
    val observationRows = briefingObservationPairs(original + "\n" + disclosedEvidence?.excerpt.orEmpty())
    if (observationRows.size >= 2) {
        return copy(
            lead = lead,
            reason = this.lead,
            comparison = BriefingComparison(
                listOf(context.getString(R.string.ui107_daily_expected), context.getString(R.string.ui107_daily_observed)),
                observationRows,
            ),
            practice = BriefingPractice(context.getString(R.string.ui107_daily_compare_practice)),
        )
    }
    val related = disclosedEvidence ?: return this
    val label = when (localEvidence) {
        is BriefingLocalEvidence.Knowledge -> R.string.ui107_daily_knowledge
        is BriefingLocalEvidence.Memory -> R.string.ui107_daily_memory
        null -> R.string.ui107_daily_conversation
    }
    return copy(
        lead = lead,
        reason = this.lead,
        comparison = BriefingComparison(
            listOf(context.getString(R.string.ui107_daily_source), context.getString(R.string.ui107_daily_excerpt)),
            listOf(
                listOf(context.getString(R.string.ui107_daily_conversation), lead),
                listOf(context.getString(label), related.excerpt),
            ),
        ),
        practice = BriefingPractice(context.getString(R.string.ui107_daily_evidence_practice), answer = related.excerpt),
    )
}
