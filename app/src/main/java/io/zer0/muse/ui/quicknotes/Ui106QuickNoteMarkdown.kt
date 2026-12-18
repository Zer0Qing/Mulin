package io.zer0.muse.ui.quicknotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.data.quicknote.Ui107NoteTaskSource
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.markdown.MARKDOWN_LINE_SPLIT
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106QuickNoteMarkdown(note: QuickNoteEntity, enabled: Boolean, onChange: (String) -> Unit) {
    val lines = remember(note.content) { note.content.split(MARKDOWN_LINE_SPLIT) }
    val items = remember(note.content, note.contentType) { Ui107NoteTaskSource.checklist(note.content, note.contentType) }
    if (items.isEmpty()) {
        RenderNoteMarkdown(note.content, "quick-note-" + note.id)
        return
    }

    val lineStarts = remember(note.content) {
        listOf(0) + MARKDOWN_LINE_SPLIT.findAll(note.content).map { it.range.last + 1 }.toList()
    }
    Column {
        var fromLine = 0
        items.forEach { item ->
            if (fromLine < item.line) {
                RenderNoteMarkdown(
                    text = lines.subList(fromLine, item.line).joinToString("\n"),
                    cardId = "quick-note-" + note.id + "-" + fromLine,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .toggleable(value = item.checked, enabled = enabled, role = Role.Checkbox) { checked ->
                        val marker = lineStarts[item.line] + item.marker
                        onChange(note.content.replaceRange(marker, marker + 1, if (checked) "x" else " "))
                    }
                    .padding(vertical = MuseSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                MuseCheckbox(checked = item.checked, onCheckedChange = null, enabled = enabled)
                Text(item.label, style = MaterialTheme.typography.bodyLarge)
            }
            fromLine = item.line + 1
        }
        if (fromLine < lines.size) {
            RenderNoteMarkdown(
                text = lines.subList(fromLine, lines.size).joinToString("\n"),
                cardId = "quick-note-" + note.id + "-" + fromLine,
            )
        }
    }
}

@Composable
private fun RenderNoteMarkdown(text: String, cardId: String) {
    MarkdownText(
        text = text,
        cardId = cardId,
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
    )
}
