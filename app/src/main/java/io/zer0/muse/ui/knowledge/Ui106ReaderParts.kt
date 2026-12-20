package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.R
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarMenu
import io.zer0.muse.ui.screen.KnowledgeSearchPassage
import io.zer0.muse.ui.screen.highlightKnowledgeTerms
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseInlineTextStyles
import io.zer0.muse.ui.theme.MuseQuoteTokens
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors
import kotlin.math.roundToInt

@Composable
internal fun Ui106ReaderEntry(
    onOpen: () -> Unit,
    leading: @Composable () -> Unit,
    content: @Composable () -> Unit,
    actions: List<MuseFloatingActionItem>,
    actionDescription: String = stringResource(R.string.action_more),
) {
    Surface(
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .clickable(role = Role.Button, onClick = onOpen)
                    .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                leading()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                    content()
                }
                Icon(
                    MuseIcons.chevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                )
            }
            if (actions.isNotEmpty()) {
                MuseTopBarMenu(actions, contentDescription = actionDescription)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Ui106ReaderAvailability(
    availability: KnowledgeReaderAvailability,
    announceChanges: Boolean = true,
    assistantLookupAllowed: Boolean? = null,
) {
    val parseLabel = when (availability.parsing) {
        KnowledgeReaderParse.PENDING -> R.string.ux89_knowledge_parse_pending
        KnowledgeReaderParse.NO_TEXT -> R.string.knowledge_import_status_needs_ocr
        KnowledgeReaderParse.FAILED -> R.string.ux89_knowledge_parse_failed
        KnowledgeReaderParse.PARTIAL -> R.string.ux89_knowledge_parse_partial
        KnowledgeReaderParse.READY -> R.string.ui106_reader_readable
    }
    val indexLabel = when (availability.indexing) {
        KnowledgeReaderIndex.PENDING -> R.string.ux89_knowledge_index_pending
        KnowledgeReaderIndex.RUNNING -> R.string.knowledge_reindexing_default
        KnowledgeReaderIndex.FAILED -> R.string.ux89_knowledge_index_failed
        KnowledgeReaderIndex.FAILED_WITH_INDEX -> if (availability.parsing == KnowledgeReaderParse.PARTIAL) {
            R.string.ux89_knowledge_index_retained_partial
        } else {
            R.string.ux89_knowledge_index_retained
        }
        KnowledgeReaderIndex.READY -> if (availability.parsing == KnowledgeReaderParse.PARTIAL) {
            R.string.ui110_reader_personal_search_partial
        } else {
            R.string.ui110_reader_personal_search_available
        }
    }
    val parseFailed = availability.parsing == KnowledgeReaderParse.FAILED
    val indexFailed = availability.indexing == KnowledgeReaderIndex.FAILED ||
        availability.indexing == KnowledgeReaderIndex.FAILED_WITH_INDEX
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        Text(
            stringResource(parseLabel),
            style = MaterialTheme.typography.labelMedium,
            color = if (parseFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(indexLabel),
            modifier = if (announceChanges) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
            style = MaterialTheme.typography.labelMedium,
            color = if (indexFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (assistantLookupAllowed != null) {
            Text(
                stringResource(
                    if (assistantLookupAllowed) R.string.ui110_reader_lookup_on else R.string.ui110_reader_lookup_off,
                ),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Ui106ReaderStatusActions(
    availability: KnowledgeReaderAvailability,
    indexBusy: Boolean,
    onReplaceSource: () -> Unit,
    onReindex: () -> Unit,
    onIndexInfo: (() -> Unit)?,
    onOpenOriginal: (() -> Unit)?,
    openingOriginal: Boolean,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
        when (availability.next) {
            KnowledgeReaderNext.REPLACE_SOURCE -> Ui106ReaderTextAction(stringResource(R.string.knowledge_replace_source), onReplaceSource)
            KnowledgeReaderNext.BUILD_INDEX -> {
                val label = if (availability.indexing == KnowledgeReaderIndex.FAILED) {
                    R.string.knowledge_reindex
                } else {
                    R.string.ux89_knowledge_build_index
                }
                Ui106ReaderTextAction(stringResource(label), onReindex, enabled = !indexBusy)
            }
            KnowledgeReaderNext.INDEX_PROGRESS -> Ui106ReaderTextAction(
                stringResource(R.string.knowledge_index_progress),
                onIndexInfo ?: onReindex,
                enabled = onIndexInfo != null || !indexBusy,
            )
            KnowledgeReaderNext.INDEX_RESULT -> Ui106ReaderTextAction(
                stringResource(R.string.knowledge_index_result),
                onIndexInfo ?: onReindex,
                enabled = onIndexInfo != null || !indexBusy,
            )
            KnowledgeReaderNext.SEARCH_BODY -> Unit
        }
        if (onOpenOriginal != null) {
            Ui106ReaderTextAction(
                stringResource(R.string.knowledge_open_original),
                onOpenOriginal,
                enabled = !openingOriginal,
                busy = openingOriginal,
            )
        }
    }
}

@Composable
internal fun Ui106ReaderTextAction(label: String, onClick: () -> Unit, enabled: Boolean = true, busy: Boolean = false) {
    Row(
        modifier = Modifier
            .heightIn(min = MuseIconSizes.touchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(MuseIconSizes.iconSmall), strokeWidth = MuseIconSizes.progressStroke)
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun Ui106ReaderNotice(text: String, isError: Boolean = false) {
    Text(
        text,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

internal data class Ui106ReaderMatch(
    val passage: KnowledgeSearchPassage,
    val terms: List<String>,
    val bodyOffset: Int? = null,
) {
    val bodyMatch: IntRange?
        get() {
            val offset = bodyOffset ?: return null
            val range = passage.matchedRange ?: return null
            return offset until (offset + range.last - range.first + 1)
        }
}

@Composable
internal fun Ui106ReaderPassage(position: String, passage: KnowledgeSearchPassage, terms: List<String>) {
    val lineColor = MaterialTheme.colorScheme.outline
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MuseShapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .drawBehind {
                    val stroke = MuseQuoteTokens.barWidth.toPx()
                    val halfStroke = stroke / 2
                    val x = if (layoutDirection == LayoutDirection.Ltr) halfStroke else size.width - halfStroke
                    drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = stroke)
                }
                .padding(horizontal = MuseQuoteTokens.barGap, vertical = MuseQuoteTokens.paddingVertical),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(position, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer {
                Text(highlightKnowledgeTerms(passage.text, terms, passage.matchedRange), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

internal data class KnowledgeReaderJump(val offset: Int, val highlight: Boolean)

@Composable
internal fun Ui106ReaderBody(
    body: String,
    pageStart: Int,
    terms: List<String>,
    activeMatch: IntRange?,
    marks: List<KnowledgeReaderMark>,
    typeSize: KnowledgeReaderTypeSize,
    scroll: ScrollState,
    viewportTop: () -> Float,
    pendingJump: KnowledgeReaderJump?,
    onJumpHandled: () -> Unit,
    isJumpCurrent: (KnowledgeReaderJump) -> Boolean = { true },
    onPosition: suspend (Int) -> Unit,
) {
    val style = when (typeSize) {
        KnowledgeReaderTypeSize.SMALL -> MaterialTheme.typography.bodyMedium
        KnowledgeReaderTypeSize.STANDARD -> MaterialTheme.typography.bodyLarge
        KnowledgeReaderTypeSize.LARGE -> MaterialTheme.typography.titleLarge
    }
    var layout by remember(body, pageStart, typeSize) { mutableStateOf<TextLayoutResult?>(null) }
    var offsetInContent by remember(body, pageStart) { mutableStateOf<Float?>(null) }
    val marked = highlightKnowledgeTerms(body, terms)
    val highlight = MaterialTheme.statusColors.highlight
    val activeStyle = MuseInlineTextStyles.strong.copy(
        background = MaterialTheme.colorScheme.primary,
        color = MaterialTheme.colorScheme.onPrimary,
        textDecoration = TextDecoration.Underline,
    )
    val decorated = remember(marked, marks, highlight, pageStart, activeMatch, activeStyle) {
        buildAnnotatedString {
            append(marked)
            marks.forEach { mark ->
                val start = (mark.start - pageStart).coerceAtLeast(0)
                val end = (mark.end - pageStart).coerceAtMost(body.length)
                if (start < end) {
                    val span = when (mark.kind) {
                        KnowledgeReaderMarkKind.HIGHLIGHT -> SpanStyle(background = highlight)
                        KnowledgeReaderMarkKind.NOTE -> SpanStyle(textDecoration = TextDecoration.Underline)
                        KnowledgeReaderMarkKind.FAVORITE -> SpanStyle(background = highlight, textDecoration = TextDecoration.Underline)
                    }
                    addStyle(span, start, end)
                }
            }
            if (activeMatch != null) {
                val start = (activeMatch.first - pageStart).coerceAtLeast(0)
                val end = (activeMatch.last + 1 - pageStart).coerceAtMost(body.length)
                if (start < end) addStyle(activeStyle, start, end)
            }
        }
    }
    var landedOffset by remember(body, pageStart) { mutableStateOf<Int?>(null) }
    var landingCount by remember(body, pageStart) { mutableIntStateOf(0) }
    val dragging by scroll.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(pendingJump, pageStart, layout, offsetInContent, dragging) {
        if (dragging) landedOffset = null
        val target = pendingJump?.takeIf(isJumpCurrent) ?: return@LaunchedEffect
        if (dragging || scroll.isScrollInProgress || body.isEmpty()) {
            onJumpHandled()
            return@LaunchedEffect
        }
        val measured = layout ?: return@LaunchedEffect
        val top = offsetInContent ?: return@LaunchedEffect
        val localOffset = (target.offset - pageStart).coerceIn(0, body.lastIndex)
        val line = measured.getLineForOffset(localOffset)
        scroll.scrollTo((top + measured.getLineTop(line)).roundToInt().coerceAtLeast(0))
        if (!isJumpCurrent(target)) return@LaunchedEffect
        landedOffset = localOffset.takeIf { target.highlight }
        landingCount++
        onJumpHandled()
    }
    LaunchedEffect(body, pageStart, layout, offsetInContent, pendingJump) {
        val measured = layout ?: return@LaunchedEffect
        val top = offsetInContent ?: return@LaunchedEffect
        if (pendingJump != null) return@LaunchedEffect
        snapshotFlow {
            if (scroll.isScrollInProgress) return@snapshotFlow null
            val line = measured.getLineForVerticalPosition((scroll.value - top).coerceAtLeast(0f))
            pageStart + measured.getLineStart(line)
        }.collect { offset -> offset?.let { onPosition(it) } }
    }
    SelectionContainer {
        Text(
            text = decorated,
            modifier = Modifier.fillMaxWidth()
                .onGloballyPositioned { coordinates ->
                    offsetInContent = coordinates.positionInRoot().y - viewportTop() + scroll.value
                }
                .knowledgeLandingHighlight(landingCount, landedOffset, highlight) { layout },
            style = style,
            onTextLayout = { layout = it },
        )
    }
}
