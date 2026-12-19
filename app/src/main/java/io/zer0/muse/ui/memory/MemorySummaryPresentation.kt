package io.zer0.muse.ui.memory

import android.content.res.Resources
import io.zer0.muse.R
import io.zer0.muse.data.LegacyDisplayText
import io.zer0.muse.data.usesAuditLocalization

private val sectionLabels = mapOf(
    LegacyDisplayText.memoryFacts to R.string.audit_memory_facts,
    "## Key facts" to R.string.audit_memory_facts,
    LegacyDisplayText.memoryToday to R.string.audit_memory_today,
    "## Today" to R.string.audit_memory_today,
    LegacyDisplayText.memoryWeek to R.string.audit_memory_week,
    "## Earlier this week" to R.string.audit_memory_week,
    LegacyDisplayText.memoryLongTerm to R.string.audit_memory_longterm,
    "## Long-term context" to R.string.audit_memory_longterm,
)

internal fun localizedMemorySummary(markdown: String, resources: Resources): String {
    if (!resources.usesAuditLocalization()) return markdown
    return markdown.lineSequence().joinToString("\n") { line ->
        val heading = sectionLabels[line]
        when {
            heading != null -> "## ${resources.getString(heading)}"
            line == LegacyDisplayText.memoryEmpty || line == "(none)" -> resources.getString(R.string.audit_memory_empty)
            else -> line
        }
    }
}
