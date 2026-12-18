package io.zer0.muse.data

import kotlinx.serialization.Serializable

@Serializable
internal data class BriefingArticle(
    val title: String,
    val lead: String,
    val points: List<String> = emptyList(),
    val reason: String? = null,
    val suggestion: String? = null,
    val supportingSources: List<BriefingSource> = emptyList(),
    val comparison: BriefingComparison? = null,
    val practice: BriefingPractice? = null,
    val localEvidence: BriefingLocalEvidence? = null,
    val liveStructure: Boolean = false,
    val editorial: BriefingEditorial? = null,
) {
    val editorialLayout: BriefingEditorialLayout? get() = editorial?.layout

    fun isValidFor(primary: BriefingSource): Boolean =
        title.validArticleLine(80) && lead.validArticleLine(240) && points.size <= 3 &&
            points.all { it.validArticleLine(160) } && (listOf(lead) + points).distinct().size == points.size + 1 &&
            reason?.validArticleLine(140) != false && suggestion?.validArticleLine(160) != false &&
            comparison?.isValid() != false && practice?.isValid() != false && editorialLayoutIsValid() &&
            editorialContextIsValid(primary) &&
            supportingSources.size + (if (localEvidence == null) 0 else 1) <= 1 && supportingSources.all {
                it.sessionId == primary.sessionId && it.spaceId == primary.spaceId && it.messageId != primary.messageId
            }

    private fun editorialContextIsValid(primary: BriefingSource): Boolean {
        val source = editorial?.selectionContext?.source ?: return true
        return source.sessionId == primary.sessionId && source.spaceId == primary.spaceId &&
            source.messageId != primary.messageId && supportingSources.isEmpty() && localEvidence == null
    }

    private fun editorialLayoutIsValid(): Boolean = when (editorialLayout) {
        null -> true
        BriefingEditorialLayout.NOTE -> suggestion != null && points.isEmpty() && comparison == null && practice == null
        BriefingEditorialLayout.STEPS -> points.isNotEmpty() && comparison == null && practice == null
        BriefingEditorialLayout.COMPARISON -> comparison != null && practice == null
        BriefingEditorialLayout.PRACTICE -> practice != null && practice.answer == null && comparison == null
    }
}

@Serializable
internal data class BriefingEditorial(
    val layout: BriefingEditorialLayout,
    val fingerprint: String,
    val selectionContext: BriefingEditorialContext? = null,
)

@Serializable
internal data class BriefingEditorialContext(val source: BriefingSource, val topicId: String?)

@Serializable
internal enum class BriefingEditorialLayout { NOTE, STEPS, COMPARISON, PRACTICE }

@Serializable
internal data class BriefingComparison(val columns: List<String>, val rows: List<List<String>>) {
    fun isValid(): Boolean = columns.size in 2..3 && columns.all { it.validArticleLine(40) } &&
        rows.size in 1..4 && rows.distinct().size == rows.size &&
        rows.all { row -> row.size == columns.size && row.all { it.validArticleLine(180) } }
}

@Serializable
internal data class BriefingPractice(val question: String, val answer: String? = null) {
    fun isValid(): Boolean = question.validArticleLine(160) && answer?.validArticleLine(180) != false
}

private fun String.validArticleLine(maxLength: Int): Boolean =
    length in 1..maxLength && any(Char::isLetterOrDigit) && none { Character.isISOControl(it) } &&
        first() !in listOf('/', '!', '#', '{', '[', '<') && !contains("://")
