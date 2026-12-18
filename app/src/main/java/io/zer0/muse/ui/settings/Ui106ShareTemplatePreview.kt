package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import io.zer0.muse.R
import io.zer0.muse.data.ShareTemplateConfig
import io.zer0.muse.data.export.ExportFormat
import io.zer0.muse.data.export.SessionShareField
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

internal val SessionShareField.shareTemplateLabel: Int
    get() = when (this) {
        SessionShareField.TIMESTAMP -> R.string.ux89_share_timestamp
        SessionShareField.MODEL -> R.string.ux89_share_model
        SessionShareField.TOKEN_COUNT -> R.string.settings_share_template_usage
        SessionShareField.MOOD -> R.string.chat_mood_label
        SessionShareField.REASONING -> R.string.chat_reasoning_title
    }

@Composable
internal fun Ui106ShareTemplatePreview(
    format: ExportFormat,
    template: ShareTemplateConfig,
    reasoningVisible: Boolean,
) {
    val included = SessionShareField.entries.filter { it.isIncluded(format, template, reasoningVisible) }
    CardGroup(title = { Text(stringResource(R.string.settings_share_template_preview_title)) }) {
        content(key = "share_preview_fields") {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.settings_share_template_message_scope),
                    style = MaterialTheme.typography.bodyMedium,
                )
                included.forEach { field ->
                    val status = when (field) {
                        SessionShareField.TIMESTAMP -> if (field.isFixed(format)) {
                            R.string.settings_share_template_always_included
                        } else {
                            R.string.ux89_share_included
                        }
                        SessionShareField.MODEL, SessionShareField.TOKEN_COUNT -> R.string.ux89_share_included
                        SessionShareField.MOOD -> R.string.ui106_safety_share_if_available
                        SessionShareField.REASONING -> R.string.settings_share_template_visible_reasoning
                    }
                    ShareTemplatePreviewField(stringResource(field.shareTemplateLabel), stringResource(status))
                }
            }
        }
    }
}

private const val SHARE_PREVIEW_ROW_LINES = 2

@Composable
private fun ShareTemplatePreviewField(label: String, status: String) {
    val style = MaterialTheme.typography.bodyMedium
    val statusColor = MaterialTheme.colorScheme.onSurfaceVariant
    val textMeasurer = rememberTextMeasurer()
    val gap = MuseSpacing.sm
    val gapPx = with(LocalDensity.current) { gap.roundToPx() }
    BoxWithConstraints(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        val columnWidth = (constraints.maxWidth - gapPx) / 2
        val fitsHorizontally = constraints.hasBoundedWidth && columnWidth > 0 && listOf(label, status).all { text ->
            !textMeasurer.measure(
                text = AnnotatedString(text),
                style = style,
                maxLines = SHARE_PREVIEW_ROW_LINES,
                constraints = Constraints(maxWidth = columnWidth),
            ).hasVisualOverflow
        }
        if (fitsHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Text(
                    text = label,
                    modifier = Modifier.weight(1f),
                    style = style,
                    maxLines = SHARE_PREVIEW_ROW_LINES,
                )
                Text(
                    text = status,
                    modifier = Modifier.weight(1f),
                    color = statusColor,
                    style = style,
                    textAlign = TextAlign.End,
                    maxLines = SHARE_PREVIEW_ROW_LINES,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Text(text = label, style = style)
                Text(text = status, color = statusColor, style = style)
            }
        }
    }
}
