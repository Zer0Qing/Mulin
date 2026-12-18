package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.buildAnnotatedString
import io.zer0.muse.R
import io.zer0.muse.knowledge.integration.normalizedEvidence
import io.zer0.muse.ui.theme.MuseInlineTextStyles

private val pageAndSection = Regex("p([1-9][0-9]*)(?:s([1-9][0-9]*))?")
private val section = Regex("s([1-9][0-9]*)")

private val characterRange = Regex("chars:([1-9][0-9]*)–([1-9][0-9]*)")

internal fun citationCharacterRange(value: String): IntRange? {
    val match = characterRange.matchEntire(value) ?: return null
    val start = match.groupValues[1].toIntOrNull() ?: return null
    val end = match.groupValues[2].toIntOrNull() ?: return null
    return (start..end).takeUnless { it.isEmpty() }
}

@Composable
internal fun citationPositionLabel(locator: String?): String? {
    val value = locator ?: return null
    pageAndSection.matchEntire(value)?.let { match ->
        val page = match.groupValues[1].toIntOrNull() ?: return null
        val paragraph = match.groupValues[2].toIntOrNull()
        return if (paragraph == null) {
            stringResource(R.string.knowledge_citation_page, page)
        } else {
            stringResource(R.string.study_topic_source_page_section, page, paragraph)
        }
    }
    section.matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()?.let {
        return stringResource(R.string.study_topic_source_section, it)
    }
    citationCharacterRange(value)?.let {
        return stringResource(R.string.knowledge_citation_character_range, it.first, it.last)
    }
    val position = value.substringAfter(':', "").toIntOrNull()?.takeIf { it > 0 } ?: return null
    if (value.startsWith("text:")) return stringResource(R.string.study_topic_source_character, position)
    if (value.startsWith("chunk:")) return stringResource(R.string.knowledge_citation_segment, position)
    return null
}

@Composable
internal fun KnowledgeCitationExcerpt(source: String, quote: String) {
    val marked = remember(source, quote) {
        val text = normalizedEvidence(source)
        val excerpt = normalizedEvidence(quote)
        val start = text.indexOf(excerpt)
        buildAnnotatedString {
            append(text)
            if (start >= 0 && excerpt.isNotEmpty()) {
                addStyle(MuseInlineTextStyles.strong, start, start + excerpt.length)
            }
        }
    }
    SelectionContainer { Text(marked, style = MaterialTheme.typography.bodyMedium) }
}
